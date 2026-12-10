# 12 月 10 日真实接入进展

2026-12-10 当前：已按批准窗口完成数据库 V2→V12（41 表、45 触发器）、最小运行账号与 API/Web 联调切换；随后完成业务照片前端增量发布，55 文件/58 项公网字节 SHA256 核验通过，Web 入口 SHA256 952417397edba4bb7d384c879fbf5e9da531ff467e6caf1727228af836c15e22，API JAR SHA256 04235e860543e28b1eb9ff3516bc80617028aff442504b2b40a1b8f154032dd3。照片增量未改变 Web/API/MySQL 容器身份与生命周期。仅微盘上传 worker 开启；NAS、历史读取、通知和清理关闭。P1–P5 已部署供受控联调，P0 整体仍 BLOCKED，不代表真实业务验收或正式上线。真实经理绑定、项目、照片微盘持久化及整改闭环待真实员工；Android 企微相册本地缩略图仍失败。归档 JDBC 补丁仅源码/隔离实连验证通过，仍未打包/部署；运行 MySQL TLS 已于 2026-12-10 按批准窗口安装、持久设置并热重载，VERIFY_IDENTITY 新连接及 API 健康检查通过且容器未重启，require_secure_transport 仍为 OFF。归档账号、worker、NAS Linux 身份/挂载、独立恢复和无人值守仍待；详见 docs/testing/2026-12-10-mysql-tls-real.md 与 docs/p0/database-tls-window.md；e648 完整包保留、不重打包。此前历史段落保留，不重做已完成步骤。详见 docs/testing/2026-12-10-business-photo-publish.md。

详见[联调部署证据](../testing/2026-12-10-real-business-pilot.md)。下一步由真实员工完成项目经理邀请绑定，再创建联调项目并验证 H5 照片→微盘→整改闭环；无需再次批准已完成的切换窗口。

## 本日较早记录（联调窗口执行前）

归档 worker JDBC 信任隔离补丁已完成：18 项既有定向单元测试沿用，新实现的实际 JDBC TLS 连接与默认 HTTPS 信任隔离实测通过，7 项部署配置/脚本检查通过，隔离资源已清理。详见[验证证据](../testing/2026-12-10-archive-jdbc-isolation.md)。

本次没有修改运行数据库、API、Web 或共享基础设施，没有重复生成证书、SSH 密钥或部署包。新补丁尚未打包、部署；e648 完整包和已验 P5 API 候选不含本补丁。P0 整体 BLOCKED，P1–P5 后端/数据库未部署，自动清理关闭。

下一执行点是已准备的[真实业务联调窗口](../p0/real-business-pilot-window.md)：需明确批准本项目停 API、停写新备份、V2→V12 前向迁移、最小账号及候选 API/Web 切换；仅开微盘上传 worker，NAS/通知/历史读取/清理关闭。旧共享 Caddy 窗口不视为数据库窗口授权。

Android 相册两张加入及两种返回行为已有真机证据；相册缩略图仍失败，脱敏资源类型/策略诊断待反馈。移除/清空确认已发布并有桌面证据，Android 尚未反馈。NAS 专用凭据、Linux 挂载及第二真实身份/iOS等既有待验任务继续保留，不重复索取已填平台 Secret。
