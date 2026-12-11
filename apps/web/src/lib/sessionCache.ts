import type { Session } from './api'

// 会话在导航间复用：返回工作台时首帧即可渲染完整卡片，避免页面高度从矮到高变化导致滚动位置被截断。
let cached: Session | null = null

export function cachedSession(): Session | null { return cached }
export function rememberSession(value: Session): void { cached = value }
export function forgetSession(): void { cached = null }
