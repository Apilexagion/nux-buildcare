# 本地构建、受控升级与恢复

2026-12-10 当前：用户已批准并执行真实业务联调窗口。停写新备份完成，运行库已由 V1–V2 前向迁移至 V12（41 表、45 触发器），原身份和审计字段摘要核对通过；buildcare_runtime 逐表最小授权已应用。API 为 07866736e601，候选 JAR 04235e86…2dd3，Web 入口 cfe1601c…d4e9；52 项公网文件字节与 SHA256、11 项匿名鉴权边界通过，其他 15 个既有容器生命周期不变。仅微盘上传 worker 开启，NAS、历史读取、通知和清理关闭。P1–P5 候选已部署供受控联调，不代表真实业务验收或正式上线；P0 整体 BLOCKED。当前只有初始超管、无已绑定项目经理、无项目，须先由真实员工绑定项目经理档案，再验照片上传与整改闭环。归档 JDBC 补丁未包含于本候选，NAS 仍有独立部署门槛；e648 完整包保持。下文旧时点的“未迁移/未部署/待批准”仅为历史。 详见[联调部署证据](testing/2026-12-10-real-business-pilot.md)。

2026-12-09 21:25当前：Android企微相册一次选两张并加入候选区PASS，但相册缩略图仍FAIL；拍照/其缩略图正常，大图系统返回只关闭预览、关闭后正常返回上页均真机PASS。返回逻辑现为Vue Router的#photo-preview历史，不是离开守卫。新增移除/清空确认已实现并发布，取消保留；相册失败新增仅协议类别/页面策略信号诊断，未猜协议放宽CSP，根因与Android确认提示待用户反馈。39定向单元、类型/P0隔离构建、7组桌面交互、17公网逐字节通过；本增量API及所有容器/JAR不变，无需重新登录。当前入口088b6009…281a，证据见docs/testing/2026-12-09-media-fix.md。此前一次误发布P5前端中间构建已恢复为P0，P1–P5后端/数据库始终未部署；P0整体BLOCKED、服务号暂缓、自动清理关闭，原范围与e648完整包保留。下文旧时间记录仅历史。

**维护当前P0时必须使用infra/compose.p0-real-auth.yml覆盖层**：固定本机P0修复镜像nux-buildcare-p0-api:p0-media-20261209、禁build并清空基础Compose新增的API文件卷。核验tag对应image ID 12a2179c…add、JAR 0cab0177…8708且配置无漂移后，才可执行下列仅本项目API重建。不能直接用文末历史的单基础Compose命令；本机tag禁止pull。原p0-c715ac09-oauth-20261208仅保留作显式回退，不是当前维护版；不能用主树P5构建或旧P4 target替代。

```powershell
docker compose --env-file .env -f infra/compose.p0.yml -f infra/compose.public.yml -f infra/compose.p0-real-auth.yml up -d --no-deps --no-build --pull never api
# 仅在API重建且健康恢复后，更新现有Nginx的API地址解析。
docker exec nux-buildcare-p0-web-1 nginx -t
docker exec nux-buildcare-p0-web-1 nginx -s reload
```

本轮已备份DB到`backups/20261208T101024Z`，旧`.env/api.env`到受限`.private/p0-oauth-before-20261208`；回退前保存新现场、核对当前配置hash及并行漂移，再用原字节/同镜像覆盖层恢复，仅重建API及reload项目Nginx，不能还原或覆盖数据库。ECS出口最新精确下载主机为szfront.wxwork.qq.com，连接总期限300秒（其他限额不变），活动hash32b4f6dd…99f4；早期egress-management-config.json仅历史，不可覆盖当前配置。无共享服务重启、文件删除或自动清理授权变化。

当前运行仍为已验P0，P1–P5尚未切换；不能视作生产包验收。原演示HTML服务8767不属于正式应用。开发构建不得覆盖运行dist，已有库不能套用首次安装流程。当前候选V1–V12/41表45触发器升级使用[受控迁移步骤](p1-database-upgrade.md)，P0真实门槛未通过前不执行正式业务切换。P5开发工作区target仍为旧P4；镜像构建只能取独立验包后新解压目录中的规范JAR，或另经核验的最终隔离CI JAR。

要求：Docker Desktop处于Linux容器模式；Java17可选（使用Maven17容器构建）；Node24.14.1/npm11.11；Python3用于本机配置与备份。所有命令从仓库根目录执行。

## 开发验证（不加载真实凭证、不切换运行服务）

