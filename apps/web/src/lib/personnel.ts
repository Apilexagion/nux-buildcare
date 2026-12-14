import { ApiError, getSession, requestJson } from './api'
import type { Provider, Session } from './api'

export const roleLabels = {
  SUPER_ADMIN: '超级管理员', ADMIN: '管理员', PROJECT_MANAGER: '项目经理', ENGINEERING_LEAD: '工程部负责人', DESIGNER: '设计师',
  WORKER: '工程队 / 工人', CUSTOMER: '客户', AFTERSALES_REVIEWER: '售后审核员',
} as const
export type UserRole = keyof typeof roleLabels
export type UserStatus = 'ACTIVE' | 'DISABLED'
export const regularRoles: UserRole[] = ['PROJECT_MANAGER', 'ENGINEERING_LEAD', 'DESIGNER', 'WORKER', 'CUSTOMER', 'AFTERSALES_REVIEWER']
/** 新增人员时仅超管可额外选择管理员；超级管理员不能通过新增创建。 */
export function newUserRoles(session: ManagementSession): UserRole[] {
  return session.role === 'SUPER_ADMIN' ? ['ADMIN', ...regularRoles] : regularRoles
}
export const providerLabels: Record<Provider, string> = { wecom: '企业微信', wechat: '微信' }
export interface PersonnelUser {
  id: string; displayName: string; phone?: string; role: UserRole; status: UserStatus; preferredProvider?: Provider;
  bound: boolean; boundProviders: Provider[]; version: number; managedProjectCount: number; memberProjectCount: number;
  createdAt: string; updatedAt: string;
}
export interface UserPage { items: PersonnelUser[]; total: number; page: number; pageSize: number }
export interface UserFilters { q: string; role: UserRole | ''; status: UserStatus | ''; page: number; pageSize: number }
export interface UserInput { displayName: string; phone?: string; role: UserRole; preferredProvider?: Provider }
export interface InviteSummary { id: string; provider: Provider; status: string; expiresAt: string; createdAt: string }
export interface IssuedInvite { id: string; provider: Provider; token: string; verificationCode: string; expiresAt: string; deliveryInstruction: string }
export type ManagementSession = Extract<Session, { authenticated: true }> & { bound: true; role: 'SUPER_ADMIN' | 'ADMIN'; csrfToken: string; userId: string }

