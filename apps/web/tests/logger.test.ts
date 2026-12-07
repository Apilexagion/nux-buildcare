import { describe, expect, it, vi } from 'vitest'
import { createLogger } from 'vite'
import { createSafeLogger } from '../tooling/safe-logger'

describe('开发代理日志', () => {
  it('隐藏代理错误中的OAuth参数和原始异常对象', () => {
    const base = createLogger()
    const spy = vi.spyOn(base, 'error').mockImplementation(() => {})
    const logger = createSafeLogger(base)
    const error = new Error('code=private-code state=private-state')
    logger.error('http proxy error: /api/v1/auth/wechat/callback?code=private-code&state=private-state\nstack contains private-code', { timestamp: true, error })
    const output = JSON.stringify(spy.mock.calls)
    expect(output).not.toContain('private-code')
    expect(output).not.toContain('private-state')
    expect(spy.mock.calls[0]?.[1]).toEqual({ timestamp: true })
  })
  it('保留与代理无关的构建错误', () => {
    const base = createLogger()
    const spy = vi.spyOn(base, 'error').mockImplementation(() => {})
    createSafeLogger(base).error('Vue template compilation failed')
    expect(spy).toHaveBeenCalledWith('Vue template compilation failed', undefined)
  })
})
