# 连续 binlog 保存与隔离恢复材料

`tools/ops/binlog_archive.py` 是仅使用 Python 标准库的独立运维工具。它不读取项目 `.env`、不发现或修改运行容器、不复用 API 账号、不删除源日志、不导入任何恢复目标。当前仅针对 **MySQL Server/三个客户端均为 8.4.9、GTID=OFF、ROW、CRC32、全部业务表为 InnoDB 的本项目独占实例**。源账号须由运维独立创建；现有 P0 未部署本能力。

实现的是：带 binlog 文件/位置的一致性全备、`mysqlbinlog --raw --stop-never` 连续转存、经核验轮转日志的不可覆盖封闭清单、断线后整文件重取、配对全备与增量 SQL 恢复材料。可以选择已封闭文件末尾，或其中经事件校验确认的 XID/显式 COMMIT/ROLLBACK 完整事务位置。**不支持把活动日志、任意字节、任意时间戳或半个事务当作恢复点。**

这不代表已达到数据库 RPO≤15 分钟。低流量实例可能很久不轮转，当前恢复材料只使用封闭日志；源端有界间隔轮转、持续任务监督、封闭日志年龄告警、独立介质持久化及真实演练仍须落实。流账号没有 FLUSH/清理权限，工具不会自动轮转或 PURGE。工程上的轮询间隔为 1 秒，不能当作业务已确认的 RPO、介质保留期或调度方案。

## 一、准备与凭证边界

先由运维核对实例/卷/网络/标签及所有用户 schema，证明实例仅存本项目。配置的 `projectDedicatedInstance=true` 是操作员声明，不能证明实例独占；**原始日志为实例级日志，可能含账号管理或其他 schema 的 SQL**。不能把本工具指向混有其他项目的共享实例，也不能使用 `--database` 过滤冒充可靠的跨库隔离。必须迁往独占实例时，另行规划备份与切换，不在本工具中自动实施。

对本项目已核实的独占实例，人工审阅 `infra/mysql/binlog-backup-grants.sql`。独立创建 `buildcare_binlog` 和 `buildcare_fullbackup`，按实际备份节点收窄账号 host，并设置 `REQUIRE SSL`；模板不生成密码、不创建用户、不回收已有业务账号授权。流账号只接受 `REPLICATION SLAVE`、`REPLICATION CLIENT`、可选 `USAGE`，出现额外全局权限、角色、表级授权或 `GRANT OPTION` 即拒绝。

分别在受保护文件中填写以下两节，密码只在本机输入；不要放入聊天、命令行、Git、发布包或普通日志：

```ini
[client]
user=buildcare_binlog
password=本机安全填写
```

另一个文件的 `user` 为 `buildcare_fullbackup`，密码独立。每个 defaults 文件只允许一个 `[client]`、`user` 与 `password`，不允许 include、额外选项或角色配置。POSIX 要求当前用户所有且 mode 600；Windows 要求关闭 ACL 继承且仅当前用户、SYSTEM 可访问。TLS CA 公共证书路径独立指定。MySQL 自身的特殊字符/引号转义仍按官方 defaults 文件语法处理。

配置文件示例（路径与 UUID 必须替换为实际专用资源）：

```json
{
  "format": "buildcare-binlog-archive-v1",
  "projectDedicatedInstance": true,
  "host": "buildcare-mysql.example.internal",
  "port": 3306,
  "sourceUuid": "11111111-2222-4333-8444-555555555555",
  "connectionServerId": 99123,
  "tlsCa": "/private/buildcare/mysql-ca.pem",
  "streamDefaults": "/private/buildcare/stream.cnf",
  "backupDefaults": "/private/buildcare/fullbackup.cnf",
  "mysql": "/usr/local/bin/mysql",
  "mysqlbinlog": "/usr/local/bin/mysqlbinlog",
  "mysqldump": "/usr/local/bin/mysqldump"
}
```

