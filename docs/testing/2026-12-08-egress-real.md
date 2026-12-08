# 2026-12-08 Windows ECS真实固定出口限定验证

本次仅记录已实施的本项目独立CONNECT出口及真实外部连接，时间使用北京时间。结论为：**已部署，真实腾讯TLS链路、三次公网出口观察与修复后的Node P0路径无直连回退通过；固定出口整体验收仍未完成。** 不代表Java运行API、真实OAuth、企业凭证/API权限、网络层隔离、冷启动或P0整体通过。针对真实联调修复执行了既有出口专项22项测试，没有重跑未变化的API/Web全量CI，也没有生成新部署包。

## 版本、现场与证据

目标为Windows ECS`47.109.102.198`，EasyTier监听`10.126.126.1:18443`，唯一业务来源`10.126.126.3`。北京时间15:28使用既有原文件前台运行，15:31切为独立计划任务`NuxBuildcare-Egress`，以`LOCAL SERVICE`/`Limited`运行，`AtStartup`触发器存在；实际任务状态`Running`、监听与专用进程归属正确。首次原文件的历史SHA256：

```text
7ec779a213f95f39989a90eee9ec07a9094ea76d56a4294fc5d5cee30e368408
```

15:43因真实Node24 CONNECT兼容问题实施最小修复并仅切换本任务，**当前`infra/egress/connect-proxy.mjs`及实际运行文件的SHA256**为：

```text
7795a33c3ece3f5ec234977abde484e247ac6442aae98608503aff53efb7aaf3
```

旧文件在远端保留为`connect-proxy.before-host-compat-20261208.mjs`。没有执行Linux的systemd或host网络Docker草案。配置仅允许`qyapi.weixin.qq.com:443`与`api.weixin.qq.com:443`，`additionalDownloadHosts=[]`；管理目标`checkip.amazonaws.com:443`仅验收时临时开启，任务最终配置已关闭。程序精确校验真实TCP来源，且不采用转发头作为授权依据。

原始脱敏证据保存在本机ignored目录，不将私密配置、完整环境或真实凭证纳入版本库：

| 文件 | 记录范围 |
| --- | --- |
| `.runtime/p0-real-access/egress-foreground-20261208.log` | 前台起始时间、原文件与临时配置摘要、监听及固定结果码 |
| `.runtime/p0-real-access/egress-targets-20261208.json` | 未批准目标403；企微/服务号真实无凭证API响应 |
| `.runtime/p0-real-access/egress-observations-20261208.json` | 三次新TLS连接、证书校验与预期IP比较；原Node工具失败及未验边界 |
| `.runtime/p0-real-access/egress-runtime-20261208.json` | 最终任务、监听、最低权限、管理回显关闭与非业务来源拒绝 |
| `.runtime/p0-real-access/egress-no-fallback-20261208.json` | 修复前P0路径开/关/重启全失败；保留为失败，不证明无回退 |
| `.runtime/p0-real-access/egress-host-compat-20261208.json` | 15:43最小修复后任务启动与最终运行源码SHA256 |
| `.runtime/p0-real-access/egress-no-fallback-patched-20261208.json` | 修复后Node P0真实两腾讯端点、停服失败关闭、重启恢复及NO_PROXY覆盖 |

上述证据分别记录UTC时间：前台`07:28:52Z`，目标检查`07:29:37Z`，三次回显`07:31:17Z`至`07:31:18Z`，首次任务运行态`07:31:43Z`；修复前失败`07:38:41Z`，最小修复切换`07:43:40Z`，修复后闭环`07:44:19Z`。本报告不粘贴腾讯hint/rid、完整请求或临时响应URL。

## 实际结果与限制

