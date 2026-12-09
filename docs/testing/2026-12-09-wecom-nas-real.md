# 2026-12-09 企微 OAuth、授权域名与 NAS 真实归档

2026-12-09 21:25当前：Android企微相册一次选两张并加入候选区PASS，但相册缩略图仍FAIL；拍照/其缩略图正常，大图系统返回只关闭预览、关闭后正常返回上页均真机PASS。返回逻辑现为Vue Router的#photo-preview历史，不是离开守卫。新增移除/清空确认已实现并发布，取消保留；相册失败新增仅协议类别/页面策略信号诊断，未猜协议放宽CSP，根因与Android确认提示待用户反馈。39定向单元、类型/P0隔离构建、7组桌面交互、17公网逐字节通过；本增量API及所有容器/JAR不变，无需重新登录。当前入口088b6009…281a，证据见docs/testing/2026-12-09-media-fix.md。此前一次误发布P5前端中间构建已恢复为P0，P1–P5后端/数据库始终未部署；P0整体BLOCKED、服务号暂缓、自动清理关闭，原范围与e648完整包保留。下文旧时间记录仅历史。

## 后续补充：Android 超管详细诊断可访问（14:10收录，北京时间）

- 用户在此前同一Android企业微信已登录会话中，实际看到“技术接入验证／仅超级管理员／P0／仍有接入项受阻”，并读回MySQL、公网HTTPS、受控固定出口、企微、普通微信、微盘、拍照、NAS、安全清理、冷启动全部10项。限定通过：已绑定ACTIVE SUPER_ADMIN的真实会话能够取得并展示P0受保护详情；结合既有匿名/伪造身份401和运行JAR的requireSuperAdmin守卫，不扩大为非超管真实账号隔离已验。
- 直接复用已核运行JAR的P0Controller字节码：数据库检查是实时连接/迁移记录查询；其余接入提示按配置参数生成CONFIGURED_UNVERIFIED、NOT_RUN或BLOCKED，总体状态固定BLOCKED。页面没有读取工程验收收据或实时探测每条链路。因此“待验证”是该运行版的预设说明，不能否定已记录的HTTPS、AndroidOAuth、微盘50MiB或NAS限定实测，也不能据此把完整配额/清理/无人值守门槛算通过。
- 没有为改变提示而重建API/Web、修改运行配置/域名、迁移数据库或人工写入验收全绿；保留当前真机登录会话。照片探测使用已部署 /p0/media；其公网JS与本机P0 dist的SHA256均为b6cdd4baec01ff02e5afc58805d104511cfddd88aba5aa6b8e76d7271aeeb702，含camera capture、多选、object URL预览且未调用上传API。真机拍照/多选/预览已请求用户验证，未收到结果前仍NOT_RUN；不把本地预览标记为上传或微盘持久化。
- 脱敏追加收据：.runtime/p0-real-access/employee-p0-details-android-20261209.json；原OAuth收据不覆盖。未保存用户消息尾部无关不可见字符、Cookie、授权code或真实身份值。

## 后续补充：Android 初始超管 OAuth 验收（12:21，北京时间）

- 用户确认在 Android 企业微信内完成登录并返回业务系统；身份页刷新后显示“已绑定／初始超级管理员／SUPER_ADMIN”。对生产域名免凭证读取两个实际投放 JS 资产，SHA256 与本机 P0 dist 逐字节匹配；身份页 refresh 会重新调用 getSession，API 客户端使用 same-origin credentials 请求 /api/v1/me，并直接显示响应的 bound/role 字段。因此用户报告的刷新回显与当前会话 API 读回路径一致，作为一次真实手机会话建立/读回证据。后续用户已完整读回 /p0 的10项详细检查，补充确认Android超管详细诊断可访问性。
- 生产投放身份/API JS 的 SHA256 分别为 6a9122214b180b7e43b107719410da1a5c9e1ff470683be7f68436088dc6f1b8、f660ae058800b63de218648678d1a8290743a92adb217702f40f336ed4d73da8；均与本机原 P0 dist 匹配。没有读取或收集手机会话 Cookie、授权 code 或原始 JSON。
- 复用本轮已有的只读数据库及审计证据：运行库唯一用户为 ACTIVE SUPER_ADMIN，恰有一条企微身份绑定且无孤儿；绑定的外部身份与本机受控配置中的初始管理员精确匹配，BOOTSTRAP_SUPER_ADMIN 审计关联至真实成功身份接口请求。身份记录只记脱敏计数及比较布尔值，不保存实际身份值。
- 直接检查实际运行 JAR c715ac09daa3482d5f62b4e82c1a407d98f0bc25c42a837faa5df17e0092b829（容器 /app/api.jar；本机留存副本字节摘要一致），而非引用未部署源码：授权 state 与服务端 HttpSession 绑定并校验后消费；回调交换身份后以配置的 CorpID+初始管理员 UserID 精确匹配触发绑定；登录时轮换会话 ID、保存已绑定用户关联并生成新 CSRF 值。每次认证解析重新查身份绑定及用户状态，绑定撤销/不一致或非 ACTIVE 会使会话失效；P0 详细诊断入口要求 SUPER_ADMIN。运行库是 V1–V2 P0 schema，无 permission_version 字段；因此不能把未部署的 P1–P5 撤权版本检查算作运行能力。
- 本轮实际的匿名 /me、匿名详细诊断、伪造身份/角色头请求均为 401；受保护 Cookie 属性为 Secure、HttpOnly、SameSite=Lax；跨浏览器 state 被 400 OAUTH_STATE_INVALID 拒绝。结合身份绑定/审计、运行 JAR 字节码、生产 UI /me 调用和 Android 页面读回，限定通过：Android 企业微信初始超管登录、绑定、会话建立及绑定身份/角色读回；没有独立访问手机 Cookie 或抓取其接口载荷。
- 不代表 iOS、普通/未绑定员工与管理员之间真实角色隔离、停用/撤权后的手机会话或业务项目隔离已验。没有第二个真实账号；P1–P5项目模块未部署，未创建假账号、修改角色或冒用手机会话。补充脱敏收据：.runtime/p0-real-access/employee-oauth-confirmation-20261209.json；字节码审阅摘录保存在 ignored .runtime/p0-real-access/javap-*-20261209.txt。