`sourceUuid` 取自已核实源实例的 `SELECT @@server_uuid`；连接 server ID 必须唯一，且不同于源 server ID。工具每次核对源 UUID、版本、日志格式与授权，连接强制 TCP、`VERIFY_IDENTITY`、显式 CA、`--no-login-paths`，无明文回退；不通过命令行传密码，清除继承的 `MYSQL*` 环境变量。`mysql` 使用 10 秒连接超时，短命令另有外层超时；8.4.9 的 mysqlbinlog/mysqldump 无 `--connect-timeout`，不传该选项。连续流交由独立监督调度器处理进程失联，工具断线后失败退出，重启不会跳到当前位置。

仅 UUID/文件名不足以识别同实例 `RESET BINARY LOGS AND GTIDS` 后的日志重用。全备同时保存其位点前的原始日志前缀 SHA256；为正常轮转规范化 FDE 的 in-use 标志与对应 CRC。初始化重取该前缀，首次封闭/导出再次核对；重启还重取最后一个封闭日志作为连续性锚点。若前缀变化、日志变短或锚点已被清理，就拒绝拼接，要求建立新基点。源端日志保留必须覆盖重启所需的最后封闭日志，不能只保留当前文件。任何 RESET、恢复源卷或更换源代际都应停流并建立新全备，不能以 UUID 未变继续旧归档。

CLI 报固定错误码，不输出原始 CLI 错误。`CLIENT_TLS_FAILED` 应查服务端是否真正加载证书、CA/证书链/主机名及文件权限；不能关闭验证来消除此错误。

## 二、创建全备与连续保存

下面命令只作用于显式配置的实例及新建私密目录；路径示例不等于已授权生产部署。全备账号的 `FLUSH_TABLES` 在 `--source-data=2` 建立一致性位点时会短暂请求读锁；运维须安排 **DDL 冻结窗口**，确认没有非事务表、并发 DDL、RESET日志/源卷恢复等管理动作后才能给确认参数。工具无法自行证明冻结。全备覆盖本项目现有 schema 的表、数据、视图和触发器，不备份源实例用户/授权、存储过程或调度事件；若引入后两类对象，须先扩展工具及最小授权、重新恢复验证。现有 `tools/dev/backup.py` 不包含同等 binlog 位点，不能用旧全备清单冒充此处的配对基点。

```powershell
python -X utf8 -B tools/ops/binlog_archive.py snapshot --config C:\Private\buildcare\binlog.json --destination D:\BuildcareBackup\baseline-本次编号 --acknowledge-ddl-freeze
python -X utf8 -B tools/ops/binlog_archive.py init --config C:\Private\buildcare\binlog.json --snapshot D:\BuildcareBackup\baseline-本次编号 --destination D:\BuildcareBackup\binlogs-本次编号
python -X utf8 -B tools/ops/binlog_archive.py capture --config C:\Private\buildcare\binlog.json --archive D:\BuildcareBackup\binlogs-本次编号
```

所有目标根目录必须事先不存在，父目录须已存在；不会覆盖旧备份。路径及祖先拒绝符号链接、NTFS junction/重解析点、网络共享路径及硬链接文件。新目录限制本地权限。当前实现不直接写 UNC NAS，应先使用经核实的专用本地备份盘，再由已验独立介质流程复制；复制成功和介质在线均须另验。凭证与备份数据要分别安全保存。

目录结构：

| 路径 | 含义 |
| --- | --- |
| `archive.json` | 源 UUID/版本、首文件、配对 snapshot 清单 SHA256 |
| `archive.lock` | 系统进程锁；不按 PID 删除锁，不支持双写 |
| `sessions/<随机编号>/` | 每次从首个未封闭日志整文件读取的原始流；保留活动或中断文件 |
| `closed/<日志名>` | 远端已轮转、本地后继文件已到达、大小相同、CRC/事件/ROTATE核验后的复制 |
| `journal/000000001.json` 等 | 连续序号、源 UUID、文件大小/SHA256、前一清单 SHA256；排他写入 |

