# 本机项目指标采集

`tools/ops/project_metrics.py` 补充[独立HTTP监控](monitoring.md)的本机观测能力，仅使用 Python 3.11+ 标准库及已有 Docker CLI。它输出单次 JSON 或 Prometheus 文本，不启动服务、不注册任务、不修改容器、不发送消息。本工具只达到“本地实现/本地验证”，没有部署到公司主机或ECS，没有真实独立告警验收。

## 范围与含义

固定项目标签为 `com.docker.compose.project=nux-buildcare-p0`，配置必须逐项列出预期 Compose service。先按此标签执行 `ps --all`，对每个ID仅提取 ID、项目/service标签、运行/health状态和重启次数；全部归属通过后才按这些明确ID执行只读 `stats`。发现意外service、重复副本、标签变化或不合法ID时整组容器结果为 `UNKNOWN`，不继续读取stats。缺失预期容器、已退出或暂停为 `CRITICAL`。本工具不支持多副本拓扑；部署拓扑变化后须先调整并审核采集设计。

Docker CLI固定连接本机 `npipe:////./pipe/docker_engine`（Windows）或 `unix:///var/run/docker.sock`（Linux），使用临时空CLI配置目录及最小子进程环境，不继承远端context、Docker认证环境或用户默认CLI配置。它不会探测其他端点或自动切换其他daemon。端点不可用输出 `UNKNOWN`；先检查本项目Docker运行位置，不通过全局扫描寻找资源。具备Docker socket权限的账号本身权能较大，采集命令是只读并不等于该账号获得了操作系统级只读权限；独立只读代理/账号隔离还需部署时落实。

| 输出 | 解释及限制 |
| --- | --- |
| `cpu_percent` | Docker单次CPU样本，100%约等于占满一个逻辑核，多核可超过100%；不是整台主机CPU。 |
| `memory_percent`、`memory_*_bytes_approx` | Docker stats口径，字节由其舍入后的显示值换算，容器缓存扣除等遵循Docker平台口径；不是主机内存。 |
| `network_received_bytes_approx`、`network_sent_bytes_approx` | Docker stats显示的累计网络字节近似值，容器重建会重置；不是本次采样速率，不证明10Mbps带宽/公网固定出口。 |
| `state`、`health`、`restart_count` | 运行状态及配置存在时的Docker healthcheck；`NOT_CONFIGURED`仅表示没有healthcheck。`OBSERVED_RUNNING`不表示API、数据库或业务已就绪。 |
| `disk_roots` | 明确本地目录所在宿主文件系统的容量/可用空间，不遍历目录；同一卷多个目录会重复同一容量。不是目录已用字节、Docker命名卷大小、真实NAS挂载身份、归档校验或独立介质证明。 |
| `backup_receipts` | 明确单份既有清单的生成时间与年龄，始终 `verification=metadata_only`，不验证SQL、配置或照片数据。清单新鲜不证明数据完整、独立备份或恢复成功。 |

API 5xx比例/延迟、MySQL慢查询、通知/NAS积压、NAS身份心跳、命名卷字节、出口速率、主机CPU/内存及ECS自身存活仍固定列为 `unavailable_metrics/UNKNOWN`，不会用0补值。本工具不连接现有数据库、不读取容器env/业务配置/密码/SQL/照片数据；此阶段没有提供会被误用为已完成的DB最小账号或积压查询。需要按现行迁移和实际队列语义另行设计、隔离测试后落实。

## 配置和单次执行

配置文件不含凭证。以下路径仅示范本机项目文件范围，`backups`目录编号必须替换为本项目确实生成且经过权限保护的那一份；不会自动寻找“最新”备份、其他项目备份或读取 `.env`：

