# P5 真实联调候选与现有 P0 备份升级演练

2026-12-09，北京时间。本记录补齐已完成但尚未归档的候选准备成果，不代表运行库迁移、服务切换或 P0 整体验收通过。源码基于 `d163c61`；既有 `e64854bc` 完整部署包保持原样。

## 候选及来源

- API：`.runtime/p5-real-candidate-20261209/api/api-ci.jar`，SHA256 `04235e860543e28b1eb9ff3516bc80617028aff442504b2b40a1b8f154032dd3`。同次隔离 CI 的 151 项输入清单摘要为 `279b44c899f87e489655d8ee484b6600621d6643517eba5bfd94f1ab8c89a6ad`；收据为同目录 `final-jar-evidence.json`。
- 本次完整隔离 CI：212 单元、208 真实隔离集成，失败、错误和跳过均为 0。执行日志 `.runtime/p5-real-candidate-ci-20261209.log`。沿用未变化的既有前端全量测试，不重复运行。
- 与前次已验 P5 JAR 逐 entry 比较，仅 `ArchiveWorkerSettings`、`TencentOAuthGateway` 及其缓存内部类变化，新增 `WecomMediaController` 及 Config；依赖、迁移及其他 entry 相同。证据 `jar-diff-vs-verified-p5.json`。
- Web：`.runtime/p5-real-candidate-20261209/web-dist`，类型检查、隔离构建及 7 组照片浏览器交互通过。收据 `media-browser-candidate.json` 明确为桌面 Chromium 夹具，不能替代 Android 相册资源预览或 iOS 验收。
- 镜像 tag `nux-buildcare-p5-api:d163c61-real-candidate`；不可变引用 `nux-buildcare-p5-api@sha256:2d60e8f1be569515299c0a99626ece9c167b851ae3ee7a6796e77349f1baea17`。镜像内 JAR 已与上述摘要比对，运行用户为 `buildcare`，构建上下文仅候选 JAR，不含凭证。

## 真实备份在隔离库中的升级演练

备份 `backups/20261209T135023Z` 含真实身份、审计和敏感配置，仅受限保存在本机，不提交或打包。复用该备份的脚本 `.runtime/p5-real-candidate-20261209/rehearse-existing-backup.py` 在独立临时 MySQL 中恢复数据库；不恢复配置、不调用外部平台、不改运行库。

最终收据 `existing-backup-upgrade-r3.json` 为 `PASS_ISOLATED_RESTORE_AND_V2_TO_V12_REHEARSAL`，完成以下检查：

1. 备份摘要、恢复行数及原 V1–V2 迁移历史匹配。
2. 同一候选从 V2 前向迁移至 V12，41 表、45 触发器；再次执行迁移幂等。
3. 原身份、绑定、邀请、诊断、认证审计等字段比对；V3 `preferred_provider` 回填与原身份匹配；审计 UPDATE 被拒绝。
4. 临时容器、网络精确清理。

比对边界：V3 的显式 `preferred_provider` 回填会触发 `p0_users.updated_at` 更新，仅该时间字段排除字节恒等比较；原 id/name/role/status/created_at、身份及审计字段仍逐项精确比较。不能称全部原字段完全未变。

保留失败过程：首轮 `existing-backup-upgrade.json` 因脚本 bytes/字符串处理错误中止；r2 已完成迁移，但把上述预期时间更新误作恒等失败；r3 按明确迁移语义修正断言后通过。各轮均未修改运行库。

同一候选另通过 17 项 production 最小账号、迁移及反向权限检查，临时资源已清理。收据 `.runtime/p5-runtime-probes/buildcare-runtime-probe-979b273d34df4cfeaf24679d98dd3cc3/report.json`，日志 `runtime-probe.log`。这是隔离探针，运行库尚无 `buildcare_runtime` 账号。

## 配置已准备，尚未应用

候选迁移、运行账号及 API 环境文件仅位于受限 `.private` 目录；不展示或提交其内容。复用原 HTTPS、Secure Cookie、固定代理及真实企微/微盘配置，候选 API 使用 `buildcare_runtime`、Flyway=false；文件微盘 worker=true，NAS/历史读取/通知/自动清理=false。

`.runtime/p5-real-candidate-20261209/compose.candidate.yml` 与基础 Compose/public 合并的 `config --quiet` 已通过，未执行 up。切换时不得叠加会移除文件卷的旧 `compose.p0-real-auth.yml`。这份候选配置校验不能视为部署授权或真实写入成功。

## 当前运行和剩余门槛

22:14部署前置增量：既有项目文件卷 nux-buildcare-p0_file-data 经标签/占用/只读内容核对确认为本项目空卷、无容器引用，原根属主0:0/755会阻止非root API创建目录。仅将空卷根属主改为999:999，保留755；候选默认用户创建并移除专用空目录通过，最终仍为空。未挂入运行API、未改变数据库或手机会话。空卷回退条件及后续窗口见[真实业务联调方案](../p0/real-business-pilot-window.md)。

归档时仍为 P0：API `eae0eb8a7864`、Web `0417d7f52433`、MySQL `9555d6b2b694`；运行库仅 V1–V2。API JAR SHA256 `0cab0177c4beef8c5209be9014124e3483e926d0f517b02da33e44cc07898708`；当前 P0 Web 入口摘要 `088b60091827d4eebb903d3969abac4ac7307a6d17106f8388e5ca69e9c1281a`。本次候选准备没有切换这些服务、迁移原库或使手机会话失效。

Android 初始超管 OAuth、相册直达/多选加入、拍照预览及两种返回行为的既有真机证据沿用；相册缩略图仍失败，已发布脱敏资源类型/策略诊断，待现有问题反馈。移除/清空确认已实现发布，Android 结果待反馈。NAS 仍缺专用身份、真实 Linux 挂载及语义验证；独立 worker 数据库账号和匹配主机名的可信 TLS 也未部署，见 [NAS 前置记录](2026-12-09-nas-runtime-prerequisites.md)。

P0 整体仍 BLOCKED；P1–P5 后端/数据库尚未部署。真实 H5 上传、项目访问/照片关联、微盘持久化、NAS 业务归档、整改闭环、第二真实身份/iOS、独立恢复及无人值守门槛继续保留。按 [受控迁移说明](../p1-database-upgrade.md) 处理正式切换窗口，不以本记录跳过 P0 真实门槛。更早误发布一次 P5 前端后恢复 P0 的历史仍保留，不能改称从未发生。
