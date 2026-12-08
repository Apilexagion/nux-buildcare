# P0 专用 CONNECT 固定出口

2026-12-08最新状态：Windows独立低权任务已部署，Node实际路径及相同Java传输实现均取得限定真实TLS/失败关闭证据；企微真实token成功，应用读取60020、企业可信IP未配。ECS元数据eipv4匹配47.109.102.198，控制面固定属性/来源网络ACL/运行API配置和冷启动仍未验。见本文末尾部署记录及[Java/企微新增证据](../testing/2026-12-08-java-egress-and-wecom.md)。下段“未部署”是最初交付时状态，不能覆盖最新实测；单端口回环SSH仅解决HTTPS回源，不代表出口来源ACL一并通过。

当前交付为可审查的独立服务、管理探测工具及本地测试。**未部署到 ECS，未核验 EasyTier、防火墙、公网固定 IP 或真实腾讯 API 出站；P0 固定出口仍为待验证。** 本文不授权远程操作、安装服务、修改防火墙或既有业务。

## 连接与边界

工作站 `10.126.126.3` → 经过认证且受 ACL 限制的 EasyTier → ECS `10.126.126.1:18443` → 腾讯 HTTPS。ECS 的稳定公网出站必须由真实固定公网 IP / EIP 配置证明；有 HTTPS 入站域名本身不能证明固定出站。

`infra/egress/connect-proxy.mjs` 仅使用 Node 标准库，不监听公网/回环/所有地址；专用地址不存在时失败退出，禁止回退。CLI 配置不能改变监听 IP 与唯一允许来源。只接受真实 TCP 来源，不信任任何转发头。来源地址限制不能代替 EasyTier 的节点认证/路由和对等节点 ACL，必须防止其他节点冒用工作站地址或宣告其路由。

只接受 `CONNECT 精确主机:443`，默认主机为 `qyapi.weixin.qq.com`、`api.weixin.qq.com`。下载主机须在真实微盘返回后，由管理员审核并逐个加入 `additionalDownloadHosts`，最多 16 个，不支持 IP、通配、路径、用户名、其他端口或尾点域名。禁止凭未经验证的下载地址自动扩大出口白名单。腾讯凭证只在客户端与腾讯之间的 TLS 内传输；CONNECT 头禁止 Cookie、Authorization、请求体和提前数据。

