# 项目接管

**最新现场（2026-12-08 14:34–14:48，北京时间）：内嵌Workbench控制已恢复，助手自行在目标ECS打开管理员PowerShell并执行原Windows检查脚本，完整JSON/截图已保存，无需用户再复制脚本。** 使用已打开IAB的`tabs.get`及可聚焦`#rdp-container-1`输入，剪贴板传递完整原脚本并校验SHA256；不要再走旧`cua.getTab`绑定、外部Chrome或canvas外层按键。真实ECS为Windows Server2025，sshd已装但Stopped/Manual、无配置/主机公钥；共享Caddy的443配置无gczg且admin关闭；EasyTier为10.126.126.1，到业务8300尚不通；三类Windows防火墙均关闭，新增allow不提供有效隔离。详见[真实测试](testing/2026-12-08-ecs-real.md)。SSH首次限源启用已整理方案并请求操作时确认，尚未实施；共享Caddy未改未重启。下段较早控制阻塞与人工请求现已被此实测替代。

最新优先级及真实接入现场以[2026-12-08真实接入恢复](progress/2026-12-08-real-access.md)为准：停止扩展运维工具，先解除HTTPS/固定出口/平台存储阻塞，再受控部署候选跑真实业务。远程控制和原脚本检查已完成；14:57再次核对Administrator有效、私网地址存在、22无监听、sshd仍Stopped/Manual且无启动参数覆盖、SSH目录无文件/重解析点，未发现漂移；共享Caddy服务为MMJ-HTTPS，Running/Auto。私网SSH候选完成独立复核，待首次启用的操作时确认。当前本项目凭证/平台/存储配置尚空，需本机隐藏输入；不能假定已填写。以下较早控制失败和人工脚本请求仅保留历史意义。未改运行P0，未重测或重打e648包。

当前运行仍是P0本地验证版，P0真实接入整体BLOCKED；P1–P4本地实现已完成，P5归档/通知源码已整合，尚未部署。修复EXPIRED筛选后的最终完整API隔离CI为204项单元、208项集成全通过，Web 329项、类型检查及独立构建通过；备份工具26项及一次隔离MySQL恢复通过。最终JAR及同次源码清单/测试收据位于`.runtime/p5-delivery/final-20261208`，Web只取`.runtime/p5-build/web-delivery-final-20261208`。接管后记录见[2026-12-08 P5进展](progress/2026-12-08-p5.md)与[P5验证](testing/2026-12-08-p5-local.md)。先读AGENTS.md、任务清单和最近证据，再核验Git/发布目录，不能用交接文案覆盖实际状态。

## 历史与当前版本

GC01完整本地记录、中断点及需求恢复见[接管恢复](progress/2026-12-07-takeover.md)，原始V2.1计划、V5.6权限矩阵、原HTML/MeiUI HTML和MeiUI规范/hash均保留。没有发现本项目遗留命令或Git锁，没有盲目唤醒旧任务，没有丢弃旧未提交代码。

安全阶段已提交`fe527fa`，完整包`.runtime/releases/buildcare-p0-local-fe527fa7.zip`独立验包通过：162文件，SHA256 `e5365c7ca8a595f5edcbbd1475f49228137b17fe88dc5e4c569f1c46df1587a2`。P1提交`d0af8a7`，包`buildcare-p0-local-d0af8a78.zip`独立验包通过：199文件，SHA256 `ec71e27a63a52f01cfc8ca7d0181a87113e8938f8486c1b72218604ffcb406a9`。旧18f8607a包保留。后续阶段提交与包以最新Git/发布清单为准，不覆盖同提交旧包，不自动push或上线。

P1核心：人员API和三页、七角色权限、真实身份绑定晋升、单次邀请/摘要/撤销、乐观版本/会话失效、经理及自身保护、最后有效企微超管并发保护、不可改删审计。审查修复了历史无效超管清退误拦与变更后旧邀请摘要。完整范围见[P1进度](progress/2026-12-07-p1.md)。

## P1历史验证与产物

