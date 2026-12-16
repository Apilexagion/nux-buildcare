# gczg.mmjai.cn接入与待核查状态

**17:28–17:30最新：共享窗口已获确认并实施，公网HTTPS现已通过限定实测。** 仅重启MMJ-HTTPS一次，原共享站点200/内容摘要不变；gczg合法证书、默认DNS公网IP访问、页面及匿名边界、运行静态资源通过，项目容器未变。17:33已取得用户指定的`WW_verify_gvSb6d3Q35sJdwRq.txt`原件，复用工具导入、Nginx检查/reload后，本机及`https://gczg.mmjai.cn/WW_verify_gvSb6d3Q35sJdwRq.txt`均200/16字节/与原件SHA256一致，容器原件也一致；私密路径404。可信域名/企业可信IP仍未配置，已请求用户在AgentId1000025应用后台提交`gczg.mmjai.cn`域名校验→添加47.109.102.198可信IP→授权微盘API，并回报实际结果。见[公网证据](../testing/2026-12-08-public-https-real.md)。下段16时维护窗口未获及TLS未通过仅为历史。

**2026-12-08最新覆盖下文历史：** 原Windows只读检查、内置远控及私网SSH已经助手完成，无需用户再复制脚本。受限SSH回源现为业务本机127.0.0.1:8300→ECS127.0.0.1:18300，7入口/3拒绝检查通过；共享Caddy回环候选已解析且原字节保留，待具体短维护窗口，活动配置未改，公网TLS尚未通过。企微token真实成功但应用读取60020；可信域名/IP均未配置，按HTTPS/平台原件发布→可信域名→可信IP47.109.102.198→微盘授权顺序。服务号真实接入暂缓，原任务保留。校验目录空，不能制造原件；后续继续复用既有导入工具。见[回源证据](../testing/2026-12-08-loopback-ingress.md)、[Java/企微证据](../testing/2026-12-08-java-egress-and-wecom.md)。

## 当前真实校验文件的发布步骤

校验目录为空，现有include只拒绝未导入的WW/MP路径。取得企微后台为本项目生成的`WW_verify_*.txt`原件后，使用已有位置参数CLI：`python -X utf8 -B tools/dev/domain_verification.py <原件绝对路径>`。不自造文件、不粘贴重建正文；工具不自动reload，也没有`--apply`参数。比较原件、导入副本的大小及SHA256。

导入会原子替换`.private/domain-verification/nginx.conf`，运行容器的单文件bind挂载可能仍指旧文件。因此先比较宿主include的SHA256与`docker exec nux-buildcare-p0-web-1 sha256sum /etc/nginx/snippets/domain-verification.conf`。一致则`nginx -t`成功后`nginx -s reload`；不一致则仅重建Web，必须保留两份Compose：

```powershell
docker compose --env-file .env -f infra/compose.p0.yml -f infra/compose.public.yml up -d --no-deps --force-recreate web
docker exec nux-buildcare-p0-web-1 nginx -t
```

任一步失败即停止，不重建API/MySQL。再次核容器include和`/var/lib/buildcare-domain-verification/<原文件名>`的SHA256；无需再改Caddy路由。HTTPS具备后，以正常证书校验分别获取本地15173与`https://gczg.mmjai.cn/<原文件名>`的响应原字节，禁重定向、请求`Accept-Encoding: identity`，比较原件/两端响应的大小及SHA256全部一致，确认未导入路径、私密目录和manifest仍不可公开。然后才由用户在企微后台提交可信域名，成功后添加`47.109.102.198`为企业可信IP，最后授权微盘API；文件发布不等于平台校验成功。

## 原授权与历史观察

2026-12-07用户选定该三级域名，父域mmjai.cn已有管理权限。最新用户已将A记录配置为47.109.102.198，并授权本项目最小、可回滚的公网入口/固定出口变更，已登录Workbench要求自行操作；无需再次请求相同授权。重大共享服务变更、重启及可能影响其他业务的操作仍需确认。

