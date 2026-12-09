# 归档 worker 的 JDBC 信任隔离补测

2026-12-10（北京时间）。结果：源码及隔离实际连接验证通过，未打包或部署。运行仍为 P0/V1–V2；P0 整体 BLOCKED，P1–P5 后端和数据库未部署，自动清理关闭。

## 改动与来源

归档数据库 CA 仅通过 Connector/J 的 trustCertificateKeyStoreUrl、PKCS12、固定公证书库密码 changeit 和 fallbackToSystemTrustStore=false 传入独立数据源；保持 VERIFY_IDENTITY，禁止公钥自动获取。不设置 JVM 全局信任库，避免改变微盘公网 HTTPS 的默认信任。

Compose 固定容器内信任库路径，以只读 bind 挂载，create_host_path=false；Linux launcher 要求规范绝对路径、无链接、root 所有且自身及祖先不可由组或其他用户写。部署时须使用包含本补丁的新 worker JAR/镜像。既有 e648 完整包及 12 月 9 日候选不含本补丁，保持原样。

## 验证与可复现材料

- 沿用已完成的 18 项定向单元测试：ArchiveDatabaseTlsTest 8 项、ArchiveWorkerRuntimeTest 10 项，失败/错误/跳过均 0。日志为 .runtime/p0-nas-20261210/jdbc-source-tests-r2.log；不重复执行。
- 实际连接命令：python -B .runtime/p0-nas-20261210/verify-jdbc-isolation.py。00:46:07–00:47:03 执行，收据 .runtime/p0-nas-20261210/buildcare-jdbc-0a4bf30228e9/receipt.json 为 PASS，7 项检查通过。
- 探针直接调用已编译的新 ArchiveWorkerRuntime.databaseDataSource 并建立真实 JDBC TLS 连接，Ssl_cipher 非空；同一 JVM 的默认 HTTPS 在连接前后均因证书信任拒绝该私有 CA。默认 SSLContext、HTTPS socket factory 及相关 SSL 系统属性保持不变。
- 正式源码与测试副本相同；被调用的 ArchiveWorkerRuntime.class SHA256 为 f6e50db55c80a1e4cf93c344d195ad836fbf2118d03c1055d1d18cf0122944dc。依赖来自已验候选 JAR，SHA256 为 04235e860543e28b1eb9ff3516bc80617028aff442504b2b40a1b8f154032dd3；不是把旧 JAR 冒称新 worker 成品。
- 复用既有证书，不重新生成；随机 internal 网络和 tmpfs MySQL 不接入运行数据库或持久卷。原 16 个容器的镜像、启动时间和状态检查相同，探针资源全部清理。
- Compose 仅解析非敏感模板及显式占位值，使用 config --no-env-resolution --format json，不读取实际 worker 凭据；验证配置可解析、信任库只读、不自动创建源、固定 JDBC 路径、无全局 SSL 覆盖及清理关闭。另在 network none 的临时容器执行 bash -n。7 项均通过，收据 .runtime/p0-nas-20261210/deployment-config-check.json。

## 证据边界

这是新实现的隔离连接实测，不是运行 MySQL 安装 TLS、创建归档账号或真实 NAS worker 验收。旧证据中的错误域名、错误 CA 和明文拒绝检查保留，未重复执行；它们不能单独替代本次数据源验证。

首轮单元测试因比较全部系统属性而受到 user.timezone 懒初始化影响的失败日志保留；修正为校验与信任隔离相关的对象和属性后通过。此前脚本创建的工具语法失败不是测试通过记录。

真实数据库 TLS 安装、归档账号、Linux NAS 专用身份/挂载语义、独立恢复及无人值守仍未通过。业务联调窗口仍按 docs/p0/real-business-pilot-window.md 请求明确批准；该窗口不启用 NAS worker，因此继续使用既有已验 API 候选，不因本补丁重建候选或重复打包。
