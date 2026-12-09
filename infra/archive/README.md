# 独立NAS归档worker部署

2026-12-10：JDBC 专用信任库及实际连接后的 HTTPS 信任隔离已在隔离夹具通过，[证据](../../docs/testing/2026-12-10-archive-jdbc-isolation.md)。信任库仅含数据库 CA 公证书，PKCS12 密码固定 changeit；通过 ARCHIVE_DB_TRUSTSTORE_FILE 传给 Connector/J，不设置 javax.net.ssl.trustStore 等 JVM 全局参数。Compose 插值文件填写宿主源路径，容器内固定 /etc/buildcare/db-truststore.p12，只读且禁止自动创建源路径；Linux 原生入口另校验 root 属主、规范路径及祖先写权限。须使用含本补丁的新 worker JAR/镜像，原已验 P5 候选和 e648 包均不含本补丁；运行库 TLS、归档账号和真实 NAS worker 仍未部署。

归档worker、API即时入队和API历史读取已实现，通知也有独立开关；本目录提供部署模板，**未安装、未启动、未部署，真实NAS验收为BLOCKED**。模板不挂载NAS、不创建目录/identity、不执行迁移、不启用清理，不接管其他项目。配置存在或容器运行都不能替代归档字节、真实身份、持久性与恢复验收。

2026-12-09现场补证：最终RTX 2080 Ti主机为Linux Docker Desktop，API网络到NAS的445端口可达，但仅Windows会话完成过真实归档；Linux专用身份、网络挂载及worker语义尚未验。真实共享“10 工程部”的内部空格已在候选配置解析修复，NAS_ARCHIVE_SOURCE使用mountinfo解码后的原始来源（不要写八进制转义），仍与内核来源精确比较；53项定向测试通过但未部署。见[部署前置证据](../../docs/testing/2026-12-09-nas-runtime-prerequisites.md)。

## 独立开关

| 配置 | 用途 | 默认 |
| --- | --- | --- |
| `ARCHIVE_ENQUEUE_ENABLED` | API事务后即时入队，不构造NAS target | `false` |
| `NAS_ARCHIVE_ENABLED` | 仅独立`ArchiveWorkerMain`处理归档 | `false` |
| `NAS_HISTORY_ENABLED` | API通过现有身份/项目/资源鉴权后按回执读取历史图 | `false` |
| `NOTIFICATIONS_ENABLED` / `NOTIFICATIONS_DAILY_ENABLED` | 通知真发送 / 每日汇总 | `false` / `false` |
| `NAS_CLEANUP_ENABLED` | 不提供清理执行器，任何环境均不得开启 | **始终`false`** |

普通API启动不调用worker main；history开关不启动worker。`FILES_WORKER_ENABLED`仍是微盘上传队列，不能作为NAS开关。缺历史provider或配置时返回503，不伪造读取成功。

## 部署前硬门槛

1. 最终Java17 JAR、同一不可变API镜像、统一回归、V1–V12受控迁移、41表/45触发器备份恢复和运行账号probe已通过。worker没有Flyway或HTTP入口，只读检查V10成功记录；不能用worker补迁移。当前仅本地隔离验证通过，真实库尚未迁移。
2. 运维预先在Docker引擎可见的Linux侧配置**本项目专用网络挂载**。容器内最长有效`/proc/self/mountinfo`记录必须与mount/source/fs精确一致，实际FileStore必须为nfs/nfs4/cifs/smb3。Windows宿主普通盘符、UNC外观、本地目录、普通Docker volume、Docker Desktop的9p/virtiofs转发均不能代替这项证据。最终2080Ti主机上的Linux引擎与网络挂载路径尚需真实核验，模板不自动切换引擎或创建NFS卷。
3. 人工受控预置专用`archive`目录、`.buildcare-nas-id`（精确`buildcare-nas-v1\n<固定UUID>\n`）与00–ff共256分片。禁止链接/多硬链，祖先和目录不可组/其他用户写。挂载根不授worker写权限，仅专用archive子树按镜像非root用户的**实际数字UID/GID**配置；API只需读权限。本目录没有mkdir、mount、写marker或修改ACL的脚本。
4. 真实网络文件系统须支持POSIX/SecureDirectoryStream/NOFOLLOW、FileLock、force和同目录原子rename，并完成断网/掉电/跨进程恢复与独立备份验证。API只读挂载也必须通过挂载身份和manifest/大小/SHA256复核，不能用普通路径存在性放行。
5. 由受控管理会话创建独立`buildcare_archive`账号并安装匹配数据库DNS名称的受信TLS证书。仅执行已审查的`infra/mysql/archive-runtime-grants.sql`逐表授权，库固定`nux_buildcare`，账户固定`buildcare_archive`，TLS固定`VERIFY_IDENTITY`；不允许为连通性改PREFERRED/DISABLED。不得复用API/迁移/备份账号或其他项目凭据。
6. 生产HTTPS源地址、企业微盘真实持久化、下载host精确白名单及受控固定出口代理已核验；Secret只在专用受保护文件本机填写，不发聊天、不写日志、不进Git/镜像/交付包。

## Docker独立worker模板

`compose.worker.yml`复用已经验收的API镜像，覆写entrypoint直接执行`/app/api.jar`中的`ArchiveWorkerMain`。镜像保留现有`USER buildcare`，无HTTP端口、无build/pull、无privileged/host网络/docker socket，不依赖Linux原生launcher对JAR祖先root所有的假设。独立Compose项目仅包含一个worker，现有数据库网络和衍生图卷均为`external`且必须人工核对。衍生图卷只读；整个专用NAS挂载点bind入容器以保留mountinfo身份，宿主DAC必须只允许archive子树写入。bind关闭`create_host_path`且为`rprivate`，源不存在就失败；掉线后不接纳本地替代目录。