## 最新观察与历史快照

接管新增快照：权威 `dns1.hichina.com`、公共 `223.5.5.5`、默认解析器 A 均为 `47.109.102.198`，AAAA 未返回地址；强制该 IP 的 HTTPS 仍握手失败，22/TCP 拒绝连接。下表为 GC01 期间的历史观察，本次未复现此前 DNS 分歧，不代表手机/公网链路通过。原始命令和范围见 [恢复验证](../testing/2026-12-07-recovery.md)。

| 观察 | 结果与边界 |
|---|---|
| 用户后台配置 | 已报告A指47.109.102.198；不等于各递归/权威节点已一致 |
| 指定223.5.5.5查询 | 返回10.126.126.3，属于私网地址 |
| 本机默认DNS查询 | 返回A 47.109.102.198及AAAA `240e:39a:322:1c21:1fb2:4e65:8387:331d`，IPv6来源和实际服务未确认 |
| 直连DoH | 请求超时，不能用来确认权威记录 |
| 强制47.109.102.198的HTTPS | TLS失败，尚未证明目标证书/监听可用；没有关闭证书验证 |
| 云助手实例表（最新） | 已确认47.109.102.198对应成都Windows实例i-2vch5359jxxg1mqb9as9；精确系统版本及既有服务仍未知 |
| 远端命令 | 浏览器多次超时，没有有效执行结果，已停止云助手重试；不能把画面、命令草稿或点击当作执行完成 |
| 专用SSH | 本机密钥已生成，私钥ACL仅当前用户/SYSTEM；远端授权、指纹和SSH连接未验证 |

历史早期只读检查曾见本机DNS及dns.google返回10.126.126.3，本机该地址属于EasyTier接口et_5_fd08，正常证书验证后的HTTPS HEAD到既有nginx/1.26.3返回404。保留这一快照用于比较，不覆盖最新分歧，也不推断该nginx位于ECS。私网404、默认解析的新A或用户保存DNS，均不能单独作为公网手机回调通过证据。

早期Workbench仅显示Administrator Windows RDP、当时尚未确认实例身份的观察保留为历史；最新实例表确认优先。用户已连接远程并要求助手操作；本轮复核到Workbench标签但控制绑定超时，没有执行远端脚本或命令，且不要求用户重复相同操作。当前等待可用控制通道；恢复后由助手按[Windows只读脚本](../../tools/dev/inspect_ecs_windows.ps1)采集并仅保留脱敏结果，保留专用SSH密钥，不安装新服务，不继续云助手超时重试。

## Windows 只读检查与后续 SSH

先将本交付包中的 `tools/dev/inspect_ecs_windows.ps1` 原样复制到目标 Windows ECS 的 `C:\Temp\nux-buildcare\inspect_ecs_windows.ps1`。通过当前已可信登录的 RDP/控制台，在该服务器的 PowerShell 中执行下列命令；如普通权限只能取得部分信息，可在已有管理员会话中执行，不安装组件、不调整服务或防火墙：

```powershell
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File 'C:\Temp\nux-buildcare\inspect_ecs_windows.ps1' |
    Out-File -LiteralPath 'C:\Temp\nux-buildcare\ecs-inspection.json' -Encoding utf8
Get-Content -LiteralPath 'C:\Temp\nux-buildcare\ecs-inspection.json' -Raw
```

`-ExecutionPolicy Bypass` 只作用于这一次新进程，不永久修改执行策略。复制脚本与保存 JSON 仅写入上述专用临时目录；检查脚本本身不写文件、不联网、不安装或调整服务、防火墙、SSH 配置与密钥。它读取系统/目标服务元数据、相关及 22/80/443 监听、EasyTier 地址、有限工具版本；仅在已经运行的 `sshd` 服务与进程路径一致、路径及祖先均非重解析点时，调用该既有 `sshd.exe -T` 检查配置，并仅读取对应 Ed25519 **公钥 `.pub`**。脚本不读取私钥、Secret、应用环境变量或其他项目配置，也不输出完整服务命令行、配置全文、其他项目日志。

