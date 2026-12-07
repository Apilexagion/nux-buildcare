# P5 本地性能证据恢复记录

记录日期：2026-12-08。恢复方式为只读核验历史 JSON、XML、日志、冻结源码清单与当前正式源码；没有重新执行压测，也没有操作运行服务。

已找回 20 个真实应用 HTTP 会话、10 个真实应用 HTTP 会话读取 4 MiB 原图的逐请求样本。项目列表首轮失败，保留失败后以最小连接生命周期修复进行定向复测；原始详情、待办和文件成功样本有界沿用。正式整合后的最终 CI 又执行本类全部 3 项并通过，但本记录没有取得该次 CI 对应的逐请求 JSON，不将历史 P95 写成最终 CI 的新测量值。本地证据不构成真实环境性能验收。

## 已恢复的结果

Java 耗时从客户端单调时钟起点至完整 HTTP 响应体接收完成，后续 JSON/SHA256 校验不计入耗时；每份响应仍必须通过校验。预热不参与分位值，P50/P95 使用 nearest-rank。下表的失败数按测量请求计算。

| 历史执行与入口 | 会话数 | 测量样本 | 失败 | P95 / ms | 判断 |
| --- | ---: | ---: | ---: | ---: | --- |
| 首轮项目列表 | 20 | 200 | 187 | 10003.083867 | 失败，不满足 500 ms |
| 修复后项目列表定向复测 | 20 | 200 | 0 | 105.783183 | 本地定向通过，满足 500 ms |
| 首轮项目详情 | 20 | 200 | 0 | 95.943991 | 沿用未变路径的测量组，满足 500 ms |
| 首轮待办列表 | 20 | 200 | 0 | 94.249522 | 沿用未变路径的测量组，满足 500 ms |
| 首轮 4 MiB 原图完整读取 | 10 | 30 | 0 | 380.771614 | 本地完整性与授权通过；未设 500 ms 门槛 |
| 首轮跨项目原图请求 | 10 | 10 | 0 | 52.087322 | 全部返回预期 403；未设性能门槛 |

首轮 API 测量时间为 `2026-12-07T14:13:28.830217623Z`，共 600 测量请求、120 预热请求；预热有 37 个无效请求，测量有 187 个无效请求。列表测量结果细分为 116 个 HTTP 503、71 个无响应状态的请求失败、13 个 HTTP 200。首轮 XML 为 2 项测试、1 项失败、0 error、0 skipped，整体仍明确失败，不能因详情和待办测量组满足门槛而改记完整 API 测试通过。

列表定向复测时间为 `2026-12-07T14:20:01.971756651Z`，40 预热、200 测量，均 0 失败；P50 为 92.818557 ms，最大 191.586510 ms。对应 XML 为 1 项测试、0 失败/错误/跳过，日志为 `BUILD SUCCESS`。

文件测量时间为 `2026-12-07T14:12:02.124968940Z`，10 次预热、40 次测量，均 0 失败。30 次 HTTP 200 的响应体各为 4,194,304 字节，每份独立核对 SHA256；原件摘要为 `2fef8f24701a71f8be1746aaa2062a66196cbd3b13f34e0a02a62b02f8f482c6`。图片是可被真实图像解码器接受的确定性 PNG，通过合法私有 ancillary chunk 补齐至恰好 4 MiB。另 10 次跨项目访问均为预期 HTTP 403，禁止返回图片内容。

本次从各 JSON 的 `measurements` 数组独立重算了样本数、无效数、状态分布和 P95，均与报告汇总相符；不是仅转抄汇总字段。原始预热逐请求数组没有保存在这些 JSON 内，预热计数来自当时报告与测试结果。

## 原始证据与来源

三个原始结果仍同时存在于 `.runtime/p5-stage/performance-api/target/performance-results/` 的原名文件，以及以下稳定副本；相应两份文件 SHA256 一致。

| 稳定副本 | 原始文件名 | SHA256 |
| --- | --- | --- |
| `.runtime/p5-stage/performance-r1-api-20-sessions.json` | `api-20-sessions.json` | `d21c71737678c9ef075b19a7fe353594aa7d0ded1c3f7ad4a77716e6bdf78ecd` |
| `.runtime/p5-stage/performance-r2-project-list-post-fix.json` | `api-project-list-post-fix.json` | `5c2afeec8dce21df5f44a3d88b66f96852d0ada616d6b01031ac07eae1c6cefd` |
| `.runtime/p5-stage/performance-r1-files-10-sessions-4mib.json` | `files-10-sessions-4mib.json` | `5c937ade3b092189964eb2664edcb1647b002c6ec92f874a9def206f65e9412d` |

配套证据均位于 `.runtime/p5-stage/`：

- `performance-evidence.json`：历史综合收据，SHA256 `527cee133a4843e41b79a2acaa21e401a7406eff30a7e6ab90213e3cfedc2b3a`。其中列出的 9 个 JSON/XML/日志/硬件/工具测试证据，本次逐一核对 SHA256 和长度均一致。
- `performance-it-r1.xml`、`performance-tests-r1.log`：保留首次完整专项失败。
- `performance-it-r2-list-only.xml`、`performance-tests-r2-list-only.log`：保留列表定向复测成功。
- `performance-source-manifest.json`：测试后冻结源码指纹，SHA256 `b74fd2a92e6937a2a7673109a5fb95e7dc61a8b01096732deaabac5b6d3ec1b6`；它不是构建时嵌入的源码证明。
- `performance-base-manifest.json`、`performance-project-list.diff`、`performance-integration-contract.md`、`run-performance-it.py`：原始基线、最小补丁、证据复用约定与隔离执行参数。
- `performance-r2-hardware.json`：第二轮宿主机及容器限额记录。通用文件 `performance-hardware.json` 也对应第二轮 runId，不能拿它冒充第一轮独立宿主采集。

