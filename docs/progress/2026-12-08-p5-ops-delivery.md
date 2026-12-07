# P5运维增量交付回执（2026-12-08）

完整包固定于本地源码提交`e64854bcf3c2ab22b83512f687dab89ce369f4d8`。本回执在生成及独立验包后补记，不声称包含于包自身；不因后补回执重复打相同包。旧`f63f537a`包保留。

| 项目 | 实际结果 |
| --- | --- |
| 源码提交 | `e64854bcf3c2ab22b83512f687dab89ce369f4d8`；28文件变更，本地提交，未push |
| 完整包 | `.runtime/releases/buildcare-p0-local-e64854bc.zip` |
| 字节数 | 26,366,185 |
| SHA256 | `be16d7854101e259e136a7c21edf5a05ceea6698d74be82c002c939195964f21` |
| 文件清单 | 444项：393源码、1 API JAR、50 H5；另含release-manifest.json |
| 产物来源 | `CI_VERIFIED_ARTIFACTS`，149项API pom/src和同次全绿收据/JAR仍匹配，API/Web未变 |
| API JAR | `2e3dc72fb8a9332ace4592611103b95f1ea8d09a67bdc94ed60f839c82b78b0e`，使用隔离CI字节，未取旧P4 target |
| 独立验包 | `package_release.py --verify`退出0，444项路径/敏感名/私钥头/文件大小/SHA256通过 |
| 运行与真实状态 | 旧P0三容器ID保持不变；未迁移原库、未部署P1–P5、未改ECS、未发真实告警，清理关闭 |

完整包含原P1–P5本地候选及新增binlog、三类指标/监控适配和P6准备材料；不含真实`.env`/密码/私钥、数据库、原始binlog、工程照片、备份、ignored运行证据、RPM/客户端二进制、node_modules或独立运行配置。既有已追踪的脱敏P0本地证据fixture仍属源码材料，不等于打入真实凭证证据。包名前缀`P0_LOCAL_ONLY`保留真实验收边界，不表示仅有P0代码或已获上线批准。

源码文件收录的是该干净提交对应的Windows工作树字节；受Git文本属性管理的部分旧文本文件保留CRLF，故不声称所有源文件与`git show`原blob逐字节一致。独立复核只允许按Git已声明文本属性归一化CRLF/LF，禁止忽略其他变化；JAR、H5、需求基线和ZIP清单始终按原始字节核验。

独立使用zipfile/hashlib复核444载荷及清单：393源码中304项原字节与提交一致，89项仅CRLF/LF差异，均用该提交的`git check-attr --source`核实为明确文本/eol属性，无其他差异。50个H5与冻结目录、规范JAR均原字节一致；保留`infra/egress/evidence`和`tools/p0/evidence`中既有两项已追踪脱敏fixture，无ignored运行证据。独立回执`.runtime/p5-ops/final-20261208/independent-release-verification.json`，SHA256 `e53269200cb0746d76ab42aed80deb88841485fb3462d27572f7be260b3cb970`；未解压或修改包。

## 验证依据

[运维测试记录](../testing/2026-12-08-p5-ops.md)：146项工具测试（binlog32、项目31、主机25、数据库25、HTTP监控19、报告适配14）及2个真实MySQL E2E/19类检查通过。包括带坐标全备/停流补取/XID截止恢复、同UUID RESET同名日志拒绝、41表V12最小列级账号、聚合/反向权限和TLS失败路径；两组临时标签资源根复查已消失。指标枚举错误和Linux单CPU分量回退均修复，不把原正常采样冒称为修复后新真实测量。

业务代码/依赖未变，限定沿用最终204单元/208集成、329前端、类型检查/构建、17项production账号/迁移探针及最终V12备份恢复证据，未重复全量CI。[性能证据恢复](../testing/2026-12-08-p5-performance.md)保留历史失败与组别边界，不冒称真实弱网、手机或最终CI新P95。

原始受控证据：

- `.runtime/p5-ops/final-20261208/final-ops-verification.json`（SHA256 `0239db0dcd1975df5153c6167125d302513361f39177dc3990ce2ba78bab2b8e`）：最终代码/测试/日志、历史样本报告契约、P0容器ID及精确资源清理核验。
- `.runtime/releases/build-provenance-e64854bcf3c2.json`：干净提交、同次CI来源和本阶段测试文档绑定。
- binlog及数据库真实证据具体路径、客户端官方材料验签/重建步骤见运维测试和[binlog说明](../binlog-recovery.md)；敏感原始数据不打包。

独立复核命令：

```powershell
python -X utf8 -B tools/dev/package_release.py --verify .runtime/releases/buildcare-p0-local-e64854bc.zip
```

解包到新目录并验包后才使用其中规范API JAR，按[受控迁移与部署](../deployment.md)办理真实环境检查/备份/窗口，不能用此包覆盖旧库或现有运行dist。数据库指标Docker回放夹具固定读取`.runtime/p5-delivery/final-20261208/api-ci.jar`及上述SHA；在新解包环境重放时，应把包内已验规范JAR排他复制到该新建临时路径，不从开发机旧target取字节，且仅新建独占测试资源。

## 当前阻塞及下一执行点

远端控制仍被桌面版工具网络策略/Workbench读取超时阻断，用户原授权有效，无远端命令成功；不再次索取同一授权/脚本、不循环原路径。需恢复桌面版控制通道后先执行Windows只读核查；不假设已完成SSH/HTTPS/EasyTier/固定出口。

源码实现不等于生产部署：binlog轮转/保留/监督调度、独立介质及异机恢复、DB/文件在线一致性、RPO/RTO；指标周期发布/调度、独立接收端及真实收件；API5xx/延迟、出口实测速率与真实NAS身份等仍未完成。清理删除执行器尚未实现，真实微盘语义/独立空间未验，保持关闭。P0手机/平台/存储及冷启动、P6七角色和1–2项目/培训/演练/上线决定完整保留，详见[任务清单](../plan/tasks.md)。
