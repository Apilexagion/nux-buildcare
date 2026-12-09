# 12 月 10 日业务照片前端增量发布

本增量已发布至 https://gczg.mmjai.cn，属于已批准的受控业务联调，不代表 P0 或正式业务验收通过。原始发布收据 UTC 为 2026-12-09T21:02:24.934183+00:00（北京时间为 12 月 10 日）。

## 修复与验证

- 修正文件内容路径为 /api/v1/files/{id}/content?variant=original|thumbnail|preview；校验同源路径、文件 ID 和 variant，兼容后端省略空衍生图字段。
- 业务画廊缺少衍生图时回退原图；候选队列增加本地缩略图/大图及恢复记录的鉴权图片。共用大图预览支持滑动、缩放、关闭，系统返回仅退出预览。移除或取消临时上传先确认，取消保留，释放临时对象 URL。
- 沿用本增量已通过的 122 项定向测试、类型检查和最终隔离构建，不重复执行。浏览器收据为 desktop-mocked-api，6 项交互通过、pageErrors=0，包括返回、关闭历史、候选预览、取消移除、恢复鉴权图片及确认移除；不等于手机或真实业务通过。
- 最终构建 .runtime/business-photo-20261210/web-dist-final 共 55 文件，index.html SHA256：952417397edba4bb7d384c879fbf5e9da531ff467e6caf1727228af836c15e22。
- 58 项公网核验通过：4 个 SPA 路由入口 /p0、/p0/media、/projects、/rectifications/pilot-read-only 与候选入口逐字节一致，54 个静态文件逐字节及 SHA256 一致，入口 CSP 保持。

## 发布现场与证据

首轮发布遇到公网 502，已回退旧入口；定位为原单次 SSH 回源退出，ECS 回环 18300 无监听。复用已有密钥和已批准的受限反向 SSH 在受控前台会话恢复后，公网旧版基线 200 且摘要相等，再发布本增量。没有更改 sshd/Caddy 配置或重启共享服务。受控前台隧道不构成无人值守/冷启动验收。

复用并校验首轮旧入口备份，先写静态资产、最后原子替换入口，保留旧资产；静态更新无需 nginx reload，本次未再次 reload 或重启容器。旧入口备份 .runtime/business-photo-20261210/before-web-increment/index.html，SHA256 cfe1601c0f1f4947daccd8ed61e21f688e528cfa5799f4dacd29feb1c79cd4e9。

发布前后 Web 0417d7f52433、API 07866736e601、MySQL 9555d6b2b694 的身份与生命周期一致；API JAR SHA256 保持 04235e860543e28b1eb9ff3516bc80617028aff442504b2b40a1b8f154032dd3。未重跑迁移，未修改数据库，未重打 e648 包。

原始脱敏收据保留于 .runtime/business-photo-20261210/browser-verified.json 及 web-published.json。发布收据沿用脚本状态名 PASS_P0_FRONTEND_INCREMENT，仅表示本次静态增量通过；不表示 P0 整体通过。

## 尚未通过

Android 企微相册可直接多选并加入候选，但本地缩略图仍报“此设备无法预览”；该 SDK 本地资源问题与业务文件内容 URL 修复分别跟踪，脱敏协议/策略信号待反馈，不猜测放宽 CSP。移除/清空确认的 Android 真机验收仍待。

真实经理邀请绑定、首个联调项目、H5 图片上传→微盘持久化→整改提交/完成照片/人工审核尚无成功证据；NAS 运行身份/挂载、可信数据库 TLS、独立备份恢复、iOS、网络隔离及无人值守门槛保留。仅微盘上传 worker 开启，其余自动任务保持关闭；服务号接入按用户要求暂缓。
