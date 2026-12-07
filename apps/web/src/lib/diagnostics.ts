import { getP0StatusDetails, getSession } from './api'
import type { P0Status, Session } from './api'

export interface AdminDiagnostics { session: Session; details: P0Status | null }

export async function loadAdminDiagnostics(): Promise<AdminDiagnostics> {
  // 每次重新读取真实会话，不缓存角色，也不从查询参数或浏览器存储推断权限。
  // 此判断只控制页面请求；API 仍须在每次诊断请求中执行最终鉴权。
  const session = await getSession()
  if (!session.authenticated || !session.bound || session.role !== 'SUPER_ADMIN') return { session, details: null }
  return { session, details: await getP0StatusDetails() }
}