```json
{
  "project": "nux-buildcare-p0",
  "docker_timeout_seconds": 10,
  "maximum_report_age_seconds": 120,
  "services": [
    {"id": "api", "maximum_cpu_percent": 300, "maximum_memory_percent": 90},
    {"id": "mysql", "maximum_cpu_percent": 300, "maximum_memory_percent": 90},
    {"id": "web", "maximum_cpu_percent": 100, "maximum_memory_percent": 90}
  ],
  "disk_roots": [
    {
      "id": "project_filesystem",
      "path": "F:\\CODE\\工程整改与售后\\nux-buildcare",
      "minimum_free_bytes": 1073741824,
      "maximum_used_percent": 95
    }
  ],
  "backup_receipts": [
    {
      "id": "database",
      "kind": "database_manifest",
      "directory": "F:\\CODE\\工程整改与售后\\nux-buildcare\\backups\\20261208T040000Z",
      "maximum_age_seconds": 900
    }
  ]
}
```

上述CPU/内存/磁盘/新鲜度阈值只是工程示例，尚未业务确认。900秒清单新鲜度门槛不构成RPO≤15分钟承诺；全备本身不等于连续binlog、文件配对、异机恢复或独立介质。

`database_manifest`只读取既有 `tools/dev/backup.py` 生成目录的 `manifest.json`，校验数据库标识、目录时间戳、正字节数及哈希格式；**不读取** `database.sql` 或 `configuration.env`，不复算它们的哈希。清单生成不证明备份介质仍存在或恢复可用。

`file_snapshot`目录取代上述 `kind/directory` 后，只读取[文件快照](file-backup.md)的 `manifest.json` 与 `COMPLETE.json`，校验项目/格式及两者的清单SHA256绑定；不读取 `data` 中的文件。缺完成收据、错项目、哈希不符或未来超过60秒的时间均 `UNKNOWN`，不输出年龄数值；60秒以内的时钟偏差把年龄下限设为0。超出 `maximum_age_seconds` 为 `CRITICAL`。真实全量校验须另外运行快照verify并演练恢复。

所有输入路径须绝对本地路径，拒绝上级跳转、UNC、链接/Windows重解析点；清单还拒绝硬链接及读取过程中漂移。NAS经SMB挂载的目录不应直接套作本工具输入：当前拒绝UNC，且无法证明映射盘身份或掉线后的挂载真实性。缺目录/清单、权限不足、坏JSON、重复JSON键、无时区、配置界限错误均失败关闭。配置`kind`、Docker `service/state/health`及清单`root_kind`在枚举匹配前先检查类型；数组/对象等错误类型不能触发未处理异常或回显路径。磁盘目录不读取目录项，备份清单最大32MiB、完成收据64KiB，Docker每条返回最大128KiB。每个CLI调用超时1–30秒；最多8个service，正常拓扑至多17次调用，总采样时间可接近 `17 × timeout`，不会伪称固定一分钟内完成。

人工执行；将配置保存在ignored且受控目录，避免项目输出被其他账号篡改：

```powershell
python -X utf8 -B tools/ops/project_metrics.py --config .runtime/project-metrics/config.json
$LASTEXITCODE
python -X utf8 -B tools/ops/project_metrics.py --config .runtime/project-metrics/config.json --format prometheus
$LASTEXITCODE
```

退出0表示本工具全部已要求检查正常，1为至少一个明确阈值/容器状态失败，2为配置或IO错误，3为没有已知失败但存在未知项。当前未实现的全栈项始终存在，因此当前正常采集预期退出3，不能为追求退出0删除未知项。退出1/2/3都不是“已发送告警”。JSON和指标标签只含配置中的安全ID、状态/固定错误码和度量，不输出主机路径、原始错误、容器env或业务数据。

## 下游新鲜度及告警

JSON有 `collected_at_seconds` 和 `expires_at_seconds`；Prometheus有同名含义的 `buildcare_sample_*` 两项。接入方必须先检查格式/项目、采样时间及过期，时间超前超过允许时钟偏差、当前时间超过到期、采集缺失或退出2的错误报告均视为未知/采集失败；不能沿用上次绿色状态。采样时间在调用Docker之前记录，长采集可能生成即过期，接入方仍须拒绝。当前输出文件是单次历史证据，不是后台持续监控。

