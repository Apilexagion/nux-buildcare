# 数据库队列与累计指标

`tools/ops/database_metrics.py` 是 Python 3.11+ 标准库和明确指定的 MySQL 8.4.9 客户端组成的单次只读采集器。它仅完成本地实现、单元测试及新建隔离数据库验证，没有连接当前 P0、创建真实账号、读取业务 `.env`、部署、注册任务或发送告警。API/Web 和既有数据库结构未修改。

## 采集范围

| 度量 | 口径 |
| --- | --- |
| `notification_counts` | `notification_outbox` 七个持久化状态的真实行数。`EXPIRED` 不是持久化状态，不另造一类队列状态。 |
| `notification_expired_sending` | `SENDING` 且 `lease_until` 早于数据库当前时间；缺租约单独计入 `notification_missing_sending_lease`。监控只观察，绝不重排、重发或把结果未知当成功。 |
| `notification_backlog`、`notification_oldest_pending_seconds` | `PENDING` + `SENDING` 数量及其最早 `created_at` 的年龄；不把所有历史失败/取消记录混进待发队列。`FAILED`、`UNKNOWN` 各有独立阈值。 |
| `archive_counts` | `file_archive_jobs` 的 `PENDING/RUNNING/RETRY_WAIT/DONE` 行数。 |
| `archive_expired_running`、`archive_missing_running_lease` | 已过期或缺租约的 `RUNNING` 数量，分别输出。 |
| `archive_retry_due` | `RETRY_WAIT` 且 `next_attempt_at` 到期或为空的数量；空值按现有工作器的立即可重试语义处理。 |
| `archive_backlog`、`archive_oldest_unfinished_seconds` | 非 `DONE` 数量及其关联 `file_archive_objects.created_at` 最早年龄。重试刷新 `jobs.updated_at` 不会重置该年龄。它不是文件最早业务创建时间，也不证明 NAS 已在线或归档字节可恢复。 |
| `mysql.slow_queries_total` | `SHOW GLOBAL STATUS` 的 `Slow_queries` 累计数，属于整个明确实例；可能被状态重置，并非慢日志、SQL正文、当前慢查询条数或区间速率。 |
| `mysql.uptime_seconds`、`global_long_query_time_seconds` | 当前实例 `Uptime` 与全局 `long_query_time`。其他会话可覆盖自己的阈值，单次采样不能据此重建每个会话的慢查询历史。 |

已成功且完整读取的空队列有真实零计数；对应最旧年龄为 `null`、`reason=EMPTY`，不虚构0秒年龄。连接/权限/结构/时钟/格式失败时整份采集为 `UNKNOWN`，不保留队列数值、不以0补缺。这个报告不覆盖 API 5xx/延迟、NAS身份/心跳/校验、主机资源或 ECS 自身离线。

固定查询在一个 TLS 会话、只读一致性事务中执行，UTC时区，SELECT最多执行5秒、客户端连接5秒、每次子进程总时限由配置的1–30秒限制。客户端版本检查是另一次本地进程，整个调用最长可能接近两倍配置时限；没有自动重试。返回时间使用采集开始时刻，到期以前必须消费；长调用若已过期则撤销数值并返回 `UNKNOWN`。

## 独立账号与连接边界

先由受控管理会话核实本项目目标实例、V1–V12迁移、服务端CA/主机名、来源网络与独立任务账号。新建 **`buildcare_metrics`**，要求 `REQUIRE SSL` 并限定必要来源Host；密码通过本机安全方式填写，不能贴聊天、命令行、日志、Git或部署包。账号创建不属于采集器动作，模板不会创建或更改账号密码。

审核并按实际来源Host替换 [metrics-grants.sql](../infra/mysql/metrics-grants.sql) 中全部 `%` 后，才可在获准窗口应用。只授予四张表的必要列：通知状态/租约/创建时间，归档任务状态/关联/租约/重试时间，归档对象ID/创建时间，以及迁移版本/成功标记。它不授予库级/表级/全局SELECT、PROCESS、写入、DDL、身份、通知内容、错误正文、路径、照片或审计数据读取权限。