活动文件每轮尝试 fsync，仍不是封闭完整日志，不能作为成功清单。工具终止会先结束本次 mysqlbinlog，不把当前活动文件补标完整；下次从最后封闭日志的后继 **从文件头重取**，保留旧 session 原件。若所需日志已被源端清理、序号缺失或 UUID 改变，就拒绝继续；运维必须重新建立一致性全备，不能手改首文件或跳号。

每个事件验证 CRC32，封闭日志还经同版本 mysqlbinlog 校验。清单不是数字签名；同一受信用户若能同时修改数据及所有 SHA 清单，单靠 SHA 不能识别。需要独立、受限或不可变介质提供抗篡改性。

## 三、中断后的恢复

```powershell
python -X utf8 -B tools/ops/binlog_archive.py verify --archive D:\BuildcareBackup\binlogs-本次编号
```

普通断线/终止只留下 session 原始文件，重新运行 `capture` 即可。若在复制 `closed` 与写 journal 之间宕机，`verify` 会报 `UNJOURNALED_CLOSED_FILE`/`JOURNAL_REJECTED`，停止流写入后运行：

```powershell
python -X utf8 -B tools/ops/binlog_archive.py recover-pending --config C:\Private\buildcare\binlog.json --archive D:\BuildcareBackup\binlogs-本次编号
```

该命令只处理连续序列中 **一个** 未完成落盘：核同源 UUID，要求该日志与后继仍在源端，以新 session 重取已轮转原始日志并核大小、CRC与轮转目标；必要时把原部分 `closed` 和损坏的最后 journal 原样移入新 session 的 `interrupted-closed.bin` / `interrupted-journal.bin`，再排他写入完整日志与补清单。不会删除旧成果、覆盖有效历史清单或改动源日志。多个损坏、已入链文件摘要变化、源日志已 purge 等情况均需保留现场，使用另一个新根目录及新一致性基点，不能直接删文件后假装恢复。

`archive.lock` 为操作系统锁，进程退出自动释放，磁盘文件保留。若报告 `ARCHIVE_BUSY`，先确认本次项目进程，不删除锁或停止其他服务。

## 四、导出恢复计划与受控执行

```powershell
python -X utf8 -B tools/ops/binlog_archive.py plan --config C:\Private\buildcare\binlog.json --archive D:\BuildcareBackup\binlogs-本次编号 --snapshot D:\BuildcareBackup\baseline-本次编号 --through-file buildcare-bin.000012 --destination D:\BuildcareBackup\restore-plan-本次编号
# 选定文件中某一完整事务的事件结束位置时，额外提供 --through-position 实际位置。
```

工具复核全备/清单的精确配对、连续日志的 SHA/CRC、全备位点事件边界与停止事务位置，再在 **新私密目录** 导出 `database.sql`、`incremental.sql`、`restore-plan.json`、`RESTORE.txt`。`--through-position` 仅接受已封闭文件中的 XID 或明确 COMMIT/ROLLBACK 结束位置；不按时钟猜事务边界。`start-position` 作用于首个文件，`stop-position` 作用于最后文件。未指定位置时停在已封闭日志末尾（完整轮转边界）。

此命令不连接恢复目标、不执行 SQL，`executed=false` 永久表达“本工具只生成材料”，不能改作恢复成功证明。导出的 SQL 包含完整业务数据和全局实例增量，按备份机密管理，不能放 Git/交付包/普通证据目录。不要直接执行任意来源的 SQL 或只核表数量。

执行计划的运维人员必须按顺序完成以下守卫，任何一项不符即停止：

