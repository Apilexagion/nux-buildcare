# P0本地部署与恢复

仅部署本机独立验证环境，不能视作生产包验收。原演示HTML服务8767不属于正式应用。

要求：Docker Desktop处于Linux容器模式；Java17可选（使用Maven17容器构建）；Node24.14.1/npm11.11；Python3用于本机配置与备份。所有命令从仓库根目录执行。

```powershell
python tools/dev/prepare_env.py
# 首次安装且尚无校验配置时零文件生成；已有平台原件时不删除/替换，按专项导入说明维护。
python -B tools/dev/domain_verification.py
# 下行只用于首次安装启动本项目独立MySQL，已有运行环境更新不要重复操作数据库生命周期。
docker compose --env-file .env -f infra/compose.p0.yml up -d mysql
# 待数据库healthy后执行真实MySQL集成验证和打包
powershell -ExecutionPolicy Bypass -File tools/dev/maven.ps1 -Integration
cd apps/web
npm ci
npm run typecheck
npm test -- --run
npm run build
cd ../..
docker compose --env-file .env -f infra/compose.p0.yml build api
docker compose --env-file .env -f infra/compose.p0.yml up -d --no-deps api web
docker exec nux-buildcare-p0-web-1 nginx -t
python -X utf8 -B tools/dev/smoke.py
```

正式P0服务仅localhost：H5 http://127.0.0.1:15173/p0 ，API http://127.0.0.1:18180/api/v1/health 。MySQL没有宿主机端口。数据库名nux_buildcare，测试库nux_buildcare_test，均为独立项目新建。

开发前端可在apps/web运行npm run dev，使用15173严格端口及/api代理；与容器H5二选一，禁止抢占端口。真实OAuth需要配置公共HTTPS域名、平台可信域名及Secure Cookie，本机HTTP不能替代手机端验证。

## 数据与凭证

`.env`只留本机，通过`configure_local.py --group <分组>`隐藏输入平台Secret，不使用命令行参数传Secret。`prepare_env.py`保留已有非空数据库密码、未知键和注释；`.private/api.env`仅API白名单，不含MySQL root、测试凭证、微盘独立Secret或NAS路径；`.private/test.env`仅测试库三项凭证，只有`maven.ps1 -Integration`的测试容器读取，普通构建不加载凭证。配置工具不自动启用production/Secure，详见docs/p0/local-credentials.md。MySQL用nux-buildcare-p0_mysql-data named volume；Maven缓存为nux-buildcare-p0_maven-cache。严禁执行`down -v`、`volume prune`或删除卷。不要在日志/截图/证据中暴露OAuth查询串、Secret、code或token，不执行输出完整环境的Docker inspect/config。

备份：运行`python tools/dev/backup.py`，只备份本项目DB及本机配置到ignored backups。当前尚无正式照片和NAS原件；后续必须备份文件、审计及独立NAS原件并恢复演练，不能把本地SQL备份称作文件安全验收。

回退：首先停止本项目新写入，保留当前数据库和配置，切换已验证的上一提交/镜像再启动。Flyway前向迁移不自动降级，若有不兼容迁移应先建立新隔离卷恢复备份并核验，再由用户确认切换。不得把空库或旧备份直接覆盖现有数据。单纯重启容器不证明无人登录冷启动。

停止本项目时仅执行`docker compose --env-file .env -f infra/compose.p0.yml stop`，不要停止Docker或其他Compose项目。

## 仅更新已有本地 API/Web

先核对已验证的`services/api/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar`及`apps/web/dist`存在，记录容器ID/状态；没有新代码/依赖变化时不重复已通过测试。按需执行`python tools/dev/prepare_env.py`同步配置，确认域名校验include和public挂载目录已存在。新环境零文件生成见上；已有原件不重导入或覆盖。随后仅执行`build api`、`up -d --no-deps api web`、`nginx -t`和新版smoke，不操作MySQL或其他项目。