```powershell
# 随机internal网络/tmpfs MySQL/临时源码；只清理本次标签资源。
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File tools/dev/maven.ps1 -Integration -KeepIntegrationCache
# 集成入口不修改services/api/target；需要JAR另执行含单测的普通构建。
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File tools/dev/maven.ps1
Push-Location apps/web
npm ci
npm test
# 每轮选择新的空目录，禁止覆盖运行Web直接绑定的apps/web/dist。
npm run build -- --outDir ../../.runtime/p3-build/web-dist-<本轮唯一标识>
Pop-Location
```

集成测试不读取或生成.private/test.env，只验证当次源码与新空库，不能证明运行库升级成功。普通构建不加载真实配置、不连接P0网络。本地可选缓存为.runtime/ci-api/m2。首次安装和已有环境切换均须按[受控迁移说明](p1-database-upgrade.md)先备份、迁移及建立最小账号；不得直接启动P1让旧普通账号自动迁移V3。

正式P0服务仅localhost：H5 http://127.0.0.1:15173/p0 ，API http://127.0.0.1:18180/api/v1/health 。MySQL没有宿主机端口。数据库名nux_buildcare，测试库nux_buildcare_test，均为独立项目新建。

开发前端可在apps/web运行npm run dev，使用15173严格端口及/api代理；与容器H5二选一，禁止抢占端口。真实OAuth需要配置公共HTTPS域名、平台可信域名及Secure Cookie，本机HTTP不能替代手机端验证。

## 数据与凭证

`.env`只留本机，通过`configure_local.py --group <分组>`隐藏输入平台Secret，不使用命令行参数传Secret。`prepare_env.py`保留已有非空数据库密码、未知键和注释；`.private/api.env`仅API白名单，不含MySQL root、测试凭证或NAS路径；P3微盘独立Secret在API实际使用，仅经此私密白名单传递，不进入镜像或日志；`.private/test.env`仅兼容保留，不再由集成入口读取；普通构建不加载凭证。配置工具不自动启用production/Secure，详见docs/p0/local-credentials.md。MySQL用nux-buildcare-p0_mysql-data named volume；Maven缓存为nux-buildcare-p0_maven-cache。严禁执行`down -v`、`volume prune`或删除卷。不要在日志/截图/证据中暴露OAuth查询串、Secret、code或token，不执行输出完整环境的Docker inspect/config。

备份：运行`python tools/dev/backup.py`，只备份本项目DB及本机配置到ignored backups。当前尚无正式照片和NAS原件；后续必须备份文件、审计及独立NAS原件并恢复演练，不能把本地SQL备份称作文件安全验收。

P3起候选为API增加本项目`nux-buildcare-p0_file-data` Linux named volume，挂载`/var/lib/buildcare/files`，镜像中目录属非root `buildcare`用户；只读根文件系统保留。该卷不是NAS，也不含在现有SQL备份中。升级时先按当前迁移说明完成V1–V12和最小账号核验，核对空新卷/已有文件卷来源及可恢复备份，不把NTFS目录、本地tmpfs或其他项目卷当作正式原件卷。当前仅修改候选配置，未重建运行API或创建正式文件卷，不能据此宣称文件持久化已部署。

文件上传使用2MiB分片，单图最多25片（50MiB）；Nginx只对准确的`/api/v1/file-uploads/<UUID>/parts/1..25`扩大到2MiB，其余API仍为16KB。提交后先处于本地暂存/微盘传输状态，只有远端回读大小和SHA256一致才可正式关联业务。WEDRIVE_ENABLED默认false；启用前须真实微盘权限、固定出口及下载host精确白名单验证，未配置返回明确503。状态不确定保留原件并阻止盲目重复远端创建，不能以重启或取消代替人工核实。详见[ADR0005](adr/0005-p3-file-persistence-and-transactional-events.md)。

回退：首先停止本项目新写入，保留当前数据库和配置，切换已验证的上一提交/镜像再启动。Flyway前向迁移不自动降级，若有不兼容迁移应先建立新隔离卷恢复备份并核验，再由用户确认切换。不得把空库或旧备份直接覆盖现有数据。单纯重启容器不证明无人登录冷启动。

停止本项目时仅执行`docker compose --env-file .env -f infra/compose.p0.yml stop`，不要停止Docker或其他Compose项目。

## 仅更新已有本地 API/Web

