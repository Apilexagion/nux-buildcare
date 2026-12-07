"""MySQL 8.4.9 专用实例连续原始 binlog 保存及隔离恢复材料。

不发现实例、不读取 .env、不删除源日志、不恢复已有库。所有错误均为固定代码。
"""
from __future__ import annotations

import argparse
import configparser
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import time
import uuid
import zlib

sys.path.insert(0, str(Path(__file__).absolute().parents[1] / "dev"))
from backup_safety import (BackupPathError, checked_path, create_private_directory,
                           read_checked, write_exclusive)

FORMAT = "buildcare-binlog-archive-v1"
VERSION = "8.4.9"
SCHEMA = "nux_buildcare"
LOG = re.compile(r"^([A-Za-z0-9_-]{1,80})\.([0-9]{6})$")
HASH = re.compile(r"^[0-9a-f]{64}$")
MAX_JSON = 1024 * 1024


class ArchiveError(ValueError):
    """固定错误码，不包含命令输出、SQL或凭证。"""


def need(value, code):
    if not value:
        raise ArchiveError(code)


def path(value, *, directory=False, missing=False):
    try:
        return checked_path(Path(value), directory=directory, missing=missing)
    except (ValueError, OSError):
        raise ArchiveError("PATH_REJECTED") from None


def load(value):
    try:
        result = json.loads(read_checked(path(value), maximum=MAX_JSON))
    except (ValueError, OSError):
        raise ArchiveError("METADATA_REJECTED") from None
    need(type(result) is dict, "METADATA_REJECTED")
    return result


