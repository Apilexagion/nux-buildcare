# 2026-12-08 受限 SSH 回环入口实测

截至北京时间 16:15，用户确认的单条反向 SSH 回源已实施，真实入口边界和转发限制通过；**共享 Caddy 候选尚未生效，公网 HTTPS、平台授权及 P0 整体验收仍未通过**。本轮只重建本项目 Web 并重启本项目刚启用的 sshd，没有重启 EasyTier、共享 Caddy、Docker 或主机，没有部署 P1–P5。

## 实施与实际运行

两端 Windows 防火墙均关闭，新增 Allow 不能提供网络层限源。为避免开放业务主机 EasyTier 8300 或修改共享网络策略，按用户新增明确确认，采用以下链路：

```text
待生效的 ECS Caddy
  → ECS 127.0.0.1:18300
  → 受限反向 SSH
  → 业务主机 127.0.0.1:8300
  → 本项目专用 nginx HTTPS 入口
```

- 16:04 仅重建项目 Web，新容器 ID 为 `0417d7f52433`；原本地 `127.0.0.1:15173` 保留，专用入口只映射 `127.0.0.1:8300`，继续使用已有私密入口头、Host 检查及 HTTPS 转发语义，未覆盖运行 dist。
- API `557c4b1e5889`、MySQL `9555d6b2b694` 未变；未迁移数据库、未切换 API。Compose 因顶级声明自动创建了空 `file-data` 卷，但当前 API 无该卷挂载，本次未向其写入文件；不能把空卷创建记成业务文件迁移或持久化完成。
- 复用原客户端密钥及独立 known_hosts，严格主机校验。sshd 仍只监听 `10.126.126.1:22`、保持 Manual，来源仍限定业务主机 `10.126.126.3`，仍仅公钥登录指定管理员并禁止密码。
- 有效配置为 `AllowTcpForwarding remote`、`GatewayPorts no`、`PermitListen 127.0.0.1:18300`、`PermitOpen none`、`AllowStreamLocalForwarding no`；agent/X11/tun 限制保留。原公钥仅替换相应禁止转发选项为单端口 `permitlisten`，其他来源及限制选项不变。
- 最终 SSH 候选 SHA256 为 `49bccbad798812f06515e9c68753b30313dd07387e44622812e55e50c93d9639`；应用返回 0，重启后真实严格校验登录通过。应用和回滚辅助任务已禁用并保留，不会继续执行。
- 本机隧道进程 PID `46412`，远端监听只为 `127.0.0.1:18300`，客户端目标固定为 `127.0.0.1:8300`。启动使用 `-N`、`ExitOnForwardFailure=yes` 及有限保活；当前是单次后台进程，未注册无人值守启动。

## 真实验证

本机专用入口及 ECS 经反向 SSH 的回源各执行同一组 7 项边界，最终均通过：

| 检查 | 最终真实结果 |
| --- | --- |
| 缺少入口认证头 | 404 |
| 错误 Host | 连接关闭，没有 HTTP 响应 |
| 正确认证头及 Host 的页面 | 200 |
| 最小登录能力接口 | 200 |
| 详细诊断匿名请求 | 401 |
| 公网入口健康路径 | 404 |
| 源码路径 | 404 |

入口令牌仅从受控文件读取并在请求内使用，证据不保存其正文。ECS 侧 JSON 的错误 Host 状态 `0` 表示预期的无 HTTP 响应，不能解释为 HTTP 成功。

另有 3 项真实负向验证通过：

| 检查 | 结果及含义 |
| --- | --- |
| 未批准的 remote 监听 | SSH 返回 255，转发请求被拒绝 |
| local forwarding 数据通道 | 本地临时监听可以创建，但实际 SSH 转发通道被拒绝；不能写成未产生本地监听 |
| ECS EasyTier 地址的 18300 | TCP 不可达，与仅回环监听一致 |

ECS 对业务主机 EasyTier `10.126.126.3:8300` 也不可达。实测期间共享 Caddy 一直为 PID `9608`，配置原字节未变。

**断隧道失败关闭尚未验证。** 用于停止单个隧道进程的 `Stop-Process` 命令被自动审批策略拒绝，整条命令未执行，没有取得断链或恢复证据。不得将固定出口此前的停服验证或入口正常运行推导为隧道断链通过。

## 共享 Caddy 候选与未完成项

两份配置均 `caddy adapt` 返回 0。候选完整保留原配置 6435 字节前缀，仅追加本项目站点，路由数由 1 变为 2；绑定仍为 `172.18.41.198:443`，admin 仍关闭，上游为 `127.0.0.1:18300`，保留原入口私密头。

