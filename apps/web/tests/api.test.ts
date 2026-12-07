import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, consumeInvite, getAuthorizationUrl, getLoginCapabilities, getP0StatusDetails, getSession, requestJson } from '../src/lib/api'

afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers() })
function mockResponse(body: unknown, status = 200) {
  const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } }))
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}
// 这些替身仅用于测试，不导入运行时构建。
const response = () => ({ phase: 'P0', overall: 'BLOCKED', checks: [{ id: 'oauth', name: '身份接入', status: 'NOT_CONFIGURED', detail: '尚未配置' }], capabilities: { wecom: false, wechat: false }, storage: { maxFileBytes: 52428800, autoCleanupEnabled: false } })

describe('真实接口客户端', () => {
  it('公共状态只读取登录入口开关，忽略额外诊断字段', async () => {
    const fetchMock = mockResponse(response())
    expect(await getLoginCapabilities()).toEqual({ capabilities: { wecom: false, wechat: false } })
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/p0/status')
  })
  it('公共接口无需诊断字段即可返回可用入口，不将入口开放解释为验收通过', async () => {
    mockResponse({ capabilities: { wecom: true, wechat: false } })
    expect(await getLoginCapabilities()).toEqual({ capabilities: { wecom: true, wechat: false } })
  })
  it.each([{}, { capabilities: { wecom: true } }, { capabilities: { wecom: 'true', wechat: false } }])('拒绝错误登录入口响应 %j', async (value) => {
    mockResponse(value)
    await expect(getLoginCapabilities()).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })
  it('保留服务真实未配置状态，不把可读响应当作接入通过', async () => {
    const fetchMock = mockResponse(response())
    const result = await getP0StatusDetails()
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/p0/status/details')
    expect(result.overall).toBe('BLOCKED')
    expect(result.capabilities.wecom).toBe(false)
    expect(result.checks[0]?.status).toBe('NOT_CONFIGURED')
  })
  it('拒绝不认识的状态，避免产生误导性结果', async () => {
    const value = response()
    value.checks[0]!.status = 'DEMO_PASSED'
    mockResponse(value)
    await expect(getP0StatusDetails()).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })
  it('网络失败明确报错，不回退本地假数据', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('connection refused')))
    await expect(getLoginCapabilities()).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
  })
  it('保留结构化错误与请求编号', async () => {
    mockResponse({ code: 'INVITE_EXPIRED', message: '邀请已过期', requestId: 'request-123' }, 409)
    await expect(consumeInvite('token', 'code')).rejects.toMatchObject({ code: 'INVITE_EXPIRED', message: '邀请已过期', requestId: 'request-123', status: 409 })
  })
  it('非 JSON 错误页不会作为正文显示', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('<html>internal code and stack</html>', { status: 502 })))
    await expect(getLoginCapabilities()).rejects.toMatchObject({ code: 'HTTP_502', message: '暂时无法完成请求，请稍后重试。' })
  })
  it('只有401转换为未登录；403仍为权限错误', async () => {
    mockResponse({ code: 'UNAUTHENTICATED', message: '未登录' }, 401)
    expect(await getSession()).toEqual({ authenticated: false })
    mockResponse({ code: 'ACCOUNT_DISABLED', message: '账号已停用' }, 403)
    await expect(getSession()).rejects.toMatchObject({ code: 'ACCOUNT_DISABLED' })
  })
  it('认证成功不能替代人员绑定成功', async () => {
    mockResponse({ authenticated: true, bound: false, provider: 'wecom' })
    expect(await getSession()).toEqual({ authenticated: true, bound: false, provider: 'wecom' })
  })
  it('不接受缺少绑定状态的认证响应', async () => {
    mockResponse({ authenticated: true, provider: 'wecom' })
    await expect(getSession()).rejects.toBeInstanceOf(ApiError)
  })
  it('邀请按约定提交且只在取得CSRF令牌后发送对应头', async () => {
    const fetchMock = vi.fn().mockImplementation(() => Promise.resolve(new Response(null, { status: 204 })))
    vi.stubGlobal('fetch', fetchMock)
    await consumeInvite('invite-token', 'separate-code')
    const first = fetchMock.mock.calls[0]![1] as RequestInit
    expect(first.method).toBe('POST')
    expect(first.credentials).toBe('same-origin')
    expect(new Headers(first.headers).has('X-CSRF-Token')).toBe(false)
    expect(JSON.parse(String(first.body))).toEqual({ token: 'invite-token', verificationCode: 'separate-code' })
    await consumeInvite('invite-token', 'separate-code', 'csrf-value')
    expect(new Headers((fetchMock.mock.calls[1]![1] as RequestInit).headers).get('X-CSRF-Token')).toBe('csrf-value')
  })
  it.each(['javascript:alert(1)', 'http://open.weixin.qq.com/connect', 'https://other.example/connect', 'https://open.weixin.qq.com@other.example/connect'])('拒绝不安全授权跳转 %s', async (url) => {
    mockResponse({ authorizationUrl: url })
    await expect(getAuthorizationUrl('wechat')).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })
  it('接收服务端返回的微信官方HTTPS授权地址', async () => {
    mockResponse({ authorizationUrl: 'https://open.weixin.qq.com/connect/oauth2/authorize?appid=app' })
    expect(await getAuthorizationUrl('wecom')).toBe('https://open.weixin.qq.com/connect/oauth2/authorize?appid=app')
  })
  it('超时请求被终止并给出明确错误', async () => {
    vi.useFakeTimers()
    vi.stubGlobal('fetch', vi.fn((_path: string, options: RequestInit) => new Promise((_resolve, reject) => options.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError'))))))
    const assertion = expect(requestJson('/api/v1/p0/status')).rejects.toMatchObject({ code: 'REQUEST_TIMEOUT' })
    await vi.advanceTimersByTimeAsync(15_000)
    await assertion
  })
})
