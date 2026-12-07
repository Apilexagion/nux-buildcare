# Windows ECS 接入入口

当前先执行经过本地验证的只读检查，不安装或授权 SSH。准确复制路径、PowerShell 命令、脱敏字段及后续严格主机指纹校验流程，统一维护在 [域名接入说明的 Windows 章节](domain-onboarding.md#windows-只读检查与后续-ssh)。

本机已有专用 ED25519 密钥应保留复用，不必重新运行准备工具。历史 Linux 授权草案不适用于当前 Windows ECS，禁止执行。工具测试与限制见 [专项测试](../testing/2026-12-07-windows-ssh.md)；远端仍无有效命令结果。