Prometheus的 `buildcare_check_status{kind,id,state}` 和 `buildcare_overall_status{state}` 对 `OK/CRITICAL/UNKNOWN` 各输出0/1；未知测量数值直接省略，不能用 `or vector(0)` 补成正常。容器运行但stats失败时仍可保留已知的重启次数，CPU/内存/网络数值省略。下游告警须同时覆盖采样消失/过期和状态，例如在独立测试环境审核后接入：

```promql
absent(buildcare_sample_expires_at_seconds)
time() > buildcare_sample_expires_at_seconds
buildcare_check_status{state="CRITICAL"} == 1
buildcare_check_status{state="UNKNOWN"} == 1
```

这不是已安装的Prometheus/告警规则；没有启动scraper、写textfile collector目录或向真实收件人发消息。若未来用textfile，包装器应在受控目录用临时文件+原子替换，验证输出有效并保留到期时间，不能因采集失败把旧文件永续当正常；不得把JSON配置错误输出写入 `.prom`。`health_monitor.py`新增`kind=metrics`可读取本工具的JSON，核格式/项目/时间/聚合状态，再复用持久阈值、事件去重及确认式告警流程，具体配置见[监控说明](monitoring.md)。不支持直接读取Prometheus文本。项目工具保留尚未覆盖的UNKNOWN项，接入后应暴露覆盖缺口；不得删去这些项伪造绿色。周期采集/文件发布、真实接收端及ECS外部观察点仍未部署。

## 本地验证与现状

2026-12-08最终31项单元/临时文件测试通过：原27项范围/标签/意外service/重复副本、缺失/退出容器、CPU/内存/health阈值、Docker错误和统计缺失、只读模板/空CLI配置/去除凭证环境、真实临时目录容量、DB及文件清单年龄/完成哈希/时钟偏差/硬链接拒绝、超大JSON整数拒绝、Prometheus未知值省略和CLI脱敏失败；另加4项错误枚举类型回归，覆盖配置、Docker报告、快照清单及真实CLI的脱敏错误信封。执行命令：

```powershell
python -X utf8 -B -m unittest discover -s tools/ops -p test_project_metrics.py -v
```

本机额外只读采集了实际运行的三个 **旧P0** 项目容器：`api=557c4b1e5889`、`mysql=9555d6b2b694`、`web=17cbef27c53b`。初次发现旧API/Web没有Docker healthcheck，直接字段模板报错；改为可选map索引后最终三容器均采得CPU/内存/累计网络和运行状态，MySQL health=`healthy`，API/Web为 `NOT_CONFIGURED`。没有因此标记API/业务就绪。项目路径所在文件系统容量采集正常；未读取任何真实备份清单，备份年龄缺配置，连同未实现项共11项 `UNKNOWN`，整体退出3，符合失败关闭。

原始本机证据：`.runtime/project-metrics/local-readonly-20261208.json`（首轮失败保留），最终 `.runtime/project-metrics/local-readonly-final-20261208.json` 和同名 `.prom`。这些是采样当时快照，不能作为现在的健康声明。只执行固定标签ps、最小inspect及明确ID stats，没有启动/停止/重建任何资源、没有读取SQL/真实Secret/文件卷或其他项目配置。测试不能代表公司部署、NAS/真实队列、独立收件、无人登录调度、资源阈值与冷启动验收。

类型边界修复后的31项日志为`.runtime/p5-ops/metrics-review-20261208-c71002e2e997/project-metrics-tests.log`，对应源码/测试及历史报告哈希见同目录`metrics-boundary-evidence.json`。本轮未重新读取实际Docker容器；旧样本仅限定沿用未变化的正常Docker命令、数据口径和合法字段路径，错误类型行为由本次专项测试覆盖，不能将旧样本写成修复后的新采集。