以上 `.runtime` 是本机 ignored 证据目录，不应将整个目录加入 Git 或交付包。公开仓库保留本记录及正式测试实现；本记录没有记录 Cookie、真实凭证或生产数据。

## 修复与正式源码对应关系

首轮项目列表在 JDBC 的 RowMapper 内调用 `summary(...)`，外层分页查询还占用连接时，统计查询需要再次借用连接。在 20 个并发会话、最大连接池 5 的条件下出现连接池饥饿。修复将分页结果先物化为 `List<Row>`，待分页查询返回、连接释放后再逐项调用 `summary(...)`；SQL、授权、筛选、排序、统计公式及池上限不因该修复扩大。

历史清单说明已有主源码只改动 `ProjectService.java`，新增 `ReadPerformanceIntegrationIT.java`。本次核验，两者的冻结副本与当前正式源码逐字一致，且与最终 CI 源码清单对应条目一致：

| 文件 | SHA256 |
| --- | --- |
| `services/api/src/main/java/cn/meijia/buildcare/ProjectService.java` | `2f2172bc4df8589e6228a5330639feb787b377c06ff8920b91d1da2694cc8354` |
| `services/api/src/test/java/cn/meijia/buildcare/ReadPerformanceIntegrationIT.java` | `d73a69b89434234e213af2747b2c9a42b24d405785dc53e08eb07691c42d9994` |

定向核对的 `pom.xml`、`FileIntegrationIT`、`P0IntegrationIT`、`ProjectController`、`TodoController`、`TodoService`、`FileController`、`FileService`、`FileStore`、`AuthService`、`RequestSecurity`、`RuntimeConfiguration`、`PersonnelService` 与历史冻结清单 hash 一致。当前 P5 的 `StorageService` 已因后续 EXPIRED 修复而变化；它不是本专项读取的项目、待办或原图内容接口，不能据此声称整个 P5 源码树与历史副本完全相同。

最终正式源码日志 `.runtime/ci-api/ci-api-delivery-final-20261208.log` 明确记录本类 3 项、0 失败/错误/跳过，整体 204 单元和 208 集成全绿。`.runtime/p5-delivery/final-20261208/final-jar-evidence.json` 将 149 项源码清单、测试计数与最终 JAR SHA256 `2e3dc72fb8a9332ace4592611103b95f1ea8d09a67bdc94ed60f839c82b78b0e` 绑定；源码清单 SHA256 为 `7e13afbdc41204a846c32f0a5fb8e403d0855721a502cb4411c78fa6833fda2c`。这证明三个专项在正式整合 CI 中通过；它不提供该次执行的新 P95，本记录只列可逐样本核验的历史数字。

## 环境、真实执行部分与 fixture 边界

API 和 Java HTTP 客户端在同一个 Linux amd64 Maven JVM 容器内，配额 2 CPU、1536 MiB；采样 cgroup 为 `cpu.max=200000 100000`、`memory.max=1610612736`。JVM 为 Eclipse Adoptium 17.0.17，最大堆 389,283,840 字节。独立 MySQL 容器限额 1 CPU、1024 MiB，数据为 1 GiB tmpfs；测试使用随机 internal Docker 网络，不映射宿主端口。第二轮宿主记录为 Docker Desktop、x86_64、16 逻辑 CPU、16,714,153,984 字节内存。

第一轮 runId 为 `buildcare-ci-319e1cffc1db4c0cacd482e2b08ee501`，第二轮为 `buildcare-ci-6f101823cbd447a1a31398c9501adad4`；各结果内含自身 cgroup/JVM 采样。历史综合收据保留两轮资源按精确名称检查为空的结果，本次没有重新检查或删除容器。

真实执行范围：随机端口 Spring Boot HTTP 服务、独立 MySQL SQL/授权查询、应用登录流程生成的独立 Cookie 会话、真实 HTTP 完整响应体、实际上传/图像解码/本地文件读取及逐份响应校验。20 个会话分别使用不同项目经理，每人仅有一个显式种入的项目、一条待整改记录及一条待办；每组以栅栏同时开始，每会话连续读取 10 次，无 think time。各 JSON 响应还校验只能包含调用者的授权项目。它不是浏览器渲染负载，也不是更大业务数据集的性能承诺。

OAuth 上游由 `P0IntegrationIT.GatewayConfiguration` 的测试适配器返回身份，微盘由 `FileIntegrationIT.FixtureWeDrive` 替身完成传输/校验回执；因此测试中的 `WEDRIVE_READY` 仅描述 fixture 路径。原件来自容器临时本地目录，归档入队、NAS 归档及历史读取均关闭。未调用真实企微/微信/微盘/NAS，不产生真实上游接入或真实归档回执。

## 验收边界与后续

本地 500 ms P95 门槛仅用于上述 API 读取专项，4 MiB 文件不套用此门槛。原始数字受小数据量、预热缓存、同容器客户端与 API、隔离网络及资源配额影响。未模拟或测量公网部署 RTT、10 Mbps 带宽、移动端首屏、真实 20 人网络/设备并发、真实微盘回源、NAS 历史读取或最终部署主机资源竞争。

P0 真实接入、P5 真实存储/网络性能以及 P6 真机试点与验收继续保持未通过。已有本地成功证据可沿用，后续在相应环境和版本就绪后补独立真实环境记录，不覆盖首轮失败，也不将本记录升级成部署或上线成功。
