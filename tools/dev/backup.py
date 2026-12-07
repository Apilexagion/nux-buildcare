"""只备份本项目 MySQL 和配置；原始 dump 保留，成功清单最后排他写入。"""
from __future__ import annotations

import datetime as dt
import hashlib
import json
from pathlib import Path
import subprocess

from backup_safety import checked_path, create_private_directory, read_checked, write_exclusive
import verify_backup as verification

ROOT = Path(__file__).absolute().parents[2]


def create_backup(root: Path = ROOT, stamp: str | None = None) -> Path:
    root = checked_path(root, directory=True)
    stamp = stamp or dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    verification.require(verification.STAMP.fullmatch(stamp) is not None, "备份编号不符合限制。")
    checked_path(root / ".env")
    checked_path(root / "infra" / "compose.p0.yml")
    configuration = read_checked(root / ".env", maximum=1024 * 1024)
    backups = checked_path(root / "backups", directory=True, missing=True)
    backups.mkdir(mode=0o700, exist_ok=True)
    checked_path(backups, directory=True)
    dest = backups / stamp
    checked_path(dest, directory=True, missing=True)
    verification.require(not dest.exists(), "该时间戳备份已存在，未覆盖。")
    verification.verify_container(root)
    create_private_directory(dest)
    shell = ('test -n "$MYSQL_PASSWORD" && MYSQL_PWD="$MYSQL_PASSWORD" exec mysqldump -ubuildcare '
             '--single-transaction --quick --skip-lock-tables --no-tablespaces --set-gtid-purged=OFF '
             '--default-character-set=utf8mb4 --hex-blob --triggers nux_buildcare')
    command = verification.compose_base(root) + ["exec", "-T", "mysql", "sh", "-c", shell]
    try:
        result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, cwd=root, timeout=300)
    except (OSError, subprocess.TimeoutExpired):
        raise verification.VerificationError("数据库备份命令未完成；未输出原始错误或凭证。") from None
    verification.require(result.returncode == 0, "数据库备份失败；未创建成功清单，原始错误已隐藏。")
    # 备份原始字节，不把归一后的恢复计划冒充原始 dump。
    write_exclusive(dest / "database.sql", result.stdout)
    try:
        plan = verification.normalize_dump(result.stdout.decode("utf-8"))
    except UnicodeError:
        raise verification.VerificationError("原始 SQL 备份编码不受支持，未创建成功清单。") from None
    write_exclusive(dest / "configuration.env", configuration)
    manifest = {"createdAt": stamp, "database": "nux_buildcare", "bytes": len(result.stdout),
                "sha256": hashlib.sha256(result.stdout).hexdigest(), "restoreVerified": False,
                "containsSecrets": True, "configurationSha256": hashlib.sha256(configuration).hexdigest(),
                "expectedTableRowCounts": plan.rows, "expectedTriggerNames": list(plan.trigger_names)}
    write_exclusive(dest / "manifest.json", (json.dumps(manifest, indent=2) + "\n").encode("utf-8"))
    return dest


def main() -> None:
    try:
        destination = create_backup()
    except (OSError, ValueError, verification.VerificationError):
        raise SystemExit("本项目备份未完成，未创建成功清单；检查专用路径、权限及本项目容器。原始错误与配置已隐藏。") from None
    print("本项目数据库备份已生成：" + str(destination) + "；包含配置凭证，仅本机受限保存，尚未恢复验收。")


if __name__ == "__main__":
    main()
