# 独立健康监控

`tools/ops/health_monitor.py` 是仅使用 Python 标准库的单次检查器，供独立 Windows ECS 计划任务调用。**当前只有本地实现和回环测试，没有安装监控、注册任务、探测生产目标或发送真实告警。** 它不依赖公司业务主机进程，因此公司主机或链路不可用时仍可在 ECS 运行；ECS 自身离线须由另一台独立监控器覆盖。

原 V2.1 第10、11.3、11.5节要求独立网关/主机健康告警并区分存活和就绪。本工具完成 HTTP 和本地指标报告检查、连续失败、恢复及持久投递状态。[本机项目指标](project-metrics.md)、[主机总量](host-metrics.md)和[数据库聚合](database-metrics.md)报告可通过下述契约接入同一事件流程；采集、发布文件、调度和接收端仍须分别部署核验。5xx比例、API真实延迟、实测速率、EasyTier、真实NAS身份/读回和独立介质恢复仍未落实，不能标为全栈完成。默认参数是工程建议，尚无业务阈值确认。

## 配置及执行

需要 Python 3.11 或更新版本。文件与账号使用本项目专用路径，示例 `C:\Services\nux-buildcare-monitor` 不是已经确认的ECS部署目录。先由管理员核对实际Python路径、专用低权限任务账号及已有服务，不安装/重启其他服务。检查器不读取业务 `.env`、数据库账号、SSH密钥或系统代理。

从独立验包后的同一源码版本保留 `tools/ops/health_monitor.py` 和 `tools/dev/backup_safety.py` 的相对目录结构，放入该目录；不能再仅复制一个脚本。创建 `config.json`，内容如下；样例不会由开发测试执行：

```json
{
  "project": "nux-buildcare",
  "allowed_hosts": ["gczg.mmjai.cn"],
  "failure_threshold": 3,
  "timeout_seconds": 5,
  "targets": [
    {
      "id": "public_api_ready",
      "kind": "readiness",
      "url": "https://gczg.mmjai.cn/api/v1/health",
      "expect": "json_up"
    }
  ]
}
```

每次调用每个目标只做一次GET；无重试风暴、扫描、自动发现和业务写入。阈值1–60、超时1–30秒、最多8目标；以上建议每分钟运行，连续3次失败告警。调用具有总等待上限，包含DNS/连接/TLS/响应体；使用守护线程封装阻塞网络调用，超时返回后底层请求可能短暂继续，单次进程结束时终止。超时绝不代表Webhook没有送达。输出只含目标ID、类别、状态码、固定错误码、耗时和通知状态，不含URL/响应体/原始异常。响应上限8192字节。

允许的健康路径仅 `/health`、`/healthz`、`/livez`、`/readyz`、`/api/v1/health`、`/actuator/health/liveness` 和 `/actuator/health/readiness`；只访问明确列出的主机。禁止URL中的用户名、密码、查询和片段，拒绝链接本地/组播等地址。公网目标必须HTTPS，正常校验证书及主机名，禁止重定向；HTTP仅允许明确配置的回环、私网或CGNAT字面IP。配置和主机白名单应与项目入口/已核验EasyTier地址逐项核对，不能填其他项目或未经核验的地址。

现有 `/api/v1/health` 会执行数据库查询，是 **API/数据库就绪** 检查，强制 `kind=readiness`、`expect=json_up`；只有HTTP200且JSON的`status`为`UP`才正常。HTML维护页、3xx、DOWN、503和TLS错误都失败。公网路径失败只能说明该路径不可就绪，不能直接断言主机断电、NAS离线或EasyTier故障。需要额外区分时，先核实网关自己的无敏感信息存活端点，再添加 `kind=liveness` / `expect=http_200` 的独立目标；本次没有新增或假定已存在这样的路由。

人工检查命令模板：

```powershell
$root = 'C:\Services\nux-buildcare-monitor'
$python = 'C:\Program Files\Python311\python.exe' # 替换为已核实的完整路径
New-Item -ItemType Directory -Force "$root\.runtime" | Out-Null
& $python -X utf8 -B "$root\tools\ops\health_monitor.py" --config "$root\config.json" --state "$root\.runtime\state.json"
$LASTEXITCODE
```

健康正常时退出0；目标失败退出1；配置/状态/锁/文件错误退出2；本轮存在待投递事件但投递FAILED、UNKNOWN、未配置或未启用时退出3。退出1不表示已发送告警。输出中的`all_healthy`只描述本次健康测量，与投递状态独立。

## 本地指标报告目标

可在同一 `targets` 列表中加入如下目标；纯文件检查允许 `allowed_hosts=[]`。`path` 必须是执行监控机器上的绝对本地 `.json` 路径，而非业务主机路径或UNC共享。每个目标只读取文件，不运行采集命令、不发健康GET；通知仍遵循后文显式启用规则。

