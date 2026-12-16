/** 邀请链接与一次性验证码的展示、交付和预填。验证码仍是唯一凭证，链接只负责打开绑定页并预填。 */
const STORAGE_KEY = 'buildcare-invite-code'
const CODE = /^\d{6}$/

export function inviteUrl(code: string): string {
  return `${window.location.origin}/bind?code=${encodeURIComponent(code)}`
}

/** 一键复制内容：链接与验证码同段交付，避免员工只拿到其中一项。 */
export function inviteDeliveryText(code: string): string {
  return `邀请链接：${inviteUrl(code)}\n验证码：${code}`
}

function remember(code: string): void {
  try { sessionStorage.setItem(STORAGE_KEY, code) } catch { /* 隐私模式忽略 */ }
}

/** 地址栏 code 优先；OAuth 回调整页重载后从会话存储恢复，保证邀请链接点开即可用。 */
export function readInviteCode(queryCode: unknown): string {
  if (typeof queryCode === 'string' && CODE.test(queryCode)) {
    remember(queryCode)
    return queryCode
  }
  try {
    const stored = sessionStorage.getItem(STORAGE_KEY)
    return stored && CODE.test(stored) ? stored : ''
  } catch { return '' }
}

export function forgetInviteCode(): void {
  try { sessionStorage.removeItem(STORAGE_KEY) } catch { /* 隐私模式忽略 */ }
}
