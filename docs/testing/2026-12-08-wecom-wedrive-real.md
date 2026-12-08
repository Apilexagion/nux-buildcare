# 企业微信、微盘与P0运行配置真实联调

2026-12-08，北京时间17:41起。用户确认可信域名已保存、企业可信IP已新增47.109.102.198、微盘可调用应用已授权；随后确认已在本机填写准确初始超管UserID。不重复获取CorpID、Secret或密钥。**P0整体仍BLOCKED，P1–P5未部署，服务号真实接入继续暂缓。**

## 平台权限及真实微盘小文件

- 17:41复用原只读脚本，经既有固定代理gettoken和agent/get均HTTP200/errcode0，AgentId匹配1000025；应用可见范围返回4个部门。原60020拒绝解除。接口旧redirect_domain/home_url字段为空，不能据此否定用户已保存可信域名；手机OAuth仍待实测。
- 17:55首次成功创建独立应用验证空间“工程整改与售后-P0验证-20261208”，只传space_name/space_sub_type:0；创建、space_info、根file_list均HTTP200/errcode0。不新增成员/部门授权。写前fsync恢复journal，SpaceID/root ID只保存在本机private，并自动写入本项目.env。先前一次本地目录缺失失败发生在空间写调用之前，未创建重复空间。
- 17:58上传独立56字节测试文件，file_upload/file_download均HTTP200/errcode0；只提取返回URL的hostname，未保存URL或Cookie。返回主机szfront.wxwork.qq.com，经ECS正常证书/主机校验通过，证书CN为*.wxwork.qq.com、腾讯主体，有效至2027-06-01。
- 出口只增加上述精确下载主机，保持指定来源、私网监听、管理echo关闭及全部其余限额。写前核原hash、备份，保持原ACL；仅重启NuxBuildcare-Egress，Caddy PID10068不变。新配置hash为1f222b30…4e96，原配置hash749fb378…5564。
- 18:08复用同一小文件真实Cookie下载回读：56字节，SHA256 `d507a3d65c7ce335cf7a00e14961d408fbf1197390518e61a837460902617372` 一致，文件保留。没有删除、回收站或配额释放操作；100GB企业容量不改变10GB项目逻辑配额。

原始脱敏证据：`.runtime/p0-real-access/wecom-readonly-1796722888735.json`、`wedrive-space-result-1796723752109.json`、`wedrive-download-host-1796723884439.json`、`wedrive-download-host-1796724504890.json`、`egress-download-preflight-20261208.json`及`egress-download-applied-r2-20261208.json`。空间恢复记录仅`.private/wedrive/p0-space-20261208.json`。首轮命令传输失败后改用标准输入脚本通道成功；Connection:close实验在token阶段失败、未写远端。失败原件保留，没有据此伪报成功。

## 当前P0 API真实配置生效

18:10先用既有backup.py生成本项目备份`backups/20261208T101024Z`，SQL9100字节、SHA256 `05ea8cc643a2ad7fc4abbdd0b3b00460a071380938604f7a94836b4d5ee2a472`，不是独立介质恢复验收。另将原.env及api.env保存到仅当前用户/SYSTEM可访问的`.private/p0-oauth-before-20261208`。

18:14只重建本项目API，复用原P0镜像ID `7bc3e25a6ef339de9bab172db2553f6eff62d880fbfb93ff1b3b45bb9ffca55e`，JAR仍`c715ac09…b829`；新容器`e8ee772f4f72`。启用production、https://gczg.mmjai.cn、Secure Cookie、已有真实企微配置及10.126.126.1:18443固定代理；显式关闭Flyway、微盘业务worker、NAS/通知/清理。没有构建候选、迁移数据库或新增文件卷。运行schema仍V1/V2。

当前源码Compose已有P3文件卷，故使用明确P0覆盖层清空API卷并固定原镜像；可复用配置已保存`infra/compose.p0-real-auth.yml`，不能直接用当前基础Compose重建旧API。先核镜像tag到上述image ID，运行时必须合并public覆盖层且禁止build。API健康通过后仅Nginx检查/reload，以更新upstream解析；Web、MySQL及其他容器ID/镜像/运行状态前后相同。

18:16定向公网检查：