- 最终后端22单元+22真实MySQL集成（P0 8、人员14）通过；全新隔离入口实际执行V1→V3，零失败/跳过，临时副本不改原target。
- 前端89项、typecheck和全新隔离`.runtime/p1-build/web-dist-r2`构建通过；旧隔离产物不混包。运行Web直接绑定apps/web/dist，禁止开发构建覆盖它。
- 最终JAR SHA256 `c56088a8456cfa85f5280e751a425e333b2bc825e444df511b2f82efd4555a75`。
- 7项真实隔离CLI/最小账号production探针通过。后续JAR业务重建整体不同，但7个迁移/守卫资源hash一致，仅在该范围沿用probe。
- 19+1备份恢复、11运行器、9数据库准备、5项fixture Compose结构断言通过；凭证18项为17通过/1符号链接权限不足skip，真实junction通过。发布22项通过；Windows脚本5.1/7各36、SSH Python12继续沿用未变化证据。
- 具体命令、时间、日志位置、范围见[P1本地验证](testing/2026-12-07-p1-local.md)、[备份/CI](testing/2026-12-07-backup-p1.md)和[恢复验证](testing/2026-12-07-recovery.md)。CI本地已验，云端未触发。

## P2最新本地证据

项目目录/新增/首页/资料/状态/成员/经理访问交接、离线区划快照与补录、项目范围首次邀请和项目审计已实现。邀请只允许未绑定且唯一授权为本项目的普通人员；签发/消费同锁复核，交接永久撤旧经理未消费邀请，追加身份仍走全局人员核验。见[ADR0004](adr/0004-project-scoped-identity-invites.md)。

最终40单元+42真实MySQL/HTTP集成、139前端、14张浏览器夹具截图与真实交互验证通过；未覆盖运行dist。最终JAR SHA256 `d3b64f759c563f22d9ecc9d027242b28d596d6aded03e5ff0d99383e44e7580a`，Web为`.runtime/p2-build/web-dist-r2`，不能混用P1/r1。V4实际十一表/八trigger、9探针、21+2备份恢复通过；探针和最终JAR的15个迁移/守卫/配置资源一致，仅限定复用该范围。probe临时资源已精确清理。详见[P2进度](progress/2026-12-07-p2.md)、[本地验证](testing/2026-12-07-p2-local.md)和[备份/守卫](testing/2026-12-07-backup-p2.md)。

## P3最新本地证据

P3已实现V5–V7文件分片/续传、微盘适配与远端回读门槛、原件及衍生图、整改四态/提交审核追加历史、隐蔽一图一记录/说明版本、真实整改统计与交接、事务事件/待办/Outbox（没有真实发送worker）。经理访问统一按当前manager_id，残留普通成员行不赋予经理非负责项目权限。见[ADR0005](adr/0005-p3-file-persistence-and-transactional-events.md)。

最终JAR SHA256 `43f060babb7fc852b7db9348465d653b50fd928d1f660e733206145c7129e7ee`，74项单元全过；空库62单元/86真实MySQL与HTTP IT后，最终仅SafeHTTP及内部类变化，业务/迁移/依赖282条目一致，限定沿用86IT且没有重复相加。传输完整响应体绝对deadline新增11项、连旧6项定向通过，不再重复修该问题。最终JAR另通过10项真实production最小账号/反向权限探针和7项非root只读根/独立卷复建检查。

前端190项、typecheck、隔离`.runtime/p3-build/web-dist-r1`（38文件）和11项Chrome交互/14图通过；20源/测及产物冻结hash一致，运行dist前/后/root读回一致。28表/24trigger真实dump恢复1项、备份22单元、Nginx16及Compose1项通过。专属测试容器/网络/卷/镜像已精确清理。具体日志/命令/有限复用边界见[P3测试](testing/2026-12-07-p3-local.md)，提交后完整包以发布目录实际清单为准。

## P4最新本地证据

正式源码V8/V9已整合，售后四态、三字段多图维修、SUPER/专职售后审核、最小项目投影和精确文件scope；ADMIN可提交不能审核。超管五类查询/软删、三业务typed修订、精确retain、新提交重审、不可变版本与删除留档已完成；父项目软删统一关闭目录、子业务、审核/照片/统计/待办/邀请消费等全部普通入口。项目删除快照包含原项目与业务审计，历史不能改删。见[ADR0006](adr/0006-aftersales-review-and-super-data-history.md)。

2026-12-07T13:12:22Z完整全新空库CI通过**75单元/132真实MySQL与HTTP IT**，没有沿用P3的86项冒充P4；94份构建输入与当前一致，交付同一CI JAR，SHA256 `897913e76eaacd6d592782fdd96531792809fc626570128cddc9d46c5678b50d`。首轮真实附件CHECK漏扩、夹具/旧预期与r2编译失败均保留日志，r3全绿。最终同一JAR的production最小账号12项探针于21:15:01+08全部通过并清理；反向拒权及精确报告见[P4测试](testing/2026-12-07-p4-local.md)。