JSON 含当前账号/SID、路径、IP 和公钥指纹，是诊断资料；回传前可遮盖无关账号和路径中的用户目录，但请保留 Windows 版本、`sshd` 状态/`configurationStatus`、端口、目标 EasyTier 地址及 `notes`。不要追加 `.env`、密码、私钥、完整 SSH 配置或授权密钥文件。出现 `INSPECTION_PARTIAL_ERROR_DETAILS_REDACTED` 时代表部分检查失败，不能按空数组推断服务或监听不存在。

默认 `connectionContext=GLOBAL_ONLY_NOT_AUTHORIZATION_DECISION` 不证明指定账号可以登录；Windows 管理员常有单独的 `Match` 授权文件和 ACL，须在检查结果到达后按实际账号、组和现有配置继续核验。只有实际连接两端地址已确定时，才能追加 `-TargetUser`、`-ClientAddress`、`-LocalAddress`、`-LocalPort` 得到对应 `sshd -T -C` 结果；其中 `host` 暂以客户端 IP 填写，`Match Host` 仍需另验。`SSHD_T_SUCCEEDED_RUNTIME_RELOAD_UNVERIFIED` 只证明磁盘配置可解析，不能证明运行进程已经重载；默认公钥发现也不证明它正在被服务器使用。

当前不要求安装 OpenSSH、授权公钥或连接 SSH。本机专用密钥继续保留，不必重新运行准备工具。`prepare_ssh.py` 已修复为只准备本机密钥及 Windows 待验证记录，不再生成 Linux 授权脚本；如存在历史 `.private/ssh/authorize-buildcare-key.sh`，保留原文件并标记 `HISTORICAL_LINUX_NOT_APPLICABLE_DO_NOT_EXECUTE`，不得在 Windows 执行。工具仅对自己的目录/密钥设置 ACL，不能用它代替远端授权。

待真实端口、账号、现有授权文件及 ACL 核实，并通过可信控制台核验服务器实际呈现的 Ed25519 指纹后，才把核实后的公钥写入本项目专用 `.private/ssh/known_hosts`。后续连接命令形态如下，尖括号字段按真实结果填写；此模板当前尚未执行，缺少已核验的 known_hosts 时必须失败，不能关闭严格校验或自动接受新指纹：

```powershell
ssh.exe -T -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes `
    -o 'UserKnownHostsFile=F:\CODE\工程整改与售后\nux-buildcare\.private\ssh\known_hosts' `
    -i "$env:USERPROFILE\.ssh\nux-buildcare\id_ed25519" `
    -p <已核实端口> '<已核实账号>@47.109.102.198' whoami
```

`known_hosts` 的主机字段在 22 端口使用 `47.109.102.198`，其他端口使用 `[47.109.102.198]:端口`；用户密钥指纹与服务器主机密钥指纹是两类不同证据。仅凭 `ssh-keyscan` 网络输出、目录中存在 `.pub` 或本机密钥已生成，均不能认定远端身份和 SSH 已通过。专项本地验证见 [Windows/SSH 工具测试](../testing/2026-12-07-windows-ssh.md)。

## 平台中填写的准确地址

| 项目 | 值 |
|---|---|
| 公共基础地址P0_PUBLIC_BASE_URL | `https://gczg.mmjai.cn` |
| 企微工作台应用主页 | `https://gczg.mmjai.cn/p0` |
| 企微OAuth回调 | `https://gczg.mmjai.cn/api/v1/auth/wecom/callback` |
| 服务号OAuth回调 | `https://gczg.mmjai.cn/api/v1/auth/wechat/callback` |
| 企微可信域名/服务号网页授权域名 | `gczg.mmjai.cn`（按平台字段要求不带协议或路径） |
| 绑定入口 | `https://gczg.mmjai.cn/p0` 或 `https://gczg.mmjai.cn/bind`，登录后输入六位邀请码；旧 `?token=` 邀请链接已废除 |
| 会话配置 | `SESSION_COOKIE_SECURE=true`；HTTPS生产使用 `P0_ENVIRONMENT=production` |