- capabilities显示wecom=true/wechat=false；授权入口HTTP200，AppID/AgentId/snsapi_base/精确HTTPS回调正确。
- 会话Cookie的Secure、HttpOnly、SameSite=Lax均通过；会话值、state及授权查询串不保存。
- 仅一次独立会话的故意无效code测试：运行Java经固定出口取得真实token，诊断APP_TOKEN/RESPONSE_RECEIVED/HTTP200/errcode0；随后身份接口HTTP200/40029被安全转换为502 OAUTH_UPSTREAM_FAILED。**这是传输与拒绝路径验证，不是真实员工登录。**
- 匿名详细诊断401、.env404。只读聚合核查当时人员/身份/初始超管事件均为0，未模拟或预填员工身份。

证据：`.runtime/p0-real-access/p0-oauth-before-20261208.json`、`p0-oauth-prepared-20261208.json`、`p0-oauth-activation-20261208.json`、`oauth-public-real-20261208.json`。持久P0覆盖层经真实Compose合并的8项检查通过，见`p0-real-auth-overlay-validation-20261208.json`；只读取合并结果，不把含凭证的完整config写日志。原HTTP44项是此前配置的历史范围；本次配置变化只沿用未变代码证据，新增真实授权/会话检查独立记录。

18:30按官方设置应用接口，仅在最新读取确认home_url为空后，给本项目AgentId1000025设置`https://gczg.mmjai.cn/p0`。请求只有agentid/home_url；随后agent/get回读主页准确，除home_url外的全部返回字段逐项相同，redirect_domain未改。原空主页记录存于受限private，脱敏结果`agent-home-real-20261208.json`；官方主接口文档90228原件缓存到同目录official-wecom。未修改可见范围或发送任何消息。

## 50MiB与NAS边界

50MiB首次现有工具运行失败，原报告`wedrive-50mib-real-20261208.json`保留。恢复journal没有upload_complete/fileid；只读根列表未发现该精确文件名的完成文件。随后只增加脱敏传输观察：每片约7.2–7.7秒，前24片HTTP200，第25片在整体180747ms时UND_ERR_SOCKET。请求均未超过各自20秒期限，与出口180000ms连接总时限相符。两次未完成journal及根目录核查保留，不自动重传同名文件、不声称清除了未完成分块。

仅将本项目出口`tunnelTimeoutMs`从180000调为代码原先已允许的300000；请求20秒、下载180秒、空闲30秒、流量/速率/连接数和精确主机全部不变，未改客户端/代理源码。先核活动hash、保存原配置及ACL，只重启NuxBuildcare-Egress，Caddy PID10068保持。新hash `32b4f6ddc39d7e58c666b28a348c08503ac1889c60fdf469c1e19bfd7eb099f4`；远端回退原件`C:\ProgramData\nux-buildcare\egress\config.before-50mib-timeout-20261208.json`，摘要仍`1f222b30…4e96`。独立项目配置变更未涉及共享Caddy或其他业务。

18:23–18:28复用原50MiB文件及原wedriveProbe，仅保留脱敏阶段观测，再用新随机测试名：**25片上传、finish、file_download及真实Cookie完整下载全部通过**。上传完成约184.049秒，下载约137秒，总321695ms；源与回读均52,428,800字节、SHA256 `090a7283b2113087512f73847003a40be801d08da89659d968a1cbbed5ffba35`。远端文件指纹`fdbc6ab703c94b9e`，成功fileid仅存私有journal，测试文件保留。

证据：`.runtime/p0-real-access/wedrive-50mib-observed-r2-trace-20261208.jsonl`、`wedrive-50mib-observed-r2-real-20261208.json`、`egress-50mib-timeout-applied-20261208.json`、`wedrive-50mib-bounded300-trace-20261208.jsonl`、`wedrive-50mib-bounded300-real-20261208.json`。这是随机二进制工具的真实大小/分块/完整性验证，H5业务图片处理/显示、权限、正式提交及NAS归档另验；不代替员工或整个整改闭环。

NAS地址从既有配置文档恢复为10.126.126.2：本机TCP445及5001可达，2049未连通；没有现有匹配SMB映射。net view只读共享发现返回系统错误1702/The binding handle is invalid，未修改本机网络服务、挂载或写NAS。`.runtime/p0-real-access/nas-reachability-20261208.json`仅证明端口可达，目录、专用身份、真实归档和独立备份仍未验。已请求最少量共享定位信息，未索取密码到聊天。

已请用户用指定超管的手机企微打开公网/p0完成真实登录并报告系统/结果；不代替真机、不索取OAuth code/Cookie。后续仍需Android/iOS、NAS真实归档/断网补偿/历史回读、备份恢复、网络固定性及无人值守验收；自动清理保持关闭。已有e64854bc完整包及P5测试沿用，未重跑无关CI、重打包、push或部署P1–P5。
