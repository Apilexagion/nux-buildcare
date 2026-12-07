# 域名校验片段

`empty.conf` 是零文件情况下的安全默认 `server` 级 include；只将未导入的平台文件请求返回 404，不暴露任何本机目录。

运行 `python -B tools/dev/domain_verification.py` 后，可挂载生成的 `.private/domain-verification/nginx.conf` 替代此默认片段。公开源文件需要独立只读挂载为 `/var/lib/buildcare-domain-verification`，仅生成的精确 `location = /文件名` 会使用该目录。

不要将目录配置为站点 `root`，不要添加目录级 `alias`、通配 `location` 或目录索引。部署接口、验收边界见 `docs/p0/domain-verification.md`。
