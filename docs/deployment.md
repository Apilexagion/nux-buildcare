# P0本地部署与恢复

仅部署本机独立验证环境，不能视作生产包验收。原演示HTML服务8767不属于正式应用。

要求：Docker Desktop处于Linux容器模式；Java17可选（使用Maven17容器构建）；Node24.14.1/npm11.11；Python3用于本机配置与备份。所有命令从仓库根目录执行。

```powershell
python tools/dev/prepare_env.py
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
docker compose --env-file .env -f infra/compose.p0.yml up -d api web
python tools/dev/smoke.py
```

正式P0服务仅localhost：H5 http://127.0.0.1:15173/p0 ，API http://127.0.0.1:18180/api/v1/health 。MySQL没有宿主机端口。数据库名nux_buildcare，测试库nux_buildcare_test，均为独立项目新建。

开发前端可在apps/web运行npm run dev，使用15173严格端口及/api代理；与容器H5二选一，禁止抢占端口。真实OAuth需要配置公共HTTPS域名、平台可信域名及Secure Cookie，本机HTTP不能替代手机端验证。

## 数据与凭证

`.env`只留本机，工具生成的`.private/api.env`不含MySQL root密码。MySQL用nux-buildcare-p0_mysql-data named volume；Maven缓存为nux-buildcare-p0_maven-cache。严禁执行`down -v`、`volume prune`或删除卷。不要在日志/截图/证据中暴露OAuth查询串、Secret、code或token。

备份：运行`python tools/dev/backup.py`，只备份本项目DB及本机配置到ignored backups。当前尚无正式照片和NAS原件；后续必须备份文件、审计及独立NAS原件并恢复演练，不能把本地SQL备份称作文件安全验收。

回退：首先停止本项目新写入，保留当前数据库和配置，切换已验证的上一提交/镜像再启动。Flyway前向迁移不自动降级，若有不兼容迁移应先建立新隔离卷恢复备份并核验，再由用户确认切换。不得把空库或旧备份直接覆盖现有数据。单纯重启容器不证明无人登录冷启动。

停止本项目时仅执行`docker compose --env-file .env -f infra/compose.p0.yml stop`，不要停止Docker或其他Compose项目。

## 已验证本地子阶段

2026-12-07实际运行API18180/H5 15173/MySQL私网，9单测+7MySQL集成+31前端+9工具测试、12项HTTP检查通过。运行包不含src/test身份适配器。详情见docs/testing/2026-12-07-p0-local.md。

本次备份目录backups/20261207T072718Z及验证恢复库保留，只在本项目MySQL内操作；恢复脚本命令：`python tools/dev/verify_backup.py <备份UTC目录名>`。它检查SQL及配置hash，只新建唯一隔离库，绝不覆盖或删除原库；同实例验证不等于独立NAS备份。

如在本机.env修改API配置，先运行`python tools/dev/prepare_env.py`同步.private/api.env，再仅重建本项目API：`docker compose --env-file .env -f infra/compose.p0.yml up -d --force-recreate api`。切换真实HTTPS前将SESSION_COOKIE_SECURE=true；本地HTTP测试需false，production拒绝false。

完成阶段提交后运行`python tools/dev/package_release.py`生成ignored .runtime/releases部署ZIP，含Git源码、锁文件、JAR、H5 dist、部署说明及SHA256清单；不包含.env、备份、数据库、node_modules或原始运行证据。解包后按本页初始化本机配置并构建API镜像；已有JAR/dist可跳过重新编译，但仍须配置和HTTP检查。包为P0本地验证包，不是正式业务上线包。