此流程仅适用于无schema/账号变化的已验同代版本，不能跳过[P1受控迁移](p1-database-upgrade.md)。先核对可信JAR与隔离Web候选摘要，记录原镜像ID、容器状态及私密配置回滚副本；无相关变化不重复测试。现有Web直接绑定apps/web/dist，开发构建必须隔离输出，仅在明确切换窗口才替换绑定内容并保留旧目录。既有平台原件不重导入或覆盖。随后只更新本项目API/Web并检查Nginx、HTTP及其他容器不变，不操作MySQL生命周期或其他项目。

smoke固定访问本机15173，不使用系统代理、不跟随OAuth跳转、不携带真实会话。匿名status只检查capabilities，详细诊断要求匿名401；安全失败、源码/点文件404、缺失校验文件404、缓存和本轮日志哨兵检查完成后，新建`docs/testing/http-smoke-<日期>-public-boundary-<UTC时间>.json`，不覆盖早期证据。实际HTTP数量随HTML构建资源引用数记录，2026-12-07本轮为44项。

`python -B tools/dev/prepare_ingress.py`只生成被忽略的独立配置并保留既有token，不自动启用端口或修改防火墙。2026-12-08用户确认后，已使用`compose.p0.yml`和`compose.public.yml`合并、`up -d --no-deps web`仅重建Web；public草案现仅绑定`127.0.0.1:8300`，经受限SSH到ECS回环18300，不绑定EasyTier/LAN。API/MySQL不变，已有dist未覆盖。真实边界及回退见[回源记录](testing/2026-12-08-loopback-ingress.md)。17:28用户明确批准共享窗口后，Caddy候选已生效并仅重启MMJ-HTTPS一次；原站保持、gczg正常TLS/页面/边界通过，验证后禁用定时回退。17:33复用原工具发布用户提供的WW原件，宿主与容器include摘要一致，`nginx -t`通过后仅reload；本机/公网/原件16字节及SHA256相同，未重建容器或再次重启Caddy。见[公网及校验文件记录](testing/2026-12-08-public-https-real.md)。平台提交/可信域名/IP仍待用户结果，隧道不是无人值守验收；其他共享变更继续遵守AGENTS.md。

## 已验证本地子阶段与本轮更新

2026-12-07实际运行API18180/H5 15173/MySQL私网，9单测+7MySQL集成+31前端+9工具测试、12项HTTP检查通过。运行包不含src/test身份适配器。详情见docs/testing/2026-12-07-p0-local.md。

上述为早期历史子阶段。本轮已完成14后端单测+8真实MySQL集成、53前端、23域名工具（Linux容器）、13配置工具及20出口工具测试；本次部署直接使用既有JAR/dist，没有重复这些测试。API/Web独立更新、Nginx配置及44项真实本机HTTP验收通过，其余14个容器（含MySQL）ID和状态未变。详见docs/testing/2026-12-07-public-boundary.md。两类authorize实际均503，属于未齐备配置的失败路径，不能宣称真实OAuth、公网HTTPS或固定出口已通过。

本次备份目录backups/20261207T072718Z及验证恢复库保留，只在本项目MySQL内操作；恢复脚本命令：`python tools/dev/verify_backup.py <备份UTC目录名>`。它检查SQL及配置hash，只新建唯一隔离库，绝不覆盖或删除原库；同实例验证不等于独立NAS备份。

如在本机.env修改API配置，先运行`python tools/dev/prepare_env.py`同步.private/api.env，再仅重建本项目API：`docker compose --env-file .env -f infra/compose.p0.yml up -d --no-deps --force-recreate api`。切换真实HTTPS必须明确设置`P0_ENVIRONMENT=production`、有效的HTTPS公网`P0_PUBLIC_BASE_URL`、`SESSION_COOKIE_SECURE=true`和完整有效的`P0_EGRESS_PROXY_HOST/PORT`；任一错误都拒绝启动，不能清空代理配置恢复直连。本地HTTP开发Cookie为false，不能拿它代替真实手机HTTPS验收。匿名健康只UP/DOWN，详细诊断只允许真实启用且已绑定超管会话。

完成阶段测试和提交后，先关联可信测试记录，再生成及独立验证部署包：

