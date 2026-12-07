"""准备最小运行/测试环境文件；只报告结果，绝不打印配置或凭证。"""
from __future__ import annotations

from dataclasses import dataclass
import os
from pathlib import Path
import re
import secrets
import stat
import tempfile

ROOT = Path(__file__).resolve().parents[2]
PASSWORD_KEYS = frozenset({"MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD"})
API_KEYS = (
    "SERVER_PORT", "MYSQL_HOST", "MYSQL_PORT", "MYSQL_DATABASE", "MYSQL_USERNAME", "MYSQL_PASSWORD", "MYSQL_SSL_MODE",
    "P0_ENVIRONMENT", "P0_PUBLIC_BASE_URL", "SESSION_COOKIE_SECURE", "SPRING_FLYWAY_ENABLED",
    "WECOM_CORP_ID", "WECOM_AGENT_ID", "WECOM_SECRET", "P0_BOOTSTRAP_SUPERADMIN_USER_ID",
    "WECHAT_APP_ID", "WECHAT_APP_SECRET", "WEDRIVE_SPACE_ID", "P0_EGRESS_PROXY_HOST", "P0_EGRESS_PROXY_PORT",
    "WECOM_WEDRIVE_SECRET", "WEDRIVE_FOLDER_ID", "WEDRIVE_DOWNLOAD_HOSTS", "WEDRIVE_ENABLED",
    "FILES_STORAGE_ROOT", "FILES_WORKER_ENABLED", "FILES_MAX_PIXELS", "FILES_WORKER_DELAY_MS",
    "ARCHIVE_ENQUEUE_ENABLED", "NAS_HISTORY_ENABLED", "NAS_ARCHIVE_ENABLED", "NAS_CLEANUP_ENABLED",
    "NAS_ARCHIVE_ROOT", "NAS_ARCHIVE_MOUNT", "NAS_ARCHIVE_SOURCE", "NAS_ARCHIVE_FS", "NAS_ARCHIVE_IDENTITY",
    "NAS_ARCHIVE_BATCH", "NAS_ARCHIVE_RECONCILE_PAGES", "NAS_ARCHIVE_LEASE_SECONDS", "NAS_ARCHIVE_CYCLE_SECONDS",
    "NOTIFICATIONS_ENABLED", "NOTIFICATIONS_DAILY_ENABLED", "NOTIFICATIONS_BATCH_SIZE", "NOTIFICATIONS_MAX_ATTEMPTS",
)
API_DEFAULTS = {
    "SERVER_PORT": "18180", "MYSQL_HOST": "mysql", "MYSQL_PORT": "3306", "MYSQL_DATABASE": "nux_buildcare",
    "MYSQL_USERNAME": "buildcare", "MYSQL_SSL_MODE": "PREFERRED", "P0_ENVIRONMENT": "development", "SPRING_FLYWAY_ENABLED": "true",
    "P0_PUBLIC_BASE_URL": "", "SESSION_COOKIE_SECURE": "false", "P0_EGRESS_PROXY_HOST": "", "P0_EGRESS_PROXY_PORT": "0",
    "WEDRIVE_ENABLED": "false", "FILES_STORAGE_ROOT": "/var/lib/buildcare/files", "FILES_WORKER_ENABLED": "true",
    "FILES_MAX_PIXELS": "20000000", "FILES_WORKER_DELAY_MS": "3000",
    "ARCHIVE_ENQUEUE_ENABLED": "false", "NAS_HISTORY_ENABLED": "false", "NAS_ARCHIVE_ENABLED": "false", "NAS_CLEANUP_ENABLED": "false",
    "NAS_ARCHIVE_ROOT": "", "NAS_ARCHIVE_MOUNT": "", "NAS_ARCHIVE_SOURCE": "", "NAS_ARCHIVE_FS": "", "NAS_ARCHIVE_IDENTITY": "",
    "NAS_ARCHIVE_BATCH": "20", "NAS_ARCHIVE_RECONCILE_PAGES": "5", "NAS_ARCHIVE_LEASE_SECONDS": "900", "NAS_ARCHIVE_CYCLE_SECONDS": "240",
    "NOTIFICATIONS_ENABLED": "false", "NOTIFICATIONS_DAILY_ENABLED": "false", "NOTIFICATIONS_BATCH_SIZE": "5", "NOTIFICATIONS_MAX_ATTEMPTS": "3",
}
# 示例不是启用授权：仅显式本机配置可开启这些API能力。
API_OPT_IN_KEYS = (
    "ARCHIVE_ENQUEUE_ENABLED", "NAS_HISTORY_ENABLED", "NAS_ARCHIVE_ENABLED", "NAS_CLEANUP_ENABLED",
    "NOTIFICATIONS_ENABLED", "NOTIFICATIONS_DAILY_ENABLED",
)
# NAS写入仅由独立worker启用；API不运行worker，P0验收前也不开放清理。
API_FORCED_VALUES = {"NAS_ARCHIVE_ENABLED": "false", "NAS_CLEANUP_ENABLED": "false"}
ASSIGNMENT = re.compile(r"^(\s*(?:export\s+)?)([A-Za-z_][A-Za-z0-9_]*)(\s*=\s*)(.*)$")


