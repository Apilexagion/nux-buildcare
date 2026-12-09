# 2026-12-09 企微授权域名与 NAS 真实归档

北京时间2026-12-09 09:35–09:40。沿用现有本机配置与 P0 测试产物，没有读取或输出 Secret、OAuth code、Cookie、微盘空间 ID 或员工身份。运行中的 P0 API、Web、MySQL 未重建；P1–P5仍未部署。

## 企业微信授权域名

- 09:19 通过既有固定出口执行只读 gettoken/agent/get：HTTP 200、errcode 0，AgentId 1000025 匹配，主页为本项目 /p0；agent/get 的 redirect_domain 未配置。既有应用可信域名 TXT 文件曾已发布并完成公网页面字节核验；该证据不代表应用字段已写入。
- 09:35 先在受限本机目录留存原 redirect_domain（空值），随后只对 AgentId 1000025 调用 agent/set，设置 redirect_domain=gczg.mmjai.cn。没有提交其他应用字段或变更可见范围。
- 紧接着 agent/get 回读：redirect_domain 与 gczg.mmjai.cn 完全匹配，其余 API 返回字段与写入前相同。脱敏收据位于 .runtime/p0-real-access/agent-redirect-domain-real-20261209.json；原值备份位于 .private/oauth-domain-repair-20261209/。
- 这是应用配置写入及 API 回读通过，不等同员工 OAuth 真实登录成功。用户手机先前收到“redirect_uri需使用应用可信域名”；需在企业微信内重开 https://gczg.mmjai.cn/p0 并重新尝试。尚无员工身份、回调或超管登录证据；不要求用户发送授权 code、Cookie 或带查询参数的 URL。

## NAS 精确目录真实归档

- 使用用户提供的专用 UNC 目录 \\10.126.126.2\10 工程部\02 项目施工文件\企微应用_工程整改。Windows 目录属性读取成功，工具识别存储类型为 NAS_SMB_UNC。
- 复用既有归档工具及已经验证过的 50 MiB 本机 fixture，在该目录下新建独立 .buildcare-p0 测试子目录；执行临时文件写入、落盘、SHA256 回读、原子改名、最终回读及 manifest 持久化。结果 PASS_NAS_ARCHIVE_READBACK，52,428,800 字节，源与 NAS 回读 SHA256 均为 090a7283b2113087512f73847003a40be801d08da89659d968a1cbbed5ffba35。测试文件保留，未删除或覆盖 NAS 既有数据。
- 本次证明当前 Windows 会话凭据下可向指定 SMB 目录写入和读取，并不证明专用服务身份已配置、独立备份可恢复、断网补偿完成，也不是“微盘下载→NAS”的贯通业务归档；输入是既有本机 fixture。上述业务链路及 H5 图片权限、展示和整改关联仍待真实联调。
- 成功收据为 .runtime/p0-real-access/nas-archive-real-20261209.json，归档 run_id 为 c5b72b92-235e-4afa-8500-646968489812。没有读取该共享的其他目录，没有启用清理。

## 当前状态与下一步

企微应用可信 redirect_domain 与 NAS 基础 SMB 写入/回读两项阻塞已有真实结果；P0 整体仍 BLOCKED。需要用户用真实员工手机在企业微信内重试登录并只反馈成功/错误提示及 Android/iOS，不发送 code 或 Cookie。之后以真实图片完成上传、业务关联、微盘持久化、微盘到 NAS 归档及历史回读；独立备份恢复、冷启动与清理验收仍按原门槛保留，自动清理继续关闭。
