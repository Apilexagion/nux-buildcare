# P0 真实技术探测工具

运行环境：必须使用 Node.js 24.14.1（与 CI 一致），仅使用标准库；Node 22 缺少 `setGlobalProxyFromEnv`，会在出口代理测试中产生假失败，不应据此判断代码缺陷。默认结果写入项目 `.runtime/p0/`，不得把凭证、私有运行日志或测试二进制提交 Git。所有状态描述具体证据，工具不会把配置存在、TLS 可达或本地目录成功标成外部业务通过。

在仓库根目录执行：

```powershell
node --test tools/p0/p0-probe.test.mjs
node tools/p0/p0-probe.mjs fixture
node tools/p0/p0-probe.mjs manifest
node tools/p0/p0-probe.mjs network
```

`fixture` 创建 50 MiB（52,428,800 字节）真实随机文件，已有同名文件会拒绝覆盖。`--file` 指定源文件或新建目标，`--size-mib` 仅用于生成文件。`manifest` 流式计算 SHA256 与微盘分块参数。2 MiB 中间块使用 SHA1 内部 state 的小端字节，最后块使用标准 SHA1 摘要，已用官方公开三块向量核验。

`network` 仅向固定腾讯官方主机执行 DNS 与 HTTPS HEAD 请求；HTTP 403/405 仍可证明 TLS 到达，不能证明业务 API 成功。额外指定 `--check-egress` 才向亚马逊公开 IP 回显服务发起只读请求；`--expected-egress IP` 对比预期出口。单次看到相同 IP 仍不等于出口固定。须结合 ECS/网关实际出站配置、企业可信 IP 设置及重复真实请求核验。

`network` 与真实微盘命令自动复用 API 的 `P0_EGRESS_PROXY_HOST/PORT`，使用 Node.js 内置 HTTP CONNECT 代理，并清空绕过列表；不把代理地址、凭证或请求完整 URL 写入结果。旧 Node 运行时不支持该代理能力时直接失败，禁止静默直连。未配置代理时只标记默认网络未核验；代理参数存在也只标记配置未验证，仍需真实固定出口测试。

## 微盘上传与回读

先由管理员完成企业微信微盘「API / 可调用接口的应用」授权，并提供专用 P0 测试目录。凭证仅保存在本机 ignored `.env`，不要发聊天或写命令行字面值。

| 环境变量 | 用途 |
| --- | --- |
| `WECOM_CORP_ID` | 企业 CorpID |
| `WECOM_WEDRIVE_SECRET` | 微盘专用 Secret；未填时使用已获可调用权限的 `WECOM_SECRET` |
| `WEDRIVE_SPACE_ID` | 已授权空间 ID |
| `WEDRIVE_FOLDER_ID` | 专用 P0 文件夹 ID，必须明确指定 |
| `WEDRIVE_DOWNLOAD_HOSTS` | 该企业实际返回的下载域名白名单，逗号分隔，仅主机名 |

下载域名需由管理员或已有真实下载请求确认；工具不会猜测第三方域名、发送 Cookie 到未授权主机或自动携带 Cookie 跟随重定向。缺少白名单时不会先上传，避免形成无法回读的文件。下载域名变化须重新检查并修改配置。

```powershell
# 配置检查，不发起请求，也不读取测试文件。缺配置为 BLOCKED。
node --env-file=.env tools/p0/p0-probe.mjs wedrive

# 完成真实账号、目录与网络配置，且获准写入该测试目录后执行。
node --env-file=.env tools/p0/p0-probe.mjs wedrive --execute
```

真实流程为 gettoken → file_upload_init → 每块 file_upload_part → file_upload_finish → file_download → 服务端带 Cookie 流式回读并对比字节数及 SHA256。50 MiB 文件有 25 块；所有普通 API 调用均 HTTPS。上传使用随机独立测试文件名，不覆盖既有文件、不删除任何文件、不清回收站。初始化若秒传则直接回读。任何 HTTP/业务错误、超时、文件变化、重定向、大小或摘要不一致均失败；不会自动重试写接口造成重复创建。日志只保留测试名及恢复所需 fileid，Secret/token/upload_key/下载 URL/Cookie 不落盘。中途中断时依据私有日志人工复核远端测试文件；当前探测工具没有断点续传，不代表正式生产上传模块完成。

只有 `PASS_REAL_WEDRIVE_UPLOAD_DOWNLOAD` 表示此文件真实上传与回读通过，仍不代表权限隔离、归档、删除或容量释放通过。

## NAS 归档与回读

工具只向显式提供、已经存在的目录写入独立 `.buildcare-p0/随机ID/`，文件保留。先复制为 `.part`，同步落盘，核对大小/SHA256，原子改名，再回读并持久化清单。

```powershell
# NAS 已挂载且获准写 P0 独立测试目录后，配置 BUILDCARE_P0_NAS_ROOT。
node --env-file=.env tools/p0/p0-probe.mjs archive
```

也可显式传 `--nas-root "已授权路径"`。Windows UNC 或 Linux 已挂载 NFS/CIFS/SMB 可识别为网络存储；普通本地路径与无法识别来源的映射盘即使回读成功，也只返回 `LOCAL_PASS_NAS_UNVERIFIED`。对映射盘请提供 NAS UNC 路径，或由后续环境核验补充挂载证据。工具不验证快照、断电恢复、异机备份和冷启动，不能据此打开自动清理。

## 结果与退出码

所有命令输出脱敏 JSON，可用 `--output "报告路径.json"` 指定保存位置。0 表示该命令限定范围的操作结束；1 表示失败；2 表示 BLOCKED、尚未执行或仅本地验证。顶层 `status` 才是证据范围，不能只看退出码。官方协议及尚未证实的事项见 `official-sources.md`。