前端250项、typecheck、最终隔离`.runtime/p4-build/web-dist-r1`45文件及Chrome七角色/业务交互13图通过；root核22源/测及45产物hash、运行dist13文件未变，并独立读修订/深色留档图。原pre-nav构建不混包。备份24单元、Guard6、最终V8真实33表/33trigger dump恢复1项通过，恢复含AFTERSALE前/后照真实关联与CHECK拒绝测试；OpenAPI59路径/83schema/567内ref无错误。完整范围和边界见[P4进度](progress/2026-12-07-p4.md)及[P4测试](testing/2026-12-07-p4-local.md)。

## 运行、迁移与保护边界

API回环18180、H5回环15173、MySQL私网均保留旧P0；演示8767单独存在，public8300未启用。原运行JAR SHA256 `c715ac09daa3482d5f62b4e82c1a407d98f0bc25c42a837faa5df17e0092b829`。既有44HTTP+15入口证据继续证明当时运行版本，不能拿它们证明P1已部署。

原MySQL启用binlog且trust=0，不能让普通账号盲跑V3。参照[受控升级](p1-database-upgrade.md)和[ADR0003](adr/0003-separate-database-migration.md)：受控账号`--migrate-only`，production禁自动Flyway，buildcare_runtime只含逐表权限；原MYSQL_PASSWORD供初始化/受控备份，API_MYSQL_*独立覆盖API。准备工具只写私密文件，不执行SQL或改原配置，本轮未运行真实入口。

备份/恢复工具支持原P0六表、P1十表/五trigger、P2十一表/八trigger、P3二十八表/二十四trigger及P4三十三表/三十三trigger，只恢复唯一新库，不覆盖原库。独立NAS/正式照片恢复未验；P3文件named volume不包含在SQL备份内。严禁清卷、prune、重启共享Docker/服务器或影响其他业务；未来共享重大变更与冷启动仍需明确安排。仅本项目资源可操作。

P4打包时使用P4 r1隔离Web；当前P5须使用本阶段最终CI JAR、源码清单、全绿收据和独立Web构建，完整命令见[部署说明](deployment.md)。打包前源码、测试证据须已提交；源码/产物/路径/敏感文件检查失败即停止，RECOVERED_EXISTING_ARTIFACTS不能生成新包；禁止混用各阶段JAR/H5。

## 远端与外部验收

用户已登录Workbench并要求助手自行操作。此前读到目标Administrator RDP，控制绑定/观察超时及快捷键点击失败；最新库存能看到目标Workbench会话，但单次绑定超时且kernel reset；当前无可靠原生/浏览器控制通道，没有循环同一路径。无远端命令结果、未执行检查脚本、未安装服务或改ECS；这是当前工具面限制，不能推断用户未登录。不要再次索取相同授权或要求重复同一脚本。

实例47.109.102.198/i-2vch5359jxxg1mqb9as9已确认Windows，精确版本/服务未知。权威/公共/本机A均47.109.102.198，无AAAA返回；历史DNS分歧本次未复现。正常校验强制公网IP仍TLS失败，22端口拒绝，不推断其他SSH端口。本项目ED25519密钥/ACL保留，授权/指纹/SSH连接均未通过；不读取私钥或其他项目凭证，不运行Linux部署草案。

企微AgentId1000025已创建，CorpID/Secret本机安全填写；配置存在不等于OAuth通过。真实企微/微信、Android/iOS、固定出口、微盘50MiB/NAS/独立备份/配额释放/冷启动均保持门槛，见[阻塞清单](p0/blockers.md)。自动清理关闭，微盘持久化前禁止正式业务提交。

## 继续开发

P5已从隔离候选逐文件并入正式源码：V10–V12迁移、NAS归档对象/回执/worker、受控文件回读、通知分发/人工重试、管理页面和备份工具适配均有本地代码。清理执行仍关闭，worker独立配置不得连接未经验收的真实NAS；完整本地证据与剩余问题见[阶段记录](progress/2026-12-08-p5.md)。

最终源码完整API CI、Web及发布工具验证已通过；同次API JAR的production最小账号/迁移/反向权限验证和交付收据以P5测试记录为准。阶段提交后以来源绑定工具形成新包并独立验包，保留历史包，不push、不部署或重启P0。ECS远端命令尚未取得，当前Workbench绑定超时；不再重复无效操作。P0真实验收和P6七角色/1–2项目试点、故障复测、培训/上线决策完整保留。

