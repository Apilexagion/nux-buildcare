# 项目接管

当前阶段P0（外部验收阻塞，本地子阶段已完成）。先看AGENTS.md与docs/plan/tasks.md，再看docs/progress/2026-12-07.md、docs/testing及docs/p0/acceptance.md；执行git status确认本地变化，严禁覆盖用户文件。

根目录四项原始基线保留；MeiUI规范快照及SHA256清单在docs/baseline。旧演示服务127.0.0.1:8767只供HTML预览，正式P0服务已运行为API18180/H5 15173，不混淆。

构建、部署和测试见docs/deployment.md。外部账号配置见docs/p0/configuration.md，所有Secret只在ignored .env。不要通过聊天索取凭证。真实外部接入、删除释放配额、手机和无人登录冷启动尚未验收，不能将P0或项目标记完成。

新对话应先复现本地检查，随后根据阻塞清单收集用户提供的授权/配置，完成真实P0证据；不要重写工程或越过P0上线门槛。

已确认当前电脑就是最终部署机；现有认证服务号/微盘/NAS/HTTPS域名，企微应用和NAS测试目录待创建，具体本项目凭证/域名尚未配置。不要反复询问这些已确认的条件。

## 最新交接（2026-12-07）

本地56项自动化测试+12项HTTP检查通过，三容器运行；DB备份与同实例新库恢复通过、恢复库保留。原始备份含配置凭证，在ignored backups，不要输出。测试结果在docs/testing。真实平台和手机验收尚未做，P0整体BLOCKED。

下一步优先按docs/p0/domain-onboarding.md为用户选定的gczg.mmjai.cn准备外部接入。用户尚未新增路由，本机和公共DNS目前解析10.126.126.3，HTTPS404；需用户授权独立DNS/证书/网关变更后实测公网回调。企微应用/NAS测试目录待建；已有认证服务号/微盘/NAS，Secret只填本机.env。当前不需要桌面企微，手机企微/微信用于验收。

并行其他任务已在调整mmj_wechat_dev的两个容器（用户确认），本项目不要恢复/触碰它们。其余原有5个容器ID状态保持。UI演示8767与本项目正式15173继续分开。新对话直接恢复上述进度，不重建仓库或重置数据库。

本地阶段已具备提交条件，确切版本执行git log -1；打包命令python tools/dev/package_release.py，结果位于ignored .runtime/releases。再次打包须新提交或使用现有同提交包，禁止覆盖。
