# 2026-12-08 公网HTTPS真实接入验证

北京时间17:28在用户明确批准的共享Caddy维护窗口内，已应用本项目回环回源候选，并仅重启一次共享`MMJ-HTTPS`服务。**`https://gczg.mmjai.cn/p0`公网HTTPS及七项匿名入口边界真实通过**；这只解除公网入口阻塞，不代表P0整体、平台授权、微盘、NAS或手机登录通过。API/Web/MySQL未在本轮修改或重建，P1–P5仍未部署，没有生成新部署包。

## 变更与实际运行

执行前核对共享服务`Running`、旧PID`9608`、活动配置与已审阅候选摘要，且原站正常证书校验访问为200。用户批准记录为`USER_CONFIRMED_SHARED_MAINTENANCE_WINDOW`，没有扩大到其他共享服务、Docker或主机重启。

| 对象 | SHA256 |
| --- | --- |
| 应用前活动配置 | `8d9bc44891cffa9a7927c07e4646515dcd86a4abd8fef63d24f330f2ce9c4abc` |
| 已审阅候选及应用后活动配置 | `97b2d4b6ae2ecb49e9f5f3c854b32cd227a03a16cb34853b716928cbcf7a4005` |

17:28:30（UTC`09:28:30.5345822Z`）应用后服务恢复`Running`，PID为`10068`，活动配置ACL保持不变。共享TLS监听仍为`172.18.41.198:443`，本项目上游经ECS`127.0.0.1:18300`的受限反向SSH回到业务主机`127.0.0.1:8300`；没有改为EasyTier/LAN公开监听。回源实施与限制见[受限SSH回环入口实测](2026-12-08-loopback-ingress.md)。

原站`api-test.mmjai.cn`在变更前和变更后的六次检查全部正常证书校验、HTTP200；响应均12字节、SHA256一致：

```text
77524572cc0d02ffb6ba9e8f4a92796a139aecd4cb59688d3745981608a54ade
```

这是这些采样点的原站结果，不证明服务重启瞬间所有既有连接均无中断。本项目切换后前五次检查为TLS握手失败（curl35/状态000），第六次`/p0`正常校验并HTTP200，545字节；约13秒内完成可用性与边界验证，未循环重启服务。首次失败保留为证据，不改写成首次即成功。最终首页响应SHA256为：

```text
ad686f9f25aaf1cef3c18da72392fc39c1a95c0b7488b8b805c96ff646562378
```

## 公网证书与入口边界

证书及连接使用正常链和主机名校验，没有关闭证书验证，协商TLS1.3。证书SAN包含`DNS:gczg.mmjai.cn`，签发者为Let's Encrypt `YE2`。证书时间为UTC`2026-12-08 08:30:08`至`2027-03-08 08:30:07`，即北京时间`2026-12-08 16:30:08`至`2027-03-08 16:30:07`。本次取得证书的SHA256为：

```text
0d7ced2543ab38fc6369e872922ae122880cee33e29f4587a9fc5753542d5eca
```

首次维护检查由业务主机访问ECS公网IP，curl使用`--noproxy '*'`、`--resolve <host>:443:47.109.102.198`和对应HTTPS域名URL，不跟随重定向，正常校验证书；证书采集使用Python`ssl.create_default_context()`连接`47.109.102.198:443`并指定`server_hostname=gczg.mmjai.cn`。主证据当时没有记录`--resolve`参数，后以独立方法说明补记，未修改主证据。这些检查证明业务主机至公网ECS的链路，不将指定地址请求误称默认DNS或手机网络验证。

以下七项经真实公网HTTPS检查全部符合预期；仅记录状态和摘要，不读取或粘贴响应正文、会话、入口凭证或其他配置：

| 检查路径 | 实际状态 | 结论 |
| --- | --- | --- |
| `/` | 200 | 正式P0页面可达 |
| `/api/v1/p0/status` | 200，`minimalCapabilities=true` | 只公开最小登录能力 |
| `/api/v1/p0/status/details` | 401 | 匿名详细诊断拒绝 |
| `/api/v1/health` | 404 | 健康内部路径不公开 |
| `/src/main.ts` | 404 | 源码路径不公开 |
| `/.env` | 404 | 配置路径不公开 |
| `/WW_verify_NOTIMPORTED123.txt` | 404 | 未导入平台原件不落入H5首页兜底 |

17:29最终复核中，本机默认DNS返回`47.109.102.198`，未强制地址的正常curl请求退出0、HTTP200，实际连接地址同为`47.109.102.198`。这是本机默认DNS/公网链路证据，不能替代Android/iOS蜂窝网络或企业微信内访问验证。

17:30:46另以默认DNS、正常HTTPS、无代理且不跟随重定向，获取页面实际引用的两个JS/CSS资产，均HTTP200并与运行`dist`逐字节一致：

| 实际引用路径 | 字节数 | SHA256 |
| --- | --- | --- |
| `/assets/index-BgDIfpRr.js` | 100060 | `8ecd6b988825920e4a691e0dc0f9b216e54941f24e2e9ec085205a43a2cee4f2` |
| `/assets/index-C39xXKDE.css` | 205912 | `96579fca6da4eb008ff13c6ff910a8c16835d42966734e1fa64bfb8bc47ce7b6` |

第一次资产检查脚本仅在本地读取HTML时发生编码错误，尚未发送网络请求；显式UTF-8后完成上述两资产验证。该失败不作为公网失败或通过证据，未因此重跑API/Web测试、构建或覆盖运行产物。页面及引用资产可达仍不等于完整浏览器渲染、手机登录或业务操作通过。

## 自动回退与最终现场