```json
{
  "id": "host_resources",
  "kind": "metrics",
  "path": "C:\\Services\\nux-buildcare-monitor\\reports\\host.json",
  "format": "buildcare-host-metrics-v1",
  "maximum_age_seconds": 120
}
```

支持格式为 `buildcare-project-metrics-v1`（project固定`nux-buildcare-p0`）、`buildcare-host-metrics-v1`和`buildcare-database-metrics-v1`（后二者project固定`nux-buildcare`）。格式、项目、`collected_at_seconds`、`expires_at_seconds`、非空检查结构、`overall_status`与`exit_code`必须相符。检查项`CRITICAL`优先于`UNKNOWN`，仅全部`OK`可健康；配置错误信封即使没有正常检查列表也会被判无效，不能变绿。项目报告保留尚未实现的UNKNOWN检查，不为消除告警裁掉覆盖缺口。

有效期长度不得超过目标的10–3600秒最大年龄，采样不得超前当前时间60秒，当前时间到期或样本超龄失败。缺文件、坏JSON、重复键、非有限数字、超大时间戳、格式错、链接/硬链接/NTFS目录联接、读取漂移和超过1MiB均失败关闭；输出只报固定`METRIC_REPORT_INVALID`、`METRIC_REPORT_STALE`、`METRIC_CRITICAL`或`METRIC_UNKNOWN`，不回显文件内容/路径/异常。失败使用已有连续阈值、事件ID、持久化、确认与恢复次序，不沿用旧健康值。

采集器仅向标准输出写报告。运维包装器须将UTF-8字节写入受控目录的全新临时文件、刷新后原子替换正式报告，并保留报告自身到期时间；采集失败也必须由错误报告或文件过期暴露，不能刷新旧绿色报告的时间戳。不能使用Windows PowerShell默认UTF-16重定向。本地监控目录/输入报告必须由专用账号和管理员控制；SHA校验不提供对同账号篡改的防护。跨机器转送、周期采集/监督、ACL、断电持久性和实际告警接收均尚未部署，远端源采集消失必须能够导致过期告警。

## 告警接收端与状态

默认不发送消息。必须在**计划任务实际进程环境**同时配置：

- `BUILDCARE_MONITOR_WEBHOOK_URL`：本项目专用的HTTPS确认式接收端；URL可含私密查询参数，不能放命令行或提交仓库。
- `BUILDCARE_MONITOR_WEBHOOK_HOST`：与该URL精确一致的主机白名单。
- `BUILDCARE_MONITOR_SEND_ENABLED=true`：大小写精确匹配；未配置或其他值不发送。

接收端接收POST JSON，字段为`project`、`target`、`kind`、`event`（`ALERT`/`RECOVERY`）、`eventId`、`created_at`（Unix秒）。事件无身份凭证或照片。只有HTTP200和JSON `{"accepted":true,"eventId":"与请求完全相同"}` 才计为 `SENT`。接收端必须按`eventId`持久去重，并将事件可靠接入技术负责人及超管通知流程；`SENT`仅证明该接收端确认接受，不证明最终人员收件或已读。本工具不是企微机器人Webhook协议适配器，不能直接把企微机器人地址当作上述确认式接收端。

投递状态严格区分：`SENT`已确认、`FAILED`未获得合法确认、`UNKNOWN`网络/响应异常且可能送达、`NOT_CONFIGURED`缺URL/主机、`DISABLED`未显式启用、`NOT_REQUIRED`本轮无待发事件。不得将HTTP200页面或Outbox记录视为发送成功。

本地状态使用原子替换、`fsync`和跨进程文件锁，保存连续失败计数、事件ID、是否确认及待投递事件；拒绝损坏状态和配置指纹变化，不自动重置或覆盖。状态/输出不存URL或Webhook。操作系统进程退出会释放锁；`.lock`文件可保留，不要在进程运行时删除它。拒绝状态路径的符号链接和Windows目录联接；目录仍必须由专用账号及管理员控制，避免其他用户竞争改写。

已确认的告警在持续故障时不重复发，恢复后只发一次恢复；未确认的事件沿用原ID重试，接收端去重防止“成功后本地落盘前崩溃”造成重复。已尝试投递的告警即使健康恢复也先确认该历史事件，下一轮再发恢复；同理，已尝试的恢复先确认，再为重新出现的故障创建新事件，避免超时导致接收端状态倒序。尚未配置/启用且从未尝试发送的短暂故障恢复后取消待发事件，不制造恢复通知。健康与积压消息状态仍分别输出。

配置变更必须保留旧状态，先处理尚未确认事件，再以经审核的新状态路径开始，不要通过删除原状态来隐藏投递问题。文件系统持久化不代表突然断电或独立介质恢复已经验收。

## Windows计划任务模板

