# 工程整改 P0 接入验证 API

这是开发书 D1–D3 的接入验证后端，并开始独立实现 P1 人员权限基础，使用 Java 17、Spring Boot 4.1.3、MySQL 8.4 和 Flyway。P1 尚未部署或业务验收，不表示 P0 门槛通过。运行包不包含模拟登录、种子账号或匿名创建邀请接口。当前 API 可以验证本地协议和数据库行为，真实企微、服务号、微盘、NAS 和冷启动仍需要单独实测；`overall` 固定为 `BLOCKED`，不会因填写配置或跑通本地测试自动标记 P0 完成。

## 运行与配置

构建上下文为本目录。根项目 Compose 负责建立独立 MySQL 私网、卷和环境文件；API 监听 18180。不要复用既有 MySQL 5.7 或映射数据库公网端口。

| 环境变量 | 默认值与用途 |
| --- | --- |
| `SERVER_PORT` | `18180` |
| `MYSQL_HOST` / `MYSQL_PORT` | `mysql` / `3306` |
| `MYSQL_DATABASE` / `MYSQL_USERNAME` | `nux_buildcare` / `buildcare` |
| `MYSQL_PASSWORD` | 必须由本机受控环境注入，不能提交仓库或发进聊天 |
| `MYSQL_SSL_MODE` | `PREFERRED`，适用于隔离开发私网；部署时按数据库 TLS 策略设置 |
| `P0_ENVIRONMENT` | `development`；公网生产必须设置 `production`；其他拼写直接拒绝启动 |
| `P0_PUBLIC_BASE_URL` | 开发默认空。生产必须为有效 HTTPS 公网域名源，本项目为 `https://gczg.mmjai.cn`；不允许 IP、localhost、内部/保留域名、路径、用户信息、查询或片段。本地开发仅接受 `http://localhost` 或 `http://127.0.0.1`，可带端口 |
| `SESSION_COOKIE_SECURE` | 默认 `true`；本地 HTTP 验证需显式设置 `false`。生产设置为 `false` 会拒绝启动 |
| `WECOM_CORP_ID` / `WECOM_AGENT_ID` / `WECOM_SECRET` | 默认空；缺一不提供企微授权入口 |
| `P0_BOOTSTRAP_SUPERADMIN_USER_ID` | 默认空；仅精确匹配配置 CorpID 下真实 OAuth 返回的企微 UserID 时创建初始超管 |
| `WECHAT_APP_ID` / `WECHAT_APP_SECRET` | 默认空；必须使用有网页授权能力的服务号 |
| `WEDRIVE_SPACE_ID` | 默认空；仅用于显示配置状态，当前尚未实现微盘上传适配 |
| `P0_EGRESS_PROXY_HOST` / `P0_EGRESS_PROXY_PORT` | 开发默认空 / `0`；生产必须完整配置标准 HTTP CONNECT 出口代理主机及 1–65535 端口，缺失/半配/格式错误直接拒绝启动。只在明确的开发模式允许未配置代理直接出站，详细诊断保持 `NOT_CONFIGURED` |

出口代理必须在 ECS 自身限制来源、目标、方法/路径和服务身份，不能开放公网通用代理。应用只使用固定官方 API 地址、使用正常证书信任链并显式启用 HTTPS 主机名验证、不跟随重定向，连接超时 3 秒、单请求超时 10 秒。生产代理选择结果始终为已配置代理，不包含直接连接候选；代理失败返回脱敏平台失败，不会改用直连。仅设置代理参数不证明流量实际从 ECS 公网 IP 发出。

启动时同时检查环境名称、HTTPS 公网源、安全会话 Cookie 和固定出口配置，出错即停止；OAuth 客户端构造时也独立检查网络约束。域名校验是配置格式与常见内部/保留域名检查，不会解析 DNS，也不能替代 ECS、DNS、证书与公网入口的真实验收。不要将 `development` 模式发布到公网。

