# 运行 MySQL TLS 与归档账号受控变更方案

日期：2026-12-10（北京时间）
状态：**TLS-only 窗口已于 2026-12-10 执行并验证通过；未创建归档账号、未部署 NAS worker。**

## 目的与边界

为后续独立归档 worker 建立经主机名验证的 MySQL TLS 通道，并准备独立、精确到列的数据库权限。仅涉及本项目容器 nux-buildcare-p0-mysql-1 和数据库 nux_buildcare；不迁移 schema，不重启 MySQL、Docker、API、Web、共享 Caddy 或 EasyTier；不改 API 当前连接配置；不打开 NAS 入队、历史读取、通知或清理；不访问其他项目。

2026-12-10 执行前基线：MySQL 8.4.9，数据位于本项目 named volume；服务端 TLS 路径变量当前为 ca.pem、server-cert.pem、server-key.pem，require_secure_transport=OFF；归档账号数为 0。归档 JDBC 专用补丁只通过隔离实际连接，尚未打入新 worker JAR/镜像。执行窗口必须重新只读复核全部值；有漂移即停止，不把历史快照当成当前真值。

## 2026-12-10 TLS-only 执行结果

- 已完成：复用既有材料，将 ca.pem、server-cert.pem、server-key.pem 安装到本项目 MySQL named volume 的 /var/lib/mysql/buildcare-tls-20261210/；属主 mysql:mysql，目录 750，CA/证书 644，私钥 600。目标文件 SHA-256 与受保护源文件逐一相同。
- 已完成：对 ssl_ca、ssl_cert、ssl_key 执行 SET PERSIST 和 ALTER INSTANCE RELOAD TLS。运行值、持久值及 performance_schema.tls_channel_status 的 mysql_main context 均指向新目录；require_secure_transport=OFF 保持不变。
- 已完成：项目 Docker 网络内的新 TCP 连接使用 VERIFY_IDENTITY、项目 CA 和主机名 mysql 成功，协商 cipher 为 TLS_AES_128_GCM_SHA256。API /api/v1/health 返回 HTTP 200 / UP。
- 已完成：MySQL 容器 ID、镜像、启动时间和 named volume 未变化；未迁移 schema、未创建 buildcare_archive、未启动归档/NAS worker，未改 API/Web/其他容器或共享服务。
- 收据位于忽略目录 .private/tls-window-20261210-ed77794d52/final.json；窗口前状态见同目录 baseline.json。脱敏报告见 docs/testing/2026-12-10-mysql-tls-real.md。

边界：本次证明 MySQL 服务端提供可验证 TLS context，且验证客户端可校验 CA/主机名；require_secure_transport=OFF 仍允许非 TLS 客户端。运行 API 配置未改为强制身份验证模式；API health 200 只证明数据库可用，不单独证明其连接采用 TLS。归档 worker 仍需将已验证 JDBC 补丁纳入新构建，并在独立授权窗口创建 REQUIRE SSL 最小账号后再验真实 NAS 链路。
## 可复用材料与安全判断

- 既有项目材料位于 ignored 私密目录 .private/buildcare-tls-aade216f074b/：服务端 CA/证书/私钥、客户端公有 CA 与 PKCS12 信任库。复用，不重新生成，不读取或输出私钥。服务端证书 SAN 包含 DNS:mysql 与 DNS:nux-buildcare-p0-mysql-1；worker 固定 ARCHIVE_DB_HOST=mysql。客户端 truststore 只含 CA 公证书。隔离连接证据见 docs/testing/2026-12-10-archive-jdbc-isolation.md。
- MySQL 容器只需服务端 ca.pem、server-cert.pem、server-key.pem。CA 签名私钥留在本机受保护目录，绝不复制到容器、ECS、worker 配置、日志、Git 或交付包。worker truststore 只读挂载，由 Connector/J 专用数据源使用；不设置 JVM 全局 trustStore。
- 执行前仅检查证书有效期、SAN、serverAuth 用途、证书链、文件摘要/链接数、私密目录 ACL 与 key/cert 匹配。任一不符即停止；不关闭主机名或 CA 验证，也不重新生成材料来掩盖问题。
- 2026-12-09 某次独立 preflight FAIL 收据不代表当前证书失败或运行库结果；本方案以 2026-12-10 JDBC 隔离实测通过记录为依据。

