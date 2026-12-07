"""Hosted CI/显式本地集成：随机临时 Docker 资源与空库，不使用部署配置。"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import uuid

from backup_safety import checked_path, read_checked, write_exclusive

MYSQL = "mysql:8.4.9@sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084"
MAVEN = "maven:3.9.11-eclipse-temurin-17@sha256:e4a7ace3dc0d645ed97f8d9ad0b0d3f0b14fa8d150138f27f116d7105a639b82"
ROOT = Path(__file__).absolute().parents[2]
LABEL = "cn.meijia.buildcare.ci"


def run(arguments, *, quiet=False, check=True, timeout=900):
    result = subprocess.run(arguments, cwd=ROOT, stdout=subprocess.PIPE if quiet else None,
                            stderr=subprocess.PIPE if quiet else None, timeout=timeout)
    if check and result.returncode:
        raise RuntimeError("隔离集成命令失败；不输出原始配置或数据库错误。")
    return result


class SafeParser(argparse.ArgumentParser):
    def error(self, message):
        raise SystemExit("隔离测试参数无效；仅接受 --local 与可选 --keep-cache，未操作 Docker。")


def options(arguments):
    parser = SafeParser(description=__doc__)
    parser.add_argument("--local", action="store_true", help="显式启用本地隔离空库测试")
    parser.add_argument("--keep-cache", action="store_true", help="仅本地：复用本项目.runtime/ci-api/m2，不复用部署卷")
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
            # 只有 Maven 另接 bridge 下载依赖；MySQL 仍在 internal 网络，无宿主端口。
            user = [] if os.name == "nt" else ["--user", str(os.getuid()) + ":" + str(os.getgid())]
            run(["docker", "create", "--name", maven, "--network", identifier, "--label", LABEL + "=" + identifier,
                 "--memory", "1536m", "--cpus", "2", *user, "--entrypoint", "mvn",
                 "--mount", "type=bind,source=" + str(source) + ",target=/workspace",
                 "--mount", "type=bind,source=" + str(cache) + ",target=/ci-cache", "--workdir", "/workspace",
                 "-e", "TEST_DB_URL=jdbc:mysql://mysql:3306/nux_buildcare_test?useUnicode=true&characterEncoding=UTF-8&allowPublicKeyRetrieval=true&sslMode=DISABLED",
                 "-e", "TEST_DB_USERNAME=buildcare_test", "-e", "TEST_DB_PASSWORD=ci-user-fixture-only", MAVEN, "-B", "-ntp", "-Duser.home=/tmp", "-Dmaven.repo.local=/ci-cache", "-Pintegration", "verify"], quiet=True)
            run(["docker", "network", "connect", "bridge", maven], quiet=True)
            run(["docker", "start", "-a", maven])
            finished = run(["docker", "inspect", "--format", "{{.State.ExitCode}}", maven], quiet=True)
            if finished.stdout.strip() != b"0":
                raise RuntimeError("隔离 Maven 测试未通过。")
        finally:
            cleanup(identifier, (maven, mysql))
    print("隔离空库集成验证通过；本次临时容器/网络已清理，运行数据库未使用。")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired):
        raise SystemExit("临时集成验证未完成；未读取部署凭证或操作生产服务。") from None
