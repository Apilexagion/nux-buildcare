import { createLogger } from 'vite'
import type { Logger } from 'vite'

export function createSafeLogger(base: Logger = createLogger()): Logger {
  return {
    ...base,
    error(message, options) {
      // Vite 的默认代理错误包含完整 req.url 和 err.stack，不能输出 OAuth 查询值。
      if (/(?:http|ws) proxy error:/i.test(message)) {
        base.error('开发代理连接失败，请确认后端服务可用。请求参数与异常细节已隐藏。', { timestamp: options?.timestamp })
        return
      }
      base.error(message, options)
    },
  }
}