def encode(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode("utf-8")


def write(value, data):
    try:
        write_exclusive(Path(value), data)
        with path(value).open("r+b") as source:
            os.fsync(source.fileno())
    except (ValueError, OSError):
        raise ArchiveError("EXCLUSIVE_WRITE_FAILED") from None


def new_directory(value):
    value = path(value, directory=True, missing=True)
    need(not value.exists(), "DESTINATION_EXISTS")
    path(value.parent, directory=True)
    try:
        create_private_directory(value)
    except (ValueError, OSError):
        raise ArchiveError("PRIVATE_DIRECTORY_FAILED") from None
    return value


def digest(value):
    value = path(value)
    before = value.stat()
    h = hashlib.sha256()
    with value.open("rb") as stream:
        opened = os.fstat(stream.fileno())
        need((before.st_dev, before.st_ino) == (opened.st_dev, opened.st_ino), "FILE_CHANGED")
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(chunk)
        after = os.fstat(stream.fileno())
    latest = path(value).stat()
    fields = lambda s: (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_nlink)
    need(fields(before) == fields(after) == fields(latest), "FILE_CHANGED")
    return {"bytes": latest.st_size, "sha256": h.hexdigest()}


def now():
    return datetime.now(timezone.utc).isoformat()


def log_parts(name):
    need(isinstance(name, str), "LOG_NAME_REJECTED")
    match = LOG.fullmatch(name)
    need(match is not None, "LOG_NAME_REJECTED")
    return match[1], int(match[2])


def successor(name):
    prefix, number = log_parts(name)
    need(number < 999999, "LOG_SEQUENCE_EXHAUSTED")
    return f"{prefix}.{number + 1:06d}"


def protected(value):
    value = path(value)
    if os.name == "nt":
        script = """
$ErrorActionPreference='Stop'
$sid=[System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$acl=Get-Acl -LiteralPath $env:BUILDCARE_BINLOG_PRIVATE_FILE
if(-not $acl.AreAccessRulesProtected) { exit 2 }
foreach($rule in $acl.Access) {
 if($rule.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin @($sid,'S-1-5-18')) { exit 3 }
}
"""
        import base64
        result = subprocess.run(["powershell.exe", "-NoLogo", "-NoProfile", "-EncodedCommand",
                                 base64.b64encode(script.encode("utf-16-le")).decode("ascii")],
                                env=dict(os.environ, BUILDCARE_BINLOG_PRIVATE_FILE=str(value)),
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
        need(result.returncode == 0, "DEFAULTS_PERMISSIONS_REJECTED")
    else:
        info = value.stat()
        need(info.st_uid == os.getuid() and info.st_mode & 0o077 == 0,
             "DEFAULTS_PERMISSIONS_REJECTED")
    return value


class Configuration:
    def __init__(self, filename):
        self.filename = path(filename)
        data = load(self.filename)
        expected = {"format", "projectDedicatedInstance", "host", "port", "sourceUuid", "connectionServerId",
                    "tlsCa", "streamDefaults", "backupDefaults", "mysql", "mysqlbinlog", "mysqldump"}
        need(set(data) == expected and data["format"] == FORMAT and data["projectDedicatedInstance"] is True,
             "CONFIG_REJECTED")
        need(isinstance(data["host"], str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]{0,252}", data["host"]),
             "HOST_REJECTED")
        need(type(data["port"]) is int and 1 <= data["port"] <= 65535, "PORT_REJECTED")
        need(type(data["connectionServerId"]) is int and 1 <= data["connectionServerId"] <= 4294967295,
             "SERVER_ID_REJECTED")
        try:
            need(str(uuid.UUID(data["sourceUuid"])) == data["sourceUuid"], "UUID_REJECTED")
        except (ValueError, TypeError, AttributeError):
            raise ArchiveError("UUID_REJECTED") from None
        self.data = data
        self.ca = path(data["tlsCa"])
        self.stream_defaults = self.defaults(data["streamDefaults"], "buildcare_binlog")
        self.backup_defaults = self.defaults(data["backupDefaults"], "buildcare_fullbackup")
        need(self.stream_defaults != self.backup_defaults, "SEPARATE_ACCOUNTS_REQUIRED")
        self.tools = {key: path(data[key]) for key in ("mysql", "mysqlbinlog", "mysqldump")}
        for key, binary in self.tools.items():
            output = self.run([str(binary), "--no-defaults", "--no-login-paths", "--version"])
            need(re.search(rb"\b8\.4\.9\b", output) is not None, "CLIENT_VERSION_REJECTED")

    @staticmethod
    def defaults(filename, username):
        value = protected(filename)
        parser = configparser.ConfigParser(interpolation=None, strict=True)
        try:
            parser.read_string(read_checked(value, maximum=16384).decode("utf-8"))
        except (ValueError, UnicodeError, configparser.Error):
            raise ArchiveError("DEFAULTS_REJECTED") from None
        need(parser.sections() == ["client"] and not parser.defaults()
             and set(parser["client"]) == {"user", "password"}
             and parser["client"]["user"] == username
             and bool(parser["client"]["password"]), "DEFAULTS_REJECTED")
        return value

    @staticmethod
    def run(command, *, output=None, content=None, timeout=30):
        try:
            result = subprocess.run(command, input=content, stdout=output if output is not None else subprocess.PIPE,
                                    stderr=subprocess.PIPE, timeout=timeout,
                                    env={k: v for k, v in os.environ.items() if not k.upper().startswith("MYSQL")})
        except (OSError, subprocess.TimeoutExpired):
            raise ArchiveError("CLIENT_EXECUTION_FAILED") from None
        if result.returncode:
            # 仅固定类别供运维定位；原始CLI错误可能含连接/账号等私密信息，绝不输出。
            lowered = result.stderr.lower()
            categories = ((b"unknown variable", "CLIENT_OPTION_REJECTED"), (b"unknown option", "CLIENT_OPTION_REJECTED"),
                          (b"ssl", "CLIENT_TLS_FAILED"), (b"access denied", "CLIENT_PRIVILEGE_OR_AUTH_FAILED"),
                          (b"error while loading shared libraries", "CLIENT_LIBRARY_MISSING"),
                          (b"plugin", "CLIENT_PLUGIN_FAILED"))
            for marker, code in categories:
                if marker in lowered:
                    raise ArchiveError(code)
            raise ArchiveError("CLIENT_EXECUTION_FAILED")
        return result.stdout

    def connection(self, tool, *, backup=False):
        # defaults-file 必须为首个选项；随后强制 TCP、CA和主机身份验证，无明文回退。
        defaults = self.backup_defaults if backup else self.stream_defaults
        protected(defaults)
        path(self.ca)
        command = [str(self.tools[tool]), "--defaults-file=" + str(defaults), "--no-login-paths",
                "--protocol=TCP", "--host=" + self.data["host"], "--port=" + str(self.data["port"]),
                "--ssl-mode=VERIFY_IDENTITY", "--ssl-ca=" + str(self.ca)]
        if tool == "mysql":
            command.append("--connect-timeout=10")
        return command

    def query(self, sql, *, backup=False):
        output = self.run(self.connection("mysql", backup=backup) + ["--batch", "--skip-column-names"],
                          content=sql.encode("ascii"))
        try:
            return [line.split("\t") for line in output.decode("utf-8").strip().splitlines()]
        except UnicodeError:
            raise ArchiveError("SOURCE_RESPONSE_REJECTED") from None

    def source(self):
        rows = self.query("SELECT @@version,@@server_uuid,@@server_id,@@log_bin,@@gtid_mode,@@binlog_format,@@binlog_checksum;")
        need(len(rows) == 1 and len(rows[0]) == 7, "SOURCE_RESPONSE_REJECTED")
        version, identity, server_id, enabled, gtid, mode, checksum = rows[0]
        need(version == VERSION and identity == self.data["sourceUuid"] and enabled == "1"
             and gtid == "OFF" and mode == "ROW" and checksum == "CRC32", "SOURCE_CONFIGURATION_REJECTED")
        need(server_id.isdigit() and int(server_id) != self.data["connectionServerId"], "SERVER_ID_COLLISION")
        grants = self.query("SHOW GRANTS;")
        privileges = set()
        for row in grants:
            need(len(row) == 1 and "WITH GRANT OPTION" not in row[0], "STREAM_GRANTS_REJECTED")
            match = re.fullmatch(r"GRANT (.+) ON \*\.\* TO .+", row[0])
            need(match is not None, "STREAM_GRANTS_REJECTED")
            privileges.update(match[1].split(", "))
        need(privileges - {"USAGE"} == {"REPLICATION CLIENT", "REPLICATION SLAVE"}, "STREAM_GRANTS_REJECTED")
        return {"mysqlVersion": version, "sourceUuid": identity, "sourceServerId": int(server_id),
                "schema": SCHEMA, "binlogFormat": mode, "binlogChecksum": checksum, "gtidMode": gtid}

    def logs(self):
        rows = self.query("SHOW BINARY LOGS;")
        need(bool(rows), "SOURCE_LOGS_UNAVAILABLE")
        result = {}
        previous = None
        for row in rows:
            need(len(row) == 3 and row[1].isdigit() and row[2] == "No", "SOURCE_LOGS_REJECTED")
            log_parts(row[0])
            if previous is not None:
                need(row[0] == successor(previous), "SOURCE_LOG_GAP")
            result[row[0]] = int(row[1])
            previous = row[0]
        return result


def snapshot(config, destination, *, ddl_freeze=False):
    need(ddl_freeze is True, "DDL_FREEZE_ACK_REQUIRED")
    identity = config.source()
    tables = config.query("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='nux_buildcare' "
                          "AND table_type='BASE TABLE' AND engine<>'InnoDB';", backup=True)
    need(tables == [["0"]], "NON_TRANSACTIONAL_TABLE_REJECTED")
    exists = config.query("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='nux_buildcare';", backup=True)
    need(exists == [["1"]], "SOURCE_SCHEMA_MISSING")
    root = new_directory(destination)
    sql = root / "database.sql"
    with os.fdopen(os.open(sql, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as output:
        config.run(config.connection("mysqldump", backup=True) + ["--single-transaction", "--source-data=2",
                   "--quick", "--hex-blob", "--no-tablespaces", "--set-gtid-purged=OFF", "--skip-add-locks",
                   "--databases", SCHEMA], output=output, timeout=600)
        output.flush()
        os.fsync(output.fileno())
    need(config.source() == identity, "SOURCE_IDENTITY_CHANGED")
    # 位点在mysqldump固定头部；只读有界前缀，避免大BLOB单行占用整文件内存。
    with path(sql).open("rb") as stream:
        header = stream.read(256 * 1024)
    matches = re.findall(rb"^-- CHANGE REPLICATION SOURCE TO SOURCE_LOG_FILE='([A-Za-z0-9_.-]+)', SOURCE_LOG_POS=([0-9]+);\r?$",
                         header, re.MULTILINE)
    coordinates = [(name.decode("ascii"), int(position)) for name, position in matches]
    need(len(coordinates) == 1, "SNAPSHOT_COORDINATES_REJECTED")
    name, position = coordinates[0]
    log_parts(name)
    logs = config.logs()
    need(name in logs and 4 <= position <= logs[name], "SNAPSHOT_LOG_UNAVAILABLE")
    anchor_root = new_directory(root / "source-anchor")
    config.run(config.connection("mysqlbinlog") + ["--read-from-remote-server", "--raw", "--verify-binlog-checksum",
               "--result-file=" + str(anchor_root) + os.sep, name], timeout=600)
    anchor = prefix_digest(anchor_root / name, position)
    manifest = {"format": FORMAT, "kind": "consistent-snapshot", "createdAt": now(), "source": identity,
                "sourceLogFile": name, "sourceLogPosition": position,
                "sourceLogPrefix": anchor,
                "ddlFreezeAcknowledged": True, "database": digest(sql)}
    write(root / "snapshot.json", encode(manifest))
    return manifest


def read_snapshot(root):
    root = path(root, directory=True)
    manifest = load(root / "snapshot.json")
    need(manifest.get("format") == FORMAT and manifest.get("kind") == "consistent-snapshot"
         and manifest.get("ddlFreezeAcknowledged") is True and manifest.get("source", {}).get("schema") == SCHEMA,
         "SNAPSHOT_REJECTED")
    log_parts(manifest.get("sourceLogFile"))
    need(type(manifest.get("sourceLogPosition")) is int and manifest["sourceLogPosition"] >= 4, "SNAPSHOT_REJECTED")
    need(digest(root / "database.sql") == manifest.get("database"), "SNAPSHOT_HASH_MISMATCH")
    need(prefix_digest(root / "source-anchor" / manifest["sourceLogFile"], manifest["sourceLogPosition"])
         == manifest.get("sourceLogPrefix"), "SNAPSHOT_GENERATION_MISMATCH")
    return manifest


def initialize(config, snapshot_root, destination):
    baseline = read_snapshot(snapshot_root)
    identity = config.source()
    need(identity == baseline["source"], "SNAPSHOT_SOURCE_MISMATCH")
    need(baseline["sourceLogFile"] in config.logs(), "BASE_LOG_PURGED")
    root = new_directory(destination)
    for name in ("closed", "journal", "sessions"):
        new_directory(root / name)
    anchor_session = anchor_session_directory(root, identity)
    remote_anchor = fetch_anchor(config, anchor_session, baseline["sourceLogFile"], baseline["sourceLogPosition"])
    need(remote_anchor == baseline["sourceLogPrefix"], "SOURCE_GENERATION_CHANGED")
    write(root / "archive.json", encode({"format": FORMAT, "kind": "binlog-archive", "createdAt": now(),
          "source": identity, "firstLog": baseline["sourceLogFile"],
          "baseLogPosition": baseline["sourceLogPosition"], "baseLogPrefix": baseline["sourceLogPrefix"],
          "snapshotManifestSha256": digest(Path(snapshot_root) / "snapshot.json")["sha256"]}))
    write(root / "archive.lock", b"0")
    return root


def prefix_digest(filename, position):
    """规范化FDE的in-use标志及对应CRC；轮转清除此标志，不是日志世代变化。"""
    filename = path(filename)
    need(type(position) is int and 4 <= position <= filename.stat().st_size, "ANCHOR_POSITION_REJECTED")
    digest_value = hashlib.sha256()
    with filename.open("rb") as stream:
        magic = stream.read(4)
        need(magic == b"\xfebin", "BINLOG_HEADER_REJECTED")
        digest_value.update(magic)
        current = 4
        while current < position:
            header = stream.read(19)
            need(len(header) == 19, "BINLOG_INCOMPLETE")
            _, kind, _, size, _, flags = struct.unpack("<IBIIIH", header)
            need(23 <= size <= 1024 * 1024 * 1024 and current + size <= position, "ANCHOR_POSITION_REJECTED")
            if kind == 15:
                header = header[:17] + struct.pack("<H", flags & ~1)
            digest_value.update(header)
            crc = zlib.crc32(header)
            remaining = size - 23
            while remaining:
                chunk = stream.read(min(remaining, 1024 * 1024))
                need(bool(chunk), "BINLOG_INCOMPLETE")
                digest_value.update(chunk)
                crc = zlib.crc32(chunk, crc)
                remaining -= len(chunk)
            trailer = stream.read(4)
            need(len(trailer) == 4, "BINLOG_INCOMPLETE")
            digest_value.update(struct.pack("<I", crc & 0xFFFFFFFF) if kind == 15 else trailer)
            current += size
    need(current == position, "ANCHOR_POSITION_REJECTED")
    return {"bytes": position, "sha256": digest_value.hexdigest(), "normalization": "fde-in-use-and-crc-v1"}


def anchor_session_directory(root, identity):
    session = new_directory(root / "sessions" / uuid.uuid4().hex)
    write(session / "session.json", encode({"kind": "generation-anchor", "startedAt": now(),
          "sourceUuid": identity["sourceUuid"], "complete": False}))
    return session


def fetch_anchor(config, destination, name, position):
    config.run(config.connection("mysqlbinlog") + ["--read-from-remote-server", "--raw", "--verify-binlog-checksum",
               "--result-file=" + str(destination) + os.sep, name], timeout=600)
    return prefix_digest(destination / name, position)


def check_generation(config, root, metadata, records):
    session = anchor_session_directory(root, metadata["source"])
    if records:
        last = records[-1]
        need(last["log"] in config.logs(), "CONTINUITY_ANCHOR_PURGED")
        actual = fetch_anchor(config, session, last["log"], last["file"]["bytes"])
        expected = prefix_digest(root / "closed" / last["log"], last["file"]["bytes"])
    else:
        need(metadata["firstLog"] in config.logs(), "CONTINUITY_ANCHOR_PURGED")
        actual = fetch_anchor(config, session, metadata["firstLog"], metadata["baseLogPosition"])
        expected = metadata["baseLogPrefix"]
    need(actual == expected, "SOURCE_GENERATION_CHANGED")


@contextmanager
def lock(root):
    filename = path(root / "archive.lock")
    with filename.open("r+b") as stream:
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise ArchiveError("ARCHIVE_BUSY") from None
        try:
            yield
        finally:
            if os.name == "nt":
                stream.seek(0)
                msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(stream, fcntl.LOCK_UN)


def events(filename):
    """流式检查 v4 event 边界及每个事件CRC32，返回末事件和有效位置集合。"""
    filename = path(filename)
    boundaries = {4}
    transactions = set()
    with filename.open("rb") as stream:
        need(stream.read(4) == b"\xfebin", "BINLOG_HEADER_REJECTED")
        position, last_type, last_body = 4, None, b""
        while True:
            header = stream.read(19)
            if not header:
                break
            need(len(header) == 19, "BINLOG_INCOMPLETE")
            _, event_type, _, size, next_position, _ = struct.unpack("<IBIIIH", header)
            need(23 <= size <= 1024 * 1024 * 1024, "BINLOG_EVENT_REJECTED")
            remaining = size - 19
            crc = zlib.crc32(header)
            # 只保留末四字节；大行事件不整体载入内存。
            body_prefix = b""
            tail = b""
            while remaining:
                chunk = stream.read(min(1024 * 1024, remaining))
                need(bool(chunk), "BINLOG_INCOMPLETE")
                remaining -= len(chunk)
                if len(body_prefix) < 4096:
                    body_prefix += chunk[:4096 - len(body_prefix)]
                combined = tail + chunk
                if len(combined) > 4:
                    crc = zlib.crc32(combined[:-4], crc)
                    tail = combined[-4:]
                else:
                    tail = combined
            need(len(tail) == 4 and crc & 0xFFFFFFFF == struct.unpack("<I", tail)[0], "BINLOG_CHECKSUM_MISMATCH")
            position += size
            need(next_position in (0, position), "BINLOG_POSITION_REJECTED")
            boundaries.add(position)
            last_type, last_body = event_type, body_prefix[:-4] if size - 19 <= 4096 else b""
            if event_type == 16:  # XID_EVENT：完整事务提交边界。
                transactions.add(position)
            elif event_type == 2 and len(last_body) >= 13:
                database_length = last_body[8]
                status_length = struct.unpack("<H", last_body[11:13])[0]
                query = last_body[13 + status_length + database_length + 1:].strip().upper()
                if query in (b"COMMIT", b"ROLLBACK"):
                    transactions.add(position)
    need(position == filename.stat().st_size and last_type is not None, "BINLOG_INCOMPLETE")
    return {"bytes": position, "lastType": last_type, "lastBody": last_body, "boundaries": boundaries,
            "transactionBoundaries": transactions}


def verify(root, *, allow_pending=False):
    root = path(root, directory=True)
    need({p.name for p in root.iterdir()} == {"archive.json", "archive.lock", "closed", "journal", "sessions"},
         "ARCHIVE_ENTRIES_REJECTED")
    metadata = load(root / "archive.json")
    need(metadata.get("format") == FORMAT and metadata.get("kind") == "binlog-archive", "ARCHIVE_REJECTED")
    log_parts(metadata.get("firstLog"))
    path(root / "archive.lock")
    for subdir in ("closed", "journal", "sessions"):
        path(root / subdir, directory=True)
    journals = sorted((root / "journal").iterdir())
    records, previous_hash, expected = [], None, metadata["firstLog"]
    for number, filename in enumerate(journals, 1):
        need(filename.name == f"{number:09d}.json", "JOURNAL_GAP")
        try:
            record = load(filename)
        except ArchiveError:
            need(allow_pending and number == len(journals), "JOURNAL_REJECTED")
            break
        need(record.get("number") == number and record.get("log") == expected
             and record.get("previousSha256") == previous_hash
             and record.get("sourceUuid") == metadata.get("source", {}).get("sourceUuid"), "JOURNAL_REJECTED")
        need(digest(root / "closed" / expected) == record.get("file"), "CLOSED_HASH_MISMATCH")
        checked = events(root / "closed" / expected)
        need(checked["lastType"] == 4 and checked["lastBody"][8:].decode("ascii", "replace") == successor(expected),
             "CLOSED_ROTATION_REJECTED")
        previous_hash = digest(filename)["sha256"]
        expected = successor(expected)
        records.append(record)
    if records:
        need(prefix_digest(root / "closed" / metadata["firstLog"], metadata["baseLogPosition"])
             == metadata["baseLogPrefix"], "SOURCE_GENERATION_CHANGED")
    actual = {p.name for p in (root / "closed").iterdir()}
    completed = {r["log"] for r in records}
    need(actual == completed or (allow_pending and actual == completed | {expected}), "UNJOURNALED_CLOSED_FILE")
    for session in (root / "sessions").iterdir():
        path(session, directory=True)
        need(re.fullmatch(r"[0-9a-f]{32}", session.name) is not None, "SESSION_REJECTED")
        details = load(session / "session.json")
        need(details.get("sourceUuid") == metadata["source"]["sourceUuid"], "SESSION_REJECTED")
        for active in session.iterdir():
            path(active)
            if active.name in ("interrupted-journal.bin", "interrupted-closed.bin"):
                need(details.get("kind") == "pending-journal-recovery", "SESSION_REJECTED")
            elif active.name != "session.json":
                log_parts(active.name)  # 活动文件可以不完整；绝不计入已封闭恢复范围。
    return metadata, records


def copy_exclusive(source, destination):
    before = digest(source)
    with path(source).open("rb") as origin:
        with os.fdopen(os.open(path(destination, missing=True), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as target:
            shutil.copyfileobj(origin, target, 1024 * 1024)
            target.flush()
            os.fsync(target.fileno())
    need(digest(source) == before == digest(destination), "FILE_CHANGED")


def capture(config, root, *, seconds=0, poll_seconds=1.0):
    need(type(seconds) in (int, float) and seconds >= 0 and 0.05 <= poll_seconds <= 60, "DURATION_REJECTED")
    root = path(root, directory=True)
    with lock(root):
        metadata, records = verify(root)
        need(config.source() == metadata["source"], "SOURCE_IDENTITY_CHANGED")
        first = successor(records[-1]["log"]) if records else metadata["firstLog"]
        need(first in config.logs(), "REQUIRED_LOG_PURGED")
        check_generation(config, root, metadata, records)
        active = new_directory(root / "sessions" / uuid.uuid4().hex)
        write(active / "session.json", encode({"startedAt": now(), "sourceUuid": metadata["source"]["sourceUuid"],
              "firstLog": first, "complete": False}))
        command = config.connection("mysqlbinlog") + ["--read-from-remote-server", "--raw", "--stop-never",
                   "--verify-binlog-checksum", "--connection-server-id=" + str(config.data["connectionServerId"]),
                   "--result-file=" + str(active) + os.sep, first]
        started = time.monotonic()
        process = None
        try:
            process = subprocess.Popen(command, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                       env={k: v for k, v in os.environ.items() if not k.upper().startswith("MYSQL")})
            expected = first
            while True:
                need(process.poll() is None, "STREAM_DISCONNECTED_RESTART_REQUIRED")
                logs = config.logs()
                need(config.source() == metadata["source"], "SOURCE_IDENTITY_CHANGED")
                need(expected in logs, "REQUIRED_LOG_PURGED")
                # 远端已轮转、下一文件确已流入本地、大小与远端一致，才允许封闭。
                while successor(expected) in logs and (active / successor(expected)).exists():
                    current = path(active / expected)
                    if current.stat().st_size != logs[expected]:
                        break
                    checked = events(current)
                    if not records:
                        need(prefix_digest(current, metadata["baseLogPosition"]) == metadata["baseLogPrefix"], "SOURCE_GENERATION_CHANGED")
                    need(checked["lastType"] == 4 and checked["lastBody"][8:].decode("ascii", "replace") == successor(expected),
                         "CLOSED_ROTATION_REJECTED")
                    config.run([str(config.tools["mysqlbinlog"]), "--no-defaults", "--no-login-paths", "--verify-binlog-checksum",
                                str(current)], output=subprocess.DEVNULL)
                    copy_exclusive(current, root / "closed" / expected)
                    number = len(records) + 1
                    record = {"number": number, "log": expected, "sourceUuid": metadata["source"]["sourceUuid"],
                              "closedAt": now(), "file": digest(root / "closed" / expected),
                              "previousSha256": digest(root / "journal" / f"{number - 1:09d}.json")["sha256"] if records else None}
                    write(root / "journal" / f"{number:09d}.json", encode(record))
                    records.append(record)
                    expected = successor(expected)
                for filename in active.iterdir():
                    path(filename)
                    if filename.name != "session.json":
                        log_parts(filename.name)
                        with filename.open("r+b") as stream:
                            os.fsync(stream.fileno())
                if seconds and time.monotonic() - started >= seconds:
                    break
                time.sleep(poll_seconds)
        except OSError:
            raise ArchiveError("STREAM_EXECUTION_FAILED") from None
        finally:
            if process is not None and process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=15)
        return {"closedLogs": len(records), "activeSessionRetained": True}


def recover_pending(config, root):
    """仅修复一个落盘中断：重新从同源读取已轮转日志，比对原字节后补清单。"""
    root = path(root, directory=True)
    with lock(root):
        metadata, records = verify(root, allow_pending=True)
        need(config.source() == metadata["source"], "SOURCE_IDENTITY_CHANGED")
        check_generation(config, root, metadata, records)
        expected = successor(records[-1]["log"]) if records else metadata["firstLog"]
        filename = path(root / "closed" / expected, missing=True)
        journal = root / "journal" / f"{len(records) + 1:09d}.json"
        previous_recovery = any(load(session / "session.json").get("kind") == "pending-journal-recovery"
                                and load(session / "session.json").get("firstLog") == expected
                                for session in (root / "sessions").iterdir())
        need(filename.exists() or journal.exists() or previous_recovery, "NO_PENDING_WRITE")
        logs = config.logs()
        need(expected in logs and successor(expected) in logs,
             "PENDING_SOURCE_UNAVAILABLE")
        session = new_directory(root / "sessions" / uuid.uuid4().hex)
        write(session / "session.json", encode({"kind": "pending-journal-recovery", "startedAt": now(),
              "sourceUuid": metadata["source"]["sourceUuid"], "firstLog": expected, "complete": False}))
        config.run(config.connection("mysqlbinlog") + ["--read-from-remote-server", "--raw", "--verify-binlog-checksum",
                   "--result-file=" + str(session) + os.sep, expected], timeout=600)
        fetched = session / expected
        need(digest(fetched)["bytes"] == logs[expected], "PENDING_SOURCE_HASH_MISMATCH")
        checked = events(fetched)
        need(checked["lastType"] == 4 and checked["lastBody"][8:].decode("ascii", "replace") == successor(expected),
             "CLOSED_ROTATION_REJECTED")
        if filename.exists() and digest(fetched) != digest(filename):
            # 部分复制也保留原件；只有从同UUID源重取、校验完整的日志可补齐。
            os.rename(filename, session / "interrupted-closed.bin")
        if not filename.exists():
            copy_exclusive(fetched, filename)
        number = len(records) + 1
        journal = root / "journal" / f"{number:09d}.json"
        if journal.exists():
            # 保存中断文件，绝不以覆盖/丢弃旧记录来伪造成功。
            path(journal)
            destination = session / "interrupted-journal.bin"
            need(not destination.exists(), "DESTINATION_EXISTS")
            os.rename(journal, destination)
        record = {"number": number, "log": expected, "sourceUuid": metadata["source"]["sourceUuid"],
                  "closedAt": now(), "recoveredAfterInterruptedWrite": True, "file": digest(filename),
                  "previousSha256": digest(root / "journal" / f"{number - 1:09d}.json")["sha256"] if records else None}
        write(journal, encode(record))
        verify(root)
        return record


def export_plan(config, archive_root, snapshot_root, destination, *, through_file, through_position=None):
    archive_root = path(archive_root, directory=True)
    with lock(archive_root):
        metadata, records = verify(archive_root)
        baseline = read_snapshot(snapshot_root)
        need(baseline["source"] == metadata["source"] and digest(Path(snapshot_root) / "snapshot.json")["sha256"]
             == metadata["snapshotManifestSha256"], "SNAPSHOT_PAIR_MISMATCH")
        log_parts(through_file)
        names = [record["log"] for record in records]
        need(through_file in names, "RECOVERY_POINT_NOT_SEALED")
        selected = names[:names.index(through_file) + 1]
        first = archive_root / "closed" / selected[0]
        need(baseline["sourceLogPosition"] in events(first)["boundaries"], "SNAPSHOT_POSITION_REJECTED")
        stop = records[len(selected) - 1]["file"]["bytes"]
        boundary = "sealed-log-transaction-boundary"
        if through_position is not None:
            need(type(through_position) is int and through_position in
                 events(archive_root / "closed" / through_file)["transactionBoundaries"], "STOP_POSITION_NOT_COMMITTED")
            need(len(selected) > 1 or through_position >= baseline["sourceLogPosition"], "STOP_BEFORE_SNAPSHOT")
            stop, boundary = through_position, "complete-transaction-position"
        root = new_directory(destination)
        copy_exclusive(Path(snapshot_root) / "database.sql", root / "database.sql")
        replay = root / "incremental.sql"
        with os.fdopen(os.open(replay, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as output:
            # 不使用 --database 伪造跨库安全；整个源必须是专用实例，输出只能进新隔离实例。
            config.run([str(config.tools["mysqlbinlog"]), "--no-defaults", "--no-login-paths", "--verify-binlog-checksum",
                        "--start-position=" + str(baseline["sourceLogPosition"]), "--stop-position=" + str(stop)] +
                       [str(archive_root / "closed" / name) for name in selected], output=output, timeout=600)
            output.flush()
            os.fsync(output.fileno())
        for record in records[:len(selected)]:
            need(digest(archive_root / "closed" / record["log"]) == record["file"], "CLOSED_HASH_MISMATCH")
        plan = {"format": FORMAT, "kind": "isolated-restore-plan", "createdAt": now(), "source": metadata["source"],
                "schema": SCHEMA, "start": {"file": selected[0], "position": baseline["sourceLogPosition"]},
                "stop": {"file": through_file, "position": stop, "boundary": boundary},
                "sourceLogs": records[:len(selected)], "database": digest(root / "database.sql"),
                "incremental": digest(replay), "executed": False,
                "requiredTarget": {"newDedicatedIsolatedInstance": True, "sameMysqlVersion": VERSION,
                                   "emptyUserSchemas": True, "differentSourceUuid": True,
                                   "outboundNetworkDisabled": True}}
        write(root / "restore-plan.json", encode(plan))
        write(root / "RESTORE.txt", ("仅供本次新建、断开业务/外网的 MySQL 8.4.9 隔离实例。\n"
              "先按 docs/binlog-recovery.md 核对目标 UUID、空库、专用资源标签与禁外连。\n"
              "校验 restore-plan.json 中 database.sql/incremental.sql 的大小及 SHA256。\n"
              "使用目标实例独立受限 defaults 文件，正常 TLS VERIFY_IDENTITY，依次从标准输入导入全备和增量。\n"
              "本工具不自动连接恢复目标、不覆盖源库、不运行任意传入 SQL。\n"
              "按实际业务行与字节比对后，另行测量 RPO/RTO；生成此计划不代表执行恢复。\n").encode("utf-8"))
        return plan


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="operation", required=True)
    snap = sub.add_parser("snapshot")
    snap.add_argument("--config", required=True)
    snap.add_argument("--destination", required=True)
    snap.add_argument("--acknowledge-ddl-freeze", action="store_true")
    init = sub.add_parser("init")
    init.add_argument("--config", required=True)
    init.add_argument("--snapshot", required=True)
    init.add_argument("--destination", required=True)
    stream = sub.add_parser("capture")
    stream.add_argument("--config", required=True)
    stream.add_argument("--archive", required=True)
    stream.add_argument("--seconds", type=float, default=0)
    check = sub.add_parser("verify")
    check.add_argument("--archive", required=True)
    recover = sub.add_parser("recover-pending")
    recover.add_argument("--config", required=True)
    recover.add_argument("--archive", required=True)
    plan = sub.add_parser("plan")
    plan.add_argument("--config", required=True)
    plan.add_argument("--archive", required=True)
    plan.add_argument("--snapshot", required=True)
    plan.add_argument("--destination", required=True)
    plan.add_argument("--through-file", required=True)
    plan.add_argument("--through-position", type=int)
    args = parser.parse_args()
    try:
        if args.operation == "verify":
            metadata, records = verify(Path(args.archive))
            print(json.dumps({"verifiedClosedLogs": len(records), "activeLogsAreNotRecoveryPoints": True}))
            return
        config = Configuration(args.config)
        if args.operation == "snapshot":
            snapshot(config, args.destination, ddl_freeze=args.acknowledge_ddl_freeze)
        elif args.operation == "init":
            initialize(config, args.snapshot, args.destination)
        elif args.operation == "capture":
            capture(config, args.archive, seconds=args.seconds)
        elif args.operation == "recover-pending":
            recover_pending(config, args.archive)
        else:
            export_plan(config, args.archive, args.snapshot, args.destination, through_file=args.through_file,
                        through_position=args.through_position)
        print(json.dumps({"operation": args.operation, "completed": True, "realEnvironmentAccepted": False}))
    except (ArchiveError, BackupPathError, OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        code = str(error) if isinstance(error, ArchiveError) else "OPERATION_FAILED"
        print(json.dumps({"completed": False, "error": code}), file=sys.stderr)
        raise SystemExit(2) from None


if __name__ == "__main__":
    main()
