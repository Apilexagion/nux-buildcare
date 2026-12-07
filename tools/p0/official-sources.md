# P0 官方协议核验（2026-12-07）

已只读访问以下当前官方页面。内置检索工具被本机代理拒绝后，改用 HTTPS 直接读取官方内容，没有使用镜像作为接口依据，也没有携带任何项目凭证请求业务接口。

## 企业微信

| 能力 | 官方文档与已确认协议 |
| --- | --- |
| 应用凭证 | [获取 access_token](https://developer.work.weixin.qq.com/document/path/91039)：GET `https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=…&corpsecret=…`，返回 `access_token/expires_in`；按应用分别缓存，只能后端持有 |
| 网页 OAuth | [构造授权链接](https://developer.work.weixin.qq.com/document/path/91022)：`https://open.weixin.qq.com/connect/oauth2/authorize`，参数顺序 `appid,redirect_uri,response_type=code,scope,state,agentid`，末尾 `#wechat_redirect`；基线仅需 `snsapi_base` 取成员 ID |
| 交换用户身份 | [获取访问用户身份](https://developer.work.weixin.qq.com/document/path/91023)：GET `/cgi-bin/auth/getuserinfo?access_token=…&code=…`；返回字段小写 `userid`，非企业成员可返回 `openid/external_userid`。code 单次、5 分钟，回调域名须匹配对应应用可信域名 |
| 微盘授权 | [微盘概述](https://developer.work.weixin.qq.com/document/path/93654)：管理端「协作 / 微盘 / API」配置自建应用可调用权限；接口创建的共享空间由应用管理，通知成员默认仅下载/预览。应用权限与本平台角色权限必须独立执行 |
| 普通上传 | [上传文件](https://developer.work.weixin.qq.com/document/path/97880)：POST `/cgi-bin/wedrive/file_upload?access_token=…`，JSON `spaceid/fatherid/file_name/file_base64_content`；当前上限 10M。50 MiB 必须分块 |
| 大文件上传 | [文件分块上传](https://developer.work.weixin.qq.com/document/path/98004)：固定 2,097,152 字节分块；init `spaceid/fatherid/file_name/size/block_sha/skip_push_card`；part `upload_key/index/file_base64_content`（index 从 1）；finish `upload_key`。接口分别为 `file_upload_init/file_upload_part/file_upload_finish`，最大 20G；基线单图仍限制 50 MiB |
| 摘要向量 | [官方 C++ 代码与公开示例](https://github.com/wecomopen/file_block_digest)：中间块取累计 SHA1 内部 state 的小端原始字节，最后块取整个文件的标准 SHA1。不能把每块独立摘要或累计前缀 `digest()` 当作中间值。工具测试逐项对照官方 5,999,998 字节示例的三个值 |
| 下载 | [下载文件](https://developer.work.weixin.qq.com/document/path/97881)：POST `/cgi-bin/wedrive/file_download`，JSON `fileid`；返回 `download_url/cookie_name/cookie_value`，URL 有效期 2 小时。仅普通文件，后端带 Cookie 读取，禁止返回给前端或日志 |
| 空间权限 | [获取空间信息](https://developer.work.weixin.qq.com/document/path/97858)：POST `/cgi-bin/wedrive/space_info`，JSON `spaceid`，含成员与授权信息。样例中的旧 auth 枚举与当前字段解释有不一致之处，正式最小授权需实际租户核验，不能按样例猜权限 |
| 删除 | [删除文件](https://developer.work.weixin.qq.com/document/path/97885)：POST `/cgi-bin/wedrive/file_delete`，JSON `fileid: [..]`。页面只确认删除接口，没有证明删除即刻释放存储容量。当前工具不调用删除 |
| 容量 | [版本和容量管理](https://developer.work.weixin.qq.com/document/path/95856)：`mng_pro_info`、`mng_capacity`；后者返回全员/专业**总容量**，不能直接作为已用容量下降的证据 |

未确认：当前租户服务套餐、专属 Secret 实际权限、下载域名、固定出口可信 IP、回收站保留/释放时间及清理接口、实际已用容量读数。公开目录未见能保证定向清理回收站并证明释放的接口；不得把“没有找到”解释成已确认不存在。应由真实租户或企业微信官方支持补证。自动删除与自动清理维持关闭。

## 微信服务号

当前官方入口为 [微信网页授权](https://developers.weixin.qq.com/doc/service/guide/h5/auth.html)，页面显示最后编辑于 2026-07-04。旧 `/doc/offiaccount/OA_Web_Apps/Wechat_webpage_authorization.html` 当前提示迁移，不再用旧链接作为唯一依据。

需已认证服务号并配置准确的网页授权回调域名。`snsapi_base` 静默获取 openid，保持项目基线；`snsapi_userinfo` 要求用户同意，可在未关注的情况下取用户基础信息。是否采用后者是产品决策，不在本次工具中擅自变更。未关注用户的 `snsapi_base` 真实可行性仍需账号、真机、真实域名实测，不能由文档直接标记完成。严禁依赖授权返回性别、地区；当前官方页面说明这些字段已停止返回。

已确认接口：

- GET `https://api.weixin.qq.com/sns/oauth2/access_token?appid=…&secret=…&code=…&grant_type=authorization_code`
- GET `https://api.weixin.qq.com/sns/userinfo?access_token=…&openid=…&lang=zh_CN`（仅对应用户授权 scope）
- 授权用户 token 与基础 access_token 是不同凭证，均只能服务器使用。code 单次且 5 分钟有效；随机一次性 state、服务端会话绑定和本平台邀请原子消费需另外实现。

## Spring Boot 维护状态

直接读取 [Spring Boot 官方项目页的构建数据](https://spring.io/page-data/projects/spring-boot/page-data.json)，其中 `result.data.page.fields.support.generations` 是官网支持表的数据来源；官网 [支持政策](https://spring.io/support-policy) 区分 OSS 与付费企业支持。

| 分支 | 官方 OSS 截止月份 | 当前官网 GA |
| --- | --- | --- |
| 3.5.x | 2026-06（已过） | 3.5.16 |
| 4.0.x | 2026-12 | 4.0.10 |
| 4.1.x | 2027-07 | 4.1.3 |
| 4.2.x | 2027-12 | 4.2.0（current） |

2026-12-07 新项目不应将 3.5.x 当作仍有免费社区安全维护；4.0 剩余窗口也很短。可选 4.1.3 成熟分支或当前 4.2.0，最终选择由主项目 ADR 记录。Java 17 是否满足实际锁定版本要求，以对应版本 system-requirements 及真实编译测试为准，不以 Maven Central 有某版本就推断支持状态。
