# NAS 部署前置核查与中文共享名修复

2026-12-09 21:36（北京时间）。本次沿用既有微盘50MiB→Windows会话→NAS字节回读成功证据，不重复上传或归档。未改NAS、运行配置、数据库、入口或容器生命周期。

## 新取得的实际证据

- 业务主机显卡包含RTX 2080 Ti，EasyTier本机地址为10.126.126.3；Docker报告Linux引擎、Docker Desktop (containerized)、overlayfs。只读取这些项目部署相关信息。
- 运行API的实际非root身份为UID/GID 999。当前容器内核文件系统列表未出现已注册cifs/nfs，但docker-desktop内核配置为CONFIG_CIFS=m、CONFIG_NFS_FS=m、CONFIG_NFS_V4=m，内核6.18.58.1-microsoft-standard-WSL2。模块可用不等于已加载或挂载成功；没有执行modprobe或mount。
- 从现有API容器执行一次有5秒上限的TCP连接，NAS 10.126.126.2:445可达。该探针不认证、不读取共享或更改文件，只证明该容器网络到SMB端口可通。
- Windows指定项目目录存在且无ReparsePoint。仅过滤目标服务器/共享的Get-SmbConnection查询被Windows System Error 5拒绝，没有获得可用会话身份/协议信息；没有查询凭据库、读取密码、提升权限或尝试其他账户。不能据此断言没有现有SMB会话，也不能把当前Windows访问等同Linux worker身份。
- 只读检查Debian中无mount.cifs/mount.nfs命令路径返回；未安装软件、修改该发行版、切换Docker引擎或动其他项目挂载。

## 直接影响真实目录的代码缺陷与修复

公司共享名为“10 工程部”。LinuxNasMountProbe原本已经把mountinfo的八进制空格解码，但ArchiveWorkerSettings会拒绝来源中所有ASCII空格，导致真实来源//10.126.126.2/10 工程部在挂载身份核对之前即失败。

现仅允许共享/导出路径内部的空格，保留精确字符串匹配；主机部分仍拒绝空白，来源仍拒绝控制字符、反斜线、前后空白和超长值。配置只参与身份比对，不用它拼接或执行shell命令。worker与API历史读取共用修复，挂载类型、来源、挂载点、固定identity、POSIX/NOFOLLOW、原子rename、摘要校验和清理禁止条件不变。

定向验证在新的隔离源码副本.runtime/p0-nas-20261209/api-source执行，复用既有精确Maven镜像/缓存、network none，不读取.env、不访问真实数据库或NAS。实际Maven参数为mvn -o -B -ntp -Dtest=ArchiveWorkerSettingsTest,LinuxNasMountProbeTest,NasArchiveRuntimeTest,NasArchiveStoreTest test。

结果53项通过、失败/错误/跳过均0：配置13、挂载解析7、布局8、归档存储25。新增用例把中文含空格共享/导出源与真实格式mountinfo解码结果关联，并覆盖控制字符和主机空白拒绝。日志.runtime/p0-nas-20261209/source-tests.log；临时测试容器自动移除。该结果不等于真实SMB认证、挂载、POSIX语义或无人值守验收。

## 尚未通过的部署条件

21:47后续只读检查：当前项目MySQL仅V1–V2迁移，buildcare_archive账号数量0；服务证书为MySQL自动生成CN，无subjectAltName，require_secure_transport=OFF。此为现状，不是批准修改；不能用该证书/DNS不匹配的连接宣称worker VERIFY_IDENTITY通过。后续受控迁移与独立账号/可信TLS证书准备必须纳入本项目升级窗口，不能改全局安全策略或为通过连接降低校验。

已复用既有私密目录创建函数，在本机.private/nas-access-20261209/smb.credentials创建三行空模板（username/password/domain），当前用户与SYSTEM独占ACL，Git忽略；未从现有系统读取密码、未把凭据传入容器或发到聊天。已异步请求用户准备仅指定项目子树读写的NAS专用账号并在本机填写；若用户有已登录NAS管理会话，优先自行操作。该请求和照片诊断请求均保持待回复，不重复催同一已通过项目。

需要本项目专用NAS服务身份、仅指定子目录权限，以及Docker引擎可见的真实CIFS/NFS挂载；不读取或复用当前Windows会话密码，不挂载整共享后允许本项目遍历其他目录。挂载方案须验证当前SMB是否支持worker需要的NOFOLLOW/SecureDirectoryStream、文件锁、落盘、同目录原子rename和断线恢复，不能靠强行放松配置绕过。

来源含空格的修复仅在源码/本地定向测试通过，未部署；P0 API JAR仍为0cab0177…8708，手机会话保持。旧e648完整包仍固定旧源码，不覆盖、不冒称含本修复。P0仍BLOCKED，P1–P5后端/数据库未部署；服务号暂缓、自动清理关闭。Android相册显示及确认提示继续等待既有异步问题的真机反馈，不重复索取已通过返回键结果。