| 检查 | 实际结果 | 能证明的范围 |
| --- | --- | --- |
| 独立运行 | 任务`Running`；`10.126.126.1:18443`；专用进程与`LOCAL SERVICE`身份 | 本项目Windows出口已部署并正在运行 |
| 三次新curl CONNECT/TLS管理回显 | 三次curl退出0、证书校验开启、预期`47.109.102.198`均匹配 | 当时三次新连接的观察出口一致，不能证明IP控制台固定属性或长期固定性 |
| 企微无凭证固定API | 正常TLS，业务`errcode=41004`；响应`from ip=47.109.102.198` | 真实企微API可达且观察出口一致；缺Secret的失败路径，不是OAuth/权限通过 |
| 服务号无凭证固定API | 正常TLS，业务`errcode=41002` | 真实服务号API可达；缺AppID的失败路径，不是OAuth/权限通过 |
| 未批准目标 | CONNECT返回403 | 已测未批准目标被程序拒绝 |
| 关闭管理目标后 | 管理CONNECT返回403，腾讯目标仍可连接 | 最终配置管理开关已关闭，腾讯白名单仍可用 |
| 非业务来源 | ECS自身来源被程序拒绝 | 已测非业务来源被应用层精确来源校验拒绝 |
| 原Node管理工具 | 真实失败`ECONNRESET` | 该工具未通过；同路径curl和手工Node TLS成功不能替代它 |
| 修复前P0停服测试 | before/whileStopped/after全部`FAILED_NO_RESPONSE` | 失败轮次保留，不证明无回退 |
| 修复后Node P0两腾讯端点 | 停服前/重启后均HTTP200，分别为无凭证`41004`/`41002`，企微出口匹配 | 已测Node P0路径真实连通及恢复；服务号响应没有提供出口字段，不把其`fromExpectedIp=false`当作IP不匹配 |
| 修复后仅停止本项目任务 | 两端点均`ECONNREFUSED`且无响应；重启任务后恢复 | 该Node P0固定目标路径无直连回退，通过；不覆盖Java运行API或真实凭证业务 |
| 外部`NO_PROXY='*'` | `configureEgress`实际覆盖，停服仍失败关闭 | 此次Node P0调用没有被环境绕过代理 |

专用Allow防火墙规则`Buildcare-Egress-EasyTier`只限定`10.126.126.3`、已核实的EasyTier接口与Node程序，但现场Windows防火墙各配置文件仍关闭。规则存在不表示已被系统执行；**网络层隔离未通过**。本次未擅自启用全局防火墙，未调整其他业务规则或重启共享服务。

原验证入口仍复用以下工具，失败结果已保留，本报告没有把命令存在或替代路径成功记作该工具通过：

```powershell
node --env-file=.env tools/p0/egress-check.mjs --execute --expected-ip 47.109.102.198
```

其配置只接受`P0_EGRESS_PROXY_HOST=10.126.126.1`、`P0_EGRESS_PROXY_PORT=18443`；不输出Secret。管理目标当前关闭，不能直接重跑后将403误判为链路退化。后续排查`ECONNRESET`须使用已保留证据定位差异，不循环修改工具或执行无变化的本地全量测试。

## 真实Node24 CONNECT兼容修复

修复前P0 `configureEgress`+`fetch`并未通过：Node24内置代理发出`CONNECT qyapi.weixin.qq.com:443`时，唯一`Host`为`qyapi.weixin.qq.com`，省略默认HTTPS端口；旧`validateHeaders`只接受包含`:443`的Host，因而拒绝为403。本次根因定位和修复验证仅针对这条P0路径；独立管理工具的历史`ECONNRESET`仍未解决，两者不混同。

最小修复仅允许**唯一**Host精确等于目标主机或目标主机`:443`。CONNECT authority仍由`parseTarget`严格限定为已批准精确主机`:443`；重复Host、不同主机、`:80`、`:0443`、额外敏感头及提前数据仍被拒绝。`tools/p0/egress-proxy.test.mjs`与`tools/p0/egress-check.test.mjs`合计22/22通过，包括捕获真实Node24内置代理Host、已有本地透传及拒绝路径。未增加辅助工具，没有重测无关模块。

15:43独立任务切换后，直接使用既有P0 `configureEgress`+`fetch`访问两个固定腾讯端点，并在进程环境预置`NO_PROXY='*'`。before/after的企微响应`fromExpectedIp=true`；服务号没有相同IP字段，其`fromExpectedIp=false`仅表示未取得该字段，不作为IP比较成功证据。只停本任务时两请求均`ECONNREFUSED`，启动后恢复HTTP200无凭证错误。由此仅将**该Node P0固定目标路径的停服无回退**标为通过；Java常驻API及真实凭证业务仍未验证，原管理回显工具失败仍保留。

## 回退与剩余门槛

仅在目标Windows ECS执行本项目回退，停止/禁用独立任务、禁用其专用规则，保留文件与诊断证据：

```powershell
Stop-ScheduledTask -TaskName 'NuxBuildcare-Egress'
Disable-ScheduledTask -TaskName 'NuxBuildcare-Egress'
Disable-NetFirewallRule -Name 'Buildcare-Egress-EasyTier'
```

核对本项目监听消失；如有残留仅凭完整命令与身份确认专用进程，不按Node名称批量结束。不能停止其他服务/计划任务、重启主机或共享Docker。业务固定代理配置继续保留并失败关闭，不以清空代理恢复直连。

仍需取得ECS静态公网/EIP/NAT控制台属性、EasyTier节点/路由/源地址ACL及有效网络层隔离、真实企业凭证业务与可信IP核验、Java运行API受控故障时无直连回退、无人登录冷启动与断网恢复证据；Node管理工具差异仍待定位。冷启动或共享网络策略变更需按既有生产保护边界安排，不由本报告视作已执行或已通过。
