// 表单草稿：仅缓存当前身份、当前页面作用域下未提交的纯文本字段，存 sessionStorage（关闭标签即失效，不落盘、不跨账号）。
// 照片由 PhotoUploadQueue 的上传引用单独恢复，草稿不含照片、凭证或鉴权令牌。
export interface FormDraft { fields: Record<string, string>; savedAt: number }

const PREFIX = 'buildcare:form-draft:'
const MAX_FIELD_LENGTH = 2000

export function formDraftKey(userId: string, scope: string): string {
  return PREFIX + encodeURIComponent(userId) + ':' + encodeURIComponent(scope)
}

function cleanFields(source: Record<string, unknown>, allowedKeys: readonly string[]): Record<string, string> {
  const clean: Record<string, string> = {}
  for (const key of allowedKeys) {
    const value = source[key]
    if (typeof value === 'string' && value.length <= MAX_FIELD_LENGTH) clean[key] = value
  }
  return clean
}

function hasContent(fields: Record<string, string>): boolean {
  return Object.values(fields).some(value => value.trim().length > 0)
}

export function peekFormDraft(userId: string, scope: string, allowedKeys: readonly string[]): FormDraft | null {
  try {
    const raw = sessionStorage.getItem(formDraftKey(userId, scope))
    if (!raw) return null
    const parsed: unknown = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object') return null
    const envelope = parsed as Record<string, unknown>
    const savedAt = envelope.savedAt
    const fields = envelope.fields
    if (typeof savedAt !== 'number' || !Number.isFinite(savedAt) || !fields || typeof fields !== 'object') return null
    const clean = cleanFields(fields as Record<string, unknown>, allowedKeys)
    if (!hasContent(clean)) return null
    return { fields: clean, savedAt }
  } catch { return null }
}

export function saveFormDraft(userId: string, scope: string, source: Record<string, unknown>, allowedKeys: readonly string[]): void {
  try {
    const clean = cleanFields(source, allowedKeys)
    if (!hasContent(clean)) { clearFormDraft(userId, scope); return }
    sessionStorage.setItem(formDraftKey(userId, scope), JSON.stringify({ fields: clean, savedAt: Date.now() }))
  } catch { /* 草稿不可用时不影响表单提交。 */ }
}

export function clearFormDraft(userId: string, scope: string): void {
  try { sessionStorage.removeItem(formDraftKey(userId, scope)) } catch { /* 同上。 */ }
}