class ConfigurationError(Exception):
    """不包含原始配置值的安全错误。"""


def safe_path(path: Path) -> None:
    # 必须在resolve/读写之前逐级lstat；Windows junction并不是is_symlink。
    if ".." in path.parts or str(path).startswith(("\\\\", "//")):
        raise ConfigurationError("配置路径不接受上级跳转或网络共享")
    absolute = path.absolute()
    for entry in reversed((absolute, *absolute.parents)):
        try:
            info = entry.lstat()
        except FileNotFoundError:
            continue  # 允许首次初始化尚不存在的普通目录/文件。
        except OSError:
            raise ConfigurationError("无法安全确认配置路径") from None
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 0x400:
            raise ConfigurationError("配置路径不允许链接或重解析路径")
        if entry == absolute:
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                raise ConfigurationError("配置必须是非硬链接的普通文件")
        elif not stat.S_ISDIR(info.st_mode):
            raise ConfigurationError("配置的祖先路径必须是普通目录")


def split_value(raw: str) -> tuple[str, str]:
    """读取本项目单行 dotenv 值，同时保留值后的空格和行注释。"""
    if raw.startswith(("'", '"')):
        quote = raw[0]
        index = 1
        value = []
        while index < len(raw):
            char = raw[index]
            escaped = (quote,) if quote == "'" else (quote, "\\")
            if char == "\\" and index + 1 < len(raw) and raw[index + 1] in escaped:
                value.append(raw[index + 1]); index += 2; continue
            if char == quote:
                suffix = raw[index + 1:]
                if suffix.strip() and not suffix.lstrip().startswith("#"):
                    raise ConfigurationError("配置值后的内容格式无效")
                parsed = "".join(value)
                return parsed.replace("$$", "$") if quote == '"' else parsed, suffix
            value.append(char); index += 1
        raise ConfigurationError("配置包含未闭合引号；请在本机修正后重试")
    if raw.startswith("#"): return "", " " + raw
    match = re.search(r"\s+#", raw)
    if match:
        return raw[:match.start()].rstrip(), raw[match.start():]
    return raw.rstrip(), raw[len(raw.rstrip()):]


def valid_value(value: str) -> str:
    if any(char in value for char in ("\r", "\n", "\x00")):
        raise ConfigurationError("配置只允许单行值")
    return value


def quote_value(value: str) -> str:
    valid_value(value)
    if "\\" in value or "'" in value:
        return '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("$", "$$") + '"'
    return "'" + value + "'"


