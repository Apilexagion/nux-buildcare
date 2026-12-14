import { ApiError, getSession, requestJson } from './api'
import type { Provider, Session } from './api'
import type { InviteSummary, IssuedInvite, UserRole } from './personnel'

export const projectStatuses = { PREPARING: '筹备中', IN_PROGRESS: '进行中', COMPLETED: '已完工', PAUSED: '已暂停' } as const
export const projectMemberLimit = 100
export const projectAreaPattern = '(?:0|[1-9][0-9]{0,11})(?:[.][0-9]{1,2})?'
export function validProjectArea(value: string) { return !value || new RegExp('^' + projectAreaPattern + '$').test(value) }
export type ProjectStatus = keyof typeof projectStatuses
export type ProjectSession = Extract<Session, { authenticated: true }> & { bound: true; userId: string; csrfToken: string; role: UserRole }
export interface Region { dataVersion: string; provinceCode: string; cityCode?: string; districtCode?: string; provinceName: string; cityName?: string; districtName?: string; manualCity: boolean; manualDistrict: boolean }
export interface ProjectCapabilities { editBase: boolean; changeStatus: boolean; transferManager: boolean; manageMembers: boolean; viewContacts: boolean; canCreateRectification?: boolean; canUploadHidden?: boolean; canCreateAftersale?: boolean }
export interface ProjectSummary { id: string; name: string; code: string; status: ProjectStatus; managerId: string; managerName: string; projectType?: string; version: number; capabilities: ProjectCapabilities }
export interface ProjectDetail extends ProjectSummary { region: Region; detailAddress: string; projectDate: string; clientOrg?: string; contactName?: string; contactPhone?: string; areaSquareMeters?: string; note?: string; transferCoverage: { businessItemsIntegrated: boolean; pendingModules: string[]; integratedModules?: string[] } }
export interface ProjectInput { name: string; code?: string; region: Region; detailAddress: string; projectDate: string; clientOrg?: string; contactName?: string; contactPhone?: string; areaSquareMeters?: string; projectType?: string; note?: string }
export interface ProjectFilters { q: string; status: ProjectStatus | ''; page: number; pageSize: number }
export interface Page<T> { items: T[]; total: number; page: number; pageSize: number }
export interface Candidate { id: string; displayName: string; role: UserRole; bound: boolean }
export interface ProjectMember extends Candidate { status: 'ACTIVE' | 'DISABLED'; boundProviders: Provider[]; preferredProvider?: Provider; currentManager: boolean }
export interface MemberSet { items: ProjectMember[]; version: number }
export type ExternalInput = { displayName: string; phone?: string; role: 'DESIGNER' | 'WORKER' | 'CUSTOMER'; preferredProvider: Provider; expiresInMinutes: number }
// 项目入口仅签发未绑定普通成员的首次绑定；跨项目资格由服务端再次核验。
export function projectInviteProviders(person: ProjectMember): Provider[] {
  return person.status === 'ACTIVE' && !person.bound && ['DESIGNER','WORKER','CUSTOMER'].includes(person.role) && person.preferredProvider ? [person.preferredProvider] : []
}

