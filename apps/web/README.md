# 工程整改与售后 H5

P0 使用真实接口验证身份接入、邀请绑定、照片选择和存储状态。接口不可用时明确展示错误，不加载演示用户或替代业务数据。页面为正式移动 H5，不包含原型中的仿真手机与流程演示外壳。

## 启动与检查

需要 Node.js 22.12+、24.x 或 26+；开发验证使用 Node.js 24.14.1。所有直接依赖均精确锁定，安装使用提交的 `package-lock.json`。

```powershell
cd apps/web
npm ci
npm run dev
```

开发地址为 `http://127.0.0.1:15173`，端口被占用会直接失败。`/api` 代理到 `http://127.0.0.1:18180`，需另行启动真实后端。

开发代理连接失败时仅输出固定提示，隐藏完整请求地址、查询参数及异常对象，避免 OAuth 授权码与 state 进入 Vite 日志。部署网关也需要独立设置查询参数脱敏。

```powershell
npm run typecheck
npm test
npm run build
```

构建产物位于 `dist/`。正式托管需要将前端路由回退到 `index.html`，并把 `/api` 交给同源后端；`vite preview` 只预览前端产物，不提供开发代理。

## 精确版本

| 依赖 | 版本 |
| --- | --- |
| Vue | 3.5.47 |
| Vue Router | 4.6.5 |
| Vant | 4.10.2 |
| TypeScript | 5.9.3 |
| Vite | 8.4.1 |
| Vite Vue 插件 | 6.1.1 |
| vue-tsc | 3.4.1 |
| Vitest | 5.1.2 |
| Node.js 类型 | 24.19.4 |

## 路由与接口

| 路由 | 能力 | 接口 |
| --- | --- | --- |
| `/p0` | 当前检查状态与真实 OAuth 入口 | `GET /api/v1/p0/status`、`GET /api/v1/auth/wecom/authorize`、`GET /api/v1/auth/wechat/authorize` |
| `/auth/result` | 当前登录与绑定结果 | `GET /api/v1/me` |
| `/bind?token=...` | 邀请凭证与独立验证码绑定 | `GET /api/v1/me`、`POST /api/v1/invites/consume` |
| `/p0/media` | 拍照、多选、格式与大小检查、本地预览 | 无上传请求 |
| `/p0/storage` | 存储限制、自动清理开关及真实归档检查项 | `GET /api/v1/p0/status` |

身份接口的 `401` 表示未登录，其他错误保留错误语义。邀请提交为 `{token, verificationCode}`；仅在 `/me` 提供 `csrfToken` 时发送 `X-CSRF-Token`。成功兼容 JSON 或 `204`，之后重新读取真实会话。邀请查询值读取后从地址中移除，仅保留于当前页面内存，不写入浏览器存储。

OAuth 由后端生成授权地址、校验 state、交换授权码并建立会话，成功跳转到 `/auth/result`。前端只接受 `open.weixin.qq.com` 或 `open.work.weixin.qq.com` 的 HTTPS 授权地址；不保存渠道凭证、访问令牌或授权码。

照片单张最多 `52428800` 字节（50 MiB），仅做客户端格式和大小检查，不替代后端文件验证。HEIC、HEIF、TIFF 等格式可能无法在当前浏览器预览。照片保持本地，离开页面或刷新后释放；没有上传、归档或自动清理动作。

## UI 与测试

基于 MeiUI 变量映射 Vant：默认浅色、中性色背景、局部品牌红、正文 14px、辅助文字 12px；可切换深色主题。浏览器存储只记录主题选择。移动导航横向滚动，支持安全区及键盘焦点。

Vitest 验证错误传递、请求超时、未知响应拒绝、401/403区分、授权跳转、CSRF按需发送和 50 MiB 边界。替身只位于 `tests/`，不进入运行时代码。真实 OAuth、跨设备拍照、归档落盘与清理需在服务和设备接入后验证，页面不会将本地单测结果显示为接入通过。
