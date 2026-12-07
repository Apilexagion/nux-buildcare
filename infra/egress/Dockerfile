# 单独镜像草案。正式构建前复核维护状态并锁定实际拉取镜像的sha256摘要。
FROM node:24.14.1-bookworm-slim
WORKDIR /opt/buildcare-egress
COPY --chown=node:node connect-proxy.mjs ./connect-proxy.mjs
USER node
CMD ["node", "--max-old-space-size=96", "connect-proxy.mjs", "--config", "/etc/buildcare-egress/config.json"]