```powershell
python -X utf8 -B tools/dev/ci_api.py --local --export-jar .runtime/<本次唯一CI目录>/api-ci.jar
python -X utf8 -B tools/dev/package_release.py --web-dist .runtime/<本次隔离Web构建目录> --api-jar .runtime/<本次唯一CI目录>/api-ci.jar --api-build-manifest .runtime/<本次API CI目录>/ci-source-manifest.json --api-build-receipt .runtime/<本次API CI目录>/final-jar-evidence.json --record-evidence docs/testing/<本次阶段测试记录>.md
python -X utf8 -B tools/dev/package_release.py --web-dist .runtime/<本次隔离Web构建目录> --api-jar .runtime/<本次唯一CI目录>/api-ci.jar
python -X utf8 -B tools/dev/package_release.py --verify "F:\CODE\工程整改与售后\nux-buildcare\.runtime\releases\buildcare-p0-local-<提交前8位>.zip"
```

第一条命令仅在本地隔离 Maven 与集成测试成功后导出；会在 JAR 同目录排他生成 `ci-source-manifest.json` 和 `final-jar-evidence.json`，分别记录本次隔离workspace中实际编译的 `pom/src` 文件哈希与 Surefire/Failsafe 全绿计数，并将收据绑定到导出JAR的 SHA256。为本轮选用全新的 `.runtime` 子目录，避免与历史CI产物或旧收据混用。

输出位于 ignored `.runtime/releases`，包括完整Git源码、锁文件、JAR、H5 dist、部署说明、逐文件SHA256及源码提交号。不含本机环境、私钥、备份、数据库、node_modules或原始凭证证据；任一输入或祖先目录为链接/Windows重解析点即拒绝。同提交禁止覆盖，输入或测试证据漂移须重新核验。

`ci_api.py --local --export-jar` 仅在隔离 Maven 成功后，从本次临时工作区把 JAR 排他导出到仓库 `.runtime/`；拒绝项目外路径、链接祖先及覆盖已有文件。新包须提供本阶段隔离 API CI 的 `pom/src` 输入清单和全绿最终 JAR 收据（P4 的 `.runtime/p4-tests/` 证据只对应 P4，不能复用于 P5）。工具会将清单中每个 API 源文件哈希与干净提交逐一比对，并验证收据测试无失败/错误/跳过、CI JAR SHA256 与待打包 JAR 完全相同；ZIP 内仍使用规范路径 `services/api/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar`，而文件字节取自 `.runtime` 明确指定的隔离JAR。禁止以旧 target JAR 配当前源码生成包。清单/收据须保存在仓库 `.runtime/` 内，文件内容不进入部署包。只执行 `--record-evidence` 而不提供这两项时，工具仍可记录 `RECOVERED_EXISTING_ARTIFACTS` 历史快照，但该模式无法证明构建输入，**不能生成新部署包**。历史已交付包仍可独立验证。

隔离H5由--web-dist输入，包内仍为规范apps/web/dist；证据绑定实际输入，不能混用默认/隔离输入。验证模式只读ZIP，不依赖本机产物。包名保留历史buildcare-p0-local前缀，清单phase保留P0_LOCAL_ONLY表示真实验收边界；已实现范围以包内任务/测试记录与sourceCommit为准，当前是P5本地候选。解包后按[受控迁移说明](p1-database-upgrade.md)初始化配置、迁移及构建API镜像；可信JAR/dist可跳过重新编译，仍须配置和HTTP验证。它是本地验证交付包，不是正式上线批准。旧18f8607a及安全阶段fe527fa7包均保留。

## 独立运维候选（尚未部署）

[连续binlog保存](binlog-recovery.md)须专用8.4.9客户端/独占源实例、独立流与全备账号、VERIFY_IDENTITY及DDL冻结窗口；工具只导出新恢复计划，不连接恢复目标、不自动轮转或清理源日志。先在独立环境按文档实测源保留期/定期轮转/监督调度、封闭日志年龄、受限独立介质及异机恢复，再测RPO/RTO。不得向现有P0直接应用账号模板或把原SQL备份当作有binlog坐标的新基点。

[项目指标](project-metrics.md)、[主机指标](host-metrics.md)与[数据库指标](database-metrics.md)不由现有Compose自动执行。数据库指标另设最小列级只读账号，禁止复用API或root；主机指标应在实际要观察的操作系统运行，Windows总量与Docker VM容器口径分开。仅明确本地路径的报告可接入[持久健康监控](monitoring.md)，部署时须保持`tools/ops`及`tools/dev/backup_safety.py`相对结构。报告发布、过期处理、专用账号/ACL、独立收件、无人登录调度及ECS自身离线监控仍要实际部署核验，本地测试不构成授权自动安装或生产切换。