北京时间2026-12-09 09:35–09:40。沿用现有本机配置与 P0 测试产物，没有读取或输出 Secret、OAuth code、Cookie、微盘空间 ID 或员工身份。运行中的 P0 API、Web、MySQL 未重建；P1–P5仍未部署。

## 企业微信授权域名

- 09:19 通过既有固定出口执行只读 gettoken/agent/get：HTTP 200、errcode 0，AgentId 1000025 匹配，主页为本项目 /p0；agent/get 的 redirect_domain 未配置。既有应用可信域名 TXT 文件曾已发布并完成公网页面字节核验；该证据不代表应用字段已写入。
- 09:35 先在受限本机目录留存原 redirect_domain（空值），随后只对 AgentId 1000025 调用 agent/set，设置 redirect_domain=gczg.mmjai.cn。没有提交其他应用字段或变更可见范围。
- 紧接着 agent/get 回读：redirect_domain 与 gczg.mmjai.cn 完全匹配，其余 API 返回字段与写入前相同。脱敏收据位于 .runtime/p0-real-access/agent-redirect-domain-real-20261209.json；原值备份位于 .private/oauth-domain-repair-20261209/。
- （历史）应用字段写入及 API 回读本身不等同 OAuth 登录成功；其后的 Android 超管登录及身份绑定验收见本记录补充章节。

## NAS 精确目录真实归档

- 使用用户提供的专用 UNC 目录 \\10.126.126.2\10 工程部\02 项目施工文件\企微应用_工程整改。Windows 目录属性读取成功，工具识别存储类型为 NAS_SMB_UNC。
- 复用既有归档工具及已经验证过的 50 MiB 本机 fixture，在该目录下新建独立 .buildcare-p0 测试子目录；执行临时文件写入、落盘、SHA256 回读、原子改名、最终回读及 manifest 持久化。结果 PASS_NAS_ARCHIVE_READBACK，52,428,800 字节，源与 NAS 回读 SHA256 均为 090a7283b2113087512f73847003a40be801d08da89659d968a1cbbed5ffba35。测试文件保留，未删除或覆盖 NAS 既有数据。
- 后续已使用此前由企微微盘下载的现有 50 MiB 对象（没有重新上传或删除）执行“微盘下载→独立本地文件→上述 NAS 归档工具→NAS SHA256 回读”；下载与 NAS 回读均为 52,428,800 字节、SHA256 090a7283b2113087512f73847003a40be801d08da89659d968a1cbbed5ffba35，状态 PASS_WEDRIVE_TO_NAS_READBACK，归档记录号 19da3010-87f4-466c-9446-41ecba68d708。远端原对象及 NAS 归档均保留。脱敏收据 .runtime/p0-real-access/wedrive-to-nas-real-20261209.json。
- 微盘→NAS链路已有一次真实文件下载及归档回读；NAS工具执行仍使用本机当前 Windows 会话凭据，并未证明部署服务身份/无人值守调度、断网补偿、独立备份恢复或历史业务图回读。此次输入是已有微盘测试对象，不是员工在项目H5新拍摄上传并关联整改的业务图片；H5权限、展示、项目关联及整改闭环仍待真实联调。
- 成功收据为 .runtime/p0-real-access/nas-archive-real-20261209.json，归档 run_id 为 c5b72b92-235e-4afa-8500-646968489812。没有读取该共享的其他目录，没有启用清理。

## 当前状态与下一步

企微应用可信 redirect_domain、Android初始超管的限定OAuth登录及身份回读、既有微盘对象下载至NAS并散列校验三项已有真实证据；P0整体仍BLOCKED。下一步以真实H5图片完成上传、业务关联、微盘持久化、NAS归档及整改闭环，并取得第二真实非超管身份进行账号权限隔离测试；随后继续独立备份恢复、冷启动与清理验收。用户已读回 /p0 全部10项详细检查；自动清理继续关闭。