1. 另建本次唯一命名的 MySQL **8.4.9 独占空实例**、新 tmpfs/卷、独立账号及 internal 网络；不挂载生产卷、原配置、微盘/NAS或外网，不开放业务入口。以本次随机资源标签和精确名称确认归属，保留创建记录。
2. 从该实例自身安全连接读出 UUID，与预记录的本次目标 UUID 精确相等，且 **不同于清单中的源 UUID**；确认所有用户 schema 为空，仅系统 schema 存在。旧实例里另建空库也不满足这里的独占空实例要求。
3. 核 `restore-plan.json` 格式、源 UUID、基点、停止位置和 `executed=false`，逐字节核 `database.sql` 与 `incremental.sql` 大小/SHA256，与生成计划时记录的外部摘要一致。确认本次实例的原定恢复点。
4. 仅对这个新实例，使用本次独立受保护 defaults、正常证书/主机验证的 TLS，或容器内本地安全 socket，依次将 `database.sql`、`incremental.sql` **从标准输入** 传给同版本 mysql。密码不入 CLI，SQL不入日志；任一导入失败就保留隔离现场，不对半恢复目标重放同一批数据。
5. 核实际业务行、二进制字段/图片关联、不可变历史、触发器及权限边界；有条件时读验对应文件字节。记录最后完整业务时间、故障至恢复时间，由此测 RPO/RTO。数据一致后再走既有迁移/业务核验，不能自动切换正式服务。
6. 精确核本次资源标签后清理本次演练资源，或按运维决定保留复核；不执行全局 prune 或清其他卷。

仓库的 `test_binlog_archive_docker.py` 是上述流程的实际执行示例：只创建本次随机标签、internal 网络、无宿主端口、tmpfs 的源/目标，使用假凭证；核空用户schema、目标 UUID及资源标签后导入。它不会成为任意目标 SQL 执行器。

## 五、工具链与可重放测试

