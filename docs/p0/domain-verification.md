# 平台域名校验文件导入

本工具只完成本机原件导入与受控静态路由生成。未访问真实微信平台，未修改 DNS、证书、Nginx 主配置或 Compose；公网连通、HTTPS 与平台校验仍为“尚未验证”。

## 输入与执行

由负责人从对应平台下载本项目原件后，直接传入本机文件路径。只接受严格匹配 `WW_verify_[A-Za-z0-9]+.txt` 和 `MP_verify_[A-Za-z0-9]+.txt` 的文件，每个文件须为 1 至 16384 字节，总数最多 32 个。

```powershell
# 零文件时也生成有效、安全的 include，便于网关先启动。
python -B tools/dev/domain_verification.py

# 明确指定本机原件，工具不主动扫描下载目录或联系平台。
python -B tools/dev/domain_verification.py "C:/本项目原件/WW_verify_AbC123.txt"
```

上面的导入命令只是路径格式说明，其中示例名需替换为平台原始文件名。

工具拒绝路径中的 `..`、网络共享、任一祖先的符号链接、Windows 目录联接与重解析路径，拒绝硬链接、特殊文件、空文件、超限文件及不匹配文件名。按二进制读取与写入，保留 BOM、换行和其他原始字节，不解码或输出文件内容。

同名同内容可重复导入；同名不同内容拒绝覆盖。已有文件必须与清单中的大小、SHA-256 完全一致，否则停止。原件和清单均存放在已经被仓库忽略的 `.private/` 下。

## 固定输出与网关集成接口

| 本机输出 | 容器挂载目标 | 用途 |
| --- | --- | --- |
| `.private/domain-verification/public` | `/var/lib/buildcare-domain-verification:ro` | 原始校验文件，只读文件源 |
| `.private/domain-verification/nginx.conf` | `/etc/nginx/snippets/domain-verification.conf:ro` | 生成的精确路由片段 |
| `.private/domain-verification/manifest.json` | 不公开、不挂入站点目录 | 文件名、大小、SHA-256 与未验收状态 |

在本项目独立虚拟主机的 `server {}` 内集成：

```nginx
include /etc/nginx/snippets/domain-verification.conf;
```

片段为每个已导入文件生成 `location = /原文件名` 和对应单文件 `alias`，关闭响应字符集转换和压缩，仅允许 GET/HEAD，禁用缓存，并增加 `nosniff`。只读挂载是必要前提。未导入的合法平台校验路径返回 404，不交给 H5 的首页兜底。

没有文件时，工具生成不含任何 `alias` 的安全片段。若尚未运行工具，可只读挂载仓库中的 `infra/verification/empty.conf` 作为默认 include，以避免 Nginx 因缺少片段无法启动。集成方应只选择一个片段，不能重复 include 两份。

不得将 `public` 作为站点根目录，不得设置整个目录的 URL 前缀映射、通配 alias 或目录索引。不能把 `.private`、清单或原始配置文件公开。该工具不自动更改网关配置。

## 本地测试与真实验收

```powershell
python -B -m unittest discover -s tools/dev -p "test_domain_verification.py" -v
```

测试仅创建临时本机文件，覆盖 BOM/换行字节不变、精确路由、空 include、链接、路径跳转、非法名字、大小边界、同名冲突及清单篡改，不访问真实平台。

网关集成后，需要由负责人分别验证：Nginx 配置检查、逐文件 GET/HEAD、响应字节 SHA-256、未导入文件 404、目录/清单不能访问、独立公网 DNS 与 HTTPS、最后在对应平台发起真实校验。只完成本机导入或局域网请求不能标记为平台校验通过。生成清单中的 `publicVerificationStatus` 始终为 `NOT_VERIFIED`。
