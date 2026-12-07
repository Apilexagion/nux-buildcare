# P1–P5受控迁移及账号切换

2026-12-08：此流程已准备，**当前未执行原库迁移或P1–P5切换**。P0真实门槛未通过前不执行正式业务切换。本地独立MySQL探针不等于生产验收。本文随当前候选更新；恢复历史包时使用对应包内的迁移/授权说明，不能混用当前授权SQL。

原运行MySQL 8.4.9保持`log_bin=1`、`log_bin_trust_function_creators=0`；V3含审计/版本触发器，V4增加项目，V5–V7增加文件、整改/隐蔽、事务事件/待办/Outbox，V8/V9增加售后及超管留档，V10–V12增加归档对象/回执、通知投递及人工重试不可变历史，当前共41表/45触发器。普通旧应用账号直接迁移会失败。采用[ADR0003](adr/0003-separate-database-migration.md)的受控入口，不改全局trust，不授API DDL/TRIGGER或审计改删权。

## 先核对与备份

核对切换窗口、真实接入门槛、当前数据及项目资源名称；先完成本项目受控备份和新库恢复验证，保存schema历史、原镜像ID、可信候选摘要及私密配置回滚副本。只暂停本项目新写入，不能停止共享Docker、MySQL或其他业务。DDL不保证整批回滚，失败须检查Flyway历史及实际对象，不能clean、改历史或覆盖原库。

原`MYSQL_PASSWORD`继续用于MySQL初始化及受控备份，不能替换为运行账号密码。`API_MYSQL_USERNAME`与`API_MYSQL_PASSWORD`只覆盖API配置；production必须`SPRING_FLYWAY_ENABLED=false`，并满足HTTPS、Secure Cookie与固定出口全部条件。

## 准备候选和私密文件

以下命令从**已独立验包并新解压的P5交付目录**执行，该包规范target路径含同次CI已验JAR。开发工作区target仍是旧P4，不能直接在该工作区执行候选构建；也不能覆盖旧产物来假定来源一致。先比对包清单与JAR摘要，再构建独立候选镜像，不替换运行容器：

```powershell
docker build -f infra/Dockerfile.api-local -t nux-buildcare-p5-api:candidate .
if ($LASTEXITCODE -ne 0) { throw '候选构建失败' }
$migration = python -X utf8 -B tools/dev/prepare_database_access.py --kind migration | ConvertFrom-Json
if ($LASTEXITCODE -ne 0 -or $migration.executed -ne $false) { throw '迁移文件准备失败' }
$runtime = python -X utf8 -B tools/dev/prepare_database_access.py --kind runtime | ConvertFrom-Json
if ($LASTEXITCODE -ne 0 -or $runtime.executed -ne $false) { throw '运行账号文件准备失败' }
```

准备工具只向`.private/db-access/<新唯一目录>`写文件，先设置当前用户/SYSTEM独占ACL；不执行SQL、不改原配置或服务，输出只有路径与`executed:false`。migration.env只含六个MYSQL连接键；runtime.env为新随机密码与Flyway=false。CREATE USER不带IF NOT EXISTS，同名账号已存在时必须检查现状，不能重置或复用其他账号。不要显示、截图或提交私密文件。

## 在明确切换窗口执行

先确认网络确为本项目`nux-buildcare-p0_default`，MySQL名称与下面一致；不成立即停止，不能扩大root公网访问或借用其他网络/数据库。默认mysql主机只适用于本项目Compose网络；受控root无远程迁移权时改用已有受控迁移途径，不调整全局安全策略。

```powershell
docker run --rm --network nux-buildcare-p0_default --read-only --tmpfs /tmp:size=64m --cap-drop ALL --security-opt no-new-privileges:true --env-file $migration.envFile nux-buildcare-p5-api:candidate --migrate-only
if ($LASTEXITCODE -ne 0) { throw '迁移失败，检查实际schema与Flyway历史，不继续切换' }
```

该单参数入口不启动Spring/Boot/Tomcat/HTTP/OAuth上下文。核对V1–V12完整历史、41表及45个已审阅触发器；不要将迁移配置传给常驻API。随后在本项目MySQL内通过既有受控root环境应用准备好的CREATE USER及逐表授权，不把密码写入命令行或输出：

```powershell
Get-Content -Raw -LiteralPath $runtime.sqlFile | docker exec -i nux-buildcare-p0-mysql-1 sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot'
if ($LASTEXITCODE -ne 0) { throw '账号创建/授权失败，不重置原账号，不继续切换' }
```

核对实际SHOW GRANTS与当前`infra/mysql/runtime-grants.sql`精确集合相同；项目和业务主表允许SELECT/INSERT/UPDATE，成员关系允许SELECT/INSERT/DELETE，历史、文件关联及审计仅SELECT/INSERT，文件容量单例仅SELECT/UPDATE。API对归档回执只读；归档对象/任务允许所需SELECT/INSERT/UPDATE，归档事件、通知尝试/每日汇总/人工重试仅SELECT/INSERT。文件、上传、分片、任务、历史、事件和通知均不授DELETE。拒绝额外库、全局/库级ALL、继承角色、审计改删、DDL/TRIGGER及GRANT OPTION。原buildcare账号保留供受控备份，不传给production API。若此前专用账号已存在，工具将拒绝CREATE；应核对其当前授权和回滚点后通过受控会话仅增加当前审阅的逐表权限，不重置密码，不覆盖其他账号。

NAS worker使用另外的独立账号和精确列级grants，不能将worker授权叠加到HTTP运行账号，详见[worker部署说明](../infra/archive/README.md)。首次切换保持归档、历史读取、通知及自动清理开关关闭；各项仅在真实外部条件验收后按单独步骤启用，清理执行器尚未实现、不得开启。

在本机受限编辑器将runtime.env三项合入本项目`.env`，只改API_MYSQL_USERNAME、API_MYSQL_PASSWORD、SPRING_FLYWAY_ENABLED=false，保留原MYSQL_*及其他配置；不要打印文件。运行`python -X utf8 -B tools/dev/prepare_env.py`生成API白名单配置，核对真实HTTPS/Secure Cookie/固定出口，不以本地替身补齐生产开关。

## 切换、验证和回退边界

仅切换本项目API/Web；原Web直接绑定apps/web/dist，先保留原目录与回滚副本，仅在切换窗口替换候选，开发构建始终隔离输出。执行Nginx、匿名HTTP、安全边界、真实管理会话及权限版本失效验证，核对其他容器不变后才记录“已部署”。

失败时停止本项目新写入并保留现场；按迁移兼容性决定镜像回切或另建隔离新卷恢复，不能把旧备份覆盖当前数据。最小运行账号无建表/触发器权，production守卫拒绝自动Flyway，不通过启动重试掩盖迁移失败。

全新安装同样显式迁移：先prepare_env.py及首次无原件时的域名零文件准备，只启动本项目独立mysql，再按上述迁移、账号和切换流程执行。已有库不重复初始化；所有Secret留本机，当前没有执行这些真实切换步骤。