## 实施前只读闸门

在新增批准的窗口开始时，重新核对并保存脱敏收据：容器 ID、镜像 digest、运行状态、MySQL 版本、@@datadir、named volume 精确映射、TLS 系统变量、performance_schema.persisted_variables 中相关持久值、require_secure_transport、performance_schema.tls_channel_status 中主/管理接口的活动 context、admin_address/admin_port/admin_ssl_* 是否配置、buildcare_archive 账号是否存在、所有项目容器身份/启动时间。不得读取或记录密码。

以实际 @@datadir 与 volume 映射为准，不猜容器路径。确认新增目标目录不存在、卷归属本项目、容量足够、MySQL 进程 UID/GID；确认 MySQL 8.4 支持 ALTER INSTANCE RELOAD TLS，维护账号拥有所需 SYSTEM_VARIABLES_ADMIN 与 CONNECTION_ADMIN 权限，且启动配置/持久化配置未被其他部署源覆盖。RELOAD TLS 默认作用于主连接接口；如管理接口启用独立 TLS 参数，除非另有明确授权，不对管理接口单独 reload 或改参。发现并行变更、目标不符或既有归档账号即停止，不覆盖文件、不改其他服务。

先在本机 .private 新建本次时间戳窗口目录，ACL 仅当前用户和 SYSTEM。保存原 TLS 系统变量值、对应 persisted_variables 是否存在及其值、当前活动 context 证据、服务端旧 TLS 文件摘要；只留回退所需材料，不覆盖既有备份，也不把任何密钥复制进 Git。

## 实施步骤与执行状态

1. [已完成] 使用现有受保护材料，将三份服务端文件复制到本项目 MySQL named volume 内全新、版本化的专用目录；不覆盖 MySQL 自动生成的 ca.pem 等原件。目录仅 MySQL 服务身份可访问，私钥采用最小权限。比对源/目标 SHA256，并在容器内验证证书、SAN、用途、有效期及 key/cert 配对。只复制 CA 公证书，不复制 CA 私钥。
2. [已完成] 记录运行值和持久值后，对 ssl_ca、ssl_cert、ssl_key 使用 SET PERSIST 指向新目录；随后执行 ALTER INSTANCE RELOAD TLS。禁止使用 NO ROLLBACK ON ERROR。MySQL 文档说明该 reload 只更新新连接使用的 TLS context，既有连接不受影响；默认 reload 失败会报错并保留旧 context。若 reload 失败，仍须按回退步骤恢复系统变量及持久值，避免仅凭旧 context 活着就留下错误的持久配置。
3. [已完成] 读回 system variables 与 performance_schema.tls_channel_status 的新活动 context 并验证服务端证书链。确认 require_secure_transport 仍为 OFF，不对现有 API 全局强制 TLS。使用仅位于本项目网络的一次性客户端新建 TCP 连接，明确 VERIFY_IDENTITY、CA 与主机名 mysql；确认 Ssl_cipher 非空。错误 CA/错误主机名必须拒绝。随后确认 API 能建立新数据库连接且其他容器身份/启动时间未变；若 API 新连接异常，立即回退，不改 API TLS 配置。
4. [待独立授权] 创建归档账号是另一项明确生产数据库变更，只能在 TLS 通过且专用 worker 配置已安全准备后执行。确认账号此前不存在；采用独立高熵随机口令，由安全输入路径保存至新的项目 .private worker 配置，不进入参数、Shell/PowerShell history、SQL 文件、日志、Git、工单或聊天。执行前核查服务端审计/general log 策略，选择不会泄露明文口令的账号创建路径。账号固定为 buildcare_archive、强制 REQUIRE SSL；Host 按实施时专用 worker 网络实况限定，不能盲目照抄 grants 模板的 %。从模板生成受审的 Host 限定副本后，执行 infra/mysql/archive-runtime-grants.sql 的等价列级授权。
5. 通过 SHOW GRANTS、CURRENT_ROLE() 与连接属性做反向核验：库只能为 nux_buildcare，角色为 NONE，权限表/列必须与 ArchiveWorkerRuntime.REQUIRED 完全一致，无库级/全局权限、角色、DDL、DELETE、回执/事件 UPDATE 或 GRANT OPTION；账号连接必须 REQUIRE SSL。权限不精确即锁定/停止账号，不启动 worker。
6. [待后续完成] TLS 已完成且账号通过仍不等于 worker 已上线。归档 JDBC 补丁尚需构建新不可变 worker JAR/镜像并复核摘要；NAS 专用身份、Docker Linux 网络挂载、POSIX 原子操作/锁/force、50MiB 对象归档回读、断网/掉电恢复及独立备份验收后，另行授权启用 worker。其余 NAS 历史/入队/通知/清理开关持续 false。

