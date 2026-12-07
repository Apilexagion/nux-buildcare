# 电竞工程质量整改管理平台

开发基线：完整开发计划书V2.1、V5.6权限矩阵、MeiUI改版HTML和MeiUI.md。

当前阶段：**P0技术接入可行性验证，真实外部接入尚未验收，禁止作为正式业务系统上线。** 演示HTML仅用于视觉及交互基线。

- `apps/web/`：正式H5验证应用，默认浅色MeiUI。
- `services/api/`：Java17/Spring Boot/MySQL验证服务。
- `tools/p0/`：网络、50MiB与NAS/微盘验证工具。
- `infra/`：独立本地部署，不复用其他业务资源。
- `docs/plan/tasks.md`：持续任务清单。
- `docs/p0/acceptance.md`：P0证据及退出门槛。
- `docs/p0/configuration.md`：用户需配合的账号/网络配置。
- `docs/deployment.md`：本地运行、测试、备份与回退。
- `docs/handoff.md`：新对话接管入口。

正式开发约束见AGENTS.md。阶段结果见docs/progress与docs/testing；原始凭证和探测证据不进入Git。

最新本地部署已通过并运行：访问 http://127.0.0.1:15173/p0 。本轮 API/Web 已更新，44项真实本机HTTP检查及15项入口隔离测试通过，其余14个容器（含本项目MySQL）未变。证据见 [本地部署验收](docs/testing/2026-12-07-public-boundary.md) 和 [入口隔离验证](docs/testing/2026-12-07-ingress.md)；早期56项自动化、12项HTTP及同实例隔离库恢复保留为历史记录。

云助手实例表已确认 `47.109.102.198` 对应成都 Windows 实例 `i-2vch5359jxxg1mqb9as9`，精确系统版本与既有服务仍未知。浏览器多次超时，没有有效远端命令结果，已停止重试。当前唯一需要用户执行的是远端 Windows 只读脚本，见 [最新交接](docs/handoff.md)；专用SSH密钥保留，尚未连接，不安装新服务。

本轮按8个等权交付包估算：本地安全边界、配置工具、域名校验工具、部署HTTP这4项已验；SSH、公网HTTPS、固定出口、真实平台与存储设备这4项未验，故本轮完成估计为50%。这不是整个项目或P0验收比例；P0外部仍为BLOCKED，全部原定验收范围保留，详见 [任务与退出条件](docs/plan/tasks.md) 和 [阻塞清单](docs/p0/blockers.md)。

2026-12-07 接管已从 GC01 完整本地执行记录恢复上下文，确认未提交成果和运行产物并保留历史测试。最新权威/公共/本机 DNS 的 A 均为 `47.109.102.198`，未返回 AAAA；HTTPS 握手仍失败，SSH 22 拒绝连接，远端授权仍待现场结果。中断恢复、安全修复和独立 CI 的准确范围见 [接管记录](docs/progress/2026-12-07-takeover.md) 与 [恢复验证](docs/testing/2026-12-07-recovery.md)。