配置分为两个**全新专用文件**，不要source或覆盖当前运行.env：

- `archive-compose.env.example`另存到安全绝对路径，只提供镜像digest、worker配置路径、既有本项目卷/网络名及已挂载NAS源。命令必须显式`--env-file`，避免自动读取工作目录.env。
- `archive-worker.env.example`另存到`ARCHIVE_WORKER_ENV_FILE`指定路径。保留所有开关false，安全填写worker独立DB/微盘配置。Compose使用`env_file.format: raw`，不对Secret作插值；需要支持该字段的Docker Compose版本。此文件仅供worker，不能用作API env。Docker下JAR设置不用，镜像digest与最终JAR摘要由部署人核对。

下面命令只校验配置，不启动容器；Compose配置可能包含凭据，只用`--quiet`，不要把完整config输出到日志或聊天：

```sh
docker compose --env-file /etc/buildcare/archive-compose.env -f infra/archive/compose.worker.yml --profile archive-worker config --quiet
```

全部硬门槛满足并获准实施后，人工把专用worker配置中的`NAS_ARCHIVE_ENABLED`设为true，先执行一次受控`--once`。此命令只运行本目录worker，`--no-deps`不操作API/MySQL；本项目尚未执行：

```sh
docker compose --env-file /etc/buildcare/archive-compose.env -f infra/archive/compose.worker.yml --profile archive-worker run --rm --no-deps archive-worker --once
```

核对三variant回执、manifest与字节后才安排`--daemon`监督。模板`restart: "no"`不自动重启/开机自启；生产监督必须单独审查，不能自动enable，不用`compose down`或重建其他服务。日志只含固定状态码，不输出env、远端临时URL或Secret。`--validate-config`仅语法验证，不表示NAS在线。

## API历史读取只读挂载

`compose.api-history.example.yml`只作为`infra/compose.p0.yml`的显式叠加示例。仅给api增添专用NAS**只读**bind，保留原files卷，不增worker、不操作其他服务。使用前先核对prepare_env的P5白名单/默认值，再在独立Compose插值文件填写source/fs/identity；`NAS_HISTORY_ENABLED`、入队和通知仍默认false。其配置合并与API受控重建应由最终部署步骤单独决定；不要直接复制生产env或运行整栈up来试挂载。

历史读取和worker都用容器内`/mnt/buildcare-nas`，archive根为`/mnt/buildcare-nas/archive`；两者使用相同固定卷身份及经核对的source/fs。history绝不因worker启用而启用，worker也不会替API加挂载。网络挂载离线、类型/identity/manifest/摘要不符应失败关闭，不能自动降级本地副本或直连微盘临时URL。

## 调度与恢复边界

固定5分钟补扫（启动即补扫），上海时区每日03:00分页对账。每轮默认最多20对象、5页×20条、240秒预算，租约900秒；daemon每15秒串行轮询，错误退避60秒，不重入。进程内对账游标重启后从头幂等扫描；不能用每15秒反复启动`--once`代替daemon。单对象NAS_VERIFIED不代表整图三个variant齐全，应核对`files.storage_state`与三份回执。

单个daemon监督线程覆盖启动/每轮IO，超期以124退出独立JVM，不删除part/manifest、不清DB租约；租约到期后按持久记录/CAS恢复。Java和SIGKILL不能保证立即终止不可中断内核NAS IO，实际挂载超时与主机监督仍须现场验收。本阶段不宣称24h目标、10并发原图、真实NAS独立备份、微盘或通知真发送通过。

## 可选Linux原生入口

`run-archive-worker.sh`和`buildcare-archive-worker.service`仅供另外受控的Linux原生安装，不用于Docker。专用无登录用户、root所有且祖先不可组/其他用户写的JAR/launcher、核对过的SHA256、受保护EnvironmentFile及专用已挂载路径均必须先人工准备。脚本不source其他env、不挂载、不迁移；service不自动安装/enable/start，最多每小时3次失败重启。最终业务Docker方案优先用前述独立模板。

## 精确数据库权限

| 表 | worker权限 |
| --- | --- |
| files | SELECT(id, project_id, storage_version, byte_size, sha256, storage_state, wedrive_file_id, thumbnail_ready, preview_ready, created_at); UPDATE(storage_state) |
| file_archive_objects | SELECT(id, file_id, project_id, storage_version, variant, byte_size, sha256, archive_state, receipt_id); INSERT(id, file_id, project_id, storage_version, variant, byte_size, sha256); UPDATE(archive_state, receipt_id) |
| file_archive_jobs | SELECT(object_id, job_state, attempt_count, lease_owner, lease_until, next_attempt_at, updated_at); INSERT(object_id); UPDATE(job_state, attempt_count, lease_owner, lease_until, next_attempt_at, last_error) |
| file_archive_receipts | SELECT(id, object_id, lease_owner, manifest_sha256); INSERT(id, object_id, file_id, project_id, storage_version, variant, byte_size, sha256, object_key, lease_owner, manifest_key, manifest_sha256, storage_kind, nas_verified, mount_fingerprint, verified_at, recovered) |
| file_archive_events | INSERT(file_id, object_id, action, lease_owner, error_code) |
| flyway_schema_history | SELECT(version, success, script) |

以上列集合与worker SQL及启动时的SHOW GRANTS解析器精确一致。worker启动检查实际SHOW GRANTS与CURRENT_ROLE，配置文件不等于授权正确。禁止全局/库级ALL、继承角色、DDL/TRUNCATE/DELETE、回执或事件UPDATE以及GRANT OPTION。HTTP账号对receipts仅SELECT，与worker分离；超额授权应拒绝启动，不能通过重新GRANT掩盖。