采集器检查 `CURRENT_USER()` 为专用账号、`CURRENT_ROLE()=NONE`，并严格核对完整 `SHOW GRANTS`：少列、多列、整表/库/全局权限、GRANT OPTION及已授予但未激活的角色都拒绝。模板只增加权限，不能收窄已有账号，不能把“旧的宽权限+新列权限”当最小账号。MySQL 8.4 的 `SHOW GRANTS` 不展示 `REQUIRE SSL` 账号属性，故采集器不声称已审查该属性，也不为此读取认证定义；账号属性须管理会话另行核查。采集连接自身始终强制 `VERIFY_IDENTITY`、指定CA和TCP，并核对实际 `Ssl_cipher` 非空，失败无明文回退。

配置必须明确 host/port/sourceUuid、CA、专用defaults及客户端绝对本地路径；不发现实例、不解析Docker业务配置、不读取 `.env`。核验服务端精确8.4.9、期望UUID、V1–V12成功且无未知版本、数据库时钟与本机差≤60秒，并在末尾再次核验同一UUID；UUID只用于内部校验，不出现在报告。版本升级或新迁移必须受控更新本工具和测试，不能直接放宽校验。

仅专用defaults允许 `[client]` 内 `user` 和非空 `password`；其他节/属性、include、角色或传输参数均不接纳。示例内容须在本机安全编辑：

```ini
[client]
user=buildcare_metrics
password=在本机安全填写
```

该文件及父目录由专用任务账号管理：Linux文件必须属于当前账号且无组/其他用户权限；Windows文件必须关闭继承，ACL仅当前执行账号及SYSTEM。支持复用 `tools/dev/backup_safety.py` 的私密目录创建方式；不要把私密文件放在普通可写目录。所有输入拒绝UNC、上级跳转、符号链接、Windows重解析点；文件还拒绝硬链接和读取漂移。CA/可执行文件也应由管理员控制。管理员并行修改正在采集的配置不属于可靠运行方式，变更需停止该采集任务并重新审核。

客户端使用 `--defaults-file` 作为第一个选项、`--no-login-paths`、明确 host/port、`VERIFY_IDENTITY`，关闭local infile。不继承MYSQL环境、用户HOME或登录文件覆盖；子进程仅保留启动所需的系统路径/临时目录/语言环境。密码不出现在命令参数，固定SQL只经stdin送入，原始stdout/stderr不作为日志输出。故障报告只有固定错误码，不含主机、UUID、账号、路径、SQL或原始异常。

## 配置与执行

以下仅为未部署示例，必须替换为已核实的本项目实例和路径。`sourceUuid` 占位值不能用于真实连接；阈值是工程示例，尚未业务确认，不构成通知送达/NAS归档时限承诺。

```json
{
  "format": "buildcare-database-metrics-v1",
  "project": "nux-buildcare",
  "host": "buildcare-db.example.internal",
  "port": 3306,
  "sourceUuid": "00000000-0000-0000-0000-000000000000",
  "tlsCa": "C:\\Services\\nux-buildcare-monitor\\ca.pem",
  "defaultsFile": "C:\\Services\\nux-buildcare-monitor\\.private\\metrics.cnf",
  "mysql": "C:\\Program Files\\MySQL\\MySQL Server 8.4\\bin\\mysql.exe",
  "timeoutSeconds": 10,
  "maximumReportAgeSeconds": 120,
  "thresholds": {
    "notification_expired_sending": 0,
    "notification_missing_sending_lease": 0,
    "notification_failed": 0,
    "notification_unknown": 0,
    "notification_backlog": 1000,
    "notification_oldest_pending_seconds": 300,
    "archive_expired_running": 0,
    "archive_missing_running_lease": 0,
    "archive_retry_due": 10,
    "archive_backlog": 1000,
    "archive_oldest_unfinished_seconds": 86400
  }
}
```