@dataclass
class EnvDocument:
    text: str
    bom: bool = False

    @classmethod
    def load(cls, path: Path) -> "EnvDocument":
        safe_path(path)
        raw = path.read_bytes() if path.exists() else b""
        return cls(raw.decode("utf-8-sig"), raw.startswith(b"\xef\xbb\xbf"))

    def values(self) -> dict[str, str]:
        result = {}
        for line in self.text.splitlines():
            match = ASSIGNMENT.match(line)
            if match:
                result[match[2]] = split_value(match[4])[0]
        return result

    def update(self, updates: dict[str, str]) -> None:
        if not updates: return
        for value in updates.values(): valid_value(value)
        newline = "\r\n" if "\r\n" in self.text else "\n"
        remaining = dict(updates)
        lines = []
        for line in self.text.splitlines(keepends=True):
            content = line.rstrip("\r\n")
            ending = line[len(content):]
            match = ASSIGNMENT.match(content)
            if match and match[2] in updates:
                key = match[2]
                suffix = split_value(match[4])[1]
                line = match[1] + key + match[3] + quote_value(updates[key]) + suffix + ending
                remaining.pop(key, None)
            lines.append(line)
        text = "".join(lines)
        if remaining:
            if text and not text.endswith(("\r", "\n")): text += newline
            text += "".join(f"{key}={quote_value(value)}{newline}" for key, value in remaining.items())
        self.text = text

    def save(self, path: Path) -> None:
        atomic_private_write(path, (b"\xef\xbb\xbf" if self.bom else b"") + self.text.encode("utf-8"))


def atomic_private_write(path: Path, content: bytes) -> None:
    safe_path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    descriptor, temporary = tempfile.mkstemp(prefix=".config-", dir=path.parent)
    try:
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        os.chmod(temporary, 0o600)
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary): os.unlink(temporary)


def read_env(path: Path) -> dict[str, str]:
    return EnvDocument.load(path).values()


def prepare(root: Path = ROOT) -> None:
    root = root.absolute()
    path = root / ".env"
    document = EnvDocument.load(path)
    current = document.values()
    example = read_env(root / ".env.example")
    runtime_user, runtime_password = current.get("API_MYSQL_USERNAME", ""), current.get("API_MYSQL_PASSWORD", "")
    if bool(runtime_user) != bool(runtime_password):
        raise ConfigurationError("API专用数据库账号与密码必须成对在本机配置")
    additions = {key: value for key, value in example.items() if key not in current}
    for key in ("P0_ENVIRONMENT", "SESSION_COOKIE_SECURE"):
        if key not in current: additions[key] = API_DEFAULTS[key]
    for key in API_OPT_IN_KEYS:
        if key in additions: additions[key] = API_DEFAULTS[key]
    for key in PASSWORD_KEYS:
        if not current.get(key): additions[key] = secrets.token_hex(32)
    if additions:
        document.update(additions)
        document.save(path)
        current = document.values()
    api = {key: current.get(key, API_DEFAULTS.get(key, "")) for key in API_KEYS}
    api.update(API_FORCED_VALUES)
    if runtime_user:
        api["MYSQL_USERNAME"], api["MYSQL_PASSWORD"] = runtime_user, runtime_password
    api_text = "".join(f"{key}={quote_value(value)}\n" for key, value in api.items())
    test = {
        "TEST_DB_URL": "jdbc:mysql://mysql:3306/nux_buildcare_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",
        "TEST_DB_USERNAME": current.get("MYSQL_USERNAME", "buildcare"),
        "TEST_DB_PASSWORD": current["MYSQL_PASSWORD"],
    }
    # docker run --env-file 不解析引号；只有 Compose 的 api.env 使用单引号禁止插值。
    test_text = "".join(f"{key}={valid_value(value)}\n" for key, value in test.items())
    private = root / ".private"
    atomic_private_write(private / "api.env", api_text.encode("utf-8"))
    atomic_private_write(private / "test.env", test_text.encode("utf-8"))


def main() -> int:
    try:
        prepare()
        print("本机配置已准备；运行与测试凭证已隔离，未输出凭证。请确认 .env/.private 被忽略并检查本机目录 ACL。")
        return 0
    except (ConfigurationError, OSError, UnicodeError):
        print("配置准备失败；请在本机检查路径、UTF-8 格式和单行值，未输出配置或凭证。")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