使用 Maven 17 容器时，在根项目网络中注入环境即可构建、启动。Flyway 启动时迁移 `p0_users`、`p0_user_identities`、`p0_identity_invites`、`p0_auth_audit` 和 `p0_oauth_diagnostics`；默认禁止 Flyway clean。数据库未就绪或迁移失败不会降级到内存数据源。

```powershell
mvn -B -ntp test
mvn -B -ntp -DskipTests package
java -jar target/buildcare-p0-api-0.1.0-SNAPSHOT.jar
```

上述命令应在有 Java 17/Maven 的受控构建环境中执行；不要把包含凭证的完整环境或 `docker compose config` 输出到聊天。

## HTTP 接口

接口均禁止共享缓存。会话 Cookie 为 `BUILDCARE_SESSION`，`HttpOnly`、`SameSite=Lax`，生产必须 `Secure`。不接受请求体中的 role、userId、OpenID 或 UserID 作为登录证明。

| 方法与路径 | 返回或限制 |
| --- | --- |
| `GET /api/v1/health` | 仅返回 `200 {"status":"UP"}` 或 `503 {"status":"DOWN"}`，不提供组件、迁移、配置或异常详情 |
| `GET /api/v1/p0/status` | 匿名只返回 `{capabilities:{wecom:boolean,wechat:boolean}}`，供登录按钮决定是否可用，不包含内部配置诊断 |
| `GET /api/v1/p0/status/details` | 要求真实 OAuth 后已绑定、当前启用的 `SUPER_ADMIN` 会话；返回 `phase`、`overall`、逐项 `checks`、`capabilities`、`storage`。匿名 401，未绑定及其他角色 403；角色/状态逐请求重新查询 |
| `GET /api/v1/me` | 匿名 401；OAuth 后返回 `authenticated:true`、`bound`、`provider`、`csrfToken`；已绑定时另有内部 `userId`、`displayName`、`role`，不返回外部 UserID/OpenID |
| `GET /api/v1/auth/wecom/authorize` | 缺配置返回 503；否则 `{authorizationUrl}`；同一浏览器必须保留会话 Cookie |
| `GET /api/v1/auth/wechat/authorize` | 同上，使用服务号 `snsapi_base` |
| `GET /api/v1/auth/{provider}/callback?code=...&state=...` | state 随机、5 分钟、单次、浏览器绑定；真实服务端换取身份后轮换会话 ID，302 到 `/auth/result` |
| `POST /api/v1/invites/consume` | 要求 OAuth 会话与 `X-CSRF-Token`，JSON 为 `{token,verificationCode}`；成功返回最新 `/me` 结构并轮换会话与 CSRF |
| `POST /api/v1/auth/logout` | 要求会话与 CSRF；成功 204，清除服务端会话 |

授权回调 URL 固定为 `P0_PUBLIC_BASE_URL + /api/v1/auth/{wecom|wechat}/callback`，不信任请求 Host 或转发头拼接回调地址。授权完成后尚未绑定的用户只能得到身份结果与邀请绑定所需能力。本 P0 没有全业务数据接口。

`capabilities.wecom/wechat=true` 只表示必需配置齐备，可生成授权地址；不表示已通过真机接入。单图上限固定为 52,428,800 字节（50MiB），超管详细响应中的 `storage.autoCleanupEnabled` 固定为 `false`，当前没有公开上传或清理操作。微盘适配和 NAS 归档未实现，不会用本机文件冒充真实外部存储。

前端登录页继续读取 `/p0/status` 的 `capabilities`。详细 P0 看板必须先通过 `/me` 确认已绑定超管，再访问 `/p0/status/details`；不得从匿名状态响应推导基础设施或外部验收结论。传入 `role`、`userId`、请求头或查询参数均不能取得超管权限。

通用错误格式为 `{code,message,requestId}`，不返回 SQL、异常栈、平台响应原文或凭证。会话每次 API 请求重新查询身份和人员启用状态，停用或解绑后原会话立即拒绝。服务端不记录 code、state、token、Secret 或完整 OAuth URL，部署网关也需要关闭/脱敏回调查询日志。

