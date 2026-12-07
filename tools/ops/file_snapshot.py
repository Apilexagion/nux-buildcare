"""专用工程文件目录的流式快照、独立校验及隔离恢复；不连接服务。"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import sys

sys.path.insert(0, str(Path(__file__).absolute().parents[1] / "dev"))
from backup_safety import (BackupPathError, checked_path, create_private_directory,
                           read_checked)

CHUNK_BYTES = 1024 * 1024
MAX_ENTRIES = 100_000
MAX_METADATA_BYTES = 32 * 1024 * 1024
FORMAT = "buildcare-file-snapshot-v1"
ROOT_KINDS = {"staging-export", "nas-archive"}
_RESERVED = {"restore-complete.json"}
_BAD_EXTENSIONS = {".pem", ".key", ".der", ".ppk", ".keytab", ".p12", ".pfx", ".jks", ".keystore", ".kdbx",
                   ".sql", ".dump", ".cnf", ".conf", ".ini", ".properties", ".yaml",
                   ".yml", ".toml", ".env", ".ps1", ".sh", ".bat", ".cmd", ".db", ".sqlite", ".sqlite3",
                   ".zip", ".gz", ".bz2", ".xz", ".7z", ".tar"}
_SENSITIVE_NAME = re.compile(
    r"(?:^\.env|^\.ssh$|^\.git$|^(?:application|config|settings)(?:\.|$)|^id_(?:rsa|dsa|ecdsa|ed25519)(?:\.|$)|"
    r"(?:^|[._-])(?:credentials?|secrets?|passwords?|private[-_]?keys?)(?:[._-]|$))", re.I)
_SENSITIVE_CONTENT = re.compile(
    rb"-----BEGIN (?:[A-Z0-9 ]{0,40}PRIVATE KEY|PGP PRIVATE KEY BLOCK)-----|"
    rb"(?:PuTTY-User-Key-File-[23]:|openssh-key-v1\x00)|"
    rb"(?:(?<![a-z0-9_])[\"']?(?:[a-z0-9_]{0,64}password|[a-z0-9_]{0,64}secret|private_key|access_token|refresh_token|authorization)[\"']?"
    rb"\s*[:=]\s*[\"']?[^\s\"',}\]]+)|"
    rb"(?:-- MySQL dump|CREATE\s+TABLE\s|INSERT\s+INTO\s)", re.I)
_WINDOWS_RESERVED = re.compile(r"^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)", re.I)


class SnapshotError(ValueError):
    """仅携带固定错误码，CLI不泄露异常或原文件名。"""


def _fail(code: str):
    raise SnapshotError(code)


def _identity(info):
    return (info.st_dev, info.st_ino, info.st_mode, info.st_size,
            info.st_mtime_ns, info.st_ctime_ns, info.st_nlink)


def _path(path: Path, *, directory=False, missing=False) -> Path:
    try:
        return checked_path(Path(path), directory=directory, missing=missing)
    except (BackupPathError, OSError, ValueError):
        _fail("PATH_REJECTED")


def _relative(value: str) -> str:
    if not isinstance(value, str) or not value or len(value) > 4096:
        _fail("ENTRY_PATH_REJECTED")
    parts = value.split("/")
    if len(parts) > 64 or PurePosixPath(value).is_absolute():
        _fail("ENTRY_PATH_REJECTED")
    for part in parts:
        if (part in {"", ".", ".."} or len(part) > 240 or part[-1:] in {".", " "}
                or any(ord(char) < 32 for char in part) or any(char in part for char in "\\:<>\"|?*")
                or _WINDOWS_RESERVED.match(part)):
            _fail("ENTRY_PATH_REJECTED")
        lower = part.lower()
        if lower in _RESERVED or _SENSITIVE_NAME.search(part) or Path(part).suffix.lower() in _BAD_EXTENSIONS:
            _fail("SENSITIVE_ENTRY_REJECTED")
        if lower.endswith((".sql.gz", ".sql.zip", ".sql.bz2", ".dump.gz")):
            _fail("SENSITIVE_ENTRY_REJECTED")
    return value


def _separate(source: Path, destination: Path):
    source = _path(source, directory=True)
    destination = _path(destination, directory=True, missing=True)
    if source.parent == source or destination.parent == destination:
        _fail("ROOT_DIRECTORY_REJECTED")
    if source == destination or source in destination.parents or destination in source.parents:
        _fail("OVERLAPPING_ROOTS_REJECTED")
    if destination.exists():
        _fail("DESTINATION_EXISTS")
    _path(destination.parent, directory=True)
    return source, destination


def _scan(root: Path):
    root = _path(root, directory=True)
    root_info = _identity(root.lstat())
    inventory = {}
    aliases = set()
    pending = [root]
    while pending:
        current = pending.pop()
        _path(current, directory=True)
        before = _identity(current.lstat())
        with os.scandir(current) as entries:
            names = sorted(entry.name for entry in entries)
        for name in names:
            path = current / name
            relative = _relative(path.relative_to(root).as_posix())
            folded = relative.casefold()
            if folded in aliases:
                _fail("ENTRY_ALIAS_REJECTED")
            aliases.add(folded)
            info = path.lstat()
            if stat.S_ISLNK(info.st_mode) or (getattr(info, "st_file_attributes", 0) or 0) & 0x400:
                _fail("LINK_REJECTED")
            if stat.S_ISDIR(info.st_mode):
                kind = "directory"
                pending.append(path)
            elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
                kind = "file"
            else:
                _fail("SPECIAL_OR_HARDLINK_REJECTED")
            inventory[relative] = (kind, _identity(info))
            if len(inventory) > MAX_ENTRIES:
                _fail("TOO_MANY_ENTRIES")
        if before != _identity(_path(current, directory=True).lstat()):
            _fail("SOURCE_CHANGED")
    if root_info != _identity(_path(root, directory=True).lstat()):
        _fail("SOURCE_CHANGED")
    return root_info, inventory


def _sensitive(data: bytes):
    # 去除NUL也覆盖常见UTF-16/32文本；保守拒绝，不提供跳过扫描开关。
    if _SENSITIVE_CONTENT.search(data) or _SENSITIVE_CONTENT.search(data.replace(b"\0", b"")):
        _fail("SENSITIVE_CONTENT_REJECTED")


def _stream(path: Path, expected=None, target: Path | None = None):
    path = _path(path)
    before = _identity(path.lstat())
    if expected is not None and expected != before:
        _fail("SOURCE_CHANGED")
    digest = hashlib.sha256()
    size = 0
    tail = b""
    output = None
    try:
        with path.open("rb") as source:
            if _identity(os.fstat(source.fileno())) != before:
                _fail("SOURCE_CHANGED")
            if target is not None:
                _path(target, missing=True)
                output = os.fdopen(os.open(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "wb")
            while chunk := source.read(CHUNK_BYTES):
                _sensitive(tail + chunk)
                # 先折叠空白再保留滚动窗口，防止凭证字段用跨块长空白逃过扫描。
                tail = re.sub(rb"\s+", b" ", (tail + chunk).replace(b"\0", b""))[-8192:]
                digest.update(chunk)
                size += len(chunk)
                if output is not None:
                    output.write(chunk)
            if _identity(os.fstat(source.fileno())) != before:
                _fail("SOURCE_CHANGED")
        if before != _identity(_path(path).lstat()) or size != before[3]:
            _fail("SOURCE_CHANGED")
        if output is not None:
            output.flush()
            os.fsync(output.fileno())
    finally:
        if output is not None:
            output.close()
    if target is not None:
        _path(target)
    return size, digest.hexdigest()


def _json_bytes(value):
    return (json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")


def _write(path: Path, data: bytes):
    _path(path, missing=True)
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as written:
        written.write(data)
        written.flush()
        os.fsync(written.fileno())
    _path(path)


def _new_root(path):
    try:
        create_private_directory(path)
    except (BackupPathError, OSError):
        _fail("DESTINATION_CREATE_FAILED")


def _directories(data: Path, directories):
    data.mkdir(mode=0o700, exist_ok=False)
    _path(data, directory=True)
    for relative in sorted(directories, key=lambda item: (item.count("/"), item)):
        path = data / relative
        _path(path, directory=True, missing=True)
        path.mkdir(mode=0o700, exist_ok=False)
        _path(path, directory=True)


def _source_unchanged(root, baseline, records):
    if _scan(root) != baseline:
        _fail("SOURCE_CHANGED")
    for record in records:
        actual = _stream(root / record["path"], baseline[1][record["path"]][1])
        if actual != (record["size"], record["sha256"]):
            _fail("SOURCE_CHANGED")
    if _scan(root) != baseline:
        _fail("SOURCE_CHANGED")


def snapshot(source: Path, destination: Path, *, root_kind: str):
    if root_kind not in ROOT_KINDS:
        _fail("ROOT_KIND_REJECTED")
    source, destination = _separate(source, destination)
    baseline = _scan(source)
    directories = sorted(path for path, (kind, _) in baseline[1].items() if kind == "directory")
    _new_root(destination)
    _directories(destination / "data", directories)
    records = []
    for relative, (kind, identity) in sorted(baseline[1].items()):
        if kind == "file":
            size, sha256 = _stream(source / relative, identity, destination / "data" / relative)
            records.append({"path": relative, "size": size, "sha256": sha256})
    _source_unchanged(source, baseline, records)
    manifest = {"format": FORMAT, "project": "nux-buildcare", "root_kind": root_kind,
                "created_at": datetime.now(timezone.utc).isoformat(), "directories": directories,
                "files": records, "total_bytes": sum(item["size"] for item in records)}
    raw = _json_bytes(manifest)
    if len(raw) > MAX_METADATA_BYTES:
        _fail("MANIFEST_TOO_LARGE")
    manifest_sha256 = hashlib.sha256(raw).hexdigest()
    _write(destination / "manifest.json", raw)
    # 完成标记之前重新读取备份字节；输出不完整时仅留下隔离目录，不清源或伪造成功。
    _verify_data(destination, manifest)
    _source_unchanged(source, baseline, records)
    _write(destination / "COMPLETE.json", _json_bytes({"format": FORMAT, "manifest_sha256": manifest_sha256}))
    verify(destination)
    return {"result": "SNAPSHOT_VERIFIED", "output_directory": str(destination), "manifest_sha256": manifest_sha256}


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            _fail("METADATA_REJECTED")
        result[key] = value
    return result


def _read_json(path):
    try:
        raw = read_checked(path, maximum=MAX_METADATA_BYTES)
        value = json.loads(raw, object_pairs_hook=_unique_object)
    except (BackupPathError, OSError, ValueError, UnicodeError):
        _fail("METADATA_REJECTED")
    return raw, value


def _manifest(value):
    required = {"format", "project", "root_kind", "created_at", "directories", "files", "total_bytes"}
    if (not isinstance(value, dict) or set(value) != required or value["format"] != FORMAT
            or value["project"] != "nux-buildcare" or value["root_kind"] not in ROOT_KINDS
            or not isinstance(value["created_at"], str) or type(value["total_bytes"]) is not int
            or not isinstance(value["directories"], list) or not isinstance(value["files"], list)
            or len(value["directories"]) + len(value["files"]) > MAX_ENTRIES):
        _fail("MANIFEST_REJECTED")
    paths = {}
    for relative in value["directories"]:
        _relative(relative)
        if relative.casefold() in paths:
            _fail("MANIFEST_REJECTED")
        paths[relative.casefold()] = (relative, "directory")
    total = 0
    for entry in value["files"]:
        if (not isinstance(entry, dict) or set(entry) != {"path", "size", "sha256"}
                or type(entry["size"]) is not int or entry["size"] < 0
                or not isinstance(entry["sha256"], str) or not re.fullmatch("[0-9a-f]{64}", entry["sha256"])):
            _fail("MANIFEST_REJECTED")
        relative = _relative(entry["path"])
        if relative.casefold() in paths:
            _fail("MANIFEST_REJECTED")
        paths[relative.casefold()] = (relative, "file")
        total += entry["size"]
    if total != value["total_bytes"]:
        _fail("MANIFEST_REJECTED")
    for relative, _ in paths.values():
        parent = PurePosixPath(relative).parent
        while str(parent) != ".":
            if paths.get(str(parent).casefold()) != (str(parent), "directory"):
                _fail("MANIFEST_REJECTED")
            parent = parent.parent
    return value


def _verify_data(root, manifest):
    data = _path(root / "data", directory=True)
    baseline = _scan(data)
    expected = {relative: "directory" for relative in manifest["directories"]}
    expected.update({entry["path"]: "file" for entry in manifest["files"]})
    if {path: kind for path, (kind, _) in baseline[1].items()} != expected:
        _fail("SNAPSHOT_INVENTORY_MISMATCH")
    for entry in manifest["files"]:
        actual = _stream(data / entry["path"], baseline[1][entry["path"]][1])
        if actual != (entry["size"], entry["sha256"]):
            _fail("SNAPSHOT_HASH_MISMATCH")
    if baseline != _scan(data):
        _fail("SOURCE_CHANGED")
    return baseline


def _verified(root):
    root = _path(root, directory=True)
    baseline = _scan(root)
    if {path.split("/")[0] for path in baseline[1]} != {"data", "manifest.json", "COMPLETE.json"}:
        _fail("SNAPSHOT_INVENTORY_MISMATCH")
    raw, manifest = _read_json(root / "manifest.json")
    manifest = _manifest(manifest)
    _, complete = _read_json(root / "COMPLETE.json")
    digest = hashlib.sha256(raw).hexdigest()
    if complete != {"format": FORMAT, "manifest_sha256": digest}:
        _fail("COMPLETION_MARKER_REJECTED")
    data_baseline = _verify_data(root, manifest)
    if _scan(root) != baseline:
        _fail("SOURCE_CHANGED")
    return root, manifest, digest, baseline, data_baseline


def verify(root: Path):
    root, _, digest, _, _ = _verified(root)
    return {"result": "SNAPSHOT_VERIFIED", "output_directory": str(root), "manifest_sha256": digest}


def restore(source: Path, destination: Path):
    source, destination = _separate(source, destination)
    source, manifest, digest, baseline, data_baseline = _verified(source)
    # 全量校验成功后才创建全新隔离目录，绝不直接覆盖卷或业务目录。
    _new_root(destination)
    _directories(destination / "data", manifest["directories"])
    for entry in manifest["files"]:
        actual = _stream(source / "data" / entry["path"], data_baseline[1][entry["path"]][1],
                         destination / "data" / entry["path"])
        if actual != (entry["size"], entry["sha256"]):
            _fail("SNAPSHOT_HASH_MISMATCH")
    if _scan(source) != baseline or _verified(source)[2] != digest:
        _fail("SOURCE_CHANGED")
    _verify_data(destination, manifest)
    _write(destination / "RESTORE-COMPLETE.json", _json_bytes({"format": FORMAT, "manifest_sha256": digest}))
    return {"result": "RESTORE_VERIFIED", "output_directory": str(destination), "manifest_sha256": digest}


class _Parser(argparse.ArgumentParser):
    def error(self, message):
        _fail("ARGUMENTS_REJECTED")


def main(argv=None):
    try:
        parser = _Parser(description="工程文件字节快照；不挂载、不连接数据库、不删除源。")
        subparsers = parser.add_subparsers(dest="command", required=True, parser_class=_Parser)
        for command in ("snapshot", "verify", "restore"):
            child = subparsers.add_parser(command)
            child.add_argument("--source", required=True, type=Path)
            if command != "verify":
                child.add_argument("--destination", required=True, type=Path)
                child.add_argument("--confirm-project-only", action="store_true", required=True)
                child.add_argument("--confirm-consistency-window", action="store_true", required=True)
            if command == "snapshot":
                child.add_argument("--root-kind", choices=sorted(ROOT_KINDS), required=True)
        args = parser.parse_args(argv)
        if args.command == "snapshot":
            result = snapshot(args.source, args.destination, root_kind=args.root_kind)
        elif args.command == "restore":
            result = restore(args.source, args.destination)
        else:
            result = verify(args.source)
        print(json.dumps(result, ensure_ascii=True, sort_keys=True))
        return 0
    except SnapshotError as error:
        print(json.dumps({"result": "FAILED", "code": str(error)}, sort_keys=True))
        return 1
    except (OSError, BackupPathError, ValueError, TypeError, KeyError, RecursionError):
        print(json.dumps({"result": "FAILED", "code": "IO_OR_METADATA_REJECTED"}, sort_keys=True))
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
