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

本地子阶段已通过并运行：访问 http://127.0.0.1:15173/p0 。56项自动化测试、12项HTTP检查及隔离库恢复通过；真实外部接入保持BLOCKED。详情见docs/testing/2026-12-07-p0-local.md，下一步见docs/p0/blockers.md。
