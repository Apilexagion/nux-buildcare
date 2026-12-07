# 项目接管

当前运行仍是P0本地验证版，P0真实接入整体BLOCKED；P1人员/权限、P2项目基础、P3整改/隐蔽/文件已完成本地实现、测试及隔离产物，均未部署。整改统计/未完成整改与待办交接已接通，售后及完整事项交接待P4。先读AGENTS.md、docs/plan/tasks.md及最近进度/证据，再确认git status和最新提交，不能用交接文字覆盖实际工作区。

## 历史与当前版本

GC01完整本地记录、中断点及需求恢复见[接管恢复](progress/2026-12-07-takeover.md)，原始V2.1计划、V5.6权限矩阵、原HTML/MeiUI HTML和MeiUI规范/hash均保留。没有发现本项目遗留命令或Git锁，没有盲目唤醒旧任务，没有丢弃旧未提交代码。

安全阶段已提交`fe527fa`，完整包`.runtime/releases/buildcare-p0-local-fe527fa7.zip`独立验包通过：162文件，SHA256 `e5365c7ca8a595f5edcbbd1475f49228137b17fe88dc5e4c569f1c46df1587a2`。P1提交`d0af8a7`，包`buildcare-p0-local-d0af8a78.zip`独立验包通过：199文件，SHA256 `ec71e27a63a52f01cfc8ca7d0181a87113e8938f8486c1b72218604ffcb406a9`。旧18f8607a包保留。后续阶段提交与包以最新Git/发布清单为准，不覆盖同提交旧包，不自动push或上线。

P1核心：人员API和三页、七角色权限、真实身份绑定晋升、单次邀请/摘要/撤销、乐观版本/会话失效、经理及自身保护、最后有效企微超管并发保护、不可改删审计。审查修复了历史无效超管清退误拦与变更后旧邀请摘要。完整范围见[P1进度](progress/2026-12-07-p1.md)。

## 可信验证与产物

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

## 运行、迁移与保护边界

API回环18180、H5回环15173、MySQL私网均保留旧P0；演示8767单独存在，public8300未启用。原运行JAR SHA256 `c715ac09daa3482d5f62b4e82c1a407d98f0bc25c42a837faa5df17e0092b829`。既有44HTTP+15入口证据继续证明当时运行版本，不能拿它们证明P1已部署。

原MySQL启用binlog且trust=0，不能让普通账号盲跑V3。参照[受控升级](p1-database-upgrade.md)和[ADR0003](adr/0003-separate-database-migration.md)：受控账号`--migrate-only`，production禁自动Flyway，buildcare_runtime只含逐表权限；原MYSQL_PASSWORD供初始化/受控备份，API_MYSQL_*独立覆盖API。准备工具只写私密文件，不执行SQL或改原配置，本轮未运行真实入口。

备份/恢复工具支持原P0六表、P1十表/五trigger、P2十一表/八trigger及P3二十八表/二十四trigger，只恢复唯一新库，不覆盖原库。独立NAS/正式照片恢复未验；P3文件named volume不包含在SQL备份内。严禁清卷、prune、重启共享Docker/服务器或影响其他业务；未来共享重大变更与冷启动仍需明确安排。仅本项目资源可操作。

打包前源码、测试证据须已提交；以P3 r1隔离Web执行record-evidence、打包和独立verify，完整命令见[部署说明](deployment.md)。源码/产物/路径/敏感文件检查失败即停止，RECOVERED_EXISTING_ARTIFACTS不冒充历史构建时证明；禁止将P3 JAR与P2 H5混包。

## 远端与外部验收

用户已登录Workbench并要求助手自行操作。此前读到目标Administrator RDP，控制绑定/观察超时及快捷键点击失败；最新有界库存只剩Chrome本项目GitHub页，无Workbench/RDP或原生控制面，未循环旧失败路径。无远端命令结果、未执行检查脚本、未安装服务或改ECS；这是当前工具面限制，不能推断用户未登录。不要再次索取相同授权或要求重复同一脚本。

实例47.109.102.198/i-2vch5359jxxg1mqb9as9已确认Windows，精确版本/服务未知。权威/公共/本机A均47.109.102.198，无AAAA返回；历史DNS分歧本次未复现。正常校验强制公网IP仍TLS失败，22端口拒绝，不推断其他SSH端口。本项目ED25519密钥/ACL保留，授权/指纹/SSH连接均未通过；不读取私钥或其他项目凭证，不运行Linux部署草案。

企微AgentId1000025已创建，CorpID/Secret本机安全填写；配置存在不等于OAuth通过。真实企微/微信、Android/iOS、固定出口、微盘50MiB/NAS/独立备份/配额释放/冷启动均保持门槛，见[阻塞清单](p0/blockers.md)。自动清理关闭，微盘持久化前禁止正式业务提交。

## 继续开发

P4–P6完整保留并继续实施。P4售后后端在`.runtime/p4-stage/aftersales-api`仅5项冻结文件、16项独立MySQL/HTTP IT通过，精确hash/基础hash在`.runtime/p4-stage/aftersales-files.json`；不能整树覆盖正式P3。超管V9另在该副本开发；root的真实售后文件scope/retain/Todo/统计/交接整合副本为`.runtime/p4-root/api`，尚未标正式整合完成。P5 NAS安全基础在`.runtime/p5-stage/nas-api`，32项窄测试通过，仅本地隔离夹具，不能称真实NAS。先完成P3提交验包再逐文件整合P4。微盘安全持久化前正式业务提交必须拒绝，不能以本地替身解除门槛；真实外部、P5完整安全门与P6试点全部保留。每阶段更新任务/证据、本地提交并完整打包；测试无相关变化优先复用，外部阻塞不阻断独立开发。