本次应用设置了两分钟失败保护回退，计划UTC`09:30:29.9162607Z`触发。公网检查成功后，于17:28:43（UTC`09:28:43.9127251Z`）确认当前配置并禁用回退任务；任务最后运行字段仍为初始化哨兵时间，17:29最终复核为`Disabled`、成功标记存在、自动回退标记不存在，**自动回退未执行**。不要把回退准备或任务创建记成实际回退演练通过。

最终服务仍`Running`、PID`10068`，活动摘要与候选相同，ACL未变，反向监听仅`127.0.0.1:18300`。保留原字节备份、候选、回退任务和全部诊断证据；没有清理配置、重置服务或覆盖业务数据。后续如需回退共享网关，先复核当前活动摘要无漂移，再按已审阅方案恢复原字节/ACL并在明确共享窗口内仅重启同一服务，不能覆盖其他会话的新修改。

原始脱敏记录保存在ignored目录：

- `.runtime/p0-real-access/https-activation-20261208-092827.json`：用户窗口授权、前置摘要、原站前后采样、首次TLS失败、最终证书、七项边界及成功后禁用回退。
- `.runtime/p0-real-access/https-final-state-20261208.json`：默认DNS/正常curl、最终活动配置、服务/ACL、回退标记及回环监听。
- `.runtime/p0-real-access/https-validation-method-20261208.json`：补记首次curl固定公网IP、正常证书验证、不跟随重定向及Python证书采集方法；原始主证据未改。
- `.runtime/p0-real-access/https-referenced-assets-20261208.json`：默认DNS下实际引用JS/CSS的状态、大小、SHA256及与运行dist逐字节一致结果。
- `.runtime/p0-real-access/domain-import-20261208.json`：WW原件/导入副本的大小与SHA256、宿主及容器include摘要一致。
- `.runtime/p0-real-access/domain-publication-20261208.json`：首次reload后立即本地404和错误的根manifest404预期，`allPassed=false`原样保留。
- `.runtime/p0-real-access/domain-publication-final-20261208.json`：最终本地/公网WW字节、私密路径隔离及根manifest为既有H5兜底的限定复核。

执行脚本与原始证据继续留在ignored路径，未将响应正文、凭证或其他项目配置纳入文档或交付包。

## 17:33 企微域名校验原件发布

用户提供本项目原件`F:\CODE\工程整改与售后\WW_verify_gvSb6d3Q35sJdwRq.txt`后，直接复用`tools/dev/domain_verification.py`导入，17:33完成本项目Nginx配置检查和reload，**未重建Web容器**。原件、导入副本、容器文件及最终本地/公网HTTP响应均为16字节，SHA256一致：

```text
47089acd86855564a822e10798b2c253c5854470072bb1e7ba43195c86b62f00
```

宿主与运行容器include均为同一SHA256，因此没有进行不必要的容器重建：

```text
c7306e0079256b1cf08c15ebcd2d0f51e14c6525eb9d63541bed3dcf7de8ecad
```

真实默认DNS公网`https://gczg.mmjai.cn/WW_verify_gvSb6d3Q35sJdwRq.txt`及本地15173最终均HTTP200，`Content-Type: text/plain`、`Cache-Control: no-store`、`X-Content-Type-Options: nosniff`，正文原字节与原件一致。未导入WW文件、私密文件路径、私密清单路径仍404。只记录摘要、大小和响应头，没有将WW原件正文写入报告。

首次验证的`allPassed=false`保留：异步Nginx reload后立即发出的本地请求暂为404，后续本地和公网均复核为200且字节一致；这不改记为首次成功。另有根`/manifest.json`返回200、545字节的既有H5 SPA兜底，SHA256与首页`ad686f9f25aaf1cef3c18da72392fc39c1a95c0b7488b8b805c96ff646562378`一致、`Content-Type: text/html`，**不是私密manifest内容**。首次强加根manifest必须404的预期不适用，最终按H5兜底与私密清单隔离分别核验；没有为迎合预期改动路由，也没有覆盖原false证据。

最终`domain-publication-final-20261208.json`于北京时间17:33:57记录限定检查`allPassed=true`，但平台状态仍为`PENDING_USER_SUBMISSION`、可信域名/IP均`NOT_YET_CONFIGURED`。文件真实发布已完成，尚未收到企微后台提交校验成功的结果。

原始证据同在ignored目录：`domain-import-20261208.json`绑定原件/导入副本和两端include摘要，`domain-publication-20261208.json`保留首次失败，`domain-publication-final-20261208.json`记录最终6项实际响应与限定复核结论。导入前include/manifest备份保留于`domain-before-20261208-1733`，原件与受控副本均保留，不纳入Git或本轮交付包。

## 尚未通过

17:28 HTTPS首次通过时企微校验目录仍为空；17:33已取得并真实发布上述WW原件，此历史状态已解除。当前已请求用户在企微后台按**提交可信域名校验→配置`47.109.102.198`企业可信IP→微盘API授权**顺序完成配置，尚未收到成功结果，不能预先标为通过。发布步骤复用[现有原件导入与应用流程](../p0/domain-onboarding.md)；当前企微token结果、公网页面或WW文件可达都不能替代真实员工OAuth。

微盘真实读写、NAS归档与恢复、Android/iOS手机、真实员工项目访问和整改链路均未在本次验证。当前反向SSH隧道仍为单次后台进程，未完成无人值守启动、冷启动、断网恢复或持续性验收；共享Caddy服务运行不使隧道自动具备这些能力。P0整体仍保留未通过项目与上线门槛，不因本项公网HTTPS成功自动解除。
