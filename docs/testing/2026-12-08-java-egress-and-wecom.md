# Java出口及企微真实只读验证

2026-12-08，北京时间15:58–16:01。只验证本项目固定出口和已填写企微凭证；没有更新运行API配置、启动新Spring应用、迁移数据库、发送消息、写微盘或保存token。

## Java相同传输实现

从最终已验P5 JAR提取类及依赖，在本机JDK17.0.18用一次性ignored探针反射调用`TencentOAuthGateway.createClient(P0Settings)`。已逐字节比较运行P0与候选的`TencentOAuthGateway`、`P0Settings`及三个嵌套record，五类一致；运行JAR仍为`c715ac09daa3482d5f62b4e82c1a407d98f0bc25c42a837faa5df17e0092b829`，候选为`2e3dc72fb8a9332ace4592611103b95f1ea8d09a67bdc94ed60f839c82b78b0e`。

探针显式传入production、HTTPS项目域名、`10.126.126.1:18443`及空凭证。保留正常证书/主机校验、禁止重定向，注入`NO_PROXY=*`和Java两类`nonProxyHosts=*`后仍只选择专用HTTP代理。

| 阶段 | qyapi.weixin.qq.com | api.weixin.qq.com |
| --- | --- | --- |
| 独立出口运行 | TLS/HTTP200，41004，响应含预期ECS出口IP | TLS/HTTP200，41002 |
| 仅停NuxBuildcare-Egress | 无响应，HttpConnectTimeoutException，根ConnectException | 同左 |
| finally恢复本任务后 | TLS/HTTP200，41004，预期出口匹配 | TLS/HTTP200，41002 |

停任务时先核项目任务动作及代码SHA256，确认18443监听消失；恢复后任务Running、监听恢复。没有停止其他任务/进程。原始负向runner只接受精确`ConnectException`，故记录`passed=false`；实际JDK以`HttpConnectTimeoutException`包装连接错误。保留原始结果，不伪改全绿；另有复核文件明确两目标无响应、代理唯一、根连接错误及前后恢复条件均满足。未为此重跑全量测试。

证据目录`.runtime/p0-real-access/java-egress/`：`source-evidence.json`、`positive-20261208T075812252754Z.json`、`blocked-20261208T075955399128Z.json`、`restored-20261208T080128801131Z.json`、`reviewed-real-verification-20261208.json`。其中源类/提取文件/探针及每份原证据均绑定SHA256。

**结论仅为相同Java传输实现的真实代理连接及停服失败关闭通过。运行API仍未配置该代理，OAuth、真实业务凭证调用和无人值守固定出口整体验收仍未通过。**

## 企微真实凭证

仅检查本项目`.env`字段有无，未打印值。发现CorpID、AgentId及Secret已填，AgentId匹配1000025；初始超管UserID仍未填，服务号/微盘参数/NAS仍空。使用既有Node `configureEgress`，仅向固定腾讯TLS端点发出真实只读请求；凭证通过父进程内存环境传入，不出现在命令行、输出或证据，token不落盘。

- `gettoken`：HTTP200、errcode0，取得token、有效期7200秒。
- `agent/get`：HTTP200、errcode60020。应用配置读取被企业可信IP门槛拒绝，不能推断应用可见范围、可信域名或主页配置状态。
- 用户明确：尚未配置企业可信IP；平台要求先可信域名/接收消息URL，当前无法操作后台。后续按HTTPS/校验文件→可信域名→添加47.109.102.198→微盘API授权顺序。服务号AppSecret暂缺，真实接入暂缓，原功能任务保留。

原始脱敏结果`.runtime/p0-real-access/wecom-readonly-1796716888800.json`；未记录errmsg/响应全文。token成功不等于可信IP、员工免登、超管身份或微盘授权成功。不重复索取已填写凭证，SpaceID/FolderID/下载域名待API授权后优先自行读取，不借其他项目账号。

## ECS地址元数据

通过已核验SSH在目标ECS读取固定元数据项，instance-id匹配；`eipv4`返回47.109.102.198，`public-ipv4`404。证据`ecs-public-metadata-20261208.json`。这补充EIP地址观察，不代表已核云控制面绑定/付费/生命周期、冷启动和路由ACL，也不变更任何云配置。