const obj = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === 'object' && !Array.isArray(v)
const text = (v: unknown): v is string => typeof v === 'string'
const integer = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v) && v >= 0
const roles = ['SUPER_ADMIN','ADMIN','PROJECT_MANAGER','ENGINEERING_LEAD','DESIGNER','WORKER','CUSTOMER','AFTERSALES_REVIEWER']
function invalid(): never { throw new ApiError('INVALID_RESPONSE', '项目服务返回的数据格式不正确，请重新获取。') }
function optional(v: unknown): string | undefined { if (v == null) return undefined; if (!text(v)) invalid(); return v }
export function parseRegion(v: unknown): Region {
  if (!obj(v) || !text(v.dataVersion) || !text(v.provinceCode) || !text(v.provinceName) || typeof v.manualCity !== 'boolean' || typeof v.manualDistrict !== 'boolean') invalid()
  return { dataVersion: v.dataVersion, provinceCode: v.provinceCode, cityCode: optional(v.cityCode), districtCode: optional(v.districtCode), provinceName: v.provinceName, cityName: optional(v.cityName), districtName: optional(v.districtName), manualCity: v.manualCity, manualDistrict: v.manualDistrict }
}
function summary(v: unknown): ProjectSummary {
  if (!obj(v) || !text(v.id) || !v.id || !text(v.name) || !text(v.code) || !text(v.status) || !Object.hasOwn(projectStatuses, v.status) || !text(v.managerId) || !text(v.managerName) || !integer(v.version) || v.version < 1 || !obj(v.capabilities)) invalid()
  const capabilities = v.capabilities
  for (const key of ['canCreateRectification','canUploadHidden','canCreateAftersale']) if (capabilities[key] !== undefined && typeof capabilities[key] !== 'boolean') invalid()
  for (const key of ['editBase','changeStatus','transferManager','manageMembers','viewContacts']) if (typeof capabilities[key] !== 'boolean') invalid()
  return { id: v.id, name: v.name, code: v.code, status: v.status as ProjectStatus, managerId: v.managerId, managerName: v.managerName, projectType: optional(v.projectType), version: v.version, capabilities: { editBase: capabilities.editBase as boolean, changeStatus: capabilities.changeStatus as boolean, transferManager: capabilities.transferManager as boolean, manageMembers: capabilities.manageMembers as boolean, viewContacts: capabilities.viewContacts as boolean,canCreateRectification:capabilities.canCreateRectification as boolean|undefined,canUploadHidden:capabilities.canUploadHidden as boolean|undefined,canCreateAftersale:capabilities.canCreateAftersale as boolean|undefined } }
}
function detail(v: unknown): ProjectDetail {
  const base = summary(v)
  if (!obj(v) || !text(v.detailAddress) || !text(v.projectDate) || !/^\d{4}-\d{2}-\d{2}$/.test(v.projectDate) || !obj(v.transferCoverage) || typeof v.transferCoverage.businessItemsIntegrated !== 'boolean' || !Array.isArray(v.transferCoverage.pendingModules) || !v.transferCoverage.pendingModules.every(text)) invalid()
  if(v.transferCoverage.integratedModules!==undefined&&(!Array.isArray(v.transferCoverage.integratedModules)||!v.transferCoverage.integratedModules.every(text)))invalid()
  const area = optional(v.areaSquareMeters)
  if (area !== undefined && !/^\d+(\.\d+)?$/.test(area)) invalid()
  return { ...base, region: parseRegion(v.region), detailAddress: v.detailAddress, projectDate: v.projectDate, clientOrg: optional(v.clientOrg),
    contactName: base.capabilities.viewContacts ? optional(v.contactName) : undefined, contactPhone: base.capabilities.viewContacts ? optional(v.contactPhone) : undefined,
    areaSquareMeters: area, note: optional(v.note), transferCoverage: { businessItemsIntegrated: v.transferCoverage.businessItemsIntegrated, pendingModules: v.transferCoverage.pendingModules as string[],integratedModules:v.transferCoverage.integratedModules as string[]|undefined } }
}
function page<T>(v: unknown, parse: (value: unknown) => T): Page<T> {
  if (!obj(v) || !Array.isArray(v.items) || !integer(v.total) || !integer(v.page) || v.page < 1 || !integer(v.pageSize) || v.pageSize < 1 || v.pageSize > 100) invalid()
  return { items: v.items.map(parse), total: v.total, page: v.page, pageSize: v.pageSize }
}
function candidate(v: unknown): Candidate {
  if (!obj(v) || !text(v.id) || !v.id || !text(v.displayName) || !text(v.role) || !roles.includes(v.role) || typeof v.bound !== 'boolean') invalid()
  return { id: v.id, displayName: v.displayName, role: v.role as UserRole, bound: v.bound }
}
function member(v: unknown): ProjectMember {
  const base = candidate(v)
  if (!obj(v) || !['ACTIVE','DISABLED'].includes(String(v.status)) || !Array.isArray(v.boundProviders) || !v.boundProviders.every(p => p === 'wecom' || p === 'wechat') || typeof v.currentManager !== 'boolean' || (v.preferredProvider != null && v.preferredProvider !== 'wecom' && v.preferredProvider !== 'wechat')) invalid()
  return { ...base, status: v.status as 'ACTIVE' | 'DISABLED', boundProviders: v.boundProviders as Provider[], preferredProvider: v.preferredProvider ?? undefined, currentManager: v.currentManager } as ProjectMember
}
function memberSet(v: unknown): MemberSet { if (!obj(v) || !Array.isArray(v.items) || !integer(v.version) || v.version < 1) invalid(); return { items: v.items.map(member), version: v.version } }
function invitation(v: unknown): IssuedInvite {
  if (!obj(v) || !text(v.id) || (v.provider !== 'wecom' && v.provider !== 'wechat') || !text(v.token) || !/^[A-Za-z0-9_-]{43}$/.test(v.token) || !text(v.verificationCode) || !/^\d{8}$/.test(v.verificationCode) || !text(v.expiresAt) || !text(v.deliveryInstruction)) invalid()
  return { id: v.id, provider: v.provider, token: v.token, verificationCode: v.verificationCode, expiresAt: v.expiresAt, deliveryInstruction: v.deliveryInstruction }
}
export function directoryAllowed(session: Session | null): boolean { return !!session?.authenticated && session.bound && roles.includes(session.role || '') && session.role !== 'AFTERSALES_REVIEWER' }
export async function requireProjectSession(): Promise<ProjectSession> {
  const session = await getSession()
  if (!session.authenticated) throw new ApiError('AUTHENTICATION_REQUIRED', '请先登录并完成身份绑定。', undefined, 401)
  if (!directoryAllowed(session) || !session.userId || !session.csrfToken) throw new ApiError('PROJECT_ACCESS_REQUIRED', '当前身份没有项目目录访问权限。', undefined, 403)
  return session as ProjectSession
}
export const canCreateProject = (session: ProjectSession | null) => !!session && ['SUPER_ADMIN','ADMIN'].includes(session.role)
export const projectPath = (id: string) => '/api/v1/projects/' + encodeURIComponent(id)
const headers = (actor: ProjectSession) => ({ 'Content-Type': 'application/json', 'X-CSRF-Token': actor.csrfToken })
const query = (q: string, currentPage: number, pageSize = 20) => new URLSearchParams({ q: q.trim(), page: String(currentPage), pageSize: String(pageSize) })
export async function getProjects(filters: ProjectFilters) { const params = query(filters.q, filters.page, filters.pageSize); if (filters.status) params.set('status', filters.status); return page(await requestJson('/api/v1/projects?' + params), summary) }
export async function getProject(id: string) { return detail(await requestJson(projectPath(id))) }
export async function createProject(input: ProjectInput & { status: ProjectStatus; managerId: string }, actor: ProjectSession) { return detail(await requestJson('/api/v1/projects', { method: 'POST', headers: headers(actor), body: JSON.stringify(input) })) }
export async function updateProject(id: string, input: Omit<ProjectInput, 'region'> & { region?: Region }, version: number, actor: ProjectSession) { return detail(await requestJson(projectPath(id), { method: 'PATCH', headers: headers(actor), body: JSON.stringify({ ...input, expectedVersion: version }) })) }
export async function setProjectStatus(project: ProjectDetail, status: ProjectStatus, actor: ProjectSession) { return detail(await requestJson(projectPath(project.id) + '/status', { method: 'PATCH', headers: headers(actor), body: JSON.stringify({ status, expectedVersion: project.version }) })) }
export async function transferProject(project: ProjectDetail, managerId: string, reason: string, actor: ProjectSession) { return detail(await requestJson(projectPath(project.id) + '/transfer', { method: 'POST', headers: headers(actor), body: JSON.stringify({ managerId, reason, expectedVersion: project.version }) })) }
export async function getManagerCandidates(q = '', currentPage = 1) { return page(await requestJson('/api/v1/project-manager-candidates?' + query(q, currentPage)), value => { const person = candidate(value); if (!['PROJECT_MANAGER', 'ENGINEERING_LEAD'].includes(person.role) || !person.bound) invalid(); return person }) }
export async function getMemberCandidates(id: string, q = '', currentPage = 1) { return page(await requestJson(projectPath(id) + '/member-candidates?' + query(q, currentPage)), value => { const person = candidate(value); if (!['DESIGNER','WORKER','CUSTOMER'].includes(person.role)) invalid(); return person }) }
export async function getProjectMembers(id: string) { return memberSet(await requestJson(projectPath(id) + '/members')) }
export async function addProjectMembers(id: string, userIds: string[], version: number, actor: ProjectSession) {
  if (!userIds.length || userIds.length > projectMemberLimit || new Set(userIds).size !== userIds.length) throw new ApiError('MEMBER_SELECTION_INVALID', '每次请选择1至100名不重复人员。')
  return memberSet(await requestJson(projectPath(id) + '/members', { method: 'POST', headers: headers(actor), body: JSON.stringify({ userIds, expectedVersion: version }) }))
}
export async function removeProjectMember(id: string, userId: string, version: number, actor: ProjectSession) { return memberSet(await requestJson(projectPath(id) + '/members/' + encodeURIComponent(userId) + '?' + new URLSearchParams({ expectedVersion: String(version), confirm: 'true' }), { method: 'DELETE', headers: headers(actor) })) }
export async function createExternalMember(id: string, input: ExternalInput, version: number, actor: ProjectSession) {
  const data = await requestJson(projectPath(id) + '/external-members', { method: 'POST', headers: headers(actor), body: JSON.stringify({ ...input, expectedVersion: version }) })
  if (!obj(data) || !integer(data.version) || data.version < 1) invalid()
  return { member: member(data.member), version: data.version, invitation: invitation(data.invitation) }
}
export async function getProjectInvites(id: string, userId: string): Promise<InviteSummary[]> {
  const data = await requestJson(projectPath(id) + '/members/' + encodeURIComponent(userId) + '/invites')
  if (!obj(data) || !Array.isArray(data.items)) invalid()
  return data.items.map(v => { if (!obj(v) || !text(v.id) || (v.provider !== 'wecom' && v.provider !== 'wechat') || !text(v.status) || !text(v.expiresAt) || !text(v.createdAt)) invalid(); return { id: v.id, provider: v.provider, status: v.status, expiresAt: v.expiresAt, createdAt: v.createdAt } })
}
export async function issueProjectInvite(id: string, userId: string, provider: Provider, expiresInMinutes: number, version: number, actor: ProjectSession) { return invitation(await requestJson(projectPath(id) + '/members/' + encodeURIComponent(userId) + '/invites', { method: 'POST', headers: headers(actor), body: JSON.stringify({ provider, expiresInMinutes, expectedVersion: version }) })) }
export async function revokeProjectInvite(id: string, inviteId: string, version: number, actor: ProjectSession) { await requestJson(projectPath(id) + '/invites/' + encodeURIComponent(inviteId) + '/revoke', { method: 'POST', headers: headers(actor), body: JSON.stringify({ expectedVersion: version }) }) }
export function directoryReturn(value: unknown): string { return typeof value === 'string' && /^\/projects(?:\?|$)/.test(value) && !value.includes('#') && value.length < 1500 ? value : '/projects' }
export function transferCoverageMessage(coverage:ProjectDetail['transferCoverage']):string{const labels:Record<string,string>={rectifications:'未核销整改事项',todos:'对应待办',aftersales:'售后事项'};const integrated=(coverage.integratedModules||[]).map(value=>labels[value]||value),pending=coverage.pendingModules.map(value=>labels[value]||value);return (integrated.length?'本次事务包含当前经理、访问权限及'+integrated.join('、')+'。':'本次仅交接当前经理与访问权限。')+(pending.length?pending.join('、')+'尚未接通，不能视为完整业务交接。':'已接模块以服务端事务结果为准；历史操作者保持原记录。')}
export function projectEditPayload(input: ProjectInput, replaceRegion: boolean): Omit<ProjectInput, 'region'> & { region?: Region } { const { region, ...base } = input; return replaceRegion ? { ...base, region } : base }
export function projectFilters(queryValue: Record<string, unknown>): ProjectFilters {
  const positive = (v: unknown, fallback: number, max: number) => typeof v === 'string' && /^\d+$/.test(v) && Number(v) >= 1 && Number(v) <= max ? Number(v) : fallback
  return { q: typeof queryValue.q === 'string' ? queryValue.q.slice(0,100) : '', status: typeof queryValue.status === 'string' && Object.hasOwn(projectStatuses, queryValue.status) ? queryValue.status as ProjectStatus : '', page: positive(queryValue.page, 1, 100000), pageSize: positive(queryValue.pageSize, 20, 100) }
}
