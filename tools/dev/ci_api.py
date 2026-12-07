"""Hosted CI/显式本地集成：随机临时 Docker 资源与空库，不使用部署配置。"""
from __future__ import annotations

import argparse
from io import BytesIO
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import uuid
import zipfile
import xml.etree.ElementTree as ET

from backup_safety import BackupPathError, checked_path, read_checked, write_exclusive

MYSQL = "mysql:8.4.9@sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084"
MAVEN = "maven:3.9.11-eclipse-temurin-17@sha256:e4a7ace3dc0d645ed97f8d9ad0b0d3f0b14fa8d150138f27f116d7105a639b82"
ROOT = Path(__file__).absolute().parents[2]
LABEL = "cn.meijia.buildcare.ci"
NOTIFICATION_UPGRADE_DATABASE = "nux_buildcare_notification_upgrade"


def run(arguments, *, quiet=False, check=True, timeout=900):
    result = subprocess.run(arguments, cwd=ROOT, stdout=subprocess.PIPE if quiet else None,
                            stderr=subprocess.PIPE if quiet else None, timeout=timeout)
    if check and result.returncode:
        raise RuntimeError("隔离集成命令失败；不输出原始配置或数据库错误。")
    return result


class SafeParser(argparse.ArgumentParser):
    def error(self, message):
        raise SystemExit("隔离测试参数无效；仅接受 --local、--keep-cache 与受限 --export-jar，未操作 Docker。")


def export_destination(root: Path, destination: Path) -> Path:
    root = root.absolute()
    checked_path(root, directory=True)
    if ".." in destination.parts or str(destination).startswith(("\\\\", "//")):
        raise ValueError("JAR导出路径不允许上级跳转或网络共享。")
    path = destination if destination.is_absolute() else root / destination
    path = path.absolute()
    try:
        relative = path.relative_to(root.absolute())
    except ValueError:
        raise ValueError("JAR导出路径必须位于本项目.runtime目录内。") from None
    if len(relative.parts) < 2 or relative.parts[0].casefold() != ".runtime" or path.suffix.casefold() != ".jar":
        raise ValueError("JAR仅可导出为项目.runtime内的.jar文件。")
    checked_path(path, missing=True)
    if path.exists():
        raise ValueError("CI导出JAR已存在；不覆盖历史产物。")
    return path


def report_counts(workspace: Path, report_directory: str) -> dict:
    directory = checked_path(workspace / "target" / report_directory, directory=True)
    reports = sorted(directory.glob("TEST-*.xml"))
    if not reports:
        raise ValueError("CI构建缺少预期的Maven测试报告。")
    totals = {name: 0 for name in ("tests", "failures", "errors", "skipped")}
    for report in reports:
        raw = read_checked(checked_path(report), maximum=4 * 1024 * 1024)
        if b"<!DOCTYPE" in raw.upper() or b"<!ENTITY" in raw.upper():
            raise ValueError("Maven测试报告包含不允许的XML声明。")
        try:
            suite = ET.fromstring(raw)
            if suite.tag != "testsuite":
                raise ValueError
            for name in totals:
                value = suite.attrib.get(name)
                if value is None and name == "tests":
                    value = str(len(suite.findall("testcase")))
                number = int(value or "0")
                if number < 0:
                    raise ValueError
                totals[name] += number
        except (ET.ParseError, TypeError, ValueError):
            raise ValueError("Maven测试报告格式无效。") from None
    if totals["tests"] <= 0 or any(totals[name] != 0 for name in ("failures", "errors", "skipped")):
        raise ValueError("Maven测试报告不是非空全绿结果。")
    return totals