const object = (value: unknown): value is Record<string, unknown> => value !== null && typeof value === 'object' && !Array.isArray(value)
const integer = (value: unknown): value is number => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
const provider = (value: unknown): value is Provider => value === 'wecom' || value === 'wechat'
const role = (value: unknown): value is UserRole => typeof value === 'string' && Object.hasOwn(roleLabels, value)
function invalid(): never { throw new ApiError('INVALID_RESPONSE', '人员服务返回的数据格式不正确，请稍后重试。') }
function user(value: unknown): PersonnelUser {
  if (!object(value) || typeof value.id !== 'string' || !value.id || typeof value.displayName !== 'string'
    || !role(value.role) || (value.status !== 'ACTIVE' && value.status !== 'DISABLED') || typeof value.bound !== 'boolean'
    || !Array.isArray(value.boundProviders) || !value.boundProviders.every(provider)
    || !integer(value.version) || !integer(value.managedProjectCount) || !integer(value.memberProjectCount)
    || typeof value.createdAt !== 'string' || typeof value.updatedAt !== 'string'
    || (value.phone != null && typeof value.phone !== 'string') || (value.preferredProvider != null && !provider(value.preferredProvider))) invalid()
  return { id: value.id, displayName: value.displayName, phone: (value.phone ?? undefined) as string | undefined,
    role: value.role, status: value.status as UserStatus, preferredProvider: (value.preferredProvider ?? undefined) as Provider | undefined,
    bound: value.bound, boundProviders: value.boundProviders as Provider[], version: value.version,
    managedProjectCount: value.managedProjectCount, memberProjectCount: value.memberProjectCount,
    createdAt: value.createdAt, updatedAt: value.updatedAt }
}
export function isManagementSession(session: Session | null): session is ManagementSession {
  return !!session?.authenticated && session.bound && ['SUPER_ADMIN', 'ADMIN'].includes(session.role || '')
    && typeof session.csrfToken === 'string' && !!session.csrfToken && typeof session.userId === 'string' && !!session.userId
}
export async function requireManagementSession(): Promise<ManagementSession> {
  const session = await getSession()
  if (!session.authenticated) throw new ApiError('AUTHENTICATION_REQUIRED', '请先通过企业微信或微信登录。', undefined, 401)
  if (!isManagementSession(session)) throw new ApiError('MANAGEMENT_REQUIRED', '人员管理仅向已绑定的管理员和超级管理员开放。', undefined, 403)
  return session
}
export function canEditUser(session: ManagementSession, target: PersonnelUser): boolean {
  return session.role === 'SUPER_ADMIN' || target.role !== 'SUPER_ADMIN'
}
export function roleChoices(session: ManagementSession, target?: PersonnelUser): UserRole[] {
  return (Object.keys(roleLabels) as UserRole[]).filter((candidate) => {
    if (candidate === 'SUPER_ADMIN' && session.role !== 'SUPER_ADMIN') return false
    if (candidate === target?.role) return true
    if (target && (target.id === session.userId || target.managedProjectCount > 0)) return false
    if (candidate === 'AFTERSALES_REVIEWER' && target && target.memberProjectCount > 0) return false
    if (candidate === 'SUPER_ADMIN') return !!target && target.status === 'ACTIVE' && target.bound && target.boundProviders.includes('wecom')
    if (candidate === 'ADMIN') return !!target && target.status === 'ACTIVE' && target.bound
    return true
  })
}
export function statusChangeBlocked(session: ManagementSession, target: PersonnelUser): string | null {
  if (!canEditUser(session, target)) return '普通管理员不能变更超级管理员。'
  if (target.id === session.userId) return '不能停用当前登录账号。'
  if (target.status === 'ACTIVE' && target.managedProjectCount > 0) return '请先完成当前负责项目的经理交接。'
  return null
}
function headers(session: ManagementSession): HeadersInit { return { 'Content-Type': 'application/json', 'X-CSRF-Token': session.csrfToken } }
function targetPath(id: string): string { return `/api/v1/admin/users/${encodeURIComponent(id)}` }
export async function getUsers(filters: UserFilters): Promise<UserPage> {
  const search = new URLSearchParams({ page: String(filters.page), pageSize: String(filters.pageSize) })
  if (filters.q.trim()) search.set('q', filters.q.trim())
  if (filters.role) search.set('role', filters.role)
  if (filters.status) search.set('status', filters.status)
  const data = await requestJson(`/api/v1/admin/users?${search}`)
  if (!object(data) || !Array.isArray(data.items) || !integer(data.total) || !integer(data.page) || data.page < 1 || !integer(data.pageSize) || data.pageSize < 1) invalid()
  return { items: data.items.map(user), total: data.total, page: data.page, pageSize: data.pageSize }
}
export async function getUser(id: string): Promise<PersonnelUser> { return user(await requestJson(targetPath(id))) }
export async function createUser(input: UserInput, session: ManagementSession): Promise<PersonnelUser> {
  const allowed = session.role === 'SUPER_ADMIN' ? [...regularRoles, 'ADMIN' as UserRole] : regularRoles
  if (!allowed.includes(input.role) || !provider(input.preferredProvider)) throw new ApiError('INVALID_USER_INPUT', '请选择业务角色和身份来源。')
  return user(await requestJson('/api/v1/admin/users', { method: 'POST', headers: headers(session), body: JSON.stringify(input) }))
}
export async function updateUser(id: string, input: UserInput, expectedVersion: number, confirmHighPrivilege: boolean, session: ManagementSession): Promise<PersonnelUser> {
  return user(await requestJson(targetPath(id), { method: 'PATCH', headers: headers(session), body: JSON.stringify({ ...input, expectedVersion, confirmHighPrivilege }) }))
}
export async function changeUserStatus(target: PersonnelUser, session: ManagementSession): Promise<PersonnelUser> {
  return user(await requestJson(`${targetPath(target.id)}/status`, { method: 'PATCH', headers: headers(session),
    body: JSON.stringify({ status: target.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE', expectedVersion: target.version }) }))
}
export async function deleteUser(target: PersonnelUser, session: ManagementSession): Promise<void> {
  await requestJson(`${targetPath(target.id)}?${new URLSearchParams({ expectedVersion: String(target.version), confirm: 'true' })}`, { method: 'DELETE', headers: headers(session) })
}
export async function getUserInvites(id: string): Promise<InviteSummary[]> {
  const data = await requestJson(`${targetPath(id)}/invites`)
  if (!object(data) || !Array.isArray(data.items)) invalid()
  return data.items.map((entry) => {
    if (!object(entry) || typeof entry.id !== 'string' || !provider(entry.provider) || typeof entry.status !== 'string'
      || typeof entry.expiresAt !== 'string' || typeof entry.createdAt !== 'string') invalid()
    return { id: entry.id, provider: entry.provider, status: entry.status, expiresAt: entry.expiresAt, createdAt: entry.createdAt }
  })
}
export async function issueUserInvite(id: string, source: Provider, expiresInMinutes: number, session: ManagementSession): Promise<IssuedInvite> {
  const data = await requestJson(`${targetPath(id)}/invites`, { method: 'POST', headers: headers(session), body: JSON.stringify({ provider: source, expiresInMinutes }) })
  if (!object(data) || typeof data.id !== 'string' || !provider(data.provider) || typeof data.token !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(data.token)
    || typeof data.verificationCode !== 'string' || !/^\d{8}$/.test(data.verificationCode) || typeof data.expiresAt !== 'string' || typeof data.deliveryInstruction !== 'string') invalid()
  return { id: data.id, provider: data.provider, token: data.token, verificationCode: data.verificationCode, expiresAt: data.expiresAt, deliveryInstruction: data.deliveryInstruction }
}
export async function revokeUserInvite(id: string, session: ManagementSession): Promise<void> {
  await requestJson(`/api/v1/admin/invites/${encodeURIComponent(id)}/revoke`, { method: 'POST', headers: headers(session) })
}
