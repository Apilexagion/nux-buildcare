"""打包已提交源码与既有验证产物；拒绝凭证、链接及漂移，不宣称真实环境验收。"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
from io import BytesIO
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
MODE = "CI_VERIFIED_ARTIFACTS"
RECOVERED_MODE = "RECOVERED_EXISTING_ARTIFACTS"
FORBIDDEN_DIRS = {".private", ".runtime", "runtime", "backups", "node_modules", ".git", ".ssh", ".m2", ".aws", ".azure", ".gnupg", ".kube", ".docker", "coverage", ".vite", "__pycache__", "secrets", "secret", "credentials", "credential", "certs", "certificates"}
PRIVATE_KEY = re.compile(rb"(?m)^-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\r?$")
SHA256 = re.compile(r"^[0-9a-f]{64}$")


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
    if filename == MANIFEST or filename in {
        ".envrc", ".npmrc", ".netrc", ".pypirc", ".pgpass", ".my.cnf", ".git-credentials",
        "credentials", "credentials.json", "secrets.json", "secret.json", "token.json",
        "service-account.json", "application-credentials.json", "client_secret.json", ".dockerconfigjson",
        "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", "id_xmss", "authorized_keys", "known_hosts",
    } or re.fullmatch(r"(?i:id_(?:rsa|ed25519|ecdsa|dsa|xmss)(?:[-_.].*)?)", filename):
        raise ReleaseError("部署清单含敏感或保留文件名。")
    if filename.startswith(".env") and not (filename == ".env.example" or filename.startswith(".env.") and filename.endswith(".example")):
        raise ReleaseError("部署清单含本机环境文件。")
    if path.suffix.casefold() in {
        ".pem", ".key", ".p12", ".pfx", ".p8", ".jks", ".jceks", ".keystore",
        ".sqlite", ".sqlite3", ".db", ".db3", ".mdb", ".log", ".pyc", ".dump", ".bak", ".backup",
    } or filename.endswith((".delivery.json", ".invite.sql", ".sql.gz", ".secret", ".token", ".credentials")) or re.fullmatch(r"(?:ssh_host_.+_key|id_(?:rsa|ed25519|ecdsa|dsa|xmss)(?:[-_.].*)?)", filename):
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


def api_jar_input(root: Path, api_jar: Path | None = None, *, strict: bool = False) -> tuple[Path, str]:
    path = root / JAR if api_jar is None else (api_jar if api_jar.is_absolute() else root / api_jar)
    path = checked_path(root, path)
    relative = path.relative_to(root).as_posix()
    if api_jar is not None and (not relative.startswith(".runtime/") or path.suffix.casefold() != ".jar"):
        raise ReleaseError("隔离API JAR必须是项目.runtime目录内的普通JAR文件。")
    if strict and not relative.startswith(".runtime/"):
        raise ReleaseError("CI验证的新包必须直接使用.runtime内的隔离API JAR。")
    return path, relative


def artifact_path(root: Path, name: str, web_dist: Path, api_jar: Path | None = None) -> Path:
    if name.startswith(DIST + "/"):
        return web_dist / name.removeprefix(DIST + "/")
    if name == JAR and api_jar is not None:
        return api_jar if api_jar.is_absolute() else root / api_jar
    return root / name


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


def check_jar(data: bytes) -> None:
    try:
        with zipfile.ZipFile(BytesIO(data)) as jar:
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


def capture(root: Path, web_dist: Path | None = None, api_jar: Path | None = None, *, strict_api_jar: bool = False) -> dict:
    directory = web_input(root, web_dist)
    jar_path, jar_input = api_jar_input(root, api_jar, strict=strict_api_jar)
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
    jar_data = read_checked(root, jar_path)
    check_jar(jar_data)
    jar_record = {"path": JAR, "bytes": len(jar_data), "sha256": hashlib.sha256(jar_data).hexdigest()}
    artifact_records = [jar_record if name == JAR else file_record(root, name, artifact_path(root, name, directory, jar_path)) for name in artifacts]
    return {"webDistInput": directory.relative_to(root).as_posix(), "sourceFiles": [file_record(root, x) for x in sources],
            "apiJarInput": jar_input, "artifacts": artifact_records}


def output_dir(root: Path) -> Path:
    out = checked_path(root, root / ".runtime/releases", missing=True)
    out.mkdir(parents=True, exist_ok=True)
    return checked_path(root, out)


def provenance_path(root: Path, commit: str) -> Path:
    return root / ".runtime/releases" / f"build-provenance-{commit[:12]}.json"


def validate_provenance(provenance: dict, commit: str, state: dict) -> None:
    if (not isinstance(provenance, dict) or provenance.get("schemaVersion") not in {1, 2}
            or provenance.get("sourceCommit") != commit or provenance.get("evidenceMode") not in {MODE, RECOVERED_MODE}
            or not provenance.get("limitations") or any(provenance.get(key) != value for key, value in state.items())):
        raise ReleaseError("源码或构建产物与证据快照不符；停止打包。")
    if provenance["schemaVersion"] == 1 and provenance["evidenceMode"] != RECOVERED_MODE:
        raise ReleaseError("旧版构建证据模式无效。")
    if provenance["schemaVersion"] == 2 and not isinstance(provenance.get("webDistInput"), str):
        raise ReleaseError("构建证据缺少H5输入目录。")
    if provenance["schemaVersion"] == 2 and not isinstance(provenance.get("apiJarInput"), str):
        raise ReleaseError("构建证据缺少API JAR输入路径。")
    if "apiJarInput" in provenance:
        archive_name(provenance["apiJarInput"])
    if "webDistInput" in provenance:
        archive_name(provenance["webDistInput"])
    records = {x["path"]: x for x in state["sourceFiles"]}
    evidence = provenance.get("testEvidence")
    if not isinstance(evidence, list) or not evidence or any(not isinstance(x, dict) or not x.get("path", "").startswith("docs/testing/") or records.get(x.get("path")) != x for x in evidence):
        raise ReleaseError("产物快照缺少匹配的已提交测试证据。")
    if provenance["evidenceMode"] == MODE:
        api_build = provenance.get("apiBuild")
        if not isinstance(api_build, dict) or not isinstance(api_build.get("jarSha256"), str) or not SHA256.fullmatch(api_build["jarSha256"]):
            raise ReleaseError("缺少匹配源码清单与最终JAR摘要的CI构建证据。")
        jar_records = {x["path"]: x for x in state["artifacts"]}
        if jar_records.get(JAR, {}).get("sha256") != api_build["jarSha256"]:
            raise ReleaseError("CI验证的JAR与部署JAR不一致。")
        if not provenance["apiJarInput"].startswith(".runtime/") or not provenance["apiJarInput"].casefold().endswith(".jar"):
            raise ReleaseError("新包的API JAR必须来自项目.runtime隔离产物。")
        expected_api = sorted([
            {"path": record["path"].removeprefix("services/api/"), "sha256": record["sha256"]}
            for record in state["sourceFiles"]
            if record["path"] == "services/api/pom.xml" or record["path"].startswith("services/api/src/")
        ], key=lambda item: item["path"])
        if api_build.get("sourceManifestFiles") != expected_api:
            raise ReleaseError("CI构建输入与部署源码不一致。")
        if (not isinstance(api_build.get("sourceManifestSha256"), str) or not SHA256.fullmatch(api_build["sourceManifestSha256"])
                or not isinstance(api_build.get("buildReceiptSha256"), str) or not SHA256.fullmatch(api_build["buildReceiptSha256"])):
            raise ReleaseError("CI证据摘要格式无效。")


def api_build_evidence(root: Path, state: dict, manifest_path: Path, receipt_path: Path) -> dict:
    """核验隔离CI源码清单/收据，并把匹配的输入摘要绑定到当前JAR。"""
    paths = []
    for candidate in (manifest_path, receipt_path):
        path = candidate if candidate.is_absolute() else root / candidate
        checked_path(root, path)
        relative = path.relative_to(root).as_posix()
        if not relative.startswith(".runtime/") or path.suffix.casefold() != ".json":
            raise ReleaseError("API构建证据必须是.runtime下的JSON文件。")
        paths.append((path, relative))
    try:
        manifest_bytes = read_checked(root, paths[0][0])
        receipt_bytes = read_checked(root, paths[1][0])
        manifest, receipt = json.loads(manifest_bytes), json.loads(receipt_bytes)
    except (OSError, ValueError, ReleaseError):
        raise ReleaseError("API CI构建证据缺失或格式无效。") from None
    files = manifest.get("files") if isinstance(manifest, dict) else None
    if not isinstance(files, list) or manifest.get("scope") != "ISOLATED_PUBLIC_POM_SRC_ONLY":
        raise ReleaseError("API CI输入清单范围无效。")
    normalized = []
    seen = set()
    for record in files:
        if (not isinstance(record, dict) or not isinstance(record.get("path"), str)
                or not isinstance(record.get("sha256"), str) or not SHA256.fullmatch(record["sha256"])):
            raise ReleaseError("API CI输入清单记录无效。")
        relative = archive_name(record["path"]).as_posix()
        if relative != "pom.xml" and not relative.startswith("src/"):
            raise ReleaseError("API CI输入清单超出pom/src范围。")
        folded = relative.casefold()
        if folded in seen:
            raise ReleaseError("API CI输入清单含重复路径。")
        seen.add(folded)
        normalized.append({"path": relative, "sha256": record["sha256"]})
    normalized.sort(key=lambda item: item["path"])
    expected = sorted([
        {"path": record["path"].removeprefix("services/api/"), "sha256": record["sha256"]}
        for record in state["sourceFiles"]
        if record["path"] == "services/api/pom.xml" or record["path"].startswith("services/api/src/")
    ], key=lambda item: item["path"])
    if (normalized != expected or not any(item["path"] == "pom.xml" for item in expected)
            or not any(item["path"].startswith("src/") for item in expected)):
        raise ReleaseError("API CI输入源码与当前提交不完全一致。")
    if not isinstance(receipt, dict):
        raise ReleaseError("API CI测试/源码验证收据格式无效。")
    counts = receipt.get("counts")
    if (receipt.get("sourceFiles") != len(normalized) or receipt.get("sourceManifestMatchesCurrent") is not True
            or not isinstance(counts, dict) or not counts
            or any(not isinstance(result, dict) or not isinstance(result.get("tests"), int) or result["tests"] <= 0
                   or any(result.get(key) != 0 for key in ("failures", "errors", "skipped"))
                   for result in counts.values())):
        raise ReleaseError("API CI测试/源码验证收据不完整或非全绿。")
    jar_record = next((item for item in state["artifacts"] if item["path"] == JAR), None)
    if (not jar_record or not state.get("apiJarInput", "").startswith(".runtime/")
            or receipt.get("finalJarSha256") != jar_record["sha256"]
            or not isinstance(receipt.get("artifactOrigin"), str) or not receipt["artifactOrigin"].startswith(".runtime/")):
        raise ReleaseError("CI最终JAR收据与部署JAR不一致。")
    return {
        "sourceManifestPath": paths[0][1], "sourceManifestSha256": hashlib.sha256(manifest_bytes).hexdigest(),
        "sourceManifestFiles": normalized, "buildReceiptPath": paths[1][1],
        "buildReceiptSha256": hashlib.sha256(receipt_bytes).hexdigest(), "jarSha256": jar_record["sha256"],
    }


def record_evidence(root: Path, evidence: list[str], web_dist: Path | None = None, api_jar: Path | None = None,
                    api_build_manifest: Path | None = None, api_build_receipt: Path | None = None) -> Path:
    """记录既有产物；可选绑定隔离CI的精确源码清单和最终JAR收据。"""
    if (api_build_manifest is None) != (api_build_receipt is None):
        raise ReleaseError("CI构建证据须同时提供源码清单与最终JAR收据。")
    commit = clean_commit(root)
    state = capture(root, web_dist, api_jar, strict_api_jar=api_build_manifest is not None)
    source_records = {x["path"]: x for x in state["sourceFiles"]}
    if not evidence or len(set(evidence)) != len(evidence) or any(x not in source_records or not x.startswith("docs/testing/") for x in evidence):
        raise ReleaseError("须指定已提交且无重复的docs/testing测试证据。")
    strict = api_build_manifest is not None
    api_build = api_build_evidence(root, state, api_build_manifest, api_build_receipt) if strict else None
    snapshot = {"schemaVersion": 1 if not strict else 2, "sourceCommit": commit, "recordedAt": datetime.now(timezone.utc).isoformat(),
                "evidenceMode": MODE if strict else RECOVERED_MODE,
                "limitations": ("事后恢复的快照绑定了CI源码清单、全绿测试收据和同一JAR摘要；依赖CI执行收据，不是独立可复现构建证明。" if strict else
                                "事后恢复的既有产物快照；仅关联历史测试并检测后续漂移，不能证明历史编译使用了该源码，也不是新的构建或测试通过记录。"),
                "testEvidence": [source_records[x] for x in evidence], **state}
    if api_build is not None:
        snapshot["apiBuild"] = api_build
    if state != capture(root, web_dist, api_jar, strict_api_jar=strict) or clean_commit(root) != commit:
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
            if "webDistInput" in manifest["buildProvenance"]:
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


def package_release(root: Path, web_dist: Path | None = None, api_jar: Path | None = None) -> Path:
    commit = clean_commit(root)
    directory = web_input(root, web_dist)
    state = capture(root, directory, api_jar, strict_api_jar=True)
    try:
        provenance = json.loads(read_checked(root, provenance_path(root, commit)))
    except (FileNotFoundError, ValueError, ReleaseError):
        raise ReleaseError("缺少有效产物证据快照，须先使用--record-evidence关联既有测试记录。") from None
    validate_provenance(provenance, commit, state)
    if provenance.get("evidenceMode") != MODE:
        raise ReleaseError("不能用事后关联快照生成新包；须提供与当前源码/JAR匹配的CI构建证据。")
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
                data = read_checked(root, artifact_path(root, record["path"], directory, api_jar))
                if len(data) != record["bytes"] or hashlib.sha256(data).hexdigest() != record["sha256"]:
                    raise ReleaseError("打包期间输入发生变化。")
                archive.writestr(record["path"], data)
            archive.writestr(MANIFEST, json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
        verify_release(root, temporary)
        if state != capture(root, directory, api_jar, strict_api_jar=True) or clean_commit(root) != commit:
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
    parser.add_argument("--api-jar", type=Path, metavar="JAR", help="本项目.runtime内隔离CI构建的API JAR；打包路径仍为services/api/target/...jar")
    parser.add_argument("--api-build-manifest", type=Path, metavar="JSON", help="隔离API CI的pom/src输入摘要，仅与--record-evidence一起使用")
    parser.add_argument("--api-build-receipt", type=Path, metavar="JSON", help="隔离API CI的全绿测试及最终JAR收据，仅与--record-evidence一起使用")
    args = parser.parse_args()
    try:
        if args.record_evidence:
            if (args.api_build_manifest is None) != (args.api_build_receipt is None):
                raise ReleaseError("CI构建证据须同时提供--api-build-manifest与--api-build-receipt。")
            path = record_evidence(ROOT, args.record_evidence, args.web_dist, args.api_jar, args.api_build_manifest, args.api_build_receipt)
            print("已记录产物证据快照：" + str(path))
            print("模式：" + (MODE if args.api_build_manifest else RECOVERED_MODE))
        elif args.verify:
            if args.web_dist is not None or args.api_jar is not None or args.api_build_manifest is not None or args.api_build_receipt is not None:
                raise ReleaseError("独立验包不接受本机构建输入或CI证据参数。")
            manifest = verify_release(ROOT, args.verify.absolute())
            print("部署包清单及SHA256校验通过，文件数：" + str(len(manifest["files"])))
        else:
            if args.api_build_manifest is not None or args.api_build_receipt is not None:
                raise ReleaseError("CI构建证据参数仅用于--record-evidence。")
            package = package_release(ROOT, args.web_dist, args.api_jar)
            print("P0本地部署包：" + str(package))
            print("SHA256：" + hashlib.sha256(read_checked(ROOT, package)).hexdigest())
    except (ReleaseError, OSError, subprocess.CalledProcessError) as error:
        message = str(error) if isinstance(error, ReleaseError) else "文件系统或Git检查失败；未输出系统错误原文。"
        raise SystemExit(message) from None


if __name__ == "__main__":
    main()
