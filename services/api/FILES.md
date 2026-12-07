# P3 文件上传与读取

本模块已实现本地原件持久化、浏览器分片续传、真实图片解码、衍生图及企业微信微盘协议适配器。隔离测试中的 OAuth/微盘替身只证明本地协议、数据库与鉴权；企业微信真实授权、固定公网出口、真实下载域名及真机上传仍需单独验收。缺配置、远端结果未知、回读不符均不会变成业务成功。P3 不实现 NAS 归档或自动清理。

## 配置

使用本机私密配置和 `tools/dev/prepare_env.py` 生成的 API 白名单文件，不在聊天、Git、日志或部署包中填写真实值。

| 变量 | 行为 |
|---|---|
| `FILES_STORAGE_ROOT` | Linux Docker 专用持久卷 `/var/lib/buildcare/files`；源码目录和 tmpfs 不能代替原件持久卷 |
| `FILES_WORKER_ENABLED` | 默认 `true`；只控制异步处理，不代表外部接通 |
| `FILES_WORKER_DELAY_MS` | 默认 3000 毫秒，独立单线程调度器 |
| `FILES_MAX_PIXELS` | 默认 20,000,000 像素，配置钳制为 1,000,000–40,000,000；任一边不超过 20,000 |
| `WEDRIVE_ENABLED` | 默认 `false`，显式开启且全部外部参数有效才外发 |
| `WECOM_WEDRIVE_SECRET` | 专用微盘 Secret；空值使用当前自建应用 Secret，始终仅服务端使用 |
| `WEDRIVE_SPACE_ID`、`WEDRIVE_FOLDER_ID` | 已真实授权空间和父目录，不自动创建公共空间 |
| `WEDRIVE_DOWNLOAD_HOSTS` | 真实下载响应主机的逗号分隔精确 DNS 白名单；禁止通配、URL、端口、IP、无效标签 |
| `P0_EGRESS_PROXY_HOST`、`P0_EGRESS_PROXY_PORT` | 复用生产固定出口守卫；TLS 校验开启、重定向关闭 |

文件持久化要求 Linux 文件系统支持原子重命名、目录 fsync、NOFOLLOW 及硬链接计数检查。Windows 直接运行后端不作为本模块交付环境；Windows 业务主机使用 Linux Docker 卷。原件与分片只使用服务生成的 UUID 和固定键；用户文件名不会作为磁盘路径。

## API 与恢复

1. `POST /api/v1/projects/{projectId}/file-uploads`，JSON：`purpose,fileName,mediaType,bytes,sha256`。图片为 JPEG、PNG 或真正可解码 WebP，单图 1–52,428,800 字节。HEIC 返回 415，待真机验证后另行决定转码。初始化返回 201；分片为 2,097,152 字节、索引从 1 开始，最多 25 片。每次初始化是新会话；客户端收到会话 ID 后续传，不能把重复初始化当成幂等。
2. `PUT /api/v1/file-uploads/{id}/parts/{index}`，二进制与 `X-Part-SHA256`。严格校验实际长度和小写 SHA-256；相同重试幂等，不同内容 409，支持乱序上传。
3. `GET /api/v1/file-uploads/{id}` 返回所属项目、用途、期望整图摘要、已收到分片和状态。刷新后客户端重新选择同一原图并验证摘要再续传；会话引用不包含照片或平台凭证。
4. `POST /api/v1/file-uploads/{id}/complete`，先合并并 fsync 原件、核对整图 SHA-256/大小、实际完整解码，再提交本地 `TEMP_READY` 与持久任务。正常返回 202；微盘配置缺失时明确返回 503，但已提交的原件与会话保留，GET 仍能恢复查询。
5. `POST .../retry` 仅调度安全可重试的本地待传或已知远端 ID 回读。没有远端 ID 的不确定写入返回 409，由管理员核实，禁止盲目重复创建。
6. `POST .../cancel` 仅在 RECEIVING/TEMP_READY 且未开始远端写入、未关联业务时成功；保留原件、分片和审计，仅停止任务并一次释放微盘逻辑预留。已远端写入/结果未知不能以取消冒充删除。
7. `GET /api/v1/files/{id}/content?variant=original|thumbnail|preview` 返回图片字节，URL 均为内部鉴权地址。未关联原件仅上传本人可预览；关联后核对真实未删业务资源及实时项目权限。临时原件可本人预览不等于可以正式业务提交。

所有写端点要求当前会话及 CSRF。上传会话仅本人操作，每次复查真实绑定、ACTIVE、permission_version 及项目权限。管理角色与当前项目经理可上传三种用途；项目普通成员可上传整改前图，工人另可上传隐蔽照片；整改后图只限管理角色和当前经理。非当前经理不能凭旧成员行访问其他项目文件。售后审核员暂不开放，等待 P4 最小字段投影。