真实平台错误的脱敏诊断写入 `p0_oauth_diagnostics`，仅含 `request_id`、`provider`、`stage`、`outcome`、HTTP 状态与整数 `upstream_error_code`。没有响应原文、errmsg、URL、code/token 或人员身份。技术人员可以在受控数据库客户端按前端错误中的 requestId 查询；没有匿名诊断查询接口。阶段 `RESPONSE_RECEIVED` 只证明收到 API 响应，不代表完整 OAuth 或真机验收通过。

## 受控邀请流程

初始超管只通过确切的企微 UserID 配置引导，不接受邀请码授予超管。没有自注册或匿名创建邀请接口。P1 新增受管理会话保护的人员和邀请接口（见下节），不再要求通过手工 SQL 才能完成本地人员闭环。历史 P0 的受控本地工具继续保留，不能用来绕过应用权限或数据库迁移要求。这不是公开种子账号，不提供任何预设身份或密码。

为已存在的非超管生成邀请文件：

```powershell
python tools/prepare_invite.py --target-user-id <人员UUID> --provider wechat --tenant-key <服务号AppID> --hours 24 --output-prefix <本机受控目录/本次邀请>
```

工具不读取数据库或任何平台凭证，不打印 token/核验码，不发送消息；它生成仅含哈希的 `.invite.sql` 和含单次交付材料的 `.delivery.json`。在受控客户端执行 SQL，核对 `inserted_invite_count=1` 后，将邀请与八位核验码分别交付给本人，使用后删除交付文件。Linux 文件权限为 0600；Windows 需检查父目录 ACL。两种文件均被本目录 `.gitignore` 排除。

邀请数据库只保存 `SHA256(token)` 和 `SHA256(token + ':' + verificationCode)`；token 为 32 个随机字节的 Base64URL，核验码为密码学随机八位数字。新邀请最长24小时（API默认60分钟、5–1440分钟；CLI为1–24小时）。消费使用 MySQL 行锁与唯一约束，过期/撤销/已用/来源不匹配/身份冲突均拒绝，连续五次错误核验锁定。错误次数在失败事务返回后仍持久保存。禁止绑定超级管理员，即便有人手工插入针对超管的邀请也会拒绝。

## P1 人员权限基础（独立本地开发）

接口合同以 `openapi.yaml` 为准。所有人员管理入口要求当前启用、真实绑定的 `ADMIN` 或 `SUPER_ADMIN` 会话；其余五类角色、未绑定会话及匿名请求均不能取得人员管理权限。角色是七选一，不开放 `member`，项目成员表不重复设角色。

| 方法与路径（均在 `/api/v1` 下） | 行为 |
| --- | --- |
| `GET /admin/users` | `q/role/status/page/pageSize` 查询未删除人员；字面搜索姓名/电话，分页最多100，返回项目关系数量与真实绑定来源，不返回外部标识 |
| `GET /admin/users/{id}` | 人员档案；`version` 用于后续并发校验 |
| `POST /admin/users` | 姓名1–50字、可选电话、五类普通业务角色及必选 `preferredProvider`；不能直接创建管理角色或传入真实身份绑定 |
| `PATCH /admin/users/{id}` | 资料及单选角色，须 `expectedVersion`；高权晋升另须 `confirmHighPrivilege=true` |
| `PATCH /admin/users/{id}/status` | `{status:ACTIVE或DISABLED,expectedVersion}`；停用撤销未消费邀请，旧会话立即不可用 |
| `DELETE /admin/users/{id}?expectedVersion=...&confirm=true` | 仅超管软删除，保留人员、真实绑定和审计，清除成员关系，204 |
| `GET /admin/users/{id}/invites` | 最近50项脱敏摘要；`PENDING/EXPIRED/CONSUMED/REVOKED/LOCKED`，没有交付材料回读接口 |
| `POST /admin/users/{id}/invites` | `{provider,expiresInMinutes?}`；仅本次返回随机 token、核验码、有效期和分渠道交付提示，201；同人员同来源的旧未消费邀请自动撤销 |
| `POST /admin/invites/{id}/revoke` | 撤销尚未消费邀请，204 |
| `GET /admin/audit-events` | 仅超管只读分页查询人员管理审计，包含变更前后姓名/角色/状态快照，没有凭证或邀请材料 |