每次 DNS 解析所有地址。任一地址落入私网、回环、链路本地、共享地址、组播、文档、基准或特殊用途范围即整次拒绝；只把已经校验的数值 IP 交给 TCP 连接，连接阶段不再解析主机。IPv6 仅接受全球单播 `2000::/3` 并保守排除其特殊用途；IPv4 和 IPv6 的 AS112/AMT 等特殊公网范围也拒绝。2026-12-07 对照 [IANA IPv4 特殊用途表](https://www.iana.org/assignments/iana-ipv4-special-registry/iana-ipv4-special-registry-1.csv) 和 [IPv6 特殊用途表](https://www.iana.org/assignments/iana-ipv6-special-registry/iana-ipv6-special-registry-1.csv) 核验；新增范围需更新代码和测试。

这是 **TCP 目标主机与数值 IP 限制**。服务不 MITM、不查看 TLS 明文，无法限制 TLS 内的 URL 路径、查询、HTTP Host 或 SNI，也不能充分防止共享 IP 上的域名前置。调用方仍须使用固定腾讯 URL、验证 HTTPS 证书主机、禁止重定向且无直接出站回退；不得将本服务描述为 TLS 路径白名单。默认没有通用公网代理能力，也不允许浏览器流量复用该服务。

## 限额和日志

示例配置 `infra/egress/config.example.json` 的默认值如下。配置拒绝未知字段、超范围值和重复下载主机。

| 项目 | 默认限制 |
| --- | --- |
| 已接纳 CONNECT / 入站 TCP | 8 / 9 条 |
| CONNECT 请求频率 | 全服务每分钟 60 次（固定窗口，含拒绝请求） |
| 请求头 / 完整头期限 | 8 KiB / 5 秒绝对期限，逐字节发送不能延长 |
| DNS / 连接期限 | 3 秒 / 5 秒 |
| 隧道空闲 / 绝对期限 | 30 秒 / 180 秒（包含 DNS 与建连时间） |
| 单隧道累计字节 | 双向共享 256 MiB，含 TLS 数据 |
| 单隧道传输速率 | 双向共享 8 MiB/s，无空闲突发额度，使用流背压 |
| 服务运行资源 | 部署草案 192 MiB 内存、1 CPU、32 任务、128 文件描述符 |

并发、频率、超时、字节或解析失败一律关闭，不切换其他地址/协议；无自动重试下载或上传。大文件断线需调用方按微盘会话协议重新确认。限额不是全服务器整形，8 条隧道合计理论上限为 64 MiB/s；必要时在批准的专用链路上追加系统流量限制，不改其他业务。

服务日志只记录固定结果码、时间和累计字节，不含目标、路径、查询、请求头、原始错误、凭证或请求内容。Node 解析器错误也只输出固定码。systemd 使用已有 journald 保留策略；容器草案单独限制两份 5 MiB 日志，不调整全局日志配置。监控应统计错误码/资源使用，不打开原始网络调试日志。

## 部署准备与独立安装草案

授权部署前，先确认目标服务器、维护窗口、Linux 与 EasyTier 接口/服务名称、`10.126.126.1` 地址、唯一工作站节点与 `10.126.126.3` 路由所有权、ECS 公网出站 IP。只读检查 `ip address`、`ss -ltn`、已有防火墙与服务；若 `18443` 已被占用，先处理冲突，不能停止占用者或擅改已有规则。批准的生产 Node 需核验维护状态、安装路径；本机测试版本为项目锁定的 Node `24.14.1`。

防火墙须在 EasyTier 实际入站接口上只允许来源 `10.126.126.3` 访问目的 `10.126.126.1:18443`，其他来源访问该端口拒绝；同时核验云安全组未放开此端口。规则应使用本服务独立命名的 chain/table，保留全部已有规则和策略，不能 flush。EasyTier 的加密节点身份和 ACL 必须与该源 IP 一起校验。这里不提供盲目执行的通用防火墙脚本，因为当前接口、管理方式和现有规则未确认。

选择以下一种部署方式，禁止同时启动两份：

1. systemd 草案为 `infra/egress/buildcare-egress.service`。确认 `/usr/bin/node` 指向批准版本，创建不可登录的专用 `buildcare-egress` 用户；代码安装到 `/opt/buildcare-egress`，只读配置安装到 `/etc/buildcare-egress/config.json`。代码/配置由 root 管理，服务账号无写权限，配置应为 root 与该组可读。审阅后安装独立 unit。根据现场实际 EasyTier unit 增加依赖，不能猜名称；当前只依赖 network-online，地址未出现时服务失败并有限重启。仅管理 `buildcare-egress.service`，禁止重启 EasyTier、Docker、数据库或服务器。
2. Linux 容器独立草案为 `infra/egress/Dockerfile` 与 `infra/egress/compose.egress.yaml`，使用独立项目名与容器名，不合入已有 Compose。须核验并将镜像锁定实际 `sha256` 摘要后构建。host 网络用于绑定宿主机专用 EasyTier IP，不支持 Windows Docker Desktop 直接充当正式 ECS；程序仍仅 bind 专用 IP。默认 `restart: no`，不把重启策略当无人值守验收。审阅后只对本草案执行构建和启动，不操作其他 Compose。

两种方式均先保存上一版代码和配置及校验值，再启动本服务。不得读取服务器其他应用 Secret、私钥、数据库或环境文件。正式应用配置使用 `P0_EGRESS_PROXY_HOST=10.126.126.1` 与 `P0_EGRESS_PROXY_PORT=18443`；Java 固定 ProxySelector 与 Node 探测须无 DIRECT / NO_PROXY 绕过。若只改变专用端口，应同步修改配置、应用与探测工具的固定端口约束并重新测试，不能静默降级。

## 管理回显与真实验收

`checkip.amazonaws.com:443` 是单独的固定管理回显目标。2026-12-07 直接只读请求曾返回合法公网 IP，但尚未取得官方可用性承诺，不能用它证明固定性，也不作为业务依赖。`enableManagementEcho` **默认关闭**，只能在已批准的验收时临时开启，完成后关闭；不能传入任意回显 URL。该目标与腾讯 API 白名单分开，下载列表不能添加它。

在专用工作站明确设置上述两个代理环境变量后，管理工具默认只检查配置，不发网络请求：

```powershell
node tools/p0/egress-check.mjs
```

经授权临时打开服务端管理开关后，传入已知 ECS 固定公网 IP 才能比较：

```powershell
node tools/p0/egress-check.mjs --execute --expected-ip <ECS固定公网IP>
```

工具通过手写固定 CONNECT 建连后使用 Node HTTPS/TLS 标准库验证回显服务证书，禁止重定向、任意 URL 与直接回退；不继承系统 NO_PROXY。结果仅输出 IP 的 SHA256 指纹及是否匹配，不输出实际 IP、凭证或原始异常。返回 `OBSERVED_ONCE_FIXEDNESS_UNPROVEN` 仍不等于固定出口通过；配置缺失/无效返回 `BLOCKED`，本机 TCP/TLS/回显错误返回 `FAILED`。该完整真实 TLS 路径仍未验收。

最终应保留脱敏证据：ECS EIP / NAT 配置、EasyTier 节点与源地址 ACL、专用监听和防火墙规则、管理回显多次重连及断网恢复一致、两类腾讯 API 的真实业务请求、企业可信 IP 校验、未批准目标/来源的实际拒绝，以及只关闭本服务时业务请求失败且没有直连。真实凭证仅放被忽略的环境配置，不发聊天、不放日志。结束后关闭管理目标，重验腾讯连接。本服务自身不调用腾讯写接口。

## 本地验证记录与回滚

2026-12-07 使用 `node --test tools/p0/egress*.test.mjs`：20 项通过。所有 TCP 连接均为本机临时测试端口，通过注入公网 DNS 记录与本地 connector 证明数值 IP 交接、错误分支、拒绝来源/头/方法/目标、混合私网 DNS、DNS/连接/空闲/总时限、慢请求头、超大头、并发/频率、字节上限及双向共享速率。管理工具覆盖默认不执行、固定配置、固定目标 CONNECT、拒绝响应与提前数据。证据为 `infra/egress/evidence/2026-12-07-local.json`。这些是实际本地协议测试，DNS/connector 注入不能替代真实 DNS、服务器、EasyTier、外部 TLS 或固定 IP 验收。

回滚只停止/禁用 `buildcare-egress.service`，或用独立草案停止并移除本服务容器（不带 `-v`，不执行全局清理）；恢复上版代码/配置。只删除经部署时记录的本服务专属防火墙规则/chain/table，不能删除其他规则。应用保持固定代理配置且失败关闭，不通过清空代理环境变量恢复直连。保留脱敏日志/证据，不删除任何业务数据、卷或其他容器；若需移除专用用户/目录，也应在确认没有进程引用后单独授权。

## 2026-12-08 Windows ECS真实部署与当前边界

本段更新此前“未部署到ECS”的历史状态。北京时间15:28先在Windows ECS使用既有纯JS文件前台验证，15:31已部署独立计划任务`NuxBuildcare-Egress`。任务以`LOCAL SERVICE`、`Limited`权限运行，配置`AtStartup`触发器；实际监听仅`10.126.126.1:18443`，运行态证据显示任务`Running`、进程属于本项目且身份正确。当前为**已部署并完成限定真实连接验证，固定出口整体验收仍未通过**；启动触发器存在不等于已完成无人登录冷启动。

15:28首次使用`infra/egress/connect-proxy.mjs`原件，历史SHA256为`7ec779a213f95f39989a90eee9ec07a9094ea76d56a4294fc5d5cee30e368408`；15:43因真实Node24 CONNECT兼容问题完成下述最小修复并只切换本项目任务，**当前运行源码SHA256为`7795a33c3ece3f5ec234977abde484e247ac6442aae98608503aff53efb7aaf3`**，远端旧文件保留为`connect-proxy.before-host-compat-20261208.mjs`。没有套用前述Linux服务/容器草案。启动入口仍为`node.exe --max-old-space-size=96 <专用目录>\connect-proxy.mjs --config <专用目录>\config.json`；具体路径以目标任务已核实的配置为准，不用这个命令另开第二份实例。配置保留`listenHost=10.126.126.1`、`listenPort=18443`、`allowedSource=10.126.126.3`、`additionalDownloadHosts=[]`；管理回显仅验证时临时开启，任务当前已设`enableManagementEcho=false`。

Windows专用Allow规则名为`Buildcare-Egress-EasyTier`，仅匹配来源`10.126.126.3`、已核实的EasyTier接口及本项目Node程序。**现场Windows防火墙各配置文件仍为关闭状态，该规则不能作为网络层隔离已生效的证据。** 本次没有启用共享主机防火墙或改变其全局策略；程序仍按实际TCP来源精确拒绝其他来源，ECS自身非业务来源的请求已被拒绝。EasyTier节点身份、路由/源地址ACL和网络层隔离仍须核验，不能仅据程序限源宣布完成。

真实验证结果：三次新建的curl CONNECT/TLS回显连接均启用证书校验并匹配`47.109.102.198`；经同一代理对企微、服务号固定API发出无凭证请求，分别取得`errcode=41004`和`41002`，企微错误响应的`from ip`也为`47.109.102.198`。这证明当时两类腾讯TLS链路及公网出口观察一致，不能证明OAuth、真实企业凭证/API权限、企业可信IP或公网地址控制台固定属性已通过。管理目标关闭后请求返回403，腾讯目标仍可连接，未批准目标也返回403。

既有`tools/p0/egress-check.mjs`在该真实环境返回失败，诊断为`ECONNRESET`；同路径curl及手工Node TLS连接正常。该差异尚未解决，不能把其他工具成功改记成原管理工具通过；保留现有文件及本地测试证据，不为此修改工具或重复本地CI。完整限定结果、证据路径及后续门槛见[真实出口验证](../testing/2026-12-08-egress-real.md)。

另一次真实P0 `configureEgress`+`fetch`停服验证在15:38的开/关/重启三个阶段均无响应，原证据`egress-no-fallback-20261208.json`保留为失败，不能凭该轮证明无回退。定点查明Node24内置代理的CONNECT authority仍为`target:443`，但其唯一`Host`省略默认443；旧`validateHeaders`要求Host必须包含`:443`，导致403。最小修复仅允许唯一Host精确等于`target`或`target:443`，CONNECT authority仍严格匹配白名单主机`:443`，其他端口/重复Host/不同主机仍拒绝；两份既有专项测试文件合计22/22通过，未扩大API/Web测试。

15:43切换后复用P0的`configureEgress`+`fetch`真实访问两类腾讯固定端点：任务停止前、重启后均HTTP200并分别返回无凭证错误`41004`/`41002`，企微响应均确认来自ECS公网IP。仅停止`NuxBuildcare-Egress`时两者都以`ECONNREFUSED`无响应，重新启动即恢复；预置`NO_PROXY='*'`仍由`configureEgress`覆盖。该**Node P0固定目标路径的停服失败关闭/无直连回退验证通过**，证据为`egress-host-compat-20261208.json`和`egress-no-fallback-patched-20261208.json`；不覆盖Java运行API、真实凭证或全部业务，也不解决独立`egress-check.mjs`的历史`ECONNRESET`。

Windows本项目回退仅停止并禁用上述独立任务，再禁用本项目规则；保留代码、配置与诊断证据，不删除文件，不操作其他服务或任务：

```powershell
Stop-ScheduledTask -TaskName 'NuxBuildcare-Egress'
Disable-ScheduledTask -TaskName 'NuxBuildcare-Egress'
Disable-NetFirewallRule -Name 'Buildcare-Egress-EasyTier'
```

执行后核对本项目监听已消失；若任务结束后仍残留进程，只根据本项目完整命令与身份逐一核实，不按`node.exe`名称批量停止进程。业务调用方保留固定代理并失败关闭，不通过清空代理配置恢复直连。静态公网/EIP/NAT控制台属性、冷启动、真实凭证业务、Java运行API无直连回退及完整网络ACL验收仍未完成；NAS、OAuth和P0总体状态不因本项部署自动转为通过。
