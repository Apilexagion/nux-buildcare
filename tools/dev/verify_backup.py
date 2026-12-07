"""在本项目 MySQL 的唯一新库中验证备份；从不覆盖、切换或删除已有数据库。

用法：python tools/dev/verify_backup.py 20261207T000000Z
只有本仓库 backups 的直接子目录可作为输入。配置凭证不输出、不恢复。
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid

ROOT = Path(__file__).resolve().parents[2]
COMPOSE = ROOT / "infra" / "compose.p0.yml"
PROJECT = "nux-buildcare-p0"
SOURCE_SCHEMA = "nux_buildcare"
IDENTIFIER = re.compile(r"^[A-Za-z0-9_$]+$")
STAMP = re.compile(r"^[0-9]{8}T[0-9]{6}Z$")
HASH = re.compile(r"^[0-9a-f]{64}$")
WORD = re.compile(r"[A-Za-z_@$][A-Za-z0-9_@$]*")
NUMBER = re.compile(r"[0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
COMPOSE_BASE = ["docker", "compose", "--project-name", PROJECT,
                "--env-file", str(ROOT / ".env"), "-f", str(COMPOSE)]


class VerificationError(Exception):
    """仅包含固定、可公开的错误说明，不附加数据库或进程的原始输出。"""


def require(condition: bool, message: str) -> None:
    if not condition:
        raise VerificationError(message)


def run(command: list[str], content: bytes | None = None) -> bytes:
    try:
        result = subprocess.run(command, input=content, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, cwd=ROOT, timeout=300,
                                check=False)
    except (OSError, subprocess.TimeoutExpired):
        raise VerificationError("本项目容器命令无法完成；未输出原始异常或凭证。") from None
    require(result.returncode == 0, "本项目数据库操作失败；未输出数据库错误详情或凭证。")
    return result.stdout


def read_backup(argument: str) -> tuple[Path, dict, bytes, dict[str, int]]:
    backups = ROOT / "backups"
    require(backups.is_dir() and backups.resolve() == backups,
            "备份根目录不存在或指向仓库之外。")
    candidate = Path(argument)
    if not candidate.is_absolute():
        candidate = backups / candidate if len(candidate.parts) == 1 else ROOT / candidate
    target = candidate.resolve()
    require(target.is_dir() and target.parent == backups and STAMP.fullmatch(target.name) is not None,
            "只允许指定本仓库 backups 下的直接时间戳子目录。")
    files = {name: target / name for name in ("manifest.json", "database.sql", "configuration.env")}
    for file in files.values():
        require(file.is_file() and not file.is_symlink() and file.resolve().parent == target,
                "备份文件缺失或路径不符合限制。")
    try:
        manifest = json.loads(files["manifest.json"].read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError):
        raise VerificationError("备份清单无法读取。") from None
    require(isinstance(manifest, dict), "备份清单格式不正确。")
    require(manifest.get("database") == SOURCE_SCHEMA and manifest.get("createdAt") == target.name,
            "备份清单的源数据库或时间戳不匹配。")
    expected_hash = manifest.get("sha256")
    require(isinstance(expected_hash, str) and HASH.fullmatch(expected_hash) is not None,
            "备份清单未包含有效的数据库 SHA-256。")
    try:
        sql = files["database.sql"].read_bytes()
    except OSError:
        raise VerificationError("数据库备份无法读取。") from None
    require(type(manifest.get("bytes")) is int and manifest["bytes"] == len(sql) and len(sql) > 0,
            "数据库备份大小校验失败。")
    require(hashlib.sha256(sql).hexdigest() == expected_hash, "数据库备份 SHA-256 校验失败。")
    configuration_hash = manifest.get("configurationSha256")
    if configuration_hash is not None:
        require(isinstance(configuration_hash, str) and HASH.fullmatch(configuration_hash) is not None,
                "备份清单中的配置 SHA-256 格式不正确。")
        try:
            actual = hashlib.sha256(files["configuration.env"].read_bytes()).hexdigest()
        except OSError:
            raise VerificationError("配置备份无法完成校验。") from None
        require(actual == configuration_hash, "配置备份 SHA-256 校验失败。")
    try:
        text = sql.decode("utf-8")
    except UnicodeError:
        raise VerificationError("SQL 备份不是预期的 UTF-8 文本。") from None
    # 此处校验与导入使用同一份内存字节，避免校验后重新读取被替换的 SQL。
    expected_rows = inspect_dump(text)
    return target, manifest, sql, expected_rows


def tokenize(text: str):
    """忽略普通注释和数据字符串；保留可执行版本注释中的 SQL。"""
    position = 0
    length = len(text)
    while position < length:
        char = text[position]
        if char.isspace():
            position += 1
            continue
        if char == "#" or (text.startswith("--", position)
                            and (position + 2 == length or text[position + 2].isspace())):
            end = text.find("\n", position)
            position = length if end < 0 else end + 1
            continue
        if text.startswith("/*", position):
            end = text.find("*/", position + 2)
            require(end >= 0, "SQL 备份存在未结束的注释。")
            if text.startswith("/*!", position):
                executable = re.sub(r"^\d{5,6}\s*", "", text[position + 3:end])
                yield from tokenize(executable)
            position = end + 2
            continue
        if char in ("'", '"', "`"):
            quote = char
            position += 1
            content = []
            closed = False
            while position < length:
                current = text[position]
                if current == "\\" and quote != "`":
                    if len(content) < 128:
                        content.append(text[position:position + 2])
                    position += 2
                    continue
                if current == quote:
                    if position + 1 < length and text[position + 1] == quote:
                        content.append(quote)
                        position += 2
                        continue
                    position += 1
                    closed = True
                    break
                if len(content) < 128:
                    content.append(current)
                position += 1
            require(closed, "SQL 备份存在未结束的字符串或标识符。")
            if quote == "`":
                value = "".join(content)
                require(IDENTIFIER.fullmatch(value) is not None, "SQL 包含不受支持的数据库对象标识符。")
                yield ("identifier", value)
            else:
                yield ("literal", "".join(content))
            continue
        require(char != "\\", "SQL 备份包含禁止的客户端命令。")
        word = WORD.match(text, position)
        if word:
            value = word.group(0)
            yield ("word", value)
            position += len(value)
            continue
        number = NUMBER.match(text, position)
        if number:
            yield ("number", number.group(0))
            position += len(number.group(0))
            continue
        yield ("symbol", char)
        position += 1


def inspect_dump(text: str) -> dict[str, int]:
    """只接受本项目 mysqldump 的表级语句，并解析备份时刻的表和行数。"""
    tables: dict[str, int] = {}
    statement: list[tuple[str, str]] = []

    def inspect(tokens: list[tuple[str, str]]) -> None:
        if not tokens:
            return
        values = [value.upper() if kind == "word" else value for kind, value in tokens]
        first = values[0]
        for index, token in enumerate(tokens):
            if token == ("symbol", ".") and index > 0 and index + 1 < len(tokens):
                left, right = tokens[index - 1], tokens[index + 1]
                if left[0] in ("word", "identifier") and right[0] in ("word", "identifier"):
                    require(left[1].upper().startswith("@@SESSION"), "SQL 包含禁止的跨数据库限定名。")
        require(not any(value in ("GLOBAL", "@@GLOBAL", "OUTFILE", "DUMPFILE", "LOAD_FILE")
                        for kind, value in zip((item[0] for item in tokens), values) if kind == "word"),
                "SQL 包含禁止的全局或文件操作。")
        if first == "SET":
            # 固定会改变 SQL 词法的设置，防止通过字符集/转义模式绕过静态切库检查。
            if any("SQL_MODE" in value for kind, value in zip((item[0] for item in tokens), values) if kind == "word"):
                require(values == ["SET", "@OLD_SQL_MODE", "=", "@@SQL_MODE", ",", "SQL_MODE", "=", "NO_AUTO_VALUE_ON_ZERO"]
                        or values == ["SET", "SQL_MODE", "=", "@OLD_SQL_MODE"],
                        "SQL 包含不受支持的 SQL 模式设置。")
            if "NAMES" in values:
                require(values == ["SET", "NAMES", "UTF8MB4"] or values == ["SET", "NAMES", "utf8mb4"],
                        "SQL 包含不受支持的字符集设置。")
            charset_settings = ("CHARACTER_SET_CLIENT", "CHARACTER_SET_RESULTS", "COLLATION_CONNECTION")
            for index, value in enumerate(values):
                if value in charset_settings and index + 2 < len(values) and values[index + 1] == "=":
                    require(values[index + 2] in ("UTF8MB4", "utf8mb4", "@SAVED_CS_CLIENT", "@OLD_" + value),
                            "SQL 包含不受支持的连接字符集设置。")
            return
        allowed = (("CREATE", "TABLE"), ("DROP", "TABLE"), ("ALTER", "TABLE"),
                   ("LOCK", "TABLES"), ("UNLOCK", "TABLES"), ("INSERT", "INTO"))
        require(tuple(values[:2]) in allowed, "SQL 包含非表级语句、数据库切换或不受支持的客户端指令。")
        if values[:2] == ["CREATE", "TABLE"]:
            require(len(tokens) > 3 and tokens[2][0] in ("word", "identifier"), "建表语句格式不正确。")
            name = tokens[2][1]
            require(IDENTIFIER.fullmatch(name) is not None and name not in tables,
                    "备份中存在重复或无效的表名。")
            tables[name] = 0
        if values[:2] == ["INSERT", "INTO"]:
            require(len(tokens) > 3 and tokens[2][0] in ("word", "identifier"), "数据插入语句格式不正确。")
            name = tokens[2][1]
            require(name in tables and "VALUES" in values, "备份数据未对应已声明的表。")
            index = values.index("VALUES") + 1
            depth = 0
            count = 0
            for kind, value in tokens[index:]:
                if kind == "symbol" and value == "(":
                    if depth == 0:
                        count += 1
                    depth += 1
                elif kind == "symbol" and value == ")":
                    depth -= 1
                    require(depth >= 0, "SQL 数据行结构不正确。")
            require(depth == 0 and count > 0, "SQL 数据行结构不正确。")
            tables[name] += count

    for token in tokenize(text):
        if token == ("symbol", ";"):
            inspect(statement)
            statement = []
        else:
            statement.append(token)
    inspect(statement)
    require(bool(tables), "SQL 备份未包含可恢复的表。")
    return tables


def verify_container() -> None:
    ids = run(COMPOSE_BASE + ["ps", "-q", "mysql"]).decode("ascii").split()
    require(len(ids) == 1 and re.fullmatch(r"[0-9a-f]{12,64}", ids[0]) is not None,
            "未找到本项目唯一运行中的 MySQL 容器。")
    try:
        labels = json.loads(run(["docker", "inspect", "--format", "{{json .Config.Labels}}", ids[0]]))
    except (UnicodeError, json.JSONDecodeError):
        raise VerificationError("MySQL 容器归属标签无法确认。") from None
    require(isinstance(labels, dict) and labels.get("com.docker.compose.project") == PROJECT
            and labels.get("com.docker.compose.service") == "mysql", "MySQL 容器不属于本项目。")
    configuration = labels.get("com.docker.compose.project.config_files", "")
    require(isinstance(configuration, str) and len(configuration.split(",")) == 1
            and Path(configuration).resolve() == COMPOSE.resolve(), "MySQL 容器并非由本仓库 Compose 文件创建。")


def database(schema: str | None, sql: bytes, root: bool = False) -> bytes:
    if schema is not None:
        require(IDENTIFIER.fullmatch(schema) is not None, "数据库名称不符合限制。")
    password = "MYSQL_ROOT_PASSWORD" if root else "MYSQL_PASSWORD"
    user = "root" if root else "buildcare"
    shell = (f'test -n "${password}" && MYSQL_PWD="${password}" exec mysql '
             f'--protocol=socket --binary-mode --default-character-set=utf8mb4 --batch --skip-column-names --raw -u{user}')
    if schema is not None:
        shell += " --database=" + schema
    return run(COMPOSE_BASE + ["exec", "-T", "mysql", "sh", "-c", shell], sql)


def quoted(name: str) -> str:
    require(IDENTIFIER.fullmatch(name) is not None, "数据库对象名称不符合限制。")
    return "`" + name + "`"


def snapshot(schema: str) -> dict:
    table_sql = ("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='"
                 + schema + "' AND TABLE_TYPE='BASE TABLE' ORDER BY TABLE_NAME;")
    try:
        tables = database(schema, table_sql.encode()).decode("utf-8").splitlines()
    except UnicodeError:
        raise VerificationError("数据库表信息无法解析。") from None
    counts = {}
    for name in tables:
        output = database(schema, ("SELECT COUNT(*) FROM " + quoted(name) + ";").encode()).strip()
        require(re.fullmatch(rb"[0-9]+", output) is not None, "数据库行数无法确认。")
        counts[name] = int(output)
    migration = {"present": "flyway_schema_history" in tables, "rows": 0, "fingerprintSha256": None}
    if migration["present"]:
        # 数据库只返回各迁移元数据的哈希，不返回任何原始记录内容。
        sql = ("SELECT SHA2(CONCAT_WS(CHAR(31),installed_rank,IFNULL(version,''),description,type,"
               "script,IFNULL(checksum,''),success),256) FROM flyway_schema_history ORDER BY installed_rank;")
        hashes = database(schema, sql.encode()).splitlines()
        require(all(re.fullmatch(rb"[0-9a-f]{64}", value) for value in hashes), "迁移历史指纹无法确认。")
        migration["rows"] = len(hashes)
        migration["fingerprintSha256"] = hashlib.sha256(b"\n".join(hashes)).hexdigest()
    return {"schema": schema, "tableRowCounts": counts, "migrationHistory": migration}


def write_evidence(evidence: dict, identifier: str) -> Path:
    private = ROOT / ".private"
    private.mkdir(exist_ok=True)
    require(private.resolve() == private, "验证证据目录指向仓库之外。")
    target = private / ("restore-verification-" + identifier + ".json")
    descriptor = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as output:
        json.dump(evidence, output, ensure_ascii=False, indent=2)
        output.write("\n")
    return target


def main() -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="backslashreplace")
    parser = argparse.ArgumentParser(description="只在本项目 MySQL 的全新独立库中验证本仓库备份。")
    parser.add_argument("backup", help="本仓库 backups 下的直接时间戳子目录名或路径")
    argument = parser.parse_args().backup
    identifier = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:16]
    restore_schema = "nux_buildcare_restore_" + uuid.uuid4().hex[:20]
    created = False
    evidence = {"verificationId": identifier, "sourceSchema": SOURCE_SCHEMA, "restoreSchema": restore_schema,
                "outcome": "NOT_RUN", "createdAt": dt.datetime.now(dt.timezone.utc).isoformat(),
                "scope": "仅本项目同一 MySQL 实例的新库恢复验证，不等于 NAS 独立备份验收。",
                "sourceComparisonNote": "当前源库比较仅供参考；备份时刻的表及行数是恢复验收基准。源库未被停写。",
                "originalDatabasesUntouched": True, "restoreDatabaseRetained": False}
    try:
        evidence["stage"] = "BACKUP_VALIDATION"
        target, manifest, sql, expected_rows = read_backup(argument)
        evidence.update({"backupDirectory": target.name, "backupCreatedAt": manifest["createdAt"],
                         "backupSha256": manifest["sha256"], "backupHashVerified": True,
                         "configurationHashVerified": "configurationSha256" in manifest,
                         "expectedBackupTableRowCounts": expected_rows})
        evidence["stage"] = "CONTAINER_OWNERSHIP"
        verify_container()
        # 不用 IF NOT EXISTS；任何命名碰撞都会失败，不接管已有数据库。
        evidence["stage"] = "CREATE_NEW_DATABASE"
        create = "CREATE DATABASE " + quoted(restore_schema) + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
        database(None, create.encode(), root=True)
        created = True
        evidence["restoreDatabaseRetained"] = True
        evidence["stage"] = "GRANT_NEW_DATABASE"
        database(None, ("GRANT ALL PRIVILEGES ON " + quoted(restore_schema) + ".* TO 'buildcare'@'%';").encode(), root=True)
        evidence["stage"] = "IMPORT_AS_BUILDCARE"
        database(restore_schema, sql)
        evidence["stage"] = "COMPARE_BACKUP_AND_CURRENT_SOURCE"
        restored = snapshot(restore_schema)
        source = snapshot(SOURCE_SCHEMA)
        backup_matches = restored["tableRowCounts"] == expected_rows
        evidence.update({"restored": restored, "currentSource": source,
                         "restoredMatchesBackupTableRowCounts": backup_matches,
                         "restoredMatchesCurrentSourceTableRowCounts": restored["tableRowCounts"] == source["tableRowCounts"],
                         "migrationHistoryMatchesCurrentSource": restored["migrationHistory"] == source["migrationHistory"],
                         "outcome": "LOCAL_DATABASE_RESTORE_VERIFIED" if backup_matches else "FAILED_BACKUP_SNAPSHOT_MISMATCH"})
        evidence["stage"] = "COMPLETED"
        report = write_evidence(evidence, identifier)
        print("恢复验证库：" + restore_schema)
        for name, count in restored["tableRowCounts"].items():
            print("表 " + name + "：" + str(count) + " 行")
        print("备份时刻表与行数对比：" + ("一致" if backup_matches else "不一致"))
        print("迁移历史与当前源库对比：" + ("一致" if evidence["migrationHistoryMatchesCurrentSource"] else "不一致；请查看验证证据"))
        print("本地恢复证据：" + str(report.relative_to(ROOT)))
        print("恢复库已保留；本地同实例恢复不等于 NAS 独立备份验收。")
        return 0 if backup_matches else 1
    except (VerificationError, OSError, ValueError, TypeError, KeyError) as failure:
        evidence["outcome"] = "FAILED"
        evidence["restoreDatabaseRetained"] = created
        evidence["failureReason"] = str(failure) if isinstance(failure, VerificationError) else "文件或元数据无法处理，原始异常已隐藏。"
        # 失败时也不打印异常文本：底层异常可能包含行数据、查询值或连接凭证。
        try:
            report = write_evidence(evidence, identifier)
            print("恢复验证未通过。脱敏证据：" + str(report.relative_to(ROOT)), file=sys.stderr)
        except (VerificationError, OSError):
            print("恢复验证未通过，且无法写入脱敏证据。", file=sys.stderr)
        if created:
            print("新建恢复库已保留：" + restore_schema + "；脚本没有删除或覆盖已有库。", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
