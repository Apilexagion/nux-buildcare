"""生成默认不启用的项目专用入口；密钥只保存本机，不输出。"""
from pathlib import Path
import os
import secrets
import re
import stat
import uuid

ROOT = Path(__file__).resolve().parents[2]

def require_plain(path: Path, *, directory: bool = False):
    for entry in reversed((path.absolute(), *path.absolute().parents)):
        info = entry.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 0x400:
            raise ValueError("入口输出不允许链接或重解析路径")
    info = path.lstat()
    valid = stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode) and info.st_nlink == 1
    if not valid:
        raise ValueError("入口输出必须是普通目录或文件")


def private_write(path: Path, text: str):
    if path.exists() or path.is_symlink():
        require_plain(path)
    temporary = path.with_name("." + path.name + "." + uuid.uuid4().hex + ".tmp")
    descriptor = os.open(temporary, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, "w", encoding="ascii", newline="\n") as target:
            target.write(text)
            target.flush()
            os.fsync(target.fileno())
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def prepare(output: Path):
    if ".." in output.parts:
        raise ValueError("入口输出不接受上级跳转路径")
    for entry in reversed((output.absolute(), *output.absolute().parents)):
        if entry.exists() or entry.is_symlink():
            require_plain(entry, directory=True)
    output.mkdir(parents=True, exist_ok=True, mode=0o700)
    require_plain(output, directory=True)
    token_file = output / "proxy-token"
    if token_file.exists() or token_file.is_symlink():
        require_plain(token_file)
    else:
        descriptor = os.open(token_file, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(descriptor, "w", encoding="ascii") as target:
            target.write(secrets.token_hex(32))
    if token_file.stat().st_size != 64:
        raise ValueError("入口凭证格式无效，未覆盖")
    token = token_file.read_text(encoding="ascii")
    if not re.fullmatch("[0-9a-f]{64}", token):
        raise ValueError("入口凭证格式无效，未覆盖")
    text = '''# Generated locally; contains an ingress credential. Never print or commit.
map_hash_bucket_size 128;
map $http_x_buildcare_ingress $buildcare_ingress_authorized {
    default 0;
    "__TOKEN__" 1;
}
server {
    listen 8080;
    server_name gczg.mmjai.cn;
    server_tokens off;
    access_log off;
    error_log /dev/null crit;
    if ($host != gczg.mmjai.cn) { return 444; }
    if ($buildcare_ingress_authorized = 0) { return 404; }
    root /usr/share/nginx/html;
    set $buildcare_forwarded_proto https;
    set $buildcare_forwarded_host gczg.mmjai.cn;
    client_max_body_size 51m;
    client_body_timeout 30s;
    send_timeout 30s;
    gzip on;
    gzip_vary on;
    gzip_min_length 1024;
    gzip_types text/css application/javascript application/json;
    include /etc/nginx/snippets/domain-verification.conf;
    # Spring ignores matrix parameters on every mapped path segment.
    location ~ "^/api(?:;[^/]*)?/v1(?:;[^/]*)?/health(?:;[^/]*)?(?:/|$)" { return 404; }
    location ~* "^/(?:src|services|infra|tools|docs|backups|node_modules|target|package[.]json|package-lock[.]json)(?:[;/]|$)" { return 404; }
    include /etc/nginx/snippets/buildcare-routes.conf;
}
'''.replace("__TOKEN__", token)
    private_write(output / "nginx.conf", text)
    private_write(output / "gateway-header.conf", "# Private location-level include; never print or commit.\n"
                  + 'proxy_set_header X-Buildcare-Ingress "' + token + '";\n')

if __name__ == "__main__":
    try:
        prepare(ROOT / ".private" / "ingress")
    except (OSError, UnicodeError, ValueError):
        raise SystemExit("入口配置生成失败；未输出凭证或原始异常，请核对受控输出目录。") from None
    print("项目入口草案及网关私密头片段已生成，凭证未输出；未开放端口或修改防火墙。")
