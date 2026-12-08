# 2026-12-08 真实接入恢复

本次优先解除 P0 外部阻塞，再按实际联调结果完善业务；不扩大运维工具、不重复已验 CI、不重新生成已独立核验的 `buildcare-p0-local-e64854bc.zip`。P1–P5 已实现及本地验证的范围继续有效，均未部署。Git 起点 `4364556`，工作区起点干净；没有发现本项目遗留构建或检查命令。

## 现场结果

| 检查 | 实际结果与边界 |
| --- | --- |
| 本地运行 | 旧 P0 的 API `557c4b1e5889`、Web `17cbef27c53b`、MySQL `9555d6b2b694` 仍运行，MySQL healthy；未切换、重建或迁移 |
| 网络采样 | `2026-12-08T02:51:18Z`，A 为 `47.109.102.198`；强制该 IP、域名 SNI 和正常证书校验时 TLS 握手失败；本地健康 HTTP 200/UP |
| Workbench | 目标 URL 对应成都实例 `i-2vch5359jxxg1mqb9as9`，曾取得 Windows 文件管理器截图；AX/DOM 读取超时。用户再次要求自行执行后，绑定也在 30 秒超时并重置；未输入远端命令 |
| 原生窗口 | 没有独立可控 RDP 窗口。承载内嵌会话的窗口截图报 `FrameArrived timed out`。Chrome 备用路径在恢复最小化窗口时被工具自动终止：无法可靠确定当前浏览器 URL 以执行策略检查；按要求停止 UI 操作 |
| 管理网络 | 对该 ECS 的单次定点 TCP 检查：22 被拒绝（10061），5985/5986 超时；没有认证尝试。这不证明其他端口或私网管理通道不存在 |
| 其他管理工具 | 当前工具目录无阿里云/SSH/WinRM 连接器，本机未发现 aliyun/plink 命令。现有 ssh/scp 可用，但项目尚无已核验主机身份及可达连接；未读取其他云账号或凭证 |

网络原始证据仅在 ignored `.runtime/p0-real-access/network-4bbacc322a6747a0b44c5c06b30383fa.json`。浏览器/原生错误来自本轮工具返回，不是 ECS 脚本输出；没有远端 JSON，不推断远端精确系统、sshd、网关或 EasyTier 状态。未安装服务、改防火墙、复制脚本到 ECS 或执行远端命令。

## 本机配置缺项

仅核对本项目文件的键是否配置及同步是否相同，没有输出值、修改配置或读取其他项目凭证。企微四键、服务号两键、微盘空间/目录/下载白名单、NAS 根路径及公网基础 URL 均空；出口主机空、端口为禁用值 `0`。独立微盘 Secret 也为空，可回退的企微 Secret 目前同样未配置。AgentId `1000025` 只是用户已确认信息，尚未写入当前 `.env`。

`.private/api.env` 仍为旧 P0 的 19 键，与当前映射中对应键无差异、无未知键；当前白名单共 45 键，新增 26 键未同步。未运行 `prepare_env.py`，不为了同步新版本配置而改变运行 P0。production/Secure Cookie/微盘未开启，归档及清理按默认关闭；正式 NAS 身份/挂载和独立 runtime 数据库账号未配置。已修正 `docs/p0/local-credentials.md` 中 API 不接收独立微盘 Secret 的过时说明。

## 下一步与操作边界

用户已再次明确授权复制现有检查脚本、打开管理员 PowerShell、执行并取得 JSON；缺的不是授权，而是实际可用的控制通道。当前所有已尝试通道均未取得远端执行能力，不继续循环相同失败，也不把更新桌面版建议写成已经证实的修复。

当前最小人工解阻是通过已登录的 ECS 会话，将现有 `tools/dev/inspect_ecs_windows.ps1` 原样放到 `C:\Temp\nux-buildcare\inspect_ecs_windows.ps1`，在 **ECS** 管理员 PowerShell 执行：

```powershell
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File 'C:\Temp\nux-buildcare\inspect_ecs_windows.ps1'
```

回传 JSON 可遮盖账户 name/sid，保留 windows、sshd、gateways、listeners、easyTierAddresses、notes；不回传密码/私钥。脚本不修改服务、防火墙或配置。尚未收到该结果，不标记此项完成。

收到现场结果后复用专用 ED25519 密钥，先核现有 sshd、实际端口/账号规则及可信主机指纹，再连接；依据既有 80/443 和 EasyTier 现况实施最小项目路由/固定出口，不套用 Linux/systemd 模板、不抢占共享监听。HTTPS 与固定出口分别验收。凭证由用户在本机现有隐藏输入工具配置，不能发聊天。

旧 P0 只可验证真实 OAuth、会话及独立微盘/NAS 探测；项目访问、业务照片和整改闭环须随后按既有受控迁移方案部署已验 P5 候选。NAS worker 须满足真实 Linux 网络挂载及身份门槛，P0 本地/UNC 探测不能替代。自动清理始终关闭；真实门槛未通过不正式上线。

本轮仅文档变更，进行差异及敏感内容检查；不重跑未变应用 CI、不打新包、不 push、不部署。
