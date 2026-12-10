# 运行 MySQL TLS 实测

日期：2026-12-10（北京时间）
结果：TLS-only 变更及新连接验证通过；P0 整体仍 BLOCKED。

## 执行范围

经用户批准的 TLS-only 窗口仅作用于 nux-buildcare-p0-mysql-1。复用了既有受保护证书材料，没有重新生成密钥或证书；没有迁移数据库、创建归档账号、启动 NAS worker、修改 API/Web、重启容器、Docker 或共享服务。

## 变更与验证

- MySQL 8.4.9；容器 ID 9555d6b2b694597b1b5406bb9bef1821b88af996a3e5b97ba951d95bb9f60634；镜像 digest sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084；数据卷 nux-buildcare-p0_mysql-data 挂载在 /var/lib/mysql。
- 三个 TLS 文件安装于 /var/lib/mysql/buildcare-tls-20261210/。CA、服务端证书和私钥的目标 SHA-256 均与本机受保护源文件一致；属主 mysql:mysql，目录 750，CA/证书 644，私钥 600。CA 与服务端证书公有文件摘要分别为 d5386bc7f2ad833ca9d8b55dea4c7e5073864babbd25645b4681ddbda5ffe0ef、a2bdcddcf075c934757d3d64212d104448b0c0bca5ce01fdac853d5f8724ac57。不记录或发布私钥内容/摘要。
- ssl_ca、ssl_cert、ssl_key 已通过 SET PERSIST 指向版本化目录；ALTER INSTANCE RELOAD TLS 成功。系统变量、持久变量和 performance_schema.tls_channel_status 的 mysql_main context 读回新路径。require_secure_transport=OFF，保持原值。
- 独立 MySQL 客户端在 nux-buildcare-p0_default 网络新建 TCP 连接，启用 VERIFY_IDENTITY，使用项目 CA 并验证主机名 mysql；连接成功，Ssl_cipher=TLS_AES_128_GCM_SHA256。
- API GET /api/v1/health 返回 HTTP 200、status=UP。这是 API/数据库可用性检查，不证明 API 连接池此刻使用了 TLS 或 VERIFY_IDENTITY。
- 变更前后 MySQL 容器 ID、镜像和 StartedAt=2026-12-07T07:00:33.465274787Z 相同，状态 running；原 named volume 未变。项目 API/Web 及其他原有项目容器没有在本窗口重启。
- 运行时查询确认 buildcare_archive 账号数为 0。未创建账号或启动 worker；NAS 入队、历史读取、通知、清理未开启。

## 证据与回退

完整执行收据和回退基线分别位于忽略目录 .private/tls-window-20261210-ed77794d52/final.json 与 baseline.json。受保护收据不进入 Git。实施、停止条件和回退步骤见 docs/p0/database-tls-window.md。

本次无需回退。若后续发现新连接或 API 可用性异常，按方案恢复三项窗口前值并 RESET PERSIST 三项，再执行 TLS reload 和旧路径新连接验证；验证完成前保留新证书目录，不重启容器。

## 仍未完成

require_secure_transport 有意保持 OFF，因此其他客户端仍可按原配置连接；本次只证明 MySQL TLS context 可供经验证客户端使用。现有 API 配置未切换到 VERIFY_IDENTITY。归档 JDBC 专用信任库补丁尚未打包/部署；归档账号、Linux NAS 身份及挂载、无人值守归档、断网恢复、独立备份恢复及业务照片整改闭环仍待独立实施与实测。自动清理保持关闭，P0 整体验收不变。