测试先准备三个同版本 CLI 和 Python，原 `mysql:8.4.9` 镜像不含 mysqlbinlog，不能据其标签声称已有客户端。官方 `mysqlbinlog` 操作说明见 [MySQL 8.4 mysqlbinlog](https://dev.mysql.com/doc/refman/8.4/en/mysqlbinlog.html)、[mysqlbinlog 备份](https://dev.mysql.com/doc/refman/8.4/en/mysqlbinlog-backup.html)、[mysqldump](https://dev.mysql.com/doc/refman/8.4/en/mysqldump.html)。本地已同时检查官方 RPM 随附 man 和每个实际二进制的 `--help`，不假设相似工具共享所有参数。

本次工具来源：

| 材料 | 固定版本/摘要 |
| --- | --- |
| 官方客户端 RPM | [mysql-community-client-8.4.9-1.el9.x86_64.rpm](https://repo.mysql.com/yum/mysql-8.4-community/el/9/x86_64/mysql-community-client-8.4.9-1.el9.x86_64.rpm)，SHA256 `0ac7c9e3a0193b65286dad7a97ecdec663dbe52b697c3bf131bbf80dd09fa51f` |
| 官方签名 key | [RPM-GPG-KEY-mysql-2025](https://repo.mysql.com/RPM-GPG-KEY-mysql-2025)，SHA256 `a4bcd9f16a53cc763f87b9955dbcdced33c7aa90296b157eb6ceef0f156f4327`；已用 rpm --checksig 实测 digests signatures OK |
| MySQL 镜像 | `mysql@sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084`，实际8.4.9 |
| Python 基础镜像 | `python@sha256:a3ab0b966bc4e91546a033e22093cb840908979487a9fc0e6e38295747e49ac0`，实际Python3.11.15；不依赖未来浮动3.11-slim内容 |
| 本次派生客户端镜像 | `nux-buildcare-binlog-client:8.4.9-python-full-20261208-6b26`，image ID `sha256:4c208821e61806b39fd626766228a3b46f99a936d60337906caea652f74da42f` |

可重建配方：从仓库根目录执行下面 PowerShell/Python 片段。它只在新 `.runtime/binlog-client-build-*` 目录下载固定官方材料，在 `--network none --rm` 的独立容器核签名、导出 newc，再精确提取三个已知 CLI 与许可证。构建新随机标签，不改已有镜像；不安装主机软件或使用 cpio。需要本机已有上述固定基础镜像及 Docker，缺少时按运维流程预先取得，不重启 Docker。RPM、客户端二进制及任何私钥均不进入 Git 或发布 ZIP。

```powershell
@'
import hashlib, subprocess, urllib.request, uuid
from pathlib import Path
import sys
sys.path.insert(0, str(Path('tools/dev').absolute()))
from backup_safety import create_private_directory, checked_path, write_exclusive
mysql='mysql:8.4.9@sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084'
python='python:3.11-slim@sha256:a3ab0b966bc4e91546a033e22093cb840908979487a9fc0e6e38295747e49ac0'
token=uuid.uuid4().hex
root=Path('.runtime').absolute()/('binlog-client-build-'+token)
create_private_directory(root)
rpm='mysql-community-client-8.4.9-1.el9.x86_64.rpm'
sources={
 rpm:('https://repo.mysql.com/yum/mysql-8.4-community/el/9/x86_64/'+rpm,'0ac7c9e3a0193b65286dad7a97ecdec663dbe52b697c3bf131bbf80dd09fa51f'),
 'RPM-GPG-KEY-mysql-2025':('https://repo.mysql.com/RPM-GPG-KEY-mysql-2025','a4bcd9f16a53cc763f87b9955dbcdced33c7aa90296b157eb6ceef0f156f4327')}
for name,(url,sha) in sources.items():
 with urllib.request.urlopen(url,timeout=30) as response: data=response.read(16*1024*1024+1)
 assert len(data)<=16*1024*1024 and hashlib.sha256(data).hexdigest()==sha,'SOURCE_HASH_REJECTED'
 write_exclusive(root/name,data)
base=['docker','run','--rm','--network','none','--label','cn.mmjai.buildcare.binlog-fixture='+token,
 '--mount','type=bind,source='+str(root)+',target=/fixture,readonly']
subprocess.run(base+['--entrypoint','sh',mysql,'-c',
 'rpm --import /fixture/RPM-GPG-KEY-mysql-2025 && rpm --checksig /fixture/'+rpm],check=True,timeout=60)
data=subprocess.run(base+['--entrypoint','rpm2cpio',mysql,'/fixture/'+rpm],
 stdout=subprocess.PIPE,stderr=subprocess.PIPE,check=True,timeout=60).stdout
wanted={
 './usr/bin/mysqlbinlog':('mysqlbinlog','0f23d4cced412c09373164a952f0787cb2c563425fe835af48580a7e8fe52370'),
 './usr/bin/mysql':('mysql','479a4cb55ebe1a4e925af4335761af9df518c7643d258d2d413ff7d94aab4586'),
 './usr/bin/mysqldump':('mysqldump','90a3375c20a06048b1cc5402ece72cba762deb2a143adcd6366aa9ea9210bdf3'),
 './usr/share/doc/mysql-community-client/LICENSE':('MYSQL-LICENSE','b971ab677d232904fc158f196e8b9dbc0cf3fee4501ba08285260a37841be25a')}
position=0; seen=set()
while position<len(data):
 header=data[position:position+110]
 assert len(header)==110 and header[:6] in (b'070701',b'070702'),'CPIO_HEADER_REJECTED'
 fields=[int(header[6+i*8:14+i*8],16) for i in range(13)]
 size,namesize=fields[6],fields[11]; position+=110
 assert namesize>0 and position+namesize<=len(data),'CPIO_NAME_REJECTED'
 name=data[position:position+namesize-1].decode('utf-8'); position=(position+namesize+3)&~3
 assert position+size<=len(data),'CPIO_SIZE_REJECTED'
 payload=data[position:position+size]; position=(position+size+3)&~3
 if name=='TRAILER!!!': break
 if name in wanted:
  assert name not in seen,'CPIO_DUPLICATE_REJECTED'
  filename,sha=wanted[name]
  assert hashlib.sha256(payload).hexdigest()==sha,'CLI_HASH_REJECTED'
  write_exclusive(root/filename,payload); seen.add(name)
assert seen==set(wanted),'CPIO_FILES_MISSING'
dockerfile=f'''FROM {mysql} AS client_libs
FROM {python}
LABEL cn.mmjai.buildcare.purpose="binlog-client-fixture"
COPY --chmod=0755 mysqlbinlog mysql mysqldump /usr/local/bin/
COPY --from=client_libs /usr/lib64/libncurses.so.6 /usr/local/lib/libncurses.so.6
COPY MYSQL-LICENSE /usr/share/doc/mysql-community-client/LICENSE
RUN ldconfig && mysqlbinlog --version && mysql --version && mysqldump --version && python3 --version
ENTRYPOINT []
CMD ["python3", "--version"]
'''
write_exclusive(root/'Dockerfile',dockerfile.encode())
image='nux-buildcare-binlog-client:8.4.9-rebuild-'+token
subprocess.run(['docker','build','--pull=false','--tag',image,'--file',str(root/'Dockerfile'),str(root)],check=True,timeout=300)
print('新夹具镜像：'+image)
'@ | python -X utf8 -B -
# 使用上面实际输出的新标签，不写成历史标签：
$env:BUILDCARE_BINLOG_CLIENT_IMAGE='nux-buildcare-binlog-client:8.4.9-rebuild-本次实际随机编号'
```

上述精确提取/构建方式已实际用于准备本次客户端；从镜像重新构建得到不同 image ID 时，保存新 ID 并执行以下完整测试，不能只据版本输出认定 TLS/恢复成功。

```powershell
python -X utf8 -B -m unittest discover -s tools/ops -p test_binlog_archive.py -v
python -X utf8 -B tools/ops/test_binlog_archive_docker.py
```

2026-12-08 本地最终结果：**32/32 单元测试通过**，包括真实 Windows 硬链接/NTFS junction 拒绝、Windows fsync、双写锁、序号/哈希链、半文件拒绝、位点边界、中断成果保留及世代锚点。**1 个真实 MySQL E2E（9 项检查）通过，33.372 秒**：正常 TLS 主机验证；全备后事务；停流期间写入与重取；2 个封闭日志；选定 `buildcare-bin.000004:629` XID 边界，恢复3条业务行、3条审计行、二进制字节及不可变trigger，正确排除之后的第4条事务；原部分文件/中断journal原样保留后补齐；同UUID RESET后确实重用旧日志及后继名字仍拒绝继续。3个临时容器和internal网络均已按本次标签精确清理。

最终脱敏证据：`.runtime/binlog-recovery/2f71bb0d6d184c57a5af507fdc2df76e/evidence.json`，包含资源清理、源/目标UUID、恢复摘要与下列源码SHA256，不含凭证、SQL、原始binlog或证书私钥：

| 文件 | SHA256 |
| --- | --- |
| `binlog_archive.py` | `efea68483e3cceb5434fa37ec6ed64a73e959209272e4626222a22a005b06be3` |
| `test_binlog_archive.py` | `bbcd86ac981d095a2dddf2b0c23e1eb4415a4b1ae033b3216df1029a7b119fb4` |
| `test_binlog_archive_docker.py` | `c235f758fe2468c49d1452c129ddd3d41fc70adfff04995d1632df6290b47f7f` |

此前定位并修正了临时TLS证书被mysql UID拒读、mysqldump不支持connect-timeout；Windows临时目录的docker cp失败后改为读取本次明确输出的原始字节，未据此推断Docker整体故障。没有通过降低TLS校验来通过测试。官方客户端来源/签名证据为 `.runtime/binlog-client/source-evidence.json`，证书权限单变量诊断为同目录 `tls-diagnostic-before-permissions.json`、`tls-diagnostic.json`。

测试使用的夹具只证明本机 tmpfs/临时数据闭环，不证明已部署、真实源日志保留、Windows原生mysqlbinlog进程、公司备份盘/NAS或异机/独立介质恢复，也没有测量实际业务 RPO/RTO。