平台要求的域名校验文件由负责人在对应后台下载后，通过本项目导入工具按原始字节保存并精确提供单文件路由，见domain-verification.md。不能套用其他项目校验文件或公开任意本机目录。域名工具23项Linux容器、15项入口隔离及44项本机整合HTTP已通过，证据见 [本轮部署](../testing/2026-12-07-public-boundary.md) 和 [入口测试](../testing/2026-12-07-ingress.md)；它们只证明本地边界，不证明平台校验或公网可达。配置工具不自动启用production/Secure，本记录不读取真实.env判断配置是否齐备。

## 网关与网络实施顺序

1. 当前先由用户在已确认的成都Windows实例执行本项目只读脚本，取得精确系统版本、网络接口、80/443监听及服务管理方式的脱敏结果。实例身份已确认，无需重复查证OS大类；浏览器无有效远端命令结果且已停止重试。专用SSH密钥保留，先不授权、不安装新服务；禁止执行Linux安装/授权脚本，不因已有草案假定远端存在nginx/Caddy。
2. 核对域名平台当前权威NS、A、AAAA和TTL，分别记录权威/递归结果及时间，解释223.5.5.5与默认DNS分歧。核实AAAA是否属于本项目受控入口，避免手机优先IPv6落到其他服务；不得先删除共享记录或反复覆盖用户已保存A。DoH超时和TLS失败按阶段分别排查，不关闭证书校验。
3. 核查47.109.102.198的实际HTTPS入口和EasyTier链路，备份相关路由/证书引用及回滚方式，保留已有业务。按真实OS选择独立站点与证书配置；现有Linux/nginx示例只有在环境被证明适用后才可转换为实施方案。证书名称、链、到期和SNI均须正常验证。
4. 实测ECS经EasyTier到宿主机后，按已授权范围启用本项目独立8300入口；只绑定10.126.126.3、限ECS来源，并核验项目入口认证。公共Compose为待启用草案，不能把文件存在当已开放。当前15173/18180仍仅localhost，DB不映射宿主机，不改既有8188/3010等服务。
5. 核对真实受控出口和EasyTier节点认证/ACL。专用CONNECT实现及本地20项测试见egress.md，远端尚未部署/验收；只限制精确目标主机/443与已校验数值IP，不检查TLS内路径/方法，也不能冒称应用层服务认证。应用固定腾讯端点、验证证书并禁重定向；production必须完整固定代理且失败关闭，禁止通用公网代理和直连降级。
6. 本轮本机整合HTTP已完成；在真实公网入口和固定出口通过后，再配置真实平台可信域名/IP及可见范围，执行Android/iOS企微/微信OAuth与微盘50MiB闭环。保留脱敏错误码、请求ID、出口证据和耗时，完成独立NAS/备份/清理语义及冷启动验收后再决定P0是否通过。

本文件记录用户已完成的DNS配置及最新只读观察；未将证书、EasyTier、防火墙、ECS站点、固定出口或真实OAuth标记为已通过。具体实施和回退由专项部署/SSH文档持续记录，不能拿Linux测试或本机预览替代远端证据。

本轮8个等权交付包中，本地安全边界、配置工具、域名校验工具、部署HTTP4项已验；SSH、公网HTTPS、固定出口、真实平台与存储设备4项未验。50%是本轮完成估计，不是整个项目或P0验收比例，原定范围不缩减，P0外部仍BLOCKED。
