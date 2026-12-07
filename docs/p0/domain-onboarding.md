# gczg.mmjai.cn接入草案（尚未应用）

2026-12-07用户选定该三级域名，父域mmjai.cn已有管理权限；尚未保存本项目域名/网关配置。

只读实测：本机DNS及dns.google公共解析均返回10.126.126.3；本机该地址属于EasyTier接口et_5_fd08。HTTPS HEAD通过正常证书验证后返回既有nginx/1.26.3的404，未绕过证书验证。可能是已有泛域名/内网解析与默认虚拟主机，本次未读其配置、未添加记录或修改网关。此结果不表示手机公网可访问；私网A记录不能作为公网手机回调验收。

## 平台中填写的准确地址

| 项目 | 值 |
|---|---|
| 公共基础地址P0_PUBLIC_BASE_URL | `https://gczg.mmjai.cn` |
| 企微工作台应用主页 | `https://gczg.mmjai.cn/p0` |
| 企微OAuth回调 | `https://gczg.mmjai.cn/api/v1/auth/wecom/callback` |
| 服务号OAuth回调 | `https://gczg.mmjai.cn/api/v1/auth/wechat/callback` |
| 企微可信域名/服务号网页授权域名 | `gczg.mmjai.cn`（按平台字段要求不带协议或路径） |
| 绑定入口 | `https://gczg.mmjai.cn/bind?token=<单次邀请>`；核验码独立交付 |
| 会话配置 | `SESSION_COOKIE_SECURE=true`；HTTPS生产使用 `P0_ENVIRONMENT=production` |

平台要求的域名校验文件由你在对应后台下载后放入本项目受控目录，核对文件名与内容，再在该虚拟主机精确提供静态文件。不能套用其他项目校验文件或公开任意本机目录。本机.env尚未启用上述公共地址，避免配置状态被误认为已开放。

## 网关与网络实施顺序

1. 你确认域名解析要供手机公网使用，并授权为本项目新增独立虚拟主机/证书。先备份既有网关配置，保留80/443现有业务路由。
2. 核对真实ECS公网地址（计划47.109.102.198目前未核验）及EasyTier链路。将本项目公网A记录指向核实的HTTPS入口，不能盲目把计划IP写入DNS。
3. 实测ECS经EasyTier可到宿主机。经批准后新增只绑定EasyTier地址的本项目8300入口，源仅允许ECS；当前15173/18180仍仅localhost，DB不开放端口。不修改既有8188/3010等服务。
4. ECS新增独立server_name gczg.mmjai.cn，TLS证书挂载/续期由现有证书体系管理；代理仅到经验证的10.126.126.3:8300。草案见infra/nginx/gateway.p0.conf.example，所有TODO填实测值后nginx -t再由你确认启用。
5. 可信IP使用真实受控出口。ECS入站反代不等于固定出站；应用与微盘工具的可选CONNECT参数只提供传输能力，尚无已配置代理。CONNECT只能限制目标主机/端口，TLS内路径/方法需应用固定端点或专用API网关执行，不能宣称普通CONNECT已实现全路径白名单/服务认证。需要在真实网关设计中补齐并实测，禁止公网通用代理。
6. 平台可信域名/IP及可见范围配置后，执行双手机OAuth与50MiB闭环，记录真实错误码、请求ID、出口IP及耗时，再决定P0是否通过。

本文件是可审查草案，未执行DNS、证书、EasyTier、防火墙或既有网关变更。
