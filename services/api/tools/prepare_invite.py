"""生成本地受控邀请交付文件与仅含哈希的 SQL；不读取数据库或任何平台凭证。"""
import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import uuid


def private_write(path: Path, content: str) -> None:
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as stream:
        stream.write(content)


def main() -> None:
    parser = argparse.ArgumentParser(description="为已有非超管人员生成邀请；输出文件不得提交仓库或粘贴进聊天。")
    parser.add_argument("--target-user-id", required=True, type=uuid.UUID)
    parser.add_argument("--provider", choices=("wecom", "wechat"), required=True)
    parser.add_argument("--tenant-key", required=True, help="确切 CorpID 或 AppID")
    parser.add_argument("--hours", type=int, default=24)
    parser.add_argument("--output-prefix", type=Path, required=True)
    arguments = parser.parse_args()
    if not 1 <= arguments.hours <= 24:
        parser.error("有效期必须为 1 至 24 小时")
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", arguments.tenant_key):
        parser.error("tenant-key 格式无效")
    prefix = arguments.output_prefix.resolve()
    if not prefix.parent.is_dir():
        parser.error("输出目录必须已存在；请选择受控、未被版本跟踪的目录")
    sql_path = Path(str(prefix) + ".invite.sql")
    delivery_path = Path(str(prefix) + ".delivery.json")
    if sql_path.exists() or delivery_path.exists():
        parser.error("目标文件已经存在，不覆盖旧邀请")
    token = secrets.token_urlsafe(32)
    code = f"{secrets.randbelow(100_000_000):08d}"
    token_hash = hashlib.sha256(token.encode()).hexdigest()
    verification_hash = hashlib.sha256((token + ":" + code).encode()).hexdigest()
    expires = dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=arguments.hours)
    invitation_id = uuid.uuid4()
    sql = f"""-- 仅在确认的 P0 数据库手工执行；必须使用 UTC 会话时间。
-- 未创建/停用/超级管理员目标会插入 0 行。核对 ROW_COUNT() 为 1 才能交付邀请。
SET time_zone = '+00:00';
INSERT INTO p0_identity_invites
  (id,target_user_id,provider,tenant_key,token_hash,verification_hash,expires_at,issued_by)
SELECT '{invitation_id}',id,'{arguments.provider}','{arguments.tenant_key}',
  '{token_hash}','{verification_hash}','{expires.strftime('%Y-%m-%d %H:%M:%S.%f')}','p0-local-operator'
FROM p0_users
WHERE id='{arguments.target_user_id}' AND status='ACTIVE' AND deleted_at IS NULL AND role<>'SUPER_ADMIN';
SELECT ROW_COUNT() AS inserted_invite_count;
"""
    delivery = {
        "inviteId": str(invitation_id), "provider": arguments.provider,
        "token": token, "verificationCode": code,
        "expiresAt": expires.isoformat(),
        "notice": "仅在 SQL 成功插入 1 行后交付。核验码应单独交付；使用后删除本文件。",
    }
    private_write(sql_path, sql)
    try:
        private_write(delivery_path, json.dumps(delivery, ensure_ascii=False, indent=2) + "\n")
    except Exception:
        sql_path.unlink()
        raise
    print("已生成仅含哈希的 SQL：", sql_path)
    print("已生成本地交付文件：", delivery_path)
    print("未连接数据库、未创建人员、未发送邀请。请保护交付文件；Windows 请另外检查目录 ACL。")


if __name__ == "__main__":
    main()