| 文件 | SHA256 |
| --- | --- |
| 活动 `D:\MMJ_INGRESS\https\config\Caddyfile` 及受控原字节备份 | `8d9bc44891cffa9a7927c07e4646515dcd86a4abd8fef63d24f330f2ce9c4abc` |
| `C:\ProgramData\nux-buildcare\ingress\Caddyfile.gczg-loopback.candidate` | `97b2d4b6ae2ecb49e9f5f3c854b32cd227a03a16cb34853b716928cbcf7a4005` |

现有共享站点正常证书验证请求为 200，本项目公网 TLS 握手仍失败。尚未写活动配置或重启 `MMJ-HTTPS`，正在申请约 1–2 分钟共享网关窗口；正常和回退重启均可能短暂中断已有 HTTPS 连接。执行前须复核活动 hash、现有站点和项目回源；配置漂移即停止，不能覆盖其他会话修改。

16:32已通过既有SSH/SCP将生效脚本放入ECS项目专用目录，远端PowerShell解析0错误，SHA256为`37783519d65d6ce2fc6e6fc6006ba9eddea67d1a511f0d7c699833fa6500b2aa`。脚本仅准备、未执行，未注册回退任务，活动hash及PID9608仍未变。独立复核后补充了实际写入前的hash/ACL/PID/服务漂移复核；方案明确全部公网验证通过、定时回退至少剩30秒才可禁用回退并复核后写成功标记，时间不足则接受回退。准备证据为`caddy-activation-staged-r2-20261208.json`；首版准备证据保留。本项只代表部署准备及语法验证，不代表公网或回退实测通过。

平台真实域名校验原件未取得，不能虚构文件；企业可信域名/可信 IP、真实凭证业务、微盘与 NAS 均不因本项回源通过而转为完成。隧道冷启动、无人登录运行、断网恢复和持续性仍待验。`PermitListen` 只限制服务端监听，客户端回源目标由受控启动参数及端到端验证保证，不能宣称服务端强制限定该目标。

## 证据与回退

原始脱敏证据位于 ignored `.runtime/p0-real-access/`：

- `loopback-local-ingress-20261208.json`、`loopback-ecs-origin-20261208.json`：两端最终 7 项入口边界。
- `loopback-ssh-activated-20261208.json`、`loopback-ssh-apply-20261208.json`、`loopback-tunnel-ssh-final-candidate-20261208.json`：最终候选、应用及有效配置。
- `ssh-loopback-process-20261208.json`、`loopback-negative-forwarding-20261208.json`：单次隧道及 3 项负向检查。
- `caddy-activation-preflight-20261208.json`、`caddy-route-preflight-20261208.json`：共享服务及候选路由；实施/窗口边界见同目录两份 proposal。

初次 `GetResponse` 异常包装错误产生的 `loopback-ecs-origin-incomplete-20261208.json` 和最初候选适配被原生 stderr 打断的 `loopback-tunnel-candidates-incomplete-20261208.json` 均保留，不作为通过证据。候选文件中 `activated=false` 是生成时状态，最终 SSH 运行状态以 activated 证据为准；Caddy 则确实尚未生效。

回退只针对本项目：终止唯一已核实隧道；从应用前备份还原 sshd 配置/公钥选项，语法及有效配置校验后仅重启 sshd；只重建项目 Web 恢复原 `compose.p0.yml`。停止隧道仍须满足工具审批限制，不绕过此前拒绝。保留运行 dist、空卷、备份和全部业务数据，不删卷、不改 API/MySQL。当前 Caddy 未改变，无需回退共享网关；后续若获窗口并启用，按独立 proposal 核候选 hash 后恢复原字节/ACL，再只重启同一共享服务，遇漂移不覆盖。

## 方案依据及边界

EasyTier 2.6.4 官方实现支持按 IP、端口及身份组处理数据包，并可通过精确 ACL 补丁热更新；但现场 ECS 没有已核实的管理 RPC 入口，未为此开放共享控制端口、读取完整共享网络配置或改变网络凭证。[官方 ACL 定义](https://github.com/EasyTier/EasyTier/blob/v2.6.4/easytier/src/proto/acl.proto)、[精确补丁及热更新实现](https://github.com/EasyTier/EasyTier/blob/v2.6.4/easytier/src/instance/instance.rs)

回环 SSH 是本次获确认的替代路径，不是 EasyTier 节点 ACL 验收通过。OpenSSH 的 remote forwarding、回环绑定及 `PermitListen` 限制含义以官方说明为依据，实际兼容性另由本轮目标 Windows 的有效配置及正负向连接验证确认。[OpenSSH 官方配置说明](https://github.com/openssh/openssh-portable/blob/master/sshd_config.5)
