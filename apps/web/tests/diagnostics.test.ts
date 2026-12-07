import { afterEach, describe, expect, it, vi } from 'vitest'
import { loadAdminDiagnostics } from '../src/lib/diagnostics'

afterEach(() => vi.unstubAllGlobals())
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
const admin = { authenticated: true, bound: true, provider: 'wecom', role: 'SUPER_ADMIN' }
// 会话和诊断替身仅用于验证客户端授权边界，不进入运行时。
const details = { phase: 'P0', overall: 'BLOCKED', checks: [], capabilities: { wecom: true, wechat: false }, storage: { maxFileBytes: 52428800, autoCleanupEnabled: false } }

describe('超级管理员诊断访问边界', () => {
  it('匿名只确认会话，不请求公共状态或内部诊断', async () => {
    const fetchMock = vi.fn().mockResolvedValue(json({ code: 'AUTHENTICATION_REQUIRED', message: '请先登录' }, 401))
    vi.stubGlobal('fetch', fetchMock)
    expect(await loadAdminDiagnostics()).toEqual({ session: { authenticated: false }, details: null })
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(['/api/v1/me'])
  })

  it.each([
    { ...admin, bound: false },
    { ...admin, role: 'ADMIN' },
    { ...admin, role: 'PROJECT_MANAGER' },
    { ...admin, role: 'DESIGNER' },
    { ...admin, role: 'WORKER' },
    { ...admin, role: 'CUSTOMER' },
    { ...admin, role: 'AFTERSALES_REVIEWER' },
    { authenticated: true, bound: true, provider: 'wechat' },
    { ...admin, role: 'super_admin' },
  ])('未绑定或非准确超级管理员角色不得请求诊断 %j', async (session) => {
    const fetchMock = vi.fn().mockResolvedValue(json(session))
    vi.stubGlobal('fetch', fetchMock)
    expect(await loadAdminDiagnostics()).toEqual({ session, details: null })
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(['/api/v1/me'])
  })

  it('必须等待真实会话返回后才请求详情', async () => {
    let release!: (response: Response) => void
    const pendingSession = new Promise<Response>((resolve) => { release = resolve })
    const fetchMock = vi.fn().mockReturnValueOnce(pendingSession).mockResolvedValueOnce(json(details))
    vi.stubGlobal('fetch', fetchMock)
    const pending = loadAdminDiagnostics()
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(['/api/v1/me'])
    release(json(admin))
    expect(await pending).toEqual({ session: admin, details })
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(['/api/v1/me', '/api/v1/p0/status/details'])
  })

  it.each([401, 403])('详情接口返回 %i 时保留错误，不回退公开接口或本地状态', async (status) => {
    const fetchMock = vi.fn().mockResolvedValueOnce(json(admin)).mockResolvedValueOnce(json({ code: 'SUPER_ADMIN_REQUIRED', message: '当前身份不能访问' }, status))
    vi.stubGlobal('fetch', fetchMock)
    await expect(loadAdminDiagnostics()).rejects.toMatchObject({ code: 'SUPER_ADMIN_REQUIRED', status })
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(['/api/v1/me', '/api/v1/p0/status/details'])
  })

  it('会话权限核对失败时不探测内部诊断', async () => {
    const fetchMock = vi.fn().mockResolvedValue(json({ code: 'ACCOUNT_DISABLED', message: '账号已停用' }, 403))
    vi.stubGlobal('fetch', fetchMock)
    await expect(loadAdminDiagnostics()).rejects.toMatchObject({ code: 'ACCOUNT_DISABLED', status: 403 })
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('无法获取会话时不发送诊断请求，也不假装匿名访问成功', async () => {
    const fetchMock = vi.fn().mockRejectedValue(new TypeError('connection refused'))
    vi.stubGlobal('fetch', fetchMock)
    await expect(loadAdminDiagnostics()).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('每次重新读取会话，降权后不复用超级管理员详情', async () => {
    const ordinary = { ...admin, role: 'ADMIN' }
    const fetchMock = vi.fn().mockResolvedValueOnce(json(admin)).mockResolvedValueOnce(json(details)).mockResolvedValueOnce(json(ordinary))
    vi.stubGlobal('fetch', fetchMock)
    expect((await loadAdminDiagnostics()).details?.overall).toBe('BLOCKED')
    expect(await loadAdminDiagnostics()).toEqual({ session: ordinary, details: null })
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(['/api/v1/me', '/api/v1/p0/status/details', '/api/v1/me'])
  })

  it('账号失效后不复用上次会话或诊断详情', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce(json(admin)).mockResolvedValueOnce(json(details)).mockResolvedValueOnce(json({ code: 'ACCOUNT_DISABLED', message: '账号已停用' }, 401))
    vi.stubGlobal('fetch', fetchMock)
    await loadAdminDiagnostics()
    expect(await loadAdminDiagnostics()).toEqual({ session: { authenticated: false }, details: null })
    expect(fetchMock).toHaveBeenCalledTimes(3)
  })
})
