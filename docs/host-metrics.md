# 主机CPU与物理内存总量

`tools/ops/host_metrics.py` 是单次只读采样器，补充[项目容器指标](project-metrics.md)的主机总量缺口。只需Python 3.11+标准库；没有第三方依赖、网络请求、进程/用户/设备枚举、配置修改、安装或调度注册，也不发送消息。当前完成本地实现、夹具测试及当前Windows主机的一次真实读取，没有部署或真实独立告警验收。

## 数据来源与口径

- Windows：`GetSystemTimes`读取累计idle/kernel/user两次，固定等待1秒。kernel已包含idle，因此`total=kernel+user`，`used=(delta_total-delta_idle)/delta_total`。100%表示执行本工具的Windows系统全部处理器时间繁忙，不是容器指标的“一核100%”。另仅取`GetActiveProcessorGroupCount`数量，超过一个处理器组时CPU输出`UNKNOWN`，避免把该API在多组系统上的部分处理器数据标为全主机。没有枚举处理器或调用进程API。
- Windows：`GlobalMemoryStatusEx`读取总物理内存和可用物理内存，计算使用字节/比例；不用粗粒度`dwMemoryLoad`替代。统计执行本工具的Windows系统内存总量，不是某个项目的内存，也不是显卡显存。结构尺寸与64位FILETIME拼接均有测试。
- Linux：仅读取固定`/proc/stat`的首行`cpu`和固定`/proc/meminfo`。CPU total加user/nice/system/idle/iowait/irq/softirq/steal，guest/guest_nice已包含在user/nice，不能重复累加；idle+iowait按非繁忙处理。采样内部保留这8个原始分量，先检查每项单调性及聚合一致性，再计算差分；任何一项下降，即使被其他分量增长掩盖，仍输出`UNKNOWN`。总量不增长、采样间分量结构不一致或差分异常也输出`UNKNOWN`，原始分量不写入报告。内存只使用`MemTotal`和`MemAvailable`的kB值，1kB=1024字节；缺MemAvailable不使用MemFree猜测。

