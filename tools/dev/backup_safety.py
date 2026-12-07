"""备份专用本地路径边界；不输出文件内容，不解析链接后的路径。"""
from __future__ import annotations

import os
import base64
from pathlib import Path
import stat
import subprocess


class BackupPathError(ValueError):
    pass


def checked_path(path: Path, *, directory: bool = False, missing: bool = False) -> Path:
    path = Path(path)
    if ".." in path.parts or str(path).startswith(("\\\\", "//")):
        raise BackupPathError("备份路径不允许上级跳转或网络共享。")
    path = path.absolute()
    for entry in reversed((path, *path.parents)):
        try:
            info = entry.lstat()
        except FileNotFoundError:
            if missing:
                continue
            raise BackupPathError("备份输入路径缺失。") from None
        except OSError:
            raise BackupPathError("备份路径无法核查。") from None
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 0x400:
            raise BackupPathError("备份路径及祖先不允许链接或重解析点。")
        is_directory = entry != path or directory
        if is_directory and not stat.S_ISDIR(info.st_mode):
            raise BackupPathError("备份目录必须为普通目录。")
        if not is_directory and (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1):
            raise BackupPathError("备份文件必须为非硬链接的普通文件。")
    return path


def read_checked(path: Path, *, maximum: int | None = None) -> bytes:
    path = checked_path(path)
    before = path.stat()
    if maximum is not None and before.st_size > maximum:
        raise BackupPathError("备份输入超过允许大小。")
    with path.open("rb") as source:
        opened = os.fstat(source.fileno())
        if (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) != (opened.st_dev, opened.st_ino, opened.st_size, opened.st_mtime_ns):
            raise BackupPathError("备份输入在打开前变化。")
        data = source.read()
        after = os.fstat(source.fileno())
    checked_path(path)
    latest = path.stat()
    identity = lambda info: (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_nlink)
    if identity(before) != identity(after) or identity(after) != identity(latest):
        raise BackupPathError("备份输入在读取期间变化。")
    return data


def write_exclusive(path: Path, data: bytes) -> None:
    checked_path(path, missing=True)
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "wb") as output:
        output.write(data)
    checked_path(path)


def create_private_directory(path: Path) -> None:
    checked_path(path, directory=True, missing=True)
    path.mkdir(mode=0o700, parents=False, exist_ok=False)
    checked_path(path, directory=True)
    if os.name == "nt":
        script = r"""
$ErrorActionPreference='Stop'
$sid=[System.Security.Principal.WindowsIdentity]::GetCurrent().User
$acl=New-Object System.Security.AccessControl.DirectorySecurity
$acl.SetOwner($sid)
$acl.SetAccessRuleProtection($true,$false)
foreach($value in @($sid.Value,'S-1-5-18')) {
 $rule=New-Object System.Security.AccessControl.FileSystemAccessRule([System.Security.Principal.SecurityIdentifier]$value,'FullControl','ContainerInherit,ObjectInherit','None','Allow')
 $acl.AddAccessRule($rule)
}
[System.IO.Directory]::SetAccessControl($env:BUILDCARE_BACKUP_DIRECTORY,$acl)
$actual=[System.IO.Directory]::GetAccessControl($env:BUILDCARE_BACKUP_DIRECTORY)
if(-not $actual.AreAccessRulesProtected) { throw 'Backup ACL inheritance remains enabled' }
foreach($rule in $actual.Access) {
 if($rule.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin @($sid.Value,'S-1-5-18')) { throw 'Unexpected backup ACL principal' }
}
"""
        try:
            result = subprocess.run(["powershell.exe", "-NoLogo", "-NoProfile", "-EncodedCommand", base64.b64encode(script.encode("utf-16-le")).decode("ascii")], env=dict(os.environ, BUILDCARE_BACKUP_DIRECTORY=str(path)), stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30)
        except (OSError, subprocess.TimeoutExpired):
            raise BackupPathError("新备份目录私密 ACL 设置未完成，未写入备份内容。") from None
        if result.returncode:
            raise BackupPathError("新备份目录私密 ACL 设置失败，未写入备份内容。")
        checked_path(path, directory=True)
