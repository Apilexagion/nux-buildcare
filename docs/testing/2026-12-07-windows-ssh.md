# 2026-12-07 Windows ECS 检查与专用 SSH 准备工具

本轮恢复并完成 GC01 遗留的本机工具检查：Windows PowerShell 5.1 与 PowerShell 7.6.9 分别通过 36 项检查；SSH 准备工具通过 12 项 Python 测试。全部使用独立临时文件、虚构公钥/私钥占位及命令替身，没有连接 ECS、安装组件、授权公钥、运行真实 `prepare_ssh.py`、读取实际 `.ssh/.private` 或私钥，也没有操作现有服务/容器。

## 复现与修复

- Windows PowerShell 5.1.19041.6456 中，`Split-Path -LiteralPath 'C:\Windows\notepad.exe' -Parent` 抛出参数集错误。原 `Test-PlainPath` 对叶文件进入该分支后捕获异常并返回 false，普通 `sshd.exe`、配置文件和 `.pub` 均会被错误拒绝。原实现没有复现无限循环；修复改为 `FileInfo.Directory` / `DirectoryInfo.Parent` 单向上溯，不再回到输入叶路径。
- 路径检查拒绝 UNC/设备路径、盘符相对路径、ADS、上级跳转、缺失或类型不符路径，以及文件/目录和任一祖先的重解析点。真实创建的 junction、junction 祖先和指回父目录的循环 junction 均直接拒绝，没有递归进入链接目标。
- 原公钥正则用 `\s+`，可能把换行后的第二条公钥误认为第一条公钥注释；已改为仅允许空格/制表符，严格核对 Ed25519 wire blob 结构与长度，再计算 SHA256 指纹。
- 监听结果除已识别的 SSH/nginx/Caddy/EasyTier/本项目出口进程外，还包含 22、80、443 与显式指定 SSH 端口，避免 IIS/HTTP.sys 或其他名称的已有网关占用入口时被漏报；不枚举无关服务命令行或其余监听端口。
- `prepare_ssh.py` 原先先 `resolve()` 再检查链接，会抹去祖先 junction 证据；现于任何读写/ACL 变更之前逐层 `lstat`，拒绝祖先重解析点、硬链接、上级跳转和网络路径。默认复用已有完整密钥，私钥不由 Python 读取，原生权限错误不输出原始 stderr。
- 本机准备工具不再生成 Linux 授权脚本；历史草案原样保留，仅在私密连接记录中标明 Windows 不适用。旧账号/端口/状态作为历史未验证记录保留，当前状态固定为 `LOCAL_KEY_READY_REMOTE_UNVERIFIED`。连接记录原子写入且在并行变更时拒绝覆盖。

## 重放

从仓库根目录运行：

```powershell
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File tools/dev/test_inspect_ecs_windows.ps1
pwsh.exe -NoLogo -NoProfile -File tools/dev/test_inspect_ecs_windows.ps1
python -X utf8 -B -m unittest discover -s tools/dev -p test_prepare_ssh.py -v
```

实际结果：

| 检查 | 结果 |
| --- | --- |
| Windows PowerShell 5.1.19041.6456 | `PASS`，36 项 |
| PowerShell 7.6.9 | `PASS`，36 项 |
| Python SSH 工具测试 | `Ran 12 tests`、`OK`，包括 Windows 真实 junction 与硬链接拒绝 |

PowerShell 测试用 AST 只加载四个纯帮助函数，再在临时目录验证路径/公钥/命令解析；完整报告路径通过 CIM、进程、监听、工具命令替身执行，`ProgramData` 临时指向测试目录。报告路径的当前进程 Windows 身份仅在内存使用，不输出测试日志。临时 junction 先单独删除链接本身，再核对绝对目录范围后清理普通测试目录。Python 测试的密钥生成、ACL 和指纹命令全部替换为测试函数，不运行真实准备工具。

这些结果证明本地脚本兼容性与失败边界，不证明远端 Windows 精确版本、现有 OpenSSH 可用性、管理员 `Match`、授权 ACL、运行配置已重载或主机指纹/SSH 已通过。脚本对权限不足使用部分结果/脱敏标记；默认 SSH 配置上下文不能当账号授权结论。远端唯一待操作步骤与准确命令见 [域名接入说明](../p0/domain-onboarding.md)。