API口径可对照微软[GetSystemTimes](https://learn.microsoft.com/en-us/windows/win32/api/processthreadsapi/nf-processthreadsapi-getsystemtimes)、[GlobalMemoryStatusEx](https://learn.microsoft.com/en-us/windows/win32/api/sysinfoapi/nf-sysinfoapi-globalmemorystatusex)及Linux[proc文件系统文档](https://docs.kernel.org/filesystems/proc.html)。本工具不调用这些网站。

主机总量含所有业务和操作系统的总消耗，不能归因到某个项目；本工具也不会读取其他业务的具体信息。Windows宿主和Docker Desktop Linux VM是不同口径；`project_metrics.py`观察本机daemon中的容器，不能将容器limit直接当作Windows内存总量。若在Linux虚拟机或容器中运行，本工具观察的是该执行环境暴露的proc数据，未读取cgroup限制，不能据此标记物理Windows宿主状态或容器配额。应在实际需要监控的操作系统中运行，分别记录来源。

## 配置和执行

配置不含凭证。阈值仅为工程示例，尚未业务确认；报告最多允许存在120秒，不代表采样已经周期调度：

```json
{
  "project": "nux-buildcare",
  "maximum_cpu_used_percent": 90,
  "maximum_memory_used_percent": 90,
  "minimum_available_memory_bytes": 1073741824,
  "maximum_report_age_seconds": 120
}
```

把配置存入本项目ignored且受控的本机目录，例如`.runtime/host-metrics/config.json`：

```powershell
python -X utf8 -B tools/ops/host_metrics.py --config .runtime/host-metrics/config.json
$LASTEXITCODE
```

固定1秒等待；实际差分窗口小于0.8秒或超过5秒为CPU `UNKNOWN`，不会用上次样本或0代替。内存仍独立读取/判定，已知内存失败不会被CPU未知掩盖。CPU/内存超过百分比上限，或可用内存低于下限时`CRITICAL`；等于门槛不越界。当前只反映该短窗口，没有平滑或连续失败门槛，实际告警需在接入层使用持久阈值策略。

JSON固定信封：

```json
{
  "format": "buildcare-host-metrics-v1",
  "project": "nux-buildcare",
  "collected_at_seconds": 1796702401,
  "expires_at_seconds": 1796702520,
  "overall_status": "OK",
  "exit_code": 0,
  "coverage": "host_cpu_and_physical_memory_only"
}
```

该片段仅说明字段，不是完整实际健康报告。完整输出还有开始/结束时间、请求/实际窗口，以及各自带`source/scope/status/reason`的`cpu`与`memory`。到期时间按采样开始时间计算，保守覆盖采集耗时。墙钟与单调时钟的差值变化超过2秒拒绝本次报告；下游仍必须检查当前时间、格式/项目、未来时间和过期，不允许陈旧文件无限沿用。缺失或API失败的度量不输出数值，`UNKNOWN`绝不能当0。

退出0仅表示**本次主机CPU/物理内存两项**均正常；1有已知阈值失败；3存在未知且无已知失败；2为配置/路径/JSON/时钟等错误并输出`UNKNOWN`错误信封。坏配置、重复JSON键、非有限数字、超大整数、配置越界失败关闭，且不输出路径或原始异常。输出中没有主机名、用户、进程、网络地址或设备标识。退出0不表示整个项目、API、数据库、NAS、出口或告警链路健康。

JSON报告应写到本项目受保护目录。由未来包装器使用UTF-8临时文件、刷新和原子替换，接入方检查到期并将采集失败作为异常；本工具只向标准输出写结果，未安装任何持久采集/告警。[健康监控](monitoring.md)新增`kind=metrics`/`format=buildcare-host-metrics-v1`可消费本JSON，使用持久连续失败、稳定事件及确认/恢复次序；14项本地报告契约测试通过，不代表真实接收端/文件发布已经部署。CPU/内存总量补全不改变`project_metrics.py`中其余全栈未知项，不替代通知/NAS队列、慢查询、真实NAS身份、备份恢复或ECS外部监控。

## 本地验证及可复用证据

2026-12-08最终25项测试通过，覆盖原22项Windows原生结构尺寸/FILETIME、kernel包含idle的口径、处理器多组拒绝、原生API失败；Linux首行范围/guest去重/iowait、MemAvailable必要性/单位/重复键/有界读取；固定窗口、计数重置、独立阈值、已知失败优先、未知数值省略、时钟突变、配置脱敏及超大整数。另加3项Linux原始分量回归：逐一验证8个分量的被掩盖回退、结构/范围/聚合一致性拒绝，以及正常增长时的guest去重与繁忙比例。没有模拟值冒充真实主机读取。

```powershell
python -X utf8 -B -m unittest discover -s tools/ops -p test_host_metrics.py -v
```

同日直接在当前Windows主机实际调用上述Win32 API，固定1秒样本：CPU使用13.1836%，总物理内存34,249,719,808字节，可用6,369,878,016字节，内存使用81.4017%；示例阈值下两项正常、退出0。此数据仅为采样当时快照，不能推断现在健康或已部署业务主机。未启动容器、未调用Docker、未连接数据库、未发送告警。

原始报告：`.runtime/host-metrics/windows-readonly-20261208.json`；来源回执：`.runtime/host-metrics/windows-readonly-evidence-20261208.json`，记录真实采样类别、退出码、报告SHA256及采样时工具/测试源码SHA256，`deployed=false`、`realAlertSent=false`。原22项日志`.runtime/host-metrics/unit-final-20261208.log`予以保留。

Linux分量修复后的25项日志为`.runtime/p5-ops/metrics-review-20261208-c71002e2e997/host-metrics-tests.log`，新源码/测试与原报告、回执哈希见同目录`metrics-boundary-evidence.json`。本轮未新采真实主机指标；历史Windows样本只限定沿用未变化的Win32调用、结构及正常累计总量路径，不覆盖新增Linux分量检查，也不能标记为修复后新采样。真实持续采样、独立告警、公司最终部署主机和ECS验收仍须执行并单独记录。