本节只提供命令，不自动执行。先本地完成接收端测试和账号/ACL检查；真实告警测试必须明确收件人与时间，不能把开发夹具报告为真实发送。

需要外部接收端时，在`$root\.private\delivery.json`由管理员安全填写三个同名环境字段，设为仅专用任务账号和管理员可读取；不将Secret粘贴到聊天、PowerShell命令历史、Git、部署包或日志。创建受同样保护的`$root\.private\run-monitor.ps1`：

```powershell
$ErrorActionPreference = 'Stop'
$root = 'C:\Services\nux-buildcare-monitor'
$python = 'C:\Program Files\Python311\python.exe' # 核实后填写
try {
    $privateFile = "$root\.private\delivery.json"
    if (Test-Path -LiteralPath $privateFile) {
        $delivery = Get-Content -LiteralPath $privateFile -Raw | ConvertFrom-Json
        $env:BUILDCARE_MONITOR_WEBHOOK_URL = $delivery.BUILDCARE_MONITOR_WEBHOOK_URL
        $env:BUILDCARE_MONITOR_WEBHOOK_HOST = $delivery.BUILDCARE_MONITOR_WEBHOOK_HOST
        $env:BUILDCARE_MONITOR_SEND_ENABLED = $delivery.BUILDCARE_MONITOR_SEND_ENABLED
    }
    & $python -X utf8 -B "$root\tools\ops\health_monitor.py" --config "$root\config.json" --state "$root\.runtime\state.json"
    exit $LASTEXITCODE
} catch {
    Write-Output '{"project":"nux-buildcare","error":"MONITOR_LAUNCH_FAILED"}'
    exit 2
}
```

包装器不输出私密配置。若不要发送，省略私密文件并保证任务账号未继承已有投递环境。任务注册命令使用独立任务名与低权限账号，通过安全交互获取该账号密码（不使用SYSTEM、不改现有任务）：

```powershell
$root = 'C:\Services\nux-buildcare-monitor'
$taskName = 'nux-buildcare-health-monitor'
if (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue) {
    throw '任务已存在，先核对项目归属及原配置，不覆盖。'
}
$credential = Get-Credential -Message '输入本项目专用低权限任务账号'
$action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument "-NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$root\.private\run-monitor.ps1`"" -WorkingDirectory $root
$trigger = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 1)
$settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 10)
Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -User $credential.UserName -Password $credential.GetNetworkCredential().Password -RunLevel Limited
Remove-Variable credential
Get-ScheduledTaskInfo -TaskName $taskName | Select-Object LastRunTime, LastTaskResult, NextRunTime
```

配置前应检查专用账号“作为批处理作业登录”权限、对Python和本目录的最小访问权及任务输出收集方式；上述模板不变更系统全局策略。计划任务正常注册不证明无人登录冷启动已通过。任务计划程序不自动保存脚本标准输出；若需留存报告，用本项目受ACL保护的日志路径和轮转方案，不开启网络调试或PowerShell私密配置转录。最慢配置8目标、各30秒检查加投递可接近8分钟；`IgnoreNew`避免重叠，此时采样不是每分钟一次，按实际时间验收。

停止及回滚只针对本项目任务，保留状态、配置和证据，不重启主机/共享服务：

```powershell
Disable-ScheduledTask -TaskName 'nux-buildcare-health-monitor'
# 确认该项目任务归属并等待当前执行完成后，必要时删除任务定义：
Unregister-ScheduledTask -TaskName 'nux-buildcare-health-monitor' -Confirm
```

## 验证边界

本地测试命令：

```powershell
python -X utf8 -B -m unittest discover -s tools/ops -p test_health_monitor.py -v
python -X utf8 -B -m unittest discover -s tools/ops -p test_metric_report_monitor.py -v
```

测试只用临时状态、本机随机端口HTTP夹具及注入传输；覆盖失败阈值、重启持久化/并发锁、故障/恢复去重、模糊投递与恢复顺序、发送前事件落盘、200维护页、TLS验证开关、禁重定向/系统代理、总超时、响应上限、配置漂移与敏感信息排除。未使用真实Webhook。

2026-12-08修改后重新通过原19项，新增14项报告契约测试通过，覆盖三种信封、状态聚合、超龄/未来、重复JSON/数值溢出、硬链接/真实NTFS联接、无网络读取、文件到持久事件的阈值及模糊投递恢复闭环。测试数及最终来源见[运维测试记录](testing/2026-12-08-p5-ops.md)。

真实验收仍包括：ECS专用账号无人登录调度、合法公网证书、EasyTier/主机/网关分层故障定位、断网/恢复、实际接收端幂等和技术负责人/超管收件、ECS自身离线的外部监控、状态备份与告警责任人。上述未通过前仅标记“已实现/本地测试”，不能标为“已部署/真实告警通过”。