## 验证与停止条件

- 记录变更前后 MySQL 与其他项目容器 ID、镜像摘要、启动时间；确认没有任何容器重启。
- 保存脱敏的 ssl_ca/ssl_cert/ssl_key、持久值存在性、活动 context、证书公有文件摘要、require_secure_transport=OFF。不得记录密码、私钥或完整 worker env。
- 以 mysql 客户端的 VERIFY_IDENTITY 新连接确认 TLS；最终 worker JDBC 验收必须由包含专用信任库补丁的新构建实际连接运行数据库，不能把隔离 fixture 结果当成生产 worker 通过。既有 JDBC 隔离测试沿用，不重复运行未变测试。
- 连接失败、活动 context 未切换、身份校验失败、API 新建连接异常、权限集合不精确、并行漂移或任何容器意外重启：停止，不启动 worker，不改共享服务；保留脱敏日志与状态，转入回退和调查。

## 回退步骤与限制

1. 确认归档 worker 未启动。若账号已创建且尚无业务使用，依独立批准的回退项锁定或删除本项目专用账号并复核；绝不触碰 buildcare_runtime。
2. 对三项 TLS 变量恢复窗口前的运行值。对每项 persisted_variables：若窗口前有持久值，恢复该精确值；若原先没有持久值，执行对应 RESET PERSIST。再执行默认回滚行为的 ALTER INSTANCE RELOAD TLS，不加 NO ROLLBACK ON ERROR；用 TLS 状态及原路径新建连接验证旧活动证书恢复。
3. 回退不重启 MySQL。已有连接保持不变。新旧证书目录与密钥先保留，不在新连接验证完成前删除。恢复 reload 失败时停止新增归档连接并升级处置，不尝试 require_secure_transport=ON、容器重建或数据卷恢复。
4. 只有旧证书新连接与 API 新建数据库连接均正常、全部容器身份未变、无活动引用后，才可另行核准清理新增文件；清理前后留摘要。不得回滚 schema、覆盖数据库备份或删除 NAS/微盘对象。

## 影响与审批

动态 TLS reload 不需要重启数据库进程；已有连接不受影响，新连接使用新 context。本次 TLS-only 范围已于 2026-12-10 获批并执行，详见上方执行证据。创建 buildcare_archive、配置 REQUIRE SSL 和精确列级授权属于另一项数据库变更，须按 NAS/worker 实际网络范围准备独立方案和授权。不包含启动 worker、启用 NAS 业务/历史/通知/清理或修改其他服务。

官方依据：MySQL 8.4 Reference Manual 的[加密连接运行时配置](https://dev.mysql.com/doc/refman/8.4/en/using-encrypted-connections.html)、[ALTER INSTANCE](https://dev.mysql.com/doc/refman/8.4/en/alter-instance.html)与[服务器系统变量](https://dev.mysql.com/doc/refman/8.4/en/server-system-variables.html)。其中 ALTER INSTANCE RELOAD TLS 的默认错误处理是保留原活动 context；新连接使用更新后的 context、既有连接不受影响；执行要求 CONNECTION_ADMIN。ssl_ca 等变量可动态修改，生效需后续 reload。
