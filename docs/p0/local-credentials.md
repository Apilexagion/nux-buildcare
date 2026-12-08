# 本机凭证录入与运行环境隔离

使用本项目独立终端录入凭证。不要将 Secret、数据库密码或完整 `.env` 发进聊天、提交 Git、复制到其他项目或写入命令行参数。配置存在仅表示“已配置待验证”，不表示腾讯平台、固定出口、真机或 NAS 已接通。

先明确选择要配置的分组，再在本机隐藏输入 Secret：

```powershell
python tools/dev/configure_local.py --group wecom
python tools/dev/configure_local.py --group wechat
python tools/dev/configure_local.py --group wedrive --group nas
python tools/dev/configure_local.py --group egress --group domain
```

不指定 `--group` 时工具要求交互选择，不会默认修改全部分组。分组只包括企微、微信、微盘工具、NAS 目录、出口代理、公共域名；不提供数据库密码、`P0_ENVIRONMENT` 或 `SESSION_COOKIE_SECURE` 编辑入口，也不会自动切换生产模式。

Secret 通过 `getpass` 隐藏输入；终端无法隐藏时立即取消，禁止回退到可见输入。已有值只显示“已配置”，不回显其内容；空输入保留已有值。企微 `WECOM_AGENT_ID` 只有在当前未配置时建议 `1000025`，已有非空值绝不替换。所有变更在最后输入 `yes` 才写入；取消、中断或输入换行不会写入本轮变更。

工具保留未选择的已知键、未知配置、整行及行尾注释、换行格式、UTF-8 BOM 和现有数据库密码。交互期间其他工具新增的未知配置也会保留；所选字段被并发修改时拒绝覆盖。配置文件采用原子替换，拒绝符号链接路径。单行 Secret 中的 `$`、`#`、引号等按 dotenv 格式引用，不执行环境变量插值。

保存后生成运行和测试的独立文件：

```powershell
python tools/dev/prepare_env.py
```

此命令只为 `.env.example` 中缺失的键补默认值；环境和安全 Cookie 缺失时固定使用本地开发默认值，不会从示例意外启用生产。已有环境/安全配置和非空数据库密码始终保留；密码仅在缺失或为空时生成随机值。它将 `.env` 拆分为：

| 本机文件 | 用途及允许内容 |
| --- | --- |
| `.env` | 本机完整配置，含数据库 root 密码、API、验证工具、NAS 等分组；不直接传入 API 或 Maven 容器 |
| `.private/api.env` | 明确 API 白名单：运行端口、业务数据库连接、环境/公共源/会话安全、企微与微信身份配置、微盘连接与独立 Secret、文件/归档/通知设置、出口代理；不含 root 密码、测试库凭证、P0 验证工具的 NAS 路径或未知键；API 内归档 worker 与清理开关强制关闭 |
| `.private/test.env` | 仅 `TEST_DB_URL`、`TEST_DB_USERNAME`、`TEST_DB_PASSWORD`；URL 固定为本项目独立 `nux_buildcare_test`，不包含 OAuth/微盘/NAS/root 凭证 |

`api.env`供Compose env_file使用，引用与转义防止$插值并保留反斜杠/引号；test.env仅为历史兼容保留的原始单行格式，不要交换加载方式。当前maven.ps1 -Integration通过ci_api.py --local创建随机隔离空库、公开夹具凭证和临时源码副本，不再读取或生成test.env；普通构建也不加载配置或连接P0网络。

`WECOM_WEDRIVE_SECRET` 已纳入 API 白名单，供正式文件持久化适配使用；为空时 API 和 P0 微盘工具均使用已配置的 `WECOM_SECRET`，是否具备微盘调用权限仍须真实验证。配置该 Secret 不会自动启用 `WEDRIVE_ENABLED`。NAS 历史读取设置可传入 API，实际归档写入仍由独立 worker 执行，不能将 P0 探测目录视为真实 NAS 已接通。

P1的API_MYSQL_USERNAME/API_MYSQL_PASSWORD成对覆盖API私密连接，原MYSQL_PASSWORD继续用于MySQL初始化及受控备份，不能替换为runtime密码。production还须SPRING_FLYWAY_ENABLED=false。prepare_database_access.py --kind migration或runtime只准备独占ACL文件，不执行SQL、不改.env或服务；后续显式迁移/合并见[受控升级](../p1-database-upgrade.md)。

```powershell
powershell -ExecutionPolicy Bypass -File tools/dev/maven.ps1
powershell -ExecutionPolicy Bypass -File tools/dev/maven.ps1 -Integration
```

本机 `.env`、`.private` 必须继续被 Git 忽略。文件创建使用受限权限；Windows 还需核对项目目录和 `.private` 的 ACL，仅向操作员和必要服务开放。工具不打印任何凭证，但配置目录的访问权限仍由本机 ACL 决定。

工具测试只使用独立临时目录和虚构数据，不读取或写入项目真实 `.env`：

```powershell
python -m unittest discover -s tools/dev -p test_local_credentials.py -v
```

生产启用前另行核验 HTTPS 公共源、安全 Cookie、受控固定出口和对应真实接入记录。交互录入与文件生成不自动重建容器、修改腾讯后台或完成验收。
