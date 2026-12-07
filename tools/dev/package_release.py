"""打包已提交源码与既有验证产物；拒绝凭证、链接及漂移，不宣称真实环境验收。"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import subprocess
import uuid
import zipfile

# 不 resolve：否则会在检查前消除仓库祖先的 junction/symlink 证据。
ROOT = Path(__file__).absolute().parents[2]
JAR = "services/api/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar"
DIST = "apps/web/dist"
MANIFEST = "release-manifest.json"
MODE = "RECOVERED_EXISTING_ARTIFACTS"
FORBIDDEN_DIRS = {".private", ".runtime", "runtime", "backups", "node_modules", ".git", ".ssh", ".m2", "coverage", ".vite", "__pycache__"}
PRIVATE_KEY = re.compile(rb"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$")


class ReleaseError(RuntimeError):
    """错误只包含路径/检查名称，绝不包含文件内容。"""


def git(root: Path, *args: str) -> bytes:
    return subprocess.check_output(["git", *args], cwd=root, stderr=subprocess.DEVNULL)


def checked_path(root: Path, path: Path, *, missing: bool = False) -> Path:
    """逐层 lstat；既检查最终文件，也检查仓库和输出目录的全部祖先。"""
    if ".." in root.parts or ".." in path.parts:
        raise ReleaseError("拒绝上级路径。")
    root, path = root.absolute(), path.absolute()
    if ".." in path.parts or str(path).startswith(("\\\\", "//")):
        raise ReleaseError("拒绝上级或网络路径。")
    try:
        path.relative_to(root)
    except ValueError:
        raise ReleaseError("路径超出本项目目录。") from None
    current = Path(path.anchor)
    for index, part in enumerate(path.parts[1:]):
        current = current / part
        try:
            info = current.lstat()
        except FileNotFoundError:
            if missing:
                continue
            raise ReleaseError("部署输入缺失。") from None
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 0x400:
            raise ReleaseError("拒绝符号链接或Windows重解析点（含祖先目录）。")
        final = index == len(path.parts) - 2
        if not final and not stat.S_ISDIR(info.st_mode):
            raise ReleaseError("路径祖先不是普通目录。")
        if final and not (stat.S_ISDIR(info.st_mode) or stat.S_ISREG(info.st_mode)):
            raise ReleaseError("拒绝特殊文件。")
        if stat.S_ISREG(info.st_mode) and info.st_nlink != 1:
            raise ReleaseError("拒绝硬链接文件。")
    return path


def archive_name(name: str) -> PurePosixPath:
    path = PurePosixPath(name)
    if not name or "\\" in name or ":" in name or path.is_absolute() or any(x in {"", ".", ".."} for x in name.split("/")):
        raise ReleaseError("归档路径不安全。")
    if any(part.endswith((".", " ")) for part in path.parts):
        raise ReleaseError("归档路径存在Windows名称歧义。")
    if any(re.fullmatch(r"(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])", part.split(".")[0]) for part in path.parts):
        raise ReleaseError("归档路径含Windows保留设备名。")
    return path


def allowed_name(name: str, *, artifact: bool = False) -> None:
    path = archive_name(name)
    parts, filename = [x.casefold() for x in path.parts], path.name.casefold()
    if any(x in FORBIDDEN_DIRS for x in parts) or any(parts[i:i + 2] == ["evidence", "raw"] for i in range(len(parts) - 1)):
        raise ReleaseError("部署清单含禁止目录。")
    if any(x == ".env" or x.startswith(".env.") and not x.endswith(".example") for x in parts[:-1]):
        raise ReleaseError("部署清单含环境目录。")
    if filename == MANIFEST or filename in {".envrc", ".npmrc", ".netrc", ".pypirc", "id_rsa", "id_ed25519", "id_ecdsa", "authorized_keys"}:
        raise ReleaseError("部署清单含敏感或保留文件名。")
    if filename.startswith(".env") and not (filename == ".env.example" or filename.startswith(".env.") and filename.endswith(".example")):
        raise ReleaseError("部署清单含本机环境文件。")
    if path.suffix.casefold() in {".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".log", ".pyc", ".dump", ".bak", ".backup"} or filename.endswith((".delivery.json", ".invite.sql")) or re.fullmatch(r"ssh_host_.+_key", filename):
        raise ReleaseError("部署清单含凭证、备份或运行文件。")
    if any(x in {"target", "dist"} for x in parts) and not artifact:
        raise ReleaseError("构建产物不得作为已跟踪源码混入。")
    if artifact and name != JAR and not name.startswith(DIST + "/"):
        raise ReleaseError("构建产物超出批准范围。")


def read_checked(root: Path, path: Path) -> bytes:
    checked_path(root, path)
    before = path.stat()
    if not stat.S_ISREG(before.st_mode):
        raise ReleaseError("部署输入不是普通文件。")
    with path.open("rb") as source:
        opened = os.fstat(source.fileno())
        if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) != (opened.st_dev, opened.st_ino, opened.st_size, opened.st_mtime_ns):
            raise ReleaseError("部署输入在打开前发生变化。")
        data = source.read()
        after = os.fstat(source.fileno())
    checked_path(root, path)
    latest = path.stat()
    fields = lambda info: (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_nlink)
    if fields(before) != fields(after) or fields(after) != fields(latest):
        raise ReleaseError("部署输入在读取期间发生变化。")
    if PRIVATE_KEY.search(data):
        raise ReleaseError("部署输入含私钥内容，已拒绝打包。")
    return data


def file_record(root: Path, name: str, path: Path | None = None) -> dict:
    data = read_checked(root, root / name if path is None else path)
    return {"path": name, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def web_input(root: Path, web_dist: Path | None = None) -> Path:
    directory = root / DIST if web_dist is None else web_dist
    if not directory.is_absolute():
        directory = root / directory
    directory = checked_path(root, directory)
    relative = directory.relative_to(root).as_posix()
    # 只豁免专用构建暂存目录.runtime，不能把凭证/备份目录指定成H5输入。
    if relative != DIST:
        inspection_name = "build-staging/" + relative.removeprefix(".runtime/") if relative.startswith(".runtime/") else relative
        allowed_name(inspection_name + "/placeholder", artifact=relative.startswith(DIST + "/"))
    if not directory.is_dir():
        raise ReleaseError("H5构建输入不是普通目录。")
    return directory


def artifact_path(root: Path, name: str, web_dist: Path) -> Path:
    return web_dist / name.removeprefix(DIST + "/") if name.startswith(DIST + "/") else root / name


def walk_files(root: Path, directory: Path, base: Path | None = None) -> list[str]:
    checked_path(root, directory)
    if not directory.is_dir():
        raise ReleaseError("H5构建目录缺失。")
    result = []
    base = directory if base is None else base
    for path in sorted(directory.iterdir()):
        checked_path(root, path)
        name = DIST + "/" + path.relative_to(base).as_posix()
        if path.is_dir():
            # 先检查名称再遍历，不进入伪装的私密目录。
            allowed_name(name + "/placeholder", artifact=True)
            result.extend(walk_files(root, path, base))
        else:
            result.append(name)
    return result


def check_jar(root: Path) -> None:
    checked_path(root, root / JAR)
    try:
        with zipfile.ZipFile(root / JAR) as jar:
            names = set()
            for item in jar.infolist():
                name = item.filename.rstrip("/")
                archive_name(name)
                if name.casefold() in names:
                    raise ReleaseError("运行JAR包含重复路径。")
                names.add(name.casefold())
                if "test-classes" in name or re.search(r"(?:Test|IT)(?:\$[^/]*)?\.class$", name) and name.startswith("BOOT-INF/classes/"):
                    raise ReleaseError("运行JAR不得包含测试适配器。")
                if name.startswith("BOOT-INF/classes/") and not item.is_dir():
                    allowed_name(name)
                    if PRIVATE_KEY.search(jar.read(item)):
                        raise ReleaseError("运行JAR含私钥内容。")
            if jar.testzip() is not None:
                raise ReleaseError("运行JAR校验失败。")
    except zipfile.BadZipFile:
        raise ReleaseError("API产物不是有效JAR。") from None


def clean_commit(root: Path) -> str:
    checked_path(root, root)
    if git(root, "status", "--porcelain").strip():
        raise ReleaseError("请先完成阶段测试及Git提交，再记录产物或生成部署包。")
    if any(x and (x[0].islower() or x[0] == "S") for x in git(root, "ls-files", "-v", "-z").decode("utf-8").split("\0")):
        raise ReleaseError("Git存在跳过工作区核验的标记，不能证明提交与源码一致。")
    return git(root, "rev-parse", "HEAD").decode("ascii").strip()


def capture(root: Path, web_dist: Path | None = None) -> dict:
    directory = web_input(root, web_dist)
    sources = sorted(x for x in git(root, "ls-files", "-z").decode("utf-8").split("\0") if x)
    artifacts = sorted([JAR] + walk_files(root, directory))
    if DIST + "/index.html" not in artifacts:
        raise ReleaseError("H5构建缺少index.html。")
    # 全部名称先过闸，再读取任何文件；已跟踪凭证也不能被读取或打包。
    for name in sources:
        allowed_name(name)
    for name in artifacts:
        allowed_name(name, artifact=True)
    names = sources + artifacts
    if len({x.casefold() for x in names}) != len(names):
        raise ReleaseError("部署清单有重复或大小写冲突路径。")
    check_jar(root)
    return {"webDistInput": directory.relative_to(root).as_posix(), "sourceFiles": [file_record(root, x) for x in sources],
            "artifacts": [file_record(root, x, artifact_path(root, x, directory)) for x in artifacts]}


def output_dir(root: Path) -> Path:
    out = checked_path(root, root / ".runtime/releases", missing=True)
    out.mkdir(parents=True, exist_ok=True)
    return checked_path(root, out)


def provenance_path(root: Path, commit: str) -> Path:
    return root / ".runtime/releases" / f"build-provenance-{commit[:12]}.json"


def validate_provenance(provenance: dict, commit: str, state: dict) -> None:
    if (not isinstance(provenance, dict) or provenance.get("schemaVersion") != 1
            or provenance.get("sourceCommit") != commit or provenance.get("evidenceMode") != MODE
            or not provenance.get("limitations") or any(provenance.get(key) != value for key, value in state.items())):
        raise ReleaseError("源码或构建产物与证据快照不符；停止打包。")
    archive_name(provenance["webDistInput"])
    records = {x["path"]: x for x in state["sourceFiles"]}
    evidence = provenance.get("testEvidence")
    if not isinstance(evidence, list) or not evidence or any(not isinstance(x, dict) or not x.get("path", "").startswith("docs/testing/") or records.get(x.get("path")) != x for x in evidence):
        raise ReleaseError("产物快照缺少匹配的已提交测试证据。")


def record_evidence(root: Path, evidence: list[str], web_dist: Path | None = None) -> Path:
    """恢复证据快照，不伪称事后快照能证明历史编译输入。"""
    commit = clean_commit(root)
    state = capture(root, web_dist)
    source_records = {x["path"]: x for x in state["sourceFiles"]}
    if not evidence or len(set(evidence)) != len(evidence) or any(x not in source_records or not x.startswith("docs/testing/") for x in evidence):
        raise ReleaseError("须指定已提交且无重复的docs/testing测试证据。")
    snapshot = {"schemaVersion": 1, "sourceCommit": commit, "recordedAt": datetime.now(timezone.utc).isoformat(),
                "evidenceMode": MODE,
                "limitations": "事后恢复的既有产物快照；关联历史测试证据并检测后续漂移，不能独立证明历史编译使用了该源码，也不是新的构建或测试通过记录。",
                "testEvidence": [source_records[x] for x in evidence], **state}
    if state != capture(root, web_dist) or clean_commit(root) != commit:
        raise ReleaseError("记录期间源码或产物发生变化。")
    output_dir(root)
    path = checked_path(root, provenance_path(root, commit), missing=True)
    try:
        with path.open("x", encoding="utf-8", newline="\n") as target:
            json.dump(snapshot, target, ensure_ascii=False, indent=2)
            target.write("\n")
    except FileExistsError:
        raise ReleaseError("同提交产物证据已存在，不覆盖。") from None
    return path


def verify_release(root: Path, package: Path) -> dict:
    checked_path(root, package)
    try:
        with zipfile.ZipFile(package) as archive:
            names = archive.namelist()
            if len({x.casefold() for x in names}) != len(names) or MANIFEST not in names:
                raise ReleaseError("部署包清单缺失或路径重复。")
            if any(item.is_dir() or stat.S_IFMT(item.external_attr >> 16) not in {0, stat.S_IFREG} for item in archive.infolist()):
                raise ReleaseError("部署包包含目录、链接或特殊文件。")
            manifest = json.loads(archive.read(MANIFEST))
            records = manifest["files"]
            expected = {x["path"]: x for x in records}
            if len(expected) != len(records) or set(names) != set(expected) | {MANIFEST}:
                raise ReleaseError("部署包实际内容与清单不符。")
            if manifest["phase"] != "P0_LOCAL_ONLY" or manifest["externalAcceptance"] != "BLOCKED" or manifest["containsCredentials"] is not False:
                raise ReleaseError("部署包阶段边界错误。")
            if manifest["schemaVersion"] != 2 or not re.fullmatch(r"[0-9a-f]{40,64}", manifest["sourceCommit"]):
                raise ReleaseError("部署包版本或源码提交格式错误。")
            state = {"sourceFiles": [], "artifacts": []}
            for record in records:
                name = record["path"]
                state["artifacts" if name == JAR or name.startswith(DIST + "/") else "sourceFiles"].append(record)
            for entries in state.values():
                entries.sort(key=lambda x: x["path"])
            state["webDistInput"] = manifest["buildProvenance"]["webDistInput"]
            if not {JAR, DIST + "/index.html"}.issubset(expected):
                raise ReleaseError("部署包缺少API或H5必需产物。")
            validate_provenance(manifest["buildProvenance"], manifest["sourceCommit"], state)
            for name, record in expected.items():
                allowed_name(name, artifact=name == JAR or name.startswith(DIST + "/"))
                data = archive.read(name)
                if len(data) != record["bytes"] or hashlib.sha256(data).hexdigest() != record["sha256"]:
                    raise ReleaseError("部署包文件大小或SHA256不符。")
                if PRIVATE_KEY.search(data):
                    raise ReleaseError("部署包含私钥内容。")
            if archive.testzip() is not None:
                raise ReleaseError("部署包CRC校验失败。")
            return manifest
    except (zipfile.BadZipFile, KeyError, TypeError, ValueError, AttributeError):
        raise ReleaseError("部署包或清单格式无效。") from None


def package_release(root: Path, web_dist: Path | None = None) -> Path:
    commit = clean_commit(root)
    directory = web_input(root, web_dist)
    state = capture(root, directory)
    try:
        provenance = json.loads(read_checked(root, provenance_path(root, commit)))
    except (FileNotFoundError, ValueError, ReleaseError):
        raise ReleaseError("缺少有效产物证据快照，须先使用--record-evidence关联既有测试记录。") from None
    validate_provenance(provenance, commit, state)
    manifest = {"schemaVersion": 2, "sourceCommit": commit, "phase": "P0_LOCAL_ONLY", "externalAcceptance": "BLOCKED",
                "containsCredentials": False, "buildProvenance": provenance, "files": sorted(state["sourceFiles"] + state["artifacts"], key=lambda x: x["path"])}
    out = output_dir(root)
    package = checked_path(root, out / f"buildcare-p0-local-{commit[:8]}.zip", missing=True)
    if package.exists():
        raise ReleaseError("同提交部署包已存在，不覆盖。")
    temporary = out / f".buildcare-{uuid.uuid4().hex}.tmp"
    try:
        with zipfile.ZipFile(temporary, "x", zipfile.ZIP_DEFLATED) as archive:
            for record in manifest["files"]:
                data = read_checked(root, artifact_path(root, record["path"], directory))
                if len(data) != record["bytes"] or hashlib.sha256(data).hexdigest() != record["sha256"]:
                    raise ReleaseError("打包期间输入发生变化。")
                archive.writestr(record["path"], data)
            archive.writestr(MANIFEST, json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
        verify_release(root, temporary)
        if state != capture(root, directory) or clean_commit(root) != commit:
            raise ReleaseError("打包期间源码或产物发生变化。")
        # 排他创建，避免并发或同提交覆盖；失败时仅清除本次新建文件。
        created = False
        try:
            checked_path(root, package, missing=True)
            with package.open("xb") as target:
                created = True
                with temporary.open("rb") as source:
                    while data := source.read(1024 * 1024):
                        target.write(data)
            verify_release(root, package)
        except BaseException:
            if created:
                package.unlink()
            raise
    finally:
        if temporary.exists():
            temporary.unlink()
    return package


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--record-evidence", nargs="+", metavar="TEST_RECORD", help="关联已提交测试记录，恢复既有产物哈希快照；不等同重新构建")
    group.add_argument("--verify", type=Path, metavar="ZIP", help="独立检查部署ZIP路径、清单与逐文件SHA256")
    parser.add_argument("--web-dist", type=Path, metavar="DIRECTORY", help="本项目内已构建H5输入目录；归档路径仍为apps/web/dist，默认使用该目录")
    args = parser.parse_args()
    try:
        if args.record_evidence:
            print("已恢复既有产物证据快照：" + str(record_evidence(ROOT, args.record_evidence, args.web_dist)))
            print("模式：" + MODE + "；仅关联既有测试并检测后续漂移，不证明历史编译输入。")
        elif args.verify:
            if args.web_dist is not None:
                raise ReleaseError("独立验包不使用本机H5构建目录，请省略--web-dist。")
            manifest = verify_release(ROOT, args.verify.absolute())
            print("部署包清单及SHA256校验通过，文件数：" + str(len(manifest["files"])))
        else:
            package = package_release(ROOT, args.web_dist)
            print("P0本地部署包：" + str(package))
            print("SHA256：" + hashlib.sha256(read_checked(ROOT, package)).hexdigest())
    except (ReleaseError, OSError, subprocess.CalledProcessError) as error:
        message = str(error) if isinstance(error, ReleaseError) else "文件系统或Git检查失败；未输出系统错误原文。"
        raise SystemExit(message) from None


if __name__ == "__main__":
    main()
