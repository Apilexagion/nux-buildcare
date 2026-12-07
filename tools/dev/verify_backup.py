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
from dataclasses import dataclass

from backup_safety import checked_path, read_checked, write_exclusive

ROOT = Path(__file__).absolute().parents[2]
COMPOSE = ROOT / "infra" / "compose.p0.yml"
PROJECT = "nux-buildcare-p0"
SOURCE_SCHEMA = "nux_buildcare"
IDENTIFIER = re.compile(r"^[A-Za-z0-9_$]+$")
STAMP = re.compile(r"^[0-9]{8}T[0-9]{6}Z$")
HASH = re.compile(r"^[0-9a-f]{64}$")
WORD = re.compile(r"[A-Za-z_@$][A-Za-z0-9_@$]*")
NUMBER = re.compile(r"[0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
HEX_NUMBER = re.compile(r"0[xX][0-9A-Fa-f]+|0[bB][01]+")
COMPOSE_BASE = ["docker", "compose", "--project-name", PROJECT,
                "--env-file", str(ROOT / ".env"), "-f", str(COMPOSE)]

P0_TABLES = frozenset({"flyway_schema_history", "p0_users", "p0_user_identities", "p0_identity_invites", "p0_auth_audit", "p0_oauth_diagnostics"})
P1_TABLES = P0_TABLES | {"personnel_security_lock", "projects", "project_members", "personnel_audit_events"}
P2_TABLES = P1_TABLES | {"project_audit_events"}
P3_TABLES = P2_TABLES | {"files", "file_uploads", "file_upload_parts", "file_transfer_jobs", "file_links", "file_capacity", "file_events",
                         "rectifications", "rectification_submissions", "rectification_reviews", "hidden_records", "hidden_record_versions", "business_command_keys", "business_audit_events",
                         "business_events", "work_todos", "notification_outbox"}
P4_TABLES = P3_TABLES | {"aftersales", "aftersale_submissions", "aftersale_reviews", "super_data_revisions", "super_deleted_records"}
P5_ARCHIVE_TABLES = P4_TABLES | {"file_archive_objects", "file_archive_jobs", "file_archive_receipts", "file_archive_events"}
P5_V11_TABLES = P5_ARCHIVE_TABLES | {"notification_attempt_events", "notification_daily_buckets", "notification_daily_items"}
P5_TABLES = P5_V11_TABLES | {"notification_manual_retries"}
TRIGGERS = {
    "personnel_audit_no_update": "CREATE TRIGGER personnel_audit_no_update BEFORE UPDATE ON personnel_audit_events FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'",
    "personnel_audit_no_delete": "CREATE TRIGGER personnel_audit_no_delete BEFORE DELETE ON personnel_audit_events FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'",
    "p0_auth_audit_no_update": "CREATE TRIGGER p0_auth_audit_no_update BEFORE UPDATE ON p0_auth_audit FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'",
    "p0_auth_audit_no_delete": "CREATE TRIGGER p0_auth_audit_no_delete BEFORE DELETE ON p0_auth_audit FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'",
    "p0_users_versions": "CREATE TRIGGER p0_users_versions BEFORE UPDATE ON p0_users FOR EACH ROW SET NEW.version=OLD.version+1, NEW.permission_version=OLD.permission_version + (NOT (NEW.role <=> OLD.role) OR NOT (NEW.status <=> OLD.status) OR NOT (NEW.deleted_at <=> OLD.deleted_at))",
}
P1_TRIGGER_NAMES = frozenset(TRIGGERS)
TRIGGERS.update({
    "projects_versions": "CREATE TRIGGER projects_versions BEFORE UPDATE ON projects FOR EACH ROW SET NEW.version=OLD.version+1",
    "project_audit_no_update": "CREATE TRIGGER project_audit_no_update BEFORE UPDATE ON project_audit_events FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'",
    "project_audit_no_delete": "CREATE TRIGGER project_audit_no_delete BEFORE DELETE ON project_audit_events FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'",
})
P2_TRIGGER_NAMES = frozenset(TRIGGERS)
for _table, _prefix in (("file_events", "file_events"), ("rectification_submissions", "rectification_submissions"),
                        ("rectification_reviews", "rectification_reviews"), ("hidden_record_versions", "hidden_record_versions"),
                        ("business_command_keys", "business_command_keys"), ("business_audit_events", "business_audit"),
                        ("business_events", "business_events")):
    for _action in ("update", "delete"):
        _name = _prefix + "_no_" + _action
        TRIGGERS[_name] = f"CREATE TRIGGER {_name} BEFORE {_action.upper()} ON {_table} FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'"
for _table in ("rectifications", "hidden_records"):
    _name = _table + "_versions"
    TRIGGERS[_name] = f"CREATE TRIGGER {_name} BEFORE UPDATE ON {_table} FOR EACH ROW SET NEW.version=OLD.version+1"
P3_TRIGGER_NAMES = frozenset(TRIGGERS)
TRIGGERS["aftersales_versions"] = "CREATE TRIGGER aftersales_versions BEFORE UPDATE ON aftersales FOR EACH ROW SET NEW.version=OLD.version+1"
for _table in ("aftersale_submissions", "aftersale_reviews", "super_data_revisions", "super_deleted_records"):
    for _action in ("update", "delete"):
        _name = _table + "_no_" + _action
        TRIGGERS[_name] = f"CREATE TRIGGER {_name} BEFORE {_action.upper()} ON {_table} FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'"
P4_TRIGGER_NAMES = frozenset(TRIGGERS)
for _table in ("file_archive_receipts", "file_archive_events"):
    for _action in ("update", "delete"):
        _name = _table + "_no_" + _action
        TRIGGERS[_name] = f"CREATE TRIGGER {_name} BEFORE {_action.upper()} ON {_table} FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'"
P5_ARCHIVE_TRIGGER_NAMES = frozenset(TRIGGERS)
for _table, _prefix in (("notification_attempt_events", "notification_attempts"), ("notification_daily_buckets", "notification_daily_buckets"), ("notification_daily_items", "notification_daily_items")):
    for _action in ("update", "delete"):
        _name = _prefix + "_no_" + _action
        TRIGGERS[_name] = f"CREATE TRIGGER {_name} BEFORE {_action.upper()} ON {_table} FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable'"
P5_V11_TRIGGER_NAMES = frozenset(TRIGGERS)
for _action in ("update", "delete"):
    _name = "notification_manual_retries_no_" + _action
    TRIGGERS[_name] = f"CREATE TRIGGER {_name} BEFORE {_action.upper()} ON notification_manual_retries FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Manual retry records are immutable'"
P5_TRIGGER_NAMES = frozenset(TRIGGERS)
SCHEMA_TRIGGERS = {P0_TABLES: frozenset(), P1_TABLES: P1_TRIGGER_NAMES, P2_TABLES: P2_TRIGGER_NAMES,
                   P3_TABLES: P3_TRIGGER_NAMES, P4_TABLES: P4_TRIGGER_NAMES,
                   P5_ARCHIVE_TABLES: P5_ARCHIVE_TRIGGER_NAMES, P5_V11_TABLES: P5_V11_TRIGGER_NAMES,
                   P5_TABLES: P5_TRIGGER_NAMES}



@dataclass(frozen=True)
class RestorePlan:
    rows: dict[str, int]
    table_sql: bytes
    trigger_sql: bytes
    trigger_names: tuple[str, ...]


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


def read_backup(argument: str) -> tuple[Path, dict, RestorePlan, dict[str, int]]:
    backups = ROOT / "backups"
    checked_path(backups, directory=True)
    candidate = Path(argument)
    if not candidate.is_absolute():
        candidate = backups / candidate if len(candidate.parts) == 1 else ROOT / candidate
    target = checked_path(candidate, directory=True)
    require(target.is_dir() and target.parent == backups and STAMP.fullmatch(target.name) is not None,
            "只允许指定本仓库 backups 下的直接时间戳子目录。")
    files = {name: target / name for name in ("manifest.json", "database.sql", "configuration.env")}
    for file in files.values():
        checked_path(file)
    try:
        manifest = json.loads(read_checked(files["manifest.json"], maximum=65536).decode("utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError):
        raise VerificationError("备份清单无法读取。") from None
    require(isinstance(manifest, dict), "备份清单格式不正确。")
    require(manifest.get("database") == SOURCE_SCHEMA and manifest.get("createdAt") == target.name,
            "备份清单的源数据库或时间戳不匹配。")
    expected_hash = manifest.get("sha256")
    require(isinstance(expected_hash, str) and HASH.fullmatch(expected_hash) is not None,
            "备份清单未包含有效的数据库 SHA-256。")
    try:
        sql = read_checked(files["database.sql"])
    except OSError:
        raise VerificationError("数据库备份无法读取。") from None
    require(type(manifest.get("bytes")) is int and manifest["bytes"] == len(sql) and len(sql) > 0,
            "数据库备份大小校验失败。")
    require(hashlib.sha256(sql).hexdigest() == expected_hash, "数据库备份 SHA-256 校验失败。")
    configuration_hash = manifest.get("configurationSha256")
    require(isinstance(configuration_hash, str) and HASH.fullmatch(configuration_hash) is not None,
            "备份清单缺少有效配置 SHA-256，不能跳过配置校验。")
    try:
        actual = hashlib.sha256(read_checked(files["configuration.env"], maximum=1024 * 1024)).hexdigest()
    except OSError:
        raise VerificationError("配置备份无法完成校验。") from None
    require(actual == configuration_hash, "配置备份 SHA-256 校验失败。")
    try:
        text = sql.decode("utf-8")
    except UnicodeError:
        raise VerificationError("SQL 备份不是预期的 UTF-8 文本。") from None
    # 此处校验与导入使用同一份内存字节，避免校验后重新读取被替换的 SQL。
    plan = normalize_dump(text)
    if "expectedTableRowCounts" in manifest:
        require(manifest["expectedTableRowCounts"] == plan.rows, "备份清单与 SQL 表行数不一致。")
    if "expectedTriggerNames" in manifest:
        require(manifest["expectedTriggerNames"] == list(plan.trigger_names), "备份清单与 SQL 触发器集合不一致。")
    return target, manifest, plan, plan.rows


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
                content.append(current)
                position += 1
            require(closed, "SQL 备份存在未结束的字符串或标识符。")
            if quote == "`":
                value = "".join(content)
                # mysqldump 的 DEFINER 账号/主机也使用反引号，允许其词法出现；
                # 实际对象名由表集合/触发器精确白名单校验，DEFINER 永不执行。
                require(0 < len(value) <= 256 and not any(char in value for char in "\x00\r\n"), "SQL 包含不受支持的引用标识符。")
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
        number = HEX_NUMBER.match(text, position) or NUMBER.match(text, position)
        if number:
            yield ("number", number.group(0))
            position += len(number.group(0))
            continue
        yield ("symbol", char)
        position += 1


def dump_statements(text: str):
    """只认识 mysqldump 的 ; / ;; 分隔符；字符串与注释中的分隔符不执行。"""
    buffer: list[str] = []
    position = 0
    delimiter = ";"
    line_start = True
    while position < len(text):
        if line_start:
            end = text.find("\n", position)
            end = len(text) if end < 0 else end
            line = text[position:end].rstrip("\r")
            if re.match(r"^[ \t]*DELIMITER\b", line, re.I):
                match = re.fullmatch(r"[ \t]*DELIMITER[ \t]+(;{1,2})[ \t]*", line, re.I)
                require(match is not None and not list(tokenize("".join(buffer))), "SQL 分隔符指令无效或夹在语句内部。")
                delimiter = match[1]
                buffer = []
                position = end + (end < len(text))
                continue
        char = text[position]
        if text.startswith("/*", position):
            end = text.find("*/", position + 2)
            require(end >= 0, "SQL 备份存在未结束的注释。")
            buffer.append(text[position:end + 2])
            position = end + 2
            line_start = False
            continue
        if char == "#" or (text.startswith("--", position) and (position + 2 == len(text) or text[position + 2].isspace())):
            end = text.find("\n", position)
            end = len(text) if end < 0 else end
            buffer.append(text[position:end])
            position = end
            line_start = False
            continue
        if char in ("'", '"', "`"):
            quote = char
            start = position
            position += 1
            closed = False
            while position < len(text):
                if text[position] == "\\" and quote != "`":
                    position += 2
                    continue
                if text[position] == quote:
                    if position + 1 < len(text) and text[position + 1] == quote:
                        position += 2
                        continue
                    position += 1
                    closed = True
                    break
                position += 1
            require(closed, "SQL 备份存在未结束的引号。")
            buffer.append(text[start:position])
            line_start = False
            continue
        if text.startswith(delimiter, position):
            yield "".join(buffer)
            buffer = []
            position += len(delimiter)
            line_start = False
            continue
        buffer.append(char)
        position += 1
        if char == "\n":
            line_start = True
        elif not char.isspace():
            line_start = False
    require(delimiter == ";", "SQL 备份没有恢复默认分隔符。")
    if list(tokenize("".join(buffer))):
        yield "".join(buffer)


def canonical_tokens(tokens):
    return [("name", value.upper()) if kind in ("word", "identifier") else (kind, value) for kind, value in tokens]


def checked_trigger(tokens) -> str:
    require(tokens and tokens[0][1].upper() == "CREATE", "触发器必须为 CREATE 语句。")
    rest = tokens[1:]
    if len(rest) >= 5 and [x[1].upper() for x in rest[:2]] == ["DEFINER", "="]:
        require(rest[2][0] in ("word", "identifier", "literal") and rest[3] == ("word", "@") and rest[4][0] in ("word", "identifier", "literal"), "触发器 DEFINER 格式不受支持。")
        rest = rest[5:]
    require(len(rest) >= 2 and rest[0][1].upper() == "TRIGGER" and rest[1][0] in ("word", "identifier"), "触发器定义无效。")
    name = rest[1][1].lower()
    require(name in TRIGGERS, "备份包含非本项目白名单触发器。")
    actual = canonical_tokens([tokens[0], *rest])
    expected = canonical_tokens(list(tokenize(TRIGGERS[name])))
    require(actual == expected, "触发器内容与已审阅白名单不一致。")
    return name


def check_set(tokens) -> None:
    values = [value.upper() if kind != "literal" else value for kind, value in tokens]
    if values[:2] == ["SET", "NAMES"]:
        require(len(tokens) == 3 and values[2].upper() == "UTF8MB4", "SQL 字符集设置不受支持。")
        return
    allowed = {"CHARACTER_SET_CLIENT", "CHARACTER_SET_RESULTS", "COLLATION_CONNECTION", "TIME_ZONE", "UNIQUE_CHECKS", "FOREIGN_KEY_CHECKS", "SQL_MODE", "SQL_NOTES"}
    index = 1
    while index < len(tokens):
        require(index + 2 < len(tokens) and tokens[index][0] == "word" and tokens[index + 1] == ("symbol", "="), "SQL SET 语句格式不受支持。")
        name = tokens[index][1].upper()
        value_kind, value = tokens[index + 2]
        upper = value.upper()
        if name.startswith("@OLD_"):
            setting = name[5:]
            require(setting in allowed and value_kind == "word" and upper == "@@" + setting, "SQL 保存设置不受支持。")
        elif name in ("@SAVED_CS_CLIENT", "@SAVED_CS_RESULTS", "@SAVED_COL_CONNECTION", "@SAVED_SQL_MODE"):
            target = {"@SAVED_CS_CLIENT":"CHARACTER_SET_CLIENT", "@SAVED_CS_RESULTS":"CHARACTER_SET_RESULTS", "@SAVED_COL_CONNECTION":"COLLATION_CONNECTION", "@SAVED_SQL_MODE":"SQL_MODE"}[name]
            require(value_kind == "word" and upper == "@@" + target, "SQL 保存设置不受支持。")
        else:
            require(name in allowed, "SQL 包含非白名单会话设置。")
            saved = {"CHARACTER_SET_CLIENT":"@SAVED_CS_CLIENT", "CHARACTER_SET_RESULTS":"@SAVED_CS_RESULTS", "COLLATION_CONNECTION":"@SAVED_COL_CONNECTION", "SQL_MODE":"@SAVED_SQL_MODE"}.get(name)
            if upper == "@OLD_" + name or (saved and upper == saved):
                require(value_kind == "word", "SQL 设置恢复格式无效。")
            elif name == "SQL_MODE":
                modes = {"NO_AUTO_VALUE_ON_ZERO", "ONLY_FULL_GROUP_BY", "STRICT_TRANS_TABLES", "STRICT_ALL_TABLES", "NO_ZERO_IN_DATE", "NO_ZERO_DATE", "ERROR_FOR_DIVISION_BY_ZERO", "NO_ENGINE_SUBSTITUTION"}
                require(value_kind == "literal" and all(mode in modes for mode in value.split(",")) and bool(value), "SQL 模式设置不受支持。")
            elif name == "TIME_ZONE":
                require(value_kind == "literal" and value == "+00:00", "SQL 时区设置不受支持。")
            elif name in ("UNIQUE_CHECKS", "FOREIGN_KEY_CHECKS", "SQL_NOTES"):
                require(value_kind == "number" and value in ("0", "1"), "SQL 校验设置不受支持。")
            elif name == "COLLATION_CONNECTION":
                require(value_kind in ("word", "literal") and upper in ("UTF8MB4_BIN", "UTF8MB4_0900_AI_CI", "UTF8MB4_GENERAL_CI"), "SQL 排序规则设置不受支持。")
            else:
                require(value_kind in ("word", "literal") and upper == "UTF8MB4", "SQL 字符集设置不受支持。")
        index += 3
        if index < len(tokens):
            require(tokens[index] == ("symbol", ","), "SQL SET 语句尾部不受支持。")
            index += 1
            require(index < len(tokens), "SQL SET 语句缺少赋值。")


def insert_rows(tokens, name: str) -> int:
    index = 3
    require(index < len(tokens) and tokens[index] == ("word", "VALUES"), "只支持 mysqldump 的纯 VALUES 插入。")
    index += 1
    rows = 0
    while index < len(tokens):
        require(tokens[index] == ("symbol", "("), "SQL 数据行格式无效。")
        index += 1
        while True:
            if index < len(tokens) and tokens[index][0] == "symbol" and tokens[index][1] in ("+", "-"):
                index += 1
                require(index < len(tokens) and tokens[index][0] == "number", "SQL 数字格式无效。")
            require(index < len(tokens) and (tokens[index][0] in ("literal", "number") or tokens[index] == ("word", "NULL")), "SQL 数据只允许常量，不允许表达式或函数。")
            index += 1
            require(index < len(tokens), "SQL 数据行未结束。")
            if tokens[index] == ("symbol", ")"):
                index += 1
                break
            require(tokens[index] == ("symbol", ","), "SQL 数据列分隔符无效。")
            index += 1
        rows += 1
        if index < len(tokens):
            require(tokens[index] == ("symbol", ","), "SQL 数据语句尾部不受支持。")
            index += 1
            require(index < len(tokens), "SQL 数据缺少末行。")
    require(rows > 0, "SQL 没有数据行。")
    return rows


def normalize_dump(text: str) -> RestorePlan:
    tables: dict[str, int] = {}
    table_sql: list[str] = []
    triggers: list[str] = []
    for statement in dump_statements(text):
        original = list(tokenize(statement))
        if not original:
            continue
        require(("symbol", ";") not in original, "SQL 可执行注释不允许嵌入多条语句。")
        tokens = [(kind, value.upper() if kind == "word" else value) for kind, value in original]
        values = [value for kind, value in tokens]
        if values[0] == "CREATE" and any(value == "TRIGGER" for kind, value in tokens[:8]):
            name = checked_trigger(original)
            require(name not in triggers, "备份重复定义触发器。")
            triggers.append(name)
            continue
        if values[0] == "SET":
            check_set(tokens)
            continue  # 所有 dump 环境包装均归一为固定会话设置，不执行原始 SET。
        require(not any(kind == "word" and (value.startswith("@@GLOBAL") or value in {"GLOBAL", "OUTFILE", "DUMPFILE", "LOAD_FILE", "DIRECTORY", "TABLESPACE", "CONNECTION", "SELECT", "PARTITION"}) for kind, value in tokens), "SQL 包含禁止的全局、文件、查询或外部存储操作。")
        require(not any(token == ("symbol", ".") for token in tokens), "SQL 包含禁止的跨库限定名。")
        pair = values[:2]
        if pair == ["CREATE", "TABLE"]:
            require(len(tokens) > 4 and tokens[2][0] in ("word", "identifier") and tokens[3] == ("symbol", "("), "建表格式不受支持。")
            name = original[2][1]
            require(name in P5_TABLES and name not in tables, "备份包含未知或重复项目表。")
            engine = [(index, value) for index, (kind, value) in enumerate(tokens) if kind == "word" and value == "ENGINE"]
            require(len(engine) == 1 and [x[1] for x in tokens[engine[0][0] + 1:engine[0][0] + 3]] == ["=", "INNODB"], "只允许本项目 InnoDB 表。")
            # 表定义不能调用任意服务器函数/UDF。项目只使用这些类型/约束函数，
            # 另允许 KEY/REFERENCES 后的已知对象名，不接受任意默认值或生成列函数。
            calls = {"CHAR", "VARCHAR", "BINARY", "VARBINARY", "BIT", "INT", "INTEGER", "BIGINT", "TINYINT", "SMALLINT", "MEDIUMINT", "DECIMAL", "NUMERIC", "TIMESTAMP", "DATETIME", "TIME", "CURRENT_TIMESTAMP", "CHECK", "IN", "KEY", "AND", "OR", "NOT"}
            for index, (kind, value) in enumerate(tokens[:-1]):
                if tokens[index + 1] != ("symbol", "(") or kind not in ("word", "identifier"):
                    continue
                previous = tokens[index - 1][1] if index else ""
                require(index == 2 or (kind == "word" and value in calls) or (previous in ("KEY", "REFERENCES") and (kind == "identifier" or original[index][1] in P5_TABLES)), "建表语句包含非白名单函数或对象调用。")
            tables[name] = 0
        elif pair == ["DROP", "TABLE"]:
            require(len(tokens) == 5 and values[2:4] == ["IF", "EXISTS"] and original[4][1] in P5_TABLES, "删表仅允许已知项目表的 dump 前置语句。")
        elif pair == ["ALTER", "TABLE"]:
            require(len(tokens) == 5 and original[2][1] in tables and values[3] in ("DISABLE", "ENABLE") and values[4] == "KEYS", "ALTER 仅允许 dump 键开关。")
        elif pair == ["LOCK", "TABLES"]:
            require(len(tokens) == 4 and original[2][1] in tables and values[3] == "WRITE", "LOCK 仅允许已声明项目表。")
            continue  # 新恢复库无人使用，不需要继承原始表锁。
        elif pair == ["UNLOCK", "TABLES"]:
            require(len(tokens) == 2, "UNLOCK 格式不受支持。")
            continue
        elif pair == ["INSERT", "INTO"]:
            require(len(tokens) > 4 and original[2][1] in tables, "数据未对应已声明的项目表。")
            tables[original[2][1]] += insert_rows(tokens, original[2][1])
        else:
            raise VerificationError("SQL 包含非白名单语句、数据库切换或客户端指令。")
        table_sql.append(statement + ";\n")
    require(frozenset(tables) in SCHEMA_TRIGGERS, "备份表集合不是完整的已知P0至P5项目结构。")
    require(set(triggers) == SCHEMA_TRIGGERS[frozenset(tables)], "备份触发器集合不完整或与项目阶段不匹配。")
    prefix = "SET NAMES utf8mb4;\nSET SESSION SQL_MODE='NO_AUTO_VALUE_ON_ZERO';\nSET SESSION TIME_ZONE='+00:00';\nSET SESSION FOREIGN_KEY_CHECKS=0;\nSET SESSION UNIQUE_CHECKS=0;\n"
    suffix = "SET SESSION FOREIGN_KEY_CHECKS=1;\nSET SESSION UNIQUE_CHECKS=1;\n"
    trigger_sql = "SET NAMES utf8mb4;\nSET SESSION SQL_MODE='NO_AUTO_VALUE_ON_ZERO';\n" + "\n".join(TRIGGERS[name] + ";" for name in sorted(triggers))
    return RestorePlan(tables, (prefix + "".join(table_sql) + suffix).encode("utf-8"), trigger_sql.encode("utf-8") if triggers else b"", tuple(sorted(triggers)))


def inspect_dump(text: str) -> dict[str, int]:
    return normalize_dump(text).rows


def compose_base(root: Path | None = None) -> list[str]:
    root = ROOT if root is None else root
    checked_path(root, directory=True)
    checked_path(root / ".env")
    checked_path(root / "infra" / "compose.p0.yml")
    return ["docker", "compose", "--project-name", PROJECT, "--env-file", str(root / ".env"), "-f", str(root / "infra" / "compose.p0.yml")]


def verify_container(root: Path | None = None) -> None:
    root = ROOT if root is None else root
    ids = run(compose_base(root) + ["ps", "-q", "mysql"]).decode("ascii").split()
    require(len(ids) == 1 and re.fullmatch(r"[0-9a-f]{12,64}", ids[0]) is not None,
            "未找到本项目唯一运行中的 MySQL 容器。")
    try:
        labels = json.loads(run(["docker", "inspect", "--format", "{{json .Config.Labels}}", ids[0]]))
    except (UnicodeError, json.JSONDecodeError):
        raise VerificationError("MySQL 容器归属标签无法确认。") from None
    require(isinstance(labels, dict) and labels.get("com.docker.compose.project") == PROJECT
            and labels.get("com.docker.compose.service") == "mysql", "MySQL 容器不属于本项目。")
    configuration = labels.get("com.docker.compose.project.config_files", "")
    require(isinstance(configuration, str) and len(configuration.split(",")) == 1, "MySQL 容器配置归属无法确认。")
    actual = checked_path(Path(configuration))
    require(actual == (root / "infra" / "compose.p0.yml").absolute(), "MySQL 容器并非由本仓库 Compose 文件创建。")


def database(schema: str | None, sql: bytes, root: bool = False) -> bytes:
    if schema is not None:
        require(IDENTIFIER.fullmatch(schema) is not None, "数据库名称不符合限制。")
    password = "MYSQL_ROOT_PASSWORD" if root else "MYSQL_PASSWORD"
    user = "root" if root else "buildcare"
    shell = (f'test -n "${password}" && MYSQL_PWD="${password}" exec mysql '
             f'--protocol=socket --binary-mode --default-character-set=utf8mb4 --batch --skip-column-names --raw -u{user}')
    if schema is not None:
        shell += " --database=" + schema
    return run(compose_base() + ["exec", "-T", "mysql", "sh", "-c", shell], sql)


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
    checked_path(private, directory=True, missing=True)
    private.mkdir(mode=0o700, exist_ok=True)
    checked_path(private, directory=True)
    require(re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[0-9a-f]{16}", identifier) is not None, "验证证据编号不符合限制。")
    target = private / ("restore-verification-" + identifier + ".json")
    write_exclusive(target, (json.dumps(evidence, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))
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
        target, manifest, plan, expected_rows = read_backup(argument)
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
        database(restore_schema, plan.table_sql)
        if plan.trigger_sql:
            # binary log trust=0 时普通应用账号不能创建触发器。只在刚创建的新恢复库
            # 内以受控 root 创建静态白名单DDL，不导入 dump 的 DEFINER、不改全局参数。
            evidence["stage"] = "CREATE_REVIEWED_TRIGGERS_IN_NEW_DATABASE"
            database(restore_schema, plan.trigger_sql, root=True)
        evidence["expectedTriggerNames"] = list(plan.trigger_names)
        actual_triggers = database(restore_schema, ("SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA='" + restore_schema + "' ORDER BY TRIGGER_NAME;").encode()).decode("utf-8").splitlines()
        require(sorted(actual_triggers) == sorted(plan.trigger_names), "恢复后的触发器集合与白名单不一致。")
        evidence["restoredTriggerSetVerified"] = True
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
