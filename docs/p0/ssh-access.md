# Windows ECS 接入操作说明

当前目标 ECS 已确认是 Windows；精确版本、现有 OpenSSH 服务、监听端口、指定账号授权、服务器主机指纹和 SSH 登录都尚无通过证据。本说明只记录项目专用接入流程，不授权安装/重启服务、改防火墙或写入其他项目配置。先沿用已生成的本项目 ED25519 密钥，不读出或传送私钥；CorpID、应用 Secret、密码也不要发到聊天或写进部署包。

## 1. 只读检查 Windows 现状

先通过已授权的远程桌面/Workbench 文件传输，把仓库中的 `tools/dev/inspect_ecs_windows.ps1` 原样放到 ECS 的 `C:\Temp\nux-buildcare\inspect_ecs_windows.ps1`。在 ECS PowerShell 执行：

```powershell
New-Item -ItemType Directory -Force -Path 'C:\Temp\nux-buildcare' | Out-Null
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File 'C:\Temp\nux-buildcare\inspect_ecs_windows.ps1' |
    Out-File -LiteralPath 'C:\Temp\nux-buildcare\ecs-inspection.json' -Encoding utf8
Get-Content -LiteralPath 'C:\Temp\nux-buildcare\ecs-inspection.json' -Raw
```

如果文件传输已创建目录，可省略 `New-Item`。`-ExecutionPolicy Bypass` 仅用于这一次 PowerShell 子进程；脚本只读，不安装或修改服务、SSH 配置、防火墙、密钥或系统策略。回传 JSON 前可遮盖无关账号和用户目录，但保留 Windows 版本、`sshd.status`、`configurationStatus`、端口、目标 EasyTier 地址及 `notes`。不要回传密码、私钥、完整 SSH 配置或授权密钥文件。若结果包含 `INSPECTION_PARTIAL_ERROR_DETAILS_REDACTED`，表示部分检查失败，不可把空字段解释成服务或监听不存在。

完整检查字段、`sshd -T -C` 上下文限制及结果解释见[域名接入说明](domain-onboarding.md#windows-只读检查与后续-ssh)。检查结果尚未取得前，不推断远端已安装 OpenSSH/nginx/Caddy，也不执行 Linux 脚本。

## 2. 登录前置核验

只有在检查确认现有 `sshd` 服务、有效端口及账号/组规则后，才继续。Windows 管理员可能由 `Match` 规则指向单独的授权文件；需按实际目标账号、来源地址、服务端当前磁盘配置和既有 ACL 核验 `sshd -T -C`。`SSHD_T_SUCCEEDED_RUNTIME_RELOAD_UNVERIFIED` 只表示磁盘配置可解析，不证明运行进程已加载该配置。服务端默认 `.pub` 或本机 `.pub` 文件也不是服务器主机身份的证明。

服务器 Ed25519 主机公钥须从可信控制台/已验证的管理通道独立核对指纹，再保存到项目专用 `known_hosts`。不要把未经独立核验的 `ssh-keyscan` 输出直接当可信指纹；严禁使用 `StrictHostKeyChecking=no`、自动接受新主机或关闭主机校验。

核验完成后，在本机 PowerShell 把下方尖括号字段替换为已确认的账号和端口，再只执行 `whoami` 连接探针：

```powershell
ssh.exe -T -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes `
    -o 'UserKnownHostsFile=F:\CODE\工程整改与售后\nux-buildcare\.private\ssh\known_hosts' `
    -i "$env:USERPROFILE\.ssh\nux-buildcare\id_ed25519" `
    -p <已核实端口> '<已核实账号>@47.109.102.198' whoami
```

22 端口的 `known_hosts` 主机字段使用 `47.109.102.198`；其他端口使用 `[47.109.102.198]:端口`。用户密钥指纹与服务器主机密钥指纹不是同一项证据。若严格校验失败，停止并复核，不临时绕过。

本机 SSH 准备工具说明与专项测试见[Windows/SSH 工具测试](../testing/2026-12-07-windows-ssh.md)。曾生成的 Linux 授权草案只作为历史文件保留，标为 `HISTORICAL_LINUX_NOT_APPLICABLE_DO_NOT_EXECUTE`，不得在该 Windows ECS 执行。