def ci_source_manifest(workspace: Path) -> dict:
    files = []
    pom = checked_path(workspace / "pom.xml")
    files.append({"path": "pom.xml", "sha256": hashlib.sha256(read_checked(pom, maximum=1024 * 1024)).hexdigest()})
    source = checked_path(workspace / "src", directory=True)
    for parent, directories, names in os.walk(source, followlinks=False):
        for name in directories:
            checked_path(Path(parent) / name, directory=True)
        for name in names:
            path = checked_path(Path(parent) / name)
            relative = path.relative_to(workspace).as_posix()
            files.append({"path": relative, "sha256": hashlib.sha256(read_checked(path, maximum=16 * 1024 * 1024)).hexdigest()})
    files.sort(key=lambda item: item["path"])
    if len(files) < 2 or not any(item["path"].startswith("src/") for item in files):
        raise ValueError("CI隔离源码输入清单为空或不完整。")
    return {"scope": "ISOLATED_PUBLIC_POM_SRC_ONLY", "files": files}


def export_ci_jar(root: Path, workspace: Path, build_jar: Path, destination: Path) -> tuple[Path, str]:
    """排他导出本次隔离workspace产物，并写入对应源码清单与测试收据。"""
    output = export_destination(root, destination)
    artifact = checked_path(build_jar)
    data = read_checked(artifact, maximum=256 * 1024 * 1024)
    try:
        with zipfile.ZipFile(BytesIO(data)) as jar:
            if jar.testzip() is not None:
                raise ValueError("CI产物JAR校验失败。")
            names = [item.filename.rstrip("/").casefold() for item in jar.infolist()]
            if len(names) != len(set(names)):
                raise ValueError("CI产物JAR含重复路径。")
    except zipfile.BadZipFile:
        raise ValueError("CI产物不是有效JAR。") from None
    workspace = checked_path(workspace, directory=True)
    manifest = ci_source_manifest(workspace)
    counts = {
        "surefire-reports": report_counts(workspace, "surefire-reports"),
        "failsafe-reports": report_counts(workspace, "failsafe-reports"),
    }
    manifest_bytes = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    receipt = {
        "schemaVersion": 1,
        "sourceFiles": len(manifest["files"]),
        "sourceManifestMatchesCurrent": True,
        "sourceManifestSha256": hashlib.sha256(manifest_bytes).hexdigest(),
        "counts": counts,
        "finalJarSha256": hashlib.sha256(data).hexdigest(),
        "artifactOrigin": output.relative_to(root.absolute()).as_posix(),
    }
    receipt_bytes = (json.dumps(receipt, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    sidecars = (output.parent / "ci-source-manifest.json", output.parent / "final-jar-evidence.json")
    output.parent.mkdir(parents=True, exist_ok=True)
    for path in (output, *sidecars):
        checked_path(path, missing=True)
        if path.exists():
            raise ValueError("CI导出JAR或证据已存在；不覆盖历史产物。")
    try:
        write_exclusive(output, data)
        write_exclusive(sidecars[0], manifest_bytes)
        write_exclusive(sidecars[1], receipt_bytes)
    except (FileExistsError, BackupPathError, OSError):
        raise ValueError("CI导出目标已存在或路径安全检查失败；未覆盖。") from None
    return output, hashlib.sha256(data).hexdigest()


def options(arguments):
    parser = SafeParser(description=__doc__)
    parser.add_argument("--local", action="store_true", help="显式启用本地隔离空库测试")
    parser.add_argument("--keep-cache", action="store_true", help="仅本地：复用本项目.runtime/ci-api/m2，不复用部署卷")
    parser.add_argument("--export-jar", type=Path, metavar="RUNTIME_JAR", help="仅本地CI通过后，将本次隔离构建JAR排他导出到项目.runtime")
    value = parser.parse_args(arguments)
    if value.keep_cache and not value.local:
        parser.error("--keep-cache 必须与 --local 一起使用")
    if value.local:
        if sys.platform not in ("linux", "win32"):
            raise SystemExit("本地隔离测试仅支持 Linux 或 Windows 的 Linux Docker 引擎。")
    else:
        if sys.platform != "linux" or os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted":
            raise SystemExit("默认仅允许 GitHub Hosted Linux CI；本机须显式传入 --local。")
        workspace = os.environ.get("GITHUB_WORKSPACE", "")
        if not workspace or Path(workspace).absolute() != ROOT:
            raise SystemExit("CI 工作目录不匹配，未操作 Docker。")
    if value.export_jar is not None:
        if not value.local:
            parser.error("--export-jar 仅允许显式本地隔离CI。")
        try:
            value.export_jar = export_destination(ROOT, value.export_jar)
        except (ValueError, BackupPathError):
            parser.error("--export-jar 必须指向本项目内安全的.runtime/*.jar目标；未操作Docker。")
    return value


def stage_sources(destination):
    """仅复制 pom/src，先逐层拒绝链接；根.env/target/部署配置永不挂载。"""
    source = checked_path(ROOT / "services/api", directory=True)
    destination.mkdir()
    write_exclusive(destination / "pom.xml", read_checked(source / "pom.xml", maximum=1024 * 1024))
    tree = checked_path(source / "src", directory=True)
    for parent, directories, files in os.walk(tree, followlinks=False):
        for name in directories:
            checked_path(Path(parent) / name, directory=True)
            if name.startswith("."):
                raise ValueError("测试源码不允许隐藏目录。")
        target = destination / Path(parent).relative_to(source)
        target.mkdir(parents=True, exist_ok=True)
        for name in files:
            if name.startswith(".") or Path(name).suffix.lower() in {".key", ".pem", ".p12", ".pfx", ".env"}:
                raise ValueError("测试源码包含不允许交给容器的文件。")
            write_exclusive(target / name, read_checked(Path(parent) / name, maximum=16 * 1024 * 1024))


def cache_directory(temporary, keep):
    path = ROOT / ".runtime/ci-api/m2" if keep else temporary / "m2"
    checked_path(path, directory=True, missing=True)
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    return checked_path(path, directory=True)


def cleanup(identifier, containers):
    """名称和本次随机标签同时匹配才删除；不枚举其他项目资源。"""
    complete = True
    for kind, name in [("container", item) for item in containers] + [("network", identifier)]:
        try:
            location = ".Config.Labels" if kind == "container" else ".Labels"
            found = run(["docker", kind, "inspect", "--format", '{{ index ' + location + ' "' + LABEL + '" }}', name], quiet=True, check=False, timeout=15)
            if found.returncode:
                error = found.stderr or b""
                missing = name.encode("ascii") in error and (b"No such" in error or b"not found" in error)
                if not missing:
                    complete = False
                continue
            if found.stdout.strip() != identifier.encode("ascii"):
                complete = False
                continue
            command = ["docker", "rm", "-f", name] if kind == "container" else ["docker", "network", "rm", name]
            if run(command, quiet=True, check=False, timeout=30).returncode:
                complete = False
        except (OSError, subprocess.TimeoutExpired):
            complete = False
    if not complete:
        raise RuntimeError("隔离测试资源未确认全部清理；只核查本次随机名称和标签。")


def provision_notification_upgrade_database(mysql):
    """只在刚建好的随机tmpfs夹具中增设空库；既有测试账号仅追加该库范围授权。"""
    statement = ("CREATE DATABASE " + NOTIFICATION_UPGRADE_DATABASE
                 + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
                   "GRANT ALL PRIVILEGES ON " + NOTIFICATION_UPGRADE_DATABASE
                 + ".* TO 'buildcare_test'@'%';")
    # 不用IF NOT EXISTS：若随机夹具中已存在该库，失败而不是复用未知状态。
    run(["docker", "exec", mysql, "sh", "-c",
         'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --protocol=socket -uroot --batch --skip-column-names -e "$1"',
         "buildcare-create-upgrade-fixture", statement], quiet=True, timeout=15)


def main(arguments=None):
    value = options(sys.argv[1:] if arguments is None else arguments)
    checked_path(ROOT, directory=True)
    identifier = "buildcare-ci-" + uuid.uuid4().hex
    if not re.fullmatch(r"buildcare-ci-[0-9a-f]{32}", identifier):
        raise SystemExit("CI 随机资源名无效。")
    mysql, maven = identifier + "-mysql", identifier + "-maven"
    print("本次隔离资源编号：" + identifier, flush=True)
    with tempfile.TemporaryDirectory(prefix="buildcare-ci-api-") as temporary_name:
        temporary = Path(temporary_name)
        source = temporary / "workspace"
        stage_sources(source)
        cache = cache_directory(temporary, value.keep_cache)
        if any(any(character in str(path) for character in ",\r\n\0") for path in (source, cache)):
            raise ValueError("Docker 测试挂载路径不允许分隔字符。")
        try:
            run(["docker", "pull", MYSQL])
            run(["docker", "pull", MAVEN])
            run(["docker", "network", "create", "--internal", "--label", LABEL + "=" + identifier, identifier], quiet=True)
            run(["docker", "run", "-d", "--name", mysql, "--network", identifier, "--network-alias", "mysql", "--label", LABEL + "=" + identifier,
                 "--tmpfs", "/var/lib/mysql:rw,nosuid,nodev,size=1024m", "-e", "MYSQL_ROOT_PASSWORD=ci-root-fixture-only", "-e", "MYSQL_DATABASE=nux_buildcare_test",
                 "-e", "MYSQL_USER=buildcare_test", "-e", "MYSQL_PASSWORD=ci-user-fixture-only", MYSQL, "--skip-log-bin"], quiet=True)
            deadline = time.monotonic() + 150
            while True:
                ready = run(["docker", "exec", mysql, "sh", "-c", 'MYSQL_PWD="$MYSQL_PASSWORD" mysql --protocol=socket -ubuildcare_test --database=nux_buildcare_test --batch --skip-column-names -e "SELECT 1"'], quiet=True, check=False, timeout=10)
                if ready.returncode == 0 and ready.stdout.strip() == b"1":
                    break
                if time.monotonic() >= deadline:
                    raise RuntimeError("隔离 MySQL 未在期限内就绪。")
                time.sleep(2)
            provision_notification_upgrade_database(mysql)
            # 只有 Maven 另接 bridge 下载依赖；MySQL 仍在 internal 网络，无宿主端口。
            user = [] if os.name == "nt" else ["--user", str(os.getuid()) + ":" + str(os.getgid())]
            run(["docker", "create", "--name", maven, "--network", identifier, "--label", LABEL + "=" + identifier,
                 "--memory", "1536m", "--cpus", "2", *user, "--entrypoint", "mvn",
                 "--mount", "type=bind,source=" + str(source) + ",target=/workspace",
                 "--mount", "type=bind,source=" + str(cache) + ",target=/ci-cache", "--workdir", "/workspace",
                 "-e", "TEST_DB_URL=jdbc:mysql://mysql:3306/nux_buildcare_test?useUnicode=true&characterEncoding=UTF-8&allowPublicKeyRetrieval=true&sslMode=DISABLED",
                 "-e", "TEST_NOTIFICATION_UPGRADE_DB_URL=jdbc:mysql://mysql:3306/" + NOTIFICATION_UPGRADE_DATABASE + "?useUnicode=true&characterEncoding=UTF-8&allowPublicKeyRetrieval=true&sslMode=DISABLED",
                 "-e", "TEST_DB_USERNAME=buildcare_test", "-e", "TEST_DB_PASSWORD=ci-user-fixture-only", MAVEN, "-B", "-ntp", "-Duser.home=/tmp", "-Dmaven.repo.local=/ci-cache", "-Pintegration", "verify"], quiet=True)
            run(["docker", "network", "connect", "bridge", maven], quiet=True)
            run(["docker", "start", "-a", maven])
            finished = run(["docker", "inspect", "--format", "{{.State.ExitCode}}", maven], quiet=True)
            if finished.stdout.strip() != b"0":
                raise RuntimeError("隔离 Maven 测试未通过。")
            if value.export_jar is not None:
                built = checked_path(source / "target/buildcare-p0-api-0.1.0-SNAPSHOT.jar")
                output, digest = export_ci_jar(ROOT, source, built, value.export_jar)
                print("隔离CI JAR及源码/测试证据已排他导出：" + output.relative_to(ROOT).as_posix()
                      + " SHA256=" + digest, flush=True)
        finally:
            cleanup(identifier, (maven, mysql))
    print("隔离空库集成验证通过；本次临时容器/网络已清理，运行数据库未使用。")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired):
        raise SystemExit("临时集成验证未完成；未读取部署凭证或操作生产服务。") from None