`FAILED`/`UNKNOWN`是历史累计状态数，一旦超阈会持续告警，不能为消告警删除历史或自动重发；真实部署前须结合人工处理流程确认阈值与处置。`BLOCKED/CANCELED/SENT`仍完整计数，不自动作为故障。积压年龄覆盖所有对应状态，不等于“当前可发送/可归档”的年龄。

```powershell
python -X utf8 -B tools/ops/database_metrics.py --config C:\Services\nux-buildcare-monitor\database-config.json
$LASTEXITCODE
```

输出信封为 `format/project/collected_at_seconds/expires_at_seconds/overall_status/exit_code`，`checks`包含固定ID、`OK/CRITICAL`、值与上限；正常退出0，明确阈值超限1，配置/本地输入失败为 `UNKNOWN/2`，采集失败或采集中已过期为 `UNKNOWN/3`。退出码不是告警已发送。下游必须核对格式/项目和采样时间，过期/缺失/未知不能沿用上轮绿色值；本工具不保存报告、不自动轮询、不安装计划任务。

[健康监控](monitoring.md)可用`kind=metrics`/`format=buildcare-database-metrics-v1`消费受控本地JSON，检查信封及到期后复用连续失败、稳定事件ID和确认/恢复顺序；配置错误/采集失败的空检查报告判为无效，不能转绿。报告UTF-8原子发布、周期监督、独立接收端和真实收件未部署，不把本地sink测试视为真实告警。

## 本地验证

```powershell
python -X utf8 -B tools/ops/test_database_metrics.py
python -X utf8 -B tools/ops/test_database_metrics_docker.py
```

25项单元测试覆盖授权额外/缺列/角色、来源/版本/迁移/时钟、解析完整性、空语义、阈值、失败脱敏、defaults限制、环境隔离及超时/过期。真实Docker集成使用本地已有 `mysql:8.4.9`、Java17镜像与 [binlog工具](binlog-recovery.md) 所述的8.4.9/Python客户端镜像；客户端镜像可用 `BUILDCARE_METRICS_CLIENT_IMAGE` 显式指定。测试不pull镜像，默认测试使用已存在的 `nux-buildcare-binlog-client:8.4.9-python-full-20261208-6b26`，不依赖它的私有工作目录。

测试先核对 `.runtime/p5-delivery/final-20261208/api-ci.jar` 的SHA256为 `2e3dc72fb8a9332ace4592611103b95f1ea8d09a67bdc94ed60f839c82b78b0e`，只将其 `--migrate-only` 用于新建随机internal网络/tmpfs库，实际生成V1–V12/41表。随后验证空队列、全部状态、过期/缺租约、到期重试、原始对象年龄及实例累计指标；真实敏感列/身份/回执/写入/DDL/全局修改被拒；错误UUID、TLS主机名、宽权限、未激活角色、错误密码均失败关闭。报告不含UUID/路径/正文/凭证，测试只按本次随机标签匹配删除自己的容器/网络，不映射宿主机端口、不接现有P0。

证据写入 `.runtime/database-metrics/<本次随机标识>/evidence.json`，包含固定检查名、脱敏样本与资源清理确认；失败轮次保留自身历史，不能把失败证据当通过。独立真实生产账号、采样频率/负载、HTTPS告警接收端、业务阈值及人员收件仍未验收。

2026-12-08最终本地结果为25单元、1真实Docker E2E/10检查通过（21.816秒），证据`.runtime/database-metrics/618e5c2575454d96b247f48f232176b1/evidence.json`（SHA256 `37983dfd02fa5b62337a83ae8a3d647f2586866bdbca423f22bf39210f2dab46`），资源清理确认通过。真实V12、TLS、最小账号与全部聚合/失败路径均由本次新夹具核验，未连接现有P0。根最终来源/契约核验见[运维测试记录](testing/2026-12-08-p5-ops.md)。
