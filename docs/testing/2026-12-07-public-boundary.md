# 2026-12-07 本地公网边界补丁部署与 HTTP 验收

结论：本项目 API/Web 已更新，Nginx 配置检查及 **44 项真实本机 HTTP/路由检查通过**。本轮只验证本机部署边界；真实公网入口、固定出口、平台 OAuth、微盘/NAS、手机和冷启动仍未验收，P0 整体保持 **BLOCKED**。

机器证据为 [http-smoke-2026-12-07-public-boundary-090943735987Z.json](http-smoke-2026-12-07-public-boundary-090943735987Z.json)，记录时间为 `2026-12-07T09:09:43Z`（北京时间 17:09:43）。早期 56 项自动化及 12 项 HTTP 记录保留，未覆盖或冒充本轮结果。

## 构建产物与执行范围

使用已完成本轮后端/前端测试的现有产物，没有重复 Maven 或前端测试：

| 产物 | 实际核对 |
| --- | --- |
| `services/api/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar` | 25,084,273 字节，修改时间 `2026-12-07T08:27:08Z` |
| `apps/web/dist/index.html` | 545 字节，修改时间 `2026-12-07T08:26:05Z` |
| API 运行镜像 | 仅使用 `infra/Dockerfile.api-local` 复制已有 JAR 构建，没有重新下载 Maven 依赖 |

`prepare_env.py` 已通过工具同步 API 白名单和独立测试环境文件，保留原有数据库密码；没有展示 `.env`、`.private` 环境内容或完整 Docker inspect/config。域名校验 include 和只读 public 目录已存在，本次没有重新导入、替换或删除平台原件。入口 token/nginx/header 原先不存在，已用 `prepare_ingress.py` 生成独立草案；没有启用 `compose.public.yml`、开放 8300 或修改防火墙，后续生成须复用既有 token。

实际部署与验证命令（均从仓库根目录执行）：

```powershell
python -B tools/dev/prepare_env.py
python -B tools/dev/prepare_ingress.py
docker compose --env-file .env -f infra/compose.p0.yml build api
docker compose --env-file .env -f infra/compose.p0.yml up -d --no-deps api web
docker exec nux-buildcare-p0-web-1 nginx -t
python -X utf8 -B tools/dev/smoke.py
```

本次 Python 使用应用捆绑的 Python 3，命令中的 `python` 对应本机该运行时。API 最小健康检查在执行完整 smoke 前已返回 `UP`；`nginx -t` 返回语法及配置检查成功。没有重启主机/Docker，没有操作 MySQL 生命周期、重置迁移、清卷、停止或修改其他项目。

## 容器隔离复核

前后均为 16 个容器，只替换本项目 API/Web；其余 14 个容器的 ID 和状态逐项一致。MySQL 仍为 `9555d6b2b694`，运行且 healthy。

| 本项目容器 | 更新前 ID / 状态 | 更新后 ID / 状态 |
| --- | --- | --- |
| API | `1fdc4c6e961f` / running | `557c4b1e5889` / running |
| Web | `92d0b22b9519` / running | `17cbef27c53b` / running |
| MySQL | `9555d6b2b694` / running | `9555d6b2b694` / running |

其余容器只记录 ID 和状态，不读取其配置、环境或日志：

| ID | 前后状态 |
| --- | --- |
| `27385f4c863b` | created |
| `55bccb377a07` | created |
| `3ab974459f16` | created |
| `5e48728cc4df` | created |
| `47874bafa736` | created |
| `fd77cb1dad07` | running |
| `992bfd5adb99` | running |
| `a78fb550a4e3` | running |
| `2a617dd79e1b` | running |
| `27421ff7951e` | running |
| `7cacaff32275` | exited |
| `538cf4950ea7` | exited |
| `c86e96455402` | exited |

## 44 项 HTTP 检查的证据范围

| 检查 | 实际结果 |
| --- | --- |
| 健康与匿名登录能力 | health 为 200 且仅 `status=UP`；status 为 200 且仅含两类布尔 capabilities，未公开内部检查/配置 |
| 匿名身份和详细诊断 | me、details、伪造角色 query/Cookie/请求头访问 details 均 401；错误结构和请求编号符合约定 |
| 匿名写入/退出 | 邀请消费及 logout 均 401，没有创建邀请、用户或业务数据 |
| 两类授权入口/回调 | wecom、wechat authorize 均 503，表示当前必需配置未齐备；无效回调均在身份兑换前返回 503，没有访问腾讯 OAuth |
| API 路由与方法 | 未知来源/未知 API 为 JSON 404；错误方法为 JSON 405，没有回退到 H5 首页 |
| H5 与缓存 | 5 个 H5 入口可访问，HTML 为 no-store，含 CSP/nosniff/no-referrer/DENY；实际 JS/CSS 为版本化长期缓存 |
| 敏感路径 | 18 类点文件、私密目录、源码/配置/工具/文档/备份等路径均 404，不返回 H5 首页 |
| 缺失校验与资源 | 随机缺失 WW/MP 校验文件 GET/HEAD 均 404，缺失 JS 资源为 404，没有 SPA 兜底 |
| API 缓存与错误 | 成功及错误 API 都为 no-store/no-cache，包含请求编号；错误没有额外内部字段 |
| 本轮敏感日志 | 随机 query/body/header 哨兵未出现在本项目 API/Web 本轮时间范围内的日志中，没有打印原始日志、授权 URL、Cookie 或请求体 |

日志检查通过两个 Compose 标签定位本项目运行容器，再执行 `docker logs --since`；没有解析 Compose 环境或读取凭证文件。检查末尾再次确认 API/Web ID 未发生变更。证据按 UTC 时间新建文件，使用排他创建，不覆盖历史。

本轮没有真实超管会话，因此不能把匿名 401 检查称为真实超管正向访问验收；这部分仍依赖真实 OAuth 和手机。域名校验工具的本地/Linux 测试也不能证明 ECS 运行 Linux。DNS/AAAA 分歧、远端系统身份、合法 HTTPS 和真实固定出口继续按 [domain-onboarding.md](../p0/domain-onboarding.md) 核查，自动清理保持关闭。本轮未执行 Git 提交。