P5已本地提交`f63f537a`，完整包`.runtime/releases/buildcare-p0-local-f63f537a.zip`独立验包423项通过；SHA256为`1b62ce86264cb44c669452258e4fa38fca06d1c1ff860a1af31bec1e2ffdadb5`。见[实际交付回执](progress/2026-12-08-p5-delivery.md)。包固定该源码提交，之后的交接/回执属于后补文档，不声称被包自身包含；未改API/Web源码，不需要因此重跑CI。

P6[试点、培训、恢复与验收材料](pilot/README.md)已经准备，均未实际执行。[文件字节快照/隔离恢复工具](file-backup.md)新增31项本地测试通过，未访问真实卷/NAS，不保证在线DB/文件配对一致性、独立介质或异机恢复。清理删除执行器仍有实现缺口，完整范围保留于任务清单，不以归档规划器或SQL/字节恢复测试代替。连续binlog本地能力已在下面运维增量补全，真实调度/轮转/独立介质及RPO/RTO未验。

[独立健康监控](monitoring.md)原HTTP19项在本地报告适配修改后回归通过，新增三类报告14项通过；包含就绪/本地指标观察、持久事件和确认式投递能力，未安装计划任务、未发真实告警，接收端/周期发布/全栈指标/ECS自身外部监控仍待落实。下一步不得重复跑未变化的API/Web全量测试，应按剩余实现或真实条件变化选择验证。

[性能证据恢复](testing/2026-12-08-p5-performance.md)已逐样本重算并核对9件历史证据：首轮列表失败保留，修复后20会话列表P95为105.783183ms、零错误；详情/待办和10会话4MiB原图结果限定沿用。最终正式CI中该类3项通过，未取得该次新逐请求JSON，不把历史P95当作最终CI测量。真实弱网/手机/上游性能未验。

2026-12-08继续核查远端：原生库存没有可控RDP窗口，IAB中目标Workbench标签存在但读取超时；切换Chrome控制时被工具拒绝，提示桌面版缺少浏览器网络策略且需要更新。没有远端命令或ECS变更，不推断用户未登录，也不再请求相同授权或同一脚本。后续需先恢复桌面版浏览器控制通道；不擅自更新/关闭应用，不循环超时路径。

2026-12-08[运维增量](progress/2026-12-08-p5-ops.md)继续补全：binlog配对一致性全备、raw连续转存、封闭摘要链、断线重取、末落盘修复保留原件、日志RESET世代锚点及完整事务位点导出；32单元、1真实MySQL E2E/9检查通过，3临时容器/网络已清理。专用客户端可重建官方来源配方在[说明](binlog-recovery.md)，不能只依赖ignored镜像/笔记。只适用核实独占的MySQL8.4.9实例，不自动轮转/purge，不导入真实目标；未测真实RPO/RTO、独立介质、异机或DB/文件一致性。

[项目指标](project-metrics.md)审查修复后31项、[主机总量](host-metrics.md)25项通过；先前旧P0三容器/当前Windows正常采样限定沿用，未重采或改变服务。指标报告可经本地受控JSON接入监控，不支持UNC或直接消费Prometheus；报告发布、周期监督和真实通知仍须部署。[最终运维测试](testing/2026-12-08-p5-ops.md)固定新来源/证据，业务API/Web源码未变，最终CI JAR及50文件隔离Web仍沿用，禁止混入工作区旧P4 target。

[数据库指标](database-metrics.md)25单元、1真实Docker E2E/10检查通过；用SHA绑定最终JAR在独占新实例迁移V1–V12/41表，验证专用列级只读、聚合状态/租约/原始年龄、空语义、TLS/UUID/环境隔离及反向权限，全部资源精确清理。当前运维增量合计146工具测试、2真实MySQL E2E/19类检查；根来源、历史报告契约与清理复核汇总`.runtime/p5-ops/final-20261208/final-ops-verification.json`。真实账号/周期发布/独立收件没有部署，慢查询仅累计数，不能当作慢日志/速率或真实生产已接入。

最新运维源码已提交`e64854bcf3c2ab22b83512f687dab89ce369f4d8`，完整包`.runtime/releases/buildcare-p0-local-e64854bc.zip`独立验包444项通过，26,366,185字节，SHA256 `be16d7854101e259e136a7c21edf5a05ceea6698d74be82c002c939195964f21`，见[运维交付回执](progress/2026-12-08-p5-ops-delivery.md)。旧f63包保留；本段及新回执属于后补文档，不声称被包包含，不因之重测未变API/Web或循环打包。未push、部署或改变原P0运行。
