# 电竞工程质量整改管理平台

P1–P4已完成本地实现及阶段验证；P5归档、历史回读、通知调度和管理页面已接入源码并通过隔离本地验证。最终API完整隔离CI为204项单元和208项集成测试通过，Web 329项、类型检查及独立构建通过；备份静态26项与一次隔离MySQL恢复通过。同次CI已导出源码清单、全绿收据及JAR，见[P5验证](docs/testing/2026-12-08-p5-local.md)及[P5进展](docs/progress/2026-12-08-p5.md)。**P1–P5均未部署，运行仍为旧P0；公网HTTPS、固定出口、企微/微信、微盘、真实NAS和独立备份均未验收；自动清理仍关闭。** P6真实试点尚未开始。

开发基线：完整开发计划书V2.1、V5.6权限矩阵、MeiUI改版HTML和MeiUI.md。

当前阶段：**P0技术接入可行性验证，真实外部接入尚未验收，禁止作为正式业务系统上线。** 演示HTML仅用于视觉及交互基线。

2026-12-08内嵌远控及原脚本检查已完成，私网SSH严格主机校验和真实公钥管理员登录已通过；仅10.126.126.1:22、指定来源、Manual，不开公网22。独立低权固定出口任务已部署，curl/腾讯响应确认出口47.109.102.198；Node实际P0代理路径及停服无直连回退已验，来源网络隔离及固定性仍待验。共享Caddy未改未重启，HTTPS候选仅解析通过、8300未暴露。见[真实ECS记录](docs/testing/2026-12-08-ecs-real.md)和[出口实测](docs/testing/2026-12-08-egress-real.md)，不用再人工传脚本或重新生成密钥。

- `apps/web/`：正式H5验证应用，默认浅色MeiUI。
- `services/api/`：Java17/Spring Boot/MySQL验证服务。
- `tools/p0/`：网络、50MiB与NAS/微盘验证工具。
- `infra/`：独立本地部署，不复用其他业务资源。
- `docs/plan/tasks.md`：持续任务清单。
- `docs/p0/acceptance.md`：P0证据及退出门槛。
- `docs/p0/configuration.md`：用户需配合的账号/网络配置。
- `docs/deployment.md`：本地运行、测试、备份与回退。
- `docs/handoff.md`：新对话接管入口。
- `docs/monitoring.md`、`docs/file-backup.md`：独立健康监控及文件字节快照工具，本地测试通过，尚未部署或真实恢复验收。
- `docs/project-metrics.md`、`docs/host-metrics.md`、`docs/database-metrics.md`：本机项目容器/容量/清单、主机总CPU/内存、专用数据库队列/慢查询计数只读采集，指标报告可接入持久健康监控；未部署或真实独立收件验收。
- `docs/binlog-recovery.md`：配对全备、连续日志转存及完整事务位点恢复材料；32单元和真实隔离恢复闭环通过，真实调度/独立介质/RPO与RTO未验。
- `docs/progress/2026-12-08-p5-ops.md`、`docs/testing/2026-12-08-p5-ops.md`：运维增量、来源与本地验证边界。
- `docs/pilot/README.md`：七角色试点、培训、恢复及空白验收材料，尚未实际执行。

正式开发约束见AGENTS.md。阶段结果见docs/progress与docs/testing；原始凭证和探测证据不进入Git。

最新P5运维增量已提交`e64854bc`，完整部署包444项独立验包通过，路径/摘要及未通过范围见[最新交付回执](docs/progress/2026-12-08-p5-ops-delivery.md)；原423项包保留于[前次回执](docs/progress/2026-12-08-p5-delivery.md)。这不表示已部署或真实验收通过。

[本地性能原始证据](docs/testing/2026-12-08-p5-performance.md)已恢复并核验：保留列表首轮失败及修复，20会话列表定向复测P95 105.8ms、零错误；最终CI相关3项通过。真实部署/弱网/平台性能仍待验收。

最新本地部署已通过并运行：访问 http://127.0.0.1:15173/p0 。本轮 API/Web 已更新，44项真实本机HTTP检查及15项入口隔离测试通过，其余14个容器（含本项目MySQL）未变。证据见 [本地部署验收](docs/testing/2026-12-07-public-boundary.md) 和 [入口隔离验证](docs/testing/2026-12-07-ingress.md)；早期56项自动化、12项HTTP及同实例隔离库恢复保留为历史记录。

云助手实例表已确认 `47.109.102.198` 对应成都 Windows 实例 `i-2vch5359jxxg1mqb9as9`。用户已登录Workbench并交由助手操作；此前读到RDP桌面，控制超时；最新浏览器库存再次识别目标Workbench，但绑定超时，仍没有远端命令成功结果，精确服务未知。此为历史控制失败记录；最新私网SSH已通过，状态以文首及真实测试为准。

P0外部仍为BLOCKED，全部原定验收范围保留，以 [任务与退出条件](docs/plan/tasks.md) 和 [阻塞清单](docs/p0/blockers.md) 的逐项证据为准。历史等权包估算不表示整个项目或P0完成比例。

P5归档worker与API分离，fixture不会标记为真实NAS已验证，文件状态管理和通知重试均受服务端权限/状态检查；P5实施决策见[ADR 0007](docs/adr/0007-p5-archive-and-notification-workers.md)。本地CI、浏览器和备份恢复不代表真实外部环境或生产切换。

2026-12-07 接管已从 GC01 完整本地执行记录恢复上下文，确认未提交成果和运行产物并保留历史测试。最新权威/公共/本机 DNS 的 A 均为 `47.109.102.198`，未返回 AAAA；HTTPS 握手仍失败，SSH 22 拒绝连接，远端授权仍待现场结果。中断恢复、安全修复和独立 CI 的准确范围见 [接管记录](docs/progress/2026-12-07-takeover.md) 与 [恢复验证](docs/testing/2026-12-07-recovery.md)。

P1人员与权限已独立推进：正式人员管理API/三页、七角色守卫、邀请、权限版本与审计触发器已实现；后端22单元/22真实数据库集成、前端89项和隔离r2构建通过。**尚未部署P1，当前运行页面和API仍为已验P0版本。** 新构建不覆盖运行dist，生产迁移/最小账号及真实接入仍需验收，见 [P1进度](docs/progress/2026-12-07-p1.md) 与 [本地证据](docs/testing/2026-12-07-p1-local.md)。

P2历史阶段已完成项目目录/资料/状态/成员/经理访问交接、离线区划及快照、项目scope首次邀请与不可改删项目审计，本地40单元/42真实集成、139前端及隔离浏览器验证通过。P2当时未接通的完整统计与整改/售后/待办交接已于P3/P4本地完成；这些阶段仍未部署。见 [P2进度](docs/progress/2026-12-07-p2.md)、[P2证据](docs/testing/2026-12-07-p2-local.md)及最新任务清单。
