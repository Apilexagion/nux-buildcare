"""只准备本项目私密迁移/运行账号文件；不执行SQL、不改原配置或服务。"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import secrets

from backup_safety import BackupPathError, checked_path, create_private_directory, read_checked, write_exclusive
from prepare_env import ConfigurationError, EnvDocument, valid_value

ROOT = Path(__file__).absolute().parents[2]


def prepare(kind: str, root: Path = ROOT) -> dict:
    if kind not in {"migration", "runtime"}:
        raise ConfigurationError("仅支持migration或runtime准备模式。")
    root = checked_path(root, directory=True)
    if kind == "migration":
        values = EnvDocument(read_checked(root / ".env").decode("utf-8-sig")).values()
        password = values.get("MYSQL_ROOT_PASSWORD", "")
        if not password:
            raise ConfigurationError("本机迁移凭证未配置；不生成或重置现有root密码。")
        valid_value(password)
        settings = {"MYSQL_HOST": "mysql", "MYSQL_PORT": "3306", "MYSQL_DATABASE": "nux_buildcare",
                    "MYSQL_SSL_MODE": "PREFERRED", "MYSQL_USERNAME": "root", "MYSQL_PASSWORD": password}
        sql = None
    else:
        password = secrets.token_hex(32)
        grants = read_checked(root / "infra/mysql/runtime-grants.sql").decode("utf-8")
        settings = {"API_MYSQL_USERNAME": "buildcare_runtime", "API_MYSQL_PASSWORD": password, "SPRING_FLYWAY_ENABLED": "false"}
        # 随机密码限定十六进制，不接受命令行密码或任意SQL片段；已有同名账号时CREATE USER失败，不重置。
        sql = "CREATE USER 'buildcare_runtime'@'%' IDENTIFIED BY '" + password + "';\n" + grants
    private = checked_path(root / ".private", directory=True, missing=True)
    private.mkdir(mode=0o700, exist_ok=True)
    parent = checked_path(private / "db-access", directory=True, missing=True)
    parent.mkdir(mode=0o700, exist_ok=True)
    destination = parent / (datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + secrets.token_hex(8))
    # 在任何凭证写入前，对这个全新子目录设置当前用户与SYSTEM独占ACL。
    create_private_directory(destination)
    environment = destination / (kind + ".env")
    write_exclusive(environment, "".join(key + "=" + valid_value(value) + "\n" for key, value in settings.items()).encode("utf-8"))
    result = {"kind": kind, "executed": False, "envFile": str(environment)}
    if sql is not None:
        sql_file = destination / "create-runtime.sql"
        write_exclusive(sql_file, sql.encode("utf-8"))
        result["sqlFile"] = str(sql_file)
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kind", choices=("migration", "runtime"), required=True)
    args = parser.parse_args()
    try:
        print(json.dumps(prepare(args.kind), ensure_ascii=False))
        return 0
    except (BackupPathError, ConfigurationError, OSError, UnicodeError):
        print("数据库私密文件准备失败；未执行SQL、未修改原配置或服务、未输出凭证。")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