状态为 `RECEIVING → TEMP_READY → UPLOADING → VERIFYING → WEDRIVE_READY`，异常分支为 `RECOVERY_REQUIRED/CANCELLED/EXPIRED`。接收会话 24 小时到期后只停止续传并显示 EXPIRED，不物理删除。远端任务租约 15 分钟；中断且无远端 ID 转人工核实，有 ID 只回读。未来状态 `ARCHIVING/NAS_VERIFIED/CLEAN_ELIGIBLE/WEDRIVE_REMOVED` 仅预留，不由 P3 伪造成功。

`BusinessFiles.associate` 必须位于调用业务的同一事务及安全锁内，先插入实际业务行，再关联本人上传、同项目、同用途、已通过持久化门槛的内部 file_id。相同关联幂等；跨业务复用历史照片、任意远端 ID/路径、TEMP_READY、已删资源及跨项目关联均拒绝。文件接口技术保护上限 100 个 ID，当前整改/隐蔽业务单次 20 个 ID 为技术默认，均不宣称已确认的业务图片总量上限。

缩略图长边不超过 480、预览长边不超过 1600，异步处理，不改变原图。JPEG 按 EXIF 方向生成衍生图，衍生图不保留 GPS/EXIF。体积受图像内容影响，尚未承诺固定 KB 范围。原件保留直至后续独立批准的归档与清理流程；自动清理关闭。

本应用微盘逻辑账本上限 10,000,000,000 字节，允许恰好等于上限；预留加已验证存储超过上限拒绝新会话。远端不确定时保留预留；账本不是企业真实空间配额，也不代表取消后本地磁盘已释放，需监控专用持久卷可用空间。

## 微盘协议与依赖来源

- 企业微信官方分块上传说明：`https://developer.work.weixin.qq.com/document/path/98004`。
- 企业微信官方下载说明：`https://developer.work.weixin.qq.com/document/path/97881`。
- 官方累积摘要实现示例：`https://github.com/wecomopen/file_block_digest`。
- 固定官方控制面为 `https://qyapi.weixin.qq.com/cgi-bin/wedrive/` 的 `file_upload_init/file_upload_part/file_upload_finish/file_download`，不会接受用户指定端点。
- `block_sha` 中间项为累积 SHA1 压缩状态的小端字节，最后项为整文件标准 SHA1，不能替换成逐块独立 SHA1。该 SHA1 仅满足平台传输协议，应用完整性门槛仍为整图 SHA-256。
- 上传后必须取得内部保存的 fileid，并通过官方临时下载凭证在服务器完整回读核对大小和 SHA-256，才写 WEDRIVE_READY。临时 URL、Cookie、平台令牌不进入 API 响应、数据库或日志。下载仅 HTTPS/443、精确白名单、不跟随重定向，JSON 和回读均有界。
- WebP 使用维护者 TwelveMonkeys 的纯 Java `com.twelvemonkeys.imageio:imageio-webp:3.15.3`，BSD-3-Clause：`https://github.com/haraldk/TwelveMonkeys`。2026-12-07 核对 Maven Central 主仓并固定此版本，不以运行时 CDN/GitHub 加载插件。本次下载 JAR SHA-256 为 `70d8fe5daddcdebfc3f548014bc8bb00dfee10d082c303e77c0fd5b177cf50b2`。维护者公开许可原文一并保存在 `services/api/FILES-LICENSE.txt`（来源 `https://raw.githubusercontent.com/haraldk/TwelveMonkeys/master/LICENSE.txt`，获取日 2026-12-07，SHA-256 `10e1e2688c74b337e0ca9e3a6a02e16319c3ee4cec79b768bca28ab8823ffde2`），发布源码/二进制时须随附此版权、条件及免责声明；小型测试 WebP 为本项目使用 Pillow 12.0.0 生成的 4×3 纯色图，不是外部照片或业务资料。

## 本地验证边界

文件专属单元测试：实际 JPEG/PNG/WebP 解码、EXIF 方向、像素上限、衍生图尺寸、官方累积 SHA1 向量、50MiB 边界、分片与整图摘要、幂等冲突、祖先链接/符号链接/硬链接、固定控制面、下载白名单/Cookie/重定向、响应限额、超时不重放与安全异常。

`FileIntegrationIT` 使用随机独立 MySQL 空库、HTTP 会话和临时 Linux 存储目录：14 项覆盖真实分片恢复/并发幂等、缺配置503保留、远端未知不重放、已知ID仅回读、取消不删证据、实时撤权/旧成员PM、TEMP禁止关联、真实资源删除失效、跨项目/其他上传者、10GB边界、不可改删审计、会话过期和租约恢复。OAuth/微盘接口明确为测试替身；没有真实微盘或 NAS 成功记录。
