"""准备本项目专用 SSH 密钥；Windows ECS 仅等待检查，不生成或执行远端授权脚本。"""
from __future__ import annotations
from pathlib import Path
import base64
import json
import os
import re
import stat
import subprocess
import tempfile

ROOT = Path(__file__).absolute().parents[2]


class SshPreparationError(RuntimeError):
    """错误不得包含密钥、原始命令输出或凭证。"""


def safe_path(path: Path) -> None:
    # 必须在 resolve/读写/ACL 变更之前检查原始路径及其全部祖先。
    if ".." in path.parts or str(path).startswith(("\\\\", "//")):
        raise SshPreparationError("SSH 路径不允许上级跳转或网络共享。")
    path = path.absolute()
    for entry in reversed((path, *path.parents)):
        try:
            info = entry.lstat()
        except FileNotFoundError:
            continue
        except OSError:
            raise SshPreparationError("无法安全核对 SSH 路径。") from None
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 0x400:
            raise SshPreparationError("SSH 路径不允许链接或 Windows 重解析点。")
        if stat.S_ISREG(info.st_mode) and info.st_nlink != 1:
            raise SshPreparationError("SSH 文件不允许硬链接。")
        if entry != path and not stat.S_ISDIR(info.st_mode):
            raise SshPreparationError("SSH 祖先路径必须为普通目录。")
        if entry == path and not (stat.S_ISDIR(info.st_mode) or stat.S_ISREG(info.st_mode)):
            raise SshPreparationError("SSH 路径必须为普通目录或文件。")

def powershell(script, env):
    encoded = base64.b64encode(script.encode("utf-16-le")).decode("ascii")
    result = subprocess.run(["powershell", "-NoProfile", "-EncodedCommand", encoded],
                            env=env, capture_output=True)
    if result.returncode:
        raise SshPreparationError("SSH 权限处理失败；原始错误已隐藏，请在本机核查。")
    return result.stdout.decode("utf-8-sig", errors="replace").strip()