所有写接口要求当前 `X-CSRF-Token`。管理员可以管理全部非超管档案，包括其他管理员与售后审核员，可授予 `ADMIN`；不能改超管或删人。管理权限只能授予已启用且有真实绑定的既有普通人员，超管晋升另须本企业的真实企微绑定；不能修改自己的角色、停用或删除自己。绑定后的默认邀请来源不可直接更改；同一人员可以经单独邀请核验保留多个真实来源，`preferredProvider` 不限制既有真实身份登录。

当前 `projects.manager_id` 仍指向该人员时，停用、改角色和删除均返回 `409 MANAGER_HANDOVER_REQUIRED`；转专职售后审核员前须移除所有项目成员关系。V3 只建立这些守卫必要的 `projects` 和 `project_members` 关系基础，没有项目创建、经理交接、工单迁移或项目业务验收；完整 P2 仍待开发。

人员变更和邀请消费在事务内按同一单行安全锁顺序执行，并重新核验操作者角色、真实绑定与权限版本，防止两个超管同时互相停用后无人可管理。数据库触发器维护资料 `version` 和权限 `permission_version`，角色、停用、软删除变化均使旧会话返回 `401 PERMISSIONS_CHANGED` 或 `ACCOUNT_DISABLED`，需要重新 OAuth。`409 VERSION_CONFLICT` 时应先刷新人员资料，不能覆盖并发修改。

`personnel_audit_events` 与 `p0_auth_audit` 的数据库触发器均拒绝 UPDATE/DELETE，超管也没有改删审计接口；业务软删除保留历史操作者记录。MySQL 开启 binlog 且 `log_bin_trust_function_creators=0` 时，创建触发器需要受控迁移账号；不能通过修改共享全局参数、重启 MySQL 或将管理凭证注入运行 API 来规避。V3 迁移尚未应用到现有运行库，先在独立临时测试 MySQL 验证，生产迁移权限与恢复按根项目部署说明执行。

一次性交付响应不写数据库明文、服务端日志、前端持久存储或 URL，不自动发送消息。操作者必须分别交付邀请令牌与核验码；接口实现及本地替身测试不证明真实消息、OAuth或手机接入已通过。

## 验证范围

本地单测验证 state 的浏览器绑定/过期/单次、未配置入口失败、停用/解绑/权限版本失效、八角色权限策略、CSRF、生产配置启动失败、固定出口选择、TLS 主机验证、固定官方主机/路径及脱敏上游失败。真实数据库集成测试仅允许数据库名 `nux_buildcare_test`，会清理该独立库的人员、绑定、邀请与项目关系测试数据，保留并按增量校验不可变审计；绝不回退到业务数据库或 H2。P1 使用独立临时 MySQL 实例，不向原运行数据库执行 V3。

```powershell
# 以下变量由受控环境注入；不要打印密码。
# TEST_DB_URL=jdbc:mysql://mysql:3306/nux_buildcare_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
# TEST_DB_USERNAME=buildcare
# TEST_DB_PASSWORD=<本机注入>
mvn -B -ntp -Pintegration verify
```

集成测试覆盖真实 Flyway/SQL、HTTP 安全失败路径、匿名最小响应、详细诊断超管隔离与实时降权/停用、邀请核验/过期/锁定/并发一次性、身份冲突约束、停用和精确初始超管边界。仅测试源码替换身份平台适配器，以验证本地回调协议；运行包没有此适配器或测试入口。这类测试不证明腾讯接口、ECS 固定出口、真机、微盘/NAS、备份恢复和冷启动已通过。

P0 退出仍需记录员工与未关注服务号客户在 Android/iOS 的真实结果、各链路真实出口与错误码、50MiB 上传/读图耗时、NAS 哈希/断网恢复、安全清理及真实配额释放、冷启动记录，并明确存储方案和降级决策。
