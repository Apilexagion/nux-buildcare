# 12 月 10 日受控真实业务联调部署证据

用户已明确批准本项目联调窗口；本记录只确认实际部署和限定验证，不表示 P0 或业务试点通过。时间为北京时间，原始收据保留 UTC。

## 执行结果

- 01:48 停止旧 API eae0eb8a7864，确认无其他项目库连接后创建新备份 backups/20261209T174808Z；11,605 字节，SHA256 `73dd0e78f2989506cdd1cb056930d0d992d8c6194c229b4ecf24e54b16f7a4c5`。本次核验摘要、原表行数；沿用已有真实备份隔离升级演练，本次新备份未单独恢复，不声称恢复验收。
- 01:52 使用已验候选镜像和既有私密迁移配置执行一次 --migrate-only，容器退出 0；V1–V12 全部成功、41 表和 45 触发器集合完全匹配。原六表行数与字段摘要一致，Flyway 仅比较原两行，p0_users 仅排除 V3 预期变动的 updated_at。
- 创建既有准备材料中的 buildcare_runtime，实际 41 表权限与 runtime-grants.sql 相等，无额外全局/库/列权限、GRANT OPTION 或继承角色；未更改旧账号密码。
- 仅以基础 Compose + public + `.runtime/p5-real-candidate-20261209/compose.candidate.yml` 执行 api 的 up --no-deps --no-build --pull never。API 07866736e601、UID999、只读根及项目 file-data 卷，健康 UP，重启计数 0。运行 JAR SHA256 `04235e860543e28b1eb9ff3516bc80617028aff442504b2b40a1b8f154032dd3`，实际环境匹配候选。
- API 镜像 `nux-buildcare-p5-api@sha256:2d60e8f1be569515299c0a99626ece9c167b851ae3ee7a6796e77349f1baea17`；仅开启微盘上传 worker。NAS 归档、历史读取、归档入队、通知及清理均关闭。
- 02:08 发布既有候选 Web 共 52 文件，新资产先写、index 最后原子替换，旧资产保留；仅项目 Web nginx -t/reload。Web 仍 0417d7f52433，入口 SHA256 `cfe1601c0f1f4947daccd8ed61e21f688e528cfa5799f4dacd29feb1c79cd4e9`。
- 正常 TLS 公网读取 52 文件，大小/字节摘要与发布清单全部相同。11 项公网边界通过：me、项目、详细诊断、上传状态及文件内容匿名 401，伪造身份头仍 401，敏感文件与公网 health 为 404，公开 status 仅登录能力。公网 health 的 404 是既有入口保护；本机 health 为 200/UP。
- 与停写前生命周期快照比较，其他 15 个既有容器的 ID、镜像、状态和启动时间不变；MySQL 9555d6b2b694 未重启。未重启共享 Caddy、Docker、EasyTier或主机。

## 证据与复用边界

原始脱敏收据：`.runtime/pilot-window-20261210/` 下 backup、migration-verified、runtime-account-verified、api-verified、web-published、public-assets-verified 和 public-boundary-verified。原配置、完整旧 Web、原行字段摘要和迁移日志留在受限 `.private/pilot-window-20261210/`；不得输出或打包该目录。一次性备份脚本只支持 backup，不能重复运行；迁移和切换已执行，须按收据接续。

212 单元、208 隔离集成、17 项最小账号和真实备份隔离升级演练沿用[原候选证据](2026-12-09-real-candidate.md)，没有重跑或新建同版本包。归档 worker JDBC 信任隔离补丁不在部署候选内；NAS 关闭，须单独完成该补丁与运行库可信 TLS、归档账号、NAS 服务身份/挂载验证，不能把源码测试当部署通过。

## 真实业务仍待验

切换后只读查询：唯一 ACTIVE SUPER_ADMIN，已绑定项目经理 0、项目 0。因此尚无 H5→微盘→项目整改闭环、第二真实身份隔离或新候选 OAuth 的真机成功证据。旧内存会话失效，Android 须重新登录。

下一步：超管在 /admin/users/new 创建真实员工的项目经理档案（来源企业微信），在档案签发邀请；由该员工在自己的企微会话完成 OAuth 与一次性邀请绑定，当前口径为只交付六位邀请码（旧 43 位 token + 8 位核验码已废除）。再由超管 /projects/new 新建明确标记的联调项目，选择已绑定经理；在项目整改页拍摄测试照片，等待微盘持久化后发布、完成照片提交与人工审核。禁止直接插库绑定、模拟经理身份或将初始超管改成经理绕过前置。

相册缩略图仍 FAIL，新增移除/清空确认的 Android 真机证据待补；NAS 身份/挂载、iOS、独立备份恢复、断网补偿、固定出口长期性/网络隔离和无人值守冷启动继续保留。服务号真实接入按用户指令暂缓。P0 整体 BLOCKED，自动清理关闭。