def prepare(root: Path, user_profile: Path) -> dict:
    base = user_profile.absolute() / ".ssh" / "nux-buildcare"
    private = root.absolute() / ".private" / "ssh"
    key, pub = base / "id_ed25519", base / "id_ed25519.pub"
    state = private / "connection.json"
    for path in (base, key, pub, private, state):
        safe_path(path)
    if key.exists() != pub.exists():
        raise SshPreparationError("密钥对不完整，未覆盖现有文件。")
    if key.exists() and (not key.is_file() or not pub.is_file()):
        raise SshPreparationError("密钥对必须是普通文件，未修改现有文件。")
    previous = {}
    if state.exists():
        if not state.is_file() or state.stat().st_size > 32768:
            raise SshPreparationError("SSH 连接记录格式异常，未覆盖。")
        try:
            previous = json.loads(state.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            raise SshPreparationError("SSH 连接记录无法读取，未覆盖。") from None
        if not isinstance(previous, dict):
            raise SshPreparationError("SSH 连接记录格式异常，未覆盖。")
    old_state = state.read_bytes() if state.exists() else None
    base.mkdir(parents=True, exist_ok=True)
    safe_path(key)
    env = dict(os.environ, BUILDCARE_SSH_DIR=str(base))
    powershell(r"""
$ErrorActionPreference='Stop'
$sid=[System.Security.Principal.WindowsIdentity]::GetCurrent().User
$a=New-Object System.Security.AccessControl.DirectorySecurity
$a.SetOwner($sid)
$a.SetAccessRuleProtection($true,$false)
foreach($s in @($sid.Value,'S-1-5-18')) {
 $r=New-Object System.Security.AccessControl.FileSystemAccessRule([System.Security.Principal.SecurityIdentifier]$s,'FullControl','ContainerInherit,ObjectInherit','None','Allow')
 $a.AddAccessRule($r)
}
[System.IO.Directory]::SetAccessControl($env:BUILDCARE_SSH_DIR,$a)
""", env)
    if not key.exists():
        try:
            subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-a", "100",
                            "-f", str(key), "-N", "", "-C", "nux-buildcare-gczg-20261207"],
                           check=True, capture_output=True)
        except (OSError, subprocess.CalledProcessError):
            raise SshPreparationError("专用密钥生成未完成；未覆盖已有文件，请在本机核查。") from None
    for path in (key, pub):
        safe_path(path)
        if not path.is_file():
            raise SshPreparationError("密钥对必须是普通文件。")
    # 给私钥独立 DACL，防止未来修改父目录时扩大权限。
    acl = powershell(r"""
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
$sid=[System.Security.Principal.WindowsIdentity]::GetCurrent().User
$a=New-Object System.Security.AccessControl.FileSecurity
$a.SetOwner($sid)
$a.SetAccessRuleProtection($true,$false)
foreach($s in @($sid.Value,'S-1-5-18')) {
 $a.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule([System.Security.Principal.SecurityIdentifier]$s,'FullControl','Allow')))
}
$p=Join-Path $env:BUILDCARE_SSH_DIR 'id_ed25519'
[System.IO.File]::SetAccessControl($p,$a)
$actual=[System.IO.File]::GetAccessControl($p)
$allowed=@($sid.Value,'S-1-5-18')
$actual.Access | ForEach-Object {
 if($_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin $allowed) {throw 'Unexpected private key permission'}
}
if(-not $actual.AreAccessRulesProtected) {throw 'Private key inherits permissions'}
[pscustomobject]@{protected=$actual.AreAccessRulesProtected;allowedSids=$allowed} | ConvertTo-Json -Compress
""", env)
    if pub.stat().st_size > 2048:
        raise SshPreparationError("公钥格式异常。")
    public = pub.read_text(encoding="ascii").strip()
    match = re.fullmatch(r"ssh-ed25519 ([A-Za-z0-9+/]+={0,2})(?: [^\r\n]*)?", public)
    try:
        blob = base64.b64decode(match[1], validate=True) if match else b""
    except ValueError:
        blob = b""
    if len(blob) != 51 or blob[:19] != b"\x00\x00\x00\x0bssh-ed25519\x00\x00\x00\x20":
        raise SshPreparationError("公钥格式异常。")
    safe_path(private)
    private.mkdir(parents=True, exist_ok=True)
    try:
        fingerprint = subprocess.check_output(["ssh-keygen", "-lf", str(pub), "-E", "sha256"], text=True, stderr=subprocess.DEVNULL).strip()
    except (OSError, subprocess.CalledProcessError):
        raise SshPreparationError("公钥指纹检查失败，未输出原始错误。") from None
    info = {"host": "47.109.102.198", "privateKeyPath": str(key), "publicKeyPath": str(pub),
            "publicKeyFingerprint": fingerprint, "privateKeyAcl": json.loads(acl),
            "targetOperatingSystem": "Windows", "authorizationScript": None,
            "status": "LOCAL_KEY_READY_REMOTE_UNVERIFIED",
            "username": None, "port": None}
    # 历史记录不升级为当前连接证据，不覆盖或删除旧授权草案。
    old_script = private / "authorize-buildcare-key.sh"
    if old_script.exists():
        safe_path(old_script)
        info["legacyAuthorizationScript"] = {"path": str(old_script), "status": "HISTORICAL_LINUX_NOT_APPLICABLE_DO_NOT_EXECUTE"}
    historical = {name: previous[name] for name in ("status", "username", "port", "hostFingerprint") if name in previous}
    if historical and previous.get("status") != info["status"]:
        info["previousConnectionMetadataUnverified"] = historical
    elif "previousConnectionMetadataUnverified" in previous:
        info["previousConnectionMetadataUnverified"] = previous["previousConnectionMetadataUnverified"]
    safe_path(state)
    if (state.read_bytes() if state.exists() else None) != old_state:
        raise SshPreparationError("SSH 连接记录被并行修改，未覆盖。")
    descriptor, temp_name = tempfile.mkstemp(prefix=".connection-", suffix=".tmp", dir=private)
    temporary = Path(temp_name)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as output:
            json.dump(info, output, ensure_ascii=False, indent=2)
            output.write("\n")
        safe_path(state)
        if (state.read_bytes() if state.exists() else None) != old_state:
            raise SshPreparationError("SSH 连接记录被并行修改，未覆盖。")
        os.replace(temporary, state)
    finally:
        temporary.unlink(missing_ok=True)
    return info


def main():
    if os.name != "nt":
        raise SystemExit("本工具用于当前 Windows 部署主机。")
    try:
        info = prepare(ROOT, Path(os.environ["USERPROFILE"]))
    except (SshPreparationError, OSError, ValueError):
        raise SystemExit("SSH 本机准备未完成，未执行远端操作；请在本机检查路径、文件及权限。") from None
    print(json.dumps({name: info[name] for name in ("host", "privateKeyPath", "publicKeyPath", "publicKeyFingerprint", "privateKeyAcl", "targetOperatingSystem", "status")}, ensure_ascii=False, indent=2))
    print("本机专用密钥已就绪；未授权、未连接 Windows ECS，不执行历史 Linux 授权草案。")

if __name__ == "__main__":
    main()
