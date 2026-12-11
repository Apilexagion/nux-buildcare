export class ApiError extends Error {
  constructor(public readonly code: string, message: string, public readonly requestId?: string, public readonly status?: number) {
    super(message)
    this.name = 'ApiError'
  }
}

export const checkStatuses = ['LOCAL_VERIFIED', 'CONFIGURED_UNVERIFIED', 'NOT_CONFIGURED', 'BLOCKED', 'NOT_RUN'] as const
export type CheckStatus = typeof checkStatuses[number]
export interface Check { id: string; name: string; status: CheckStatus; detail: string }
export interface LoginCapabilities { capabilities: { wecom: boolean; wechat: boolean } }
export interface P0Status {
  phase: 'P0'
  overall: string
  checks: Check[]
  capabilities: { wecom: boolean; wechat: boolean }
  storage: { maxFileBytes: number; autoCleanupEnabled: boolean }
}
export type Session = { authenticated: false } | {
  authenticated: true
  bound: boolean
  provider: string
  displayName?: string
  userId?: string
  role?: string
  csrfToken?: string
}
export type Provider = 'wecom' | 'wechat'

const AUTH_RETURN_KEY = 'buildcare-auth-return'
// 发起授权时打标记：回调整页重载后据此直接进入工作台，与主动浏览身份页区分。
export function markAuthReturn(): void {
  try { if (typeof sessionStorage !== 'undefined') sessionStorage.setItem(AUTH_RETURN_KEY, '1') } catch { /* 存储不可用时只影响自动跳转。 */ }
}
export function consumeAuthReturn(): boolean {
  try {
    if (typeof sessionStorage === 'undefined' || sessionStorage.getItem(AUTH_RETURN_KEY) !== '1') return false
    sessionStorage.removeItem(AUTH_RETURN_KEY)
    return true
  } catch { return false }
}

function object(value: unknown): value is Record<string, unknown> { return value !== null && typeof value === 'object' && !Array.isArray(value) }
function invalid(): never { throw new ApiError('INVALID_RESPONSE', '服务返回的数据格式不正确，请稍后重试。') }

export async function requestJson(path: string, options: RequestInit = {}): Promise<unknown> {
  const controller = new AbortController()
  const timeout = setTimeout(() => controller.abort(), 15_000)
  try {
    const headers = new Headers(options.headers)
    headers.set('Accept', 'application/json')
    const response = await fetch(path, { ...options, headers, credentials: 'same-origin', signal: controller.signal, cache: 'no-store' })
    if (response.status === 204 && response.ok) return undefined
    let data: unknown
    try { data = await response.json() } catch { data = null }
    if (!response.ok) {
      throw new ApiError(
        object(data) && typeof data.code === 'string' ? data.code : `HTTP_${response.status}`,
        object(data) && typeof data.message === 'string' ? data.message : '暂时无法完成请求，请稍后重试。',
        object(data) && typeof data.requestId === 'string' ? data.requestId : undefined,
        response.status,
      )
    }
    if (data === null) invalid()
    return data
  } catch (error) {
    if (error instanceof ApiError) throw error
    if (controller.signal.aborted) throw new ApiError('REQUEST_TIMEOUT', '请求超时，请检查连接后重试。')
    throw new ApiError('NETWORK_ERROR', '无法连接服务，请确认服务已启动后重试。')
  } finally { clearTimeout(timeout) }
}

export async function getLoginCapabilities(): Promise<LoginCapabilities> {
  const data = await requestJson('/api/v1/p0/status')
  if (!object(data) || !object(data.capabilities) || typeof data.capabilities.wecom !== 'boolean' || typeof data.capabilities.wechat !== 'boolean') invalid()
  // 公共接口仅消费登录入口开关，不将额外字段作为诊断信息传给页面。
  return { capabilities: { wecom: data.capabilities.wecom, wechat: data.capabilities.wechat } }
}

export async function getP0StatusDetails(): Promise<P0Status> {
  const data = await requestJson('/api/v1/p0/status/details')
  if (!object(data) || data.phase !== 'P0' || typeof data.overall !== 'string' || !Array.isArray(data.checks) || !object(data.capabilities) || !object(data.storage)) invalid()
  if (typeof data.capabilities.wecom !== 'boolean' || typeof data.capabilities.wechat !== 'boolean' || typeof data.storage.maxFileBytes !== 'number' || !Number.isSafeInteger(data.storage.maxFileBytes) || data.storage.maxFileBytes <= 0 || typeof data.storage.autoCleanupEnabled !== 'boolean') invalid()
  for (const check of data.checks) {
    if (!object(check) || typeof check.id !== 'string' || typeof check.name !== 'string' || typeof check.detail !== 'string' || !checkStatuses.includes(check.status as CheckStatus)) invalid()
  }
  return data as unknown as P0Status
}

export async function getSession(): Promise<Session> {
  let data: unknown
  try { data = await requestJson('/api/v1/me') }
  catch (error) { if (error instanceof ApiError && error.status === 401) return { authenticated: false }; throw error }
  if (!object(data) || data.authenticated !== true || typeof data.bound !== 'boolean' || typeof data.provider !== 'string') invalid()
  for (const key of ['displayName', 'role', 'csrfToken', 'userId']) if (data[key] !== undefined && data[key] !== null && typeof data[key] !== 'string') invalid()
  return data as unknown as Session
}

export async function getAuthorizationUrl(provider: Provider): Promise<string> {
  const data = await requestJson(`/api/v1/auth/${provider}/authorize`)
  if (!object(data) || typeof data.authorizationUrl !== 'string') invalid()
  let url: URL
  try { url = new URL(data.authorizationUrl) } catch { return invalid() }
  if (url.protocol !== 'https:' || !['open.weixin.qq.com', 'open.work.weixin.qq.com'].includes(url.hostname) || url.username || url.password) invalid()
  markAuthReturn()
  return url.href
}

export async function consumeInvite(token: string, verificationCode: string, csrfToken?: string): Promise<void> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' }
  if (csrfToken) headers['X-CSRF-Token'] = csrfToken
  await requestJson('/api/v1/invites/consume', { method: 'POST', headers, body: JSON.stringify({ token, verificationCode }) })
}

export function asApiError(error: unknown): ApiError { return error instanceof ApiError ? error : new ApiError('UNKNOWN_ERROR', '出现异常，请稍后重试。') }