smoke固定访问本机15173，不使用系统代理、不跟随OAuth跳转、不携带真实会话。匿名status只检查capabilities，详细诊断要求匿名401；安全失败、源码/点文件404、缺失校验文件404、缓存和本轮日志哨兵检查完成后，新建`docs/testing/http-smoke-<日期>-public-boundary-<UTC时间>.json`，不覆盖早期证据。实际HTTP数量随HTML构建资源引用数记录，2026-12-07本轮为44项。

如需准备后续专用公网入口，可运行`python -B tools/dev/prepare_ingress.py`；它只生成被忽略的独立配置并保留既有token，不启用public Compose、不开放8300、不改防火墙。当前本地更新仅使用`compose.p0.yml`。在核实ECS真实OS、EasyTier来源限制、域名/证书和回滚点之前，不能执行Linux草案或直接启用公网；用户已有的最小可回滚授权及重大共享服务边界见AGENTS.md与docs/p0/domain-onboarding.md。

## 已验证本地子阶段与本轮更新

2026-12-07实际运行API18180/H5 15173/MySQL私网，9单测+7MySQL集成+31前端+9工具测试、12项HTTP检查通过。运行包不含src/test身份适配器。详情见docs/testing/2026-12-07-p0-local.md。

上述为早期历史子阶段。本轮已完成14后端单测+8真实MySQL集成、53前端、23域名工具（Linux容器）、13配置工具及20出口工具测试；本次部署直接使用既有JAR/dist，没有重复这些测试。API/Web独立更新、Nginx配置及44项真实本机HTTP验收通过，其余14个容器（含MySQL）ID和状态未变。详见docs/testing/2026-12-07-public-boundary.md。两类authorize实际均503，属于未齐备配置的失败路径，不能宣称真实OAuth、公网HTTPS或固定出口已通过。

本次备份目录backups/20261207T072718Z及验证恢复库保留，只在本项目MySQL内操作；恢复脚本命令：`python tools/dev/verify_backup.py <备份UTC目录名>`。它检查SQL及配置hash，只新建唯一隔离库，绝不覆盖或删除原库；同实例验证不等于独立NAS备份。

如在本机.env修改API配置，先运行`python tools/dev/prepare_env.py`同步.private/api.env，再仅重建本项目API：`docker compose --env-file .env -f infra/compose.p0.yml up -d --no-deps --force-recreate api`。切换真实HTTPS必须明确设置`P0_ENVIRONMENT=production`、有效的HTTPS公网`P0_PUBLIC_BASE_URL`、`SESSION_COOKIE_SECURE=true`和完整有效的`P0_EGRESS_PROXY_HOST/PORT`；任一错误都拒绝启动，不能清空代理配置恢复直连。本地HTTP开发Cookie为false，不能拿它代替真实手机HTTPS验收。匿名健康只UP/DOWN，详细诊断只允许真实启用且已绑定超管会话。

完成阶段测试和提交后，先关联可信测试记录，再生成及独立验证部署包：

```powershell
python -X utf8 -B tools/dev/package_release.py --record-evidence docs/testing/2026-12-07-public-boundary.md docs/testing/2026-12-07-recovery.md
python -X utf8 -B tools/dev/package_release.py
python -X utf8 -B tools/dev/package_release.py --verify "F:\CODE\工程整改与售后\nux-buildcare\.runtime\releases\buildcare-p0-local-<提交前8位>.zip"
```

输出位于 ignored `.runtime/releases`，包括完整Git源码、锁文件、JAR、H5 dist、部署说明、逐文件SHA256及源码提交号。不含本机环境、私钥、备份、数据库、node_modules或原始凭证证据；任一输入或祖先目录为链接/Windows重解析点即拒绝。同提交禁止覆盖，输入或测试证据漂移须重新核验。`RECOVERED_EXISTING_ARTIFACTS` 是事后关联既有测试的哈希快照，不是构建时源码证明。

解包后按本页初始化本机配置并构建API镜像；已有可信JAR/dist可跳过重新编译，仍须配置和HTTP检查。包为P0本地验证包，不是正式业务上线包。旧 `18f8607a` 包保留，但不能作为后续加固代码的交付版本。
