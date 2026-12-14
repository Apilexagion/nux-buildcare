import { afterEach, describe, expect, it, vi } from 'vitest'
import { changeUserStatus, createUser, deleteUser, getUser, getUserInvites, getUsers, issueUserInvite, newUserRoles, requireManagementSession, roleChoices, roleLabels, statusChangeBlocked, updateUser } from '../src/lib/personnel'
import type { ManagementSession, PersonnelUser, UserRole } from '../src/lib/personnel'
import { usePersonnelList, usePersonnelProfile } from '../src/lib/usePersonnel'

// 本文件的人员、会话和邀请仅作为自动化测试输入，不导入运行时代码。
const actor: ManagementSession = { authenticated: true, bound: true, userId: 'actor-id', provider: 'wecom', role: 'SUPER_ADMIN', csrfToken: 'test-csrf' }
const target: PersonnelUser = { id: 'person-id', displayName: '测试人员', phone: '000', role: 'DESIGNER', status: 'ACTIVE', preferredProvider: 'wecom', bound: true,
  boundProviders: ['wecom'], version: 4, managedProjectCount: 0, memberProjectCount: 0, createdAt: '2026-12-07T08:00:00Z', updatedAt: '2026-12-07T08:00:00Z' }
const invitation = { id: 'invite-id', provider: 'wechat' as const, token: 't'.repeat(43), verificationCode: '12345678', expiresAt: '2026-12-07T09:00:00Z', deliveryInstruction: '分别传递' }
function response(body: unknown, status = 200) { return new Response(status === 204 ? null : JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } }) }
function sequence(...results: Array<unknown | Response>) {
  const mock = vi.fn()
  results.forEach(value => mock.mockResolvedValueOnce(value instanceof Response ? value : response(value)))
  vi.stubGlobal('fetch', mock)
  return mock
}
afterEach(() => vi.unstubAllGlobals())

describe('人员管理 API 与安全边界', () => {
  it.each([
    { authenticated: true, bound: false, provider: 'wecom', csrfToken: 'test', userId: 'test' },
    ...(['PROJECT_MANAGER', 'DESIGNER', 'WORKER', 'CUSTOMER', 'AFTERSALES_REVIEWER'] as UserRole[]).map(role => ({ ...actor, role })),
    { ...actor, csrfToken: undefined }, { ...actor, userId: undefined },
  ])('未绑定、非管理或不完整会话不访问人员数据 %j', async value => {
    const fetch = sequence(value)
    const model = usePersonnelList()
    await model.load()
    expect(model.error.value?.status).toBe(403)
    expect(model.session.value).toBeNull()
    expect(model.users.value).toEqual([])
    expect(fetch).toHaveBeenCalledTimes(1)
  })
  it('匿名只提示登录，不继续读取人员列表', async () => {
    const fetch = sequence(response({ code: 'AUTHENTICATION_REQUIRED', message: '未登录' }, 401))
    const model = usePersonnelList(); await model.load()
    expect(model.error.value?.status).toBe(401)
    expect(fetch).toHaveBeenCalledTimes(1)
  })
  it('真实会话之后才发送带编码筛选与分页的列表请求', async () => {
    const fetch = sequence(actor, { items: [target], total: 21, page: 2, pageSize: 20 })
    const model = usePersonnelList(); model.filters.value = { q: ' 张 & 李 ', role: 'WORKER', status: 'ACTIVE', page: 2, pageSize: 20 }
    await model.load()
    expect(fetch.mock.calls[0]?.[0]).toBe('/api/v1/me')
    const url = new URL(String(fetch.mock.calls[1]?.[0]), 'https://test.invalid')
    expect(Object.fromEntries(url.searchParams)).toEqual({ page: '2', pageSize: '20', q: '张 & 李', role: 'WORKER', status: 'ACTIVE' })
    expect(model.users.value[0]?.id).toBe(target.id)
    expect(model.total.value).toBe(21)
  })
  it('权限收回后清除上次列表，保留真实拒绝错误', async () => {
    sequence(actor, { items: [target], total: 1, page: 1, pageSize: 20 }, actor, response({ code: 'PERMISSIONS_CHANGED', message: '权限变更', requestId: 'request-id' }, 401))
    const model = usePersonnelList(); await model.load(); expect(model.users.value).toHaveLength(1)
    await model.load()
    expect(model.users.value).toEqual([]); expect(model.total.value).toBe(0); expect(model.session.value).toBeNull()
    expect(model.error.value).toMatchObject({ code: 'PERMISSIONS_CHANGED', requestId: 'request-id' })
  })
  it('网络失败不显示上次列表或演示数据', async () => {
    const fetch = sequence(actor, { items: [target], total: 1, page: 1, pageSize: 20 }, actor)
    fetch.mockRejectedValueOnce(new TypeError('unavailable'))
    const model = usePersonnelList(); await model.load(); await model.load()
    expect(model.users.value).toEqual([]); expect(model.error.value?.code).toBe('NETWORK_ERROR')
  })
  it('档案和邀请必须在真实管理身份后按顺序读取', async () => {
    const fetch = sequence(actor, target, { items: [] })
    const model = usePersonnelProfile(target.id); await model.load()
    expect(fetch.mock.calls.map(call => call[0])).toEqual(['/api/v1/me', '/api/v1/admin/users/person-id', '/api/v1/admin/users/person-id/invites'])
    expect(model.profile.value?.id).toBe(target.id)
  })
  it('普通管理员不进一步请求超管邀请，页面清除档案', async () => {
    const fetch = sequence({ ...actor, role: 'ADMIN' }, { ...target, role: 'SUPER_ADMIN' })
    const model = usePersonnelProfile(target.id); await model.load()
    expect(model.profile.value).toBeNull(); expect(model.error.value?.status).toBe(403); expect(fetch).toHaveBeenCalledTimes(2)
  })
  it('新建拒绝直接授予高权或缺来源，不发写请求', async () => {
    const fetch = sequence()
    await expect(createUser({ displayName: '测试', role: 'SUPER_ADMIN', preferredProvider: 'wecom' }, actor)).rejects.toMatchObject({ code: 'INVALID_USER_INPUT' })
    await expect(createUser({ displayName: '测试', role: 'WORKER' }, actor)).rejects.toMatchObject({ code: 'INVALID_USER_INPUT' })
    expect(fetch).not.toHaveBeenCalled()
  })
  it('新增角色含工程部负责人，管理员仅超管可选', () => {
    expect(roleLabels.ENGINEERING_LEAD).toBe('工程部负责人')
    expect(newUserRoles(actor)).toContain('ENGINEERING_LEAD')
    expect(newUserRoles(actor)).toContain('ADMIN')
    expect(newUserRoles({ ...actor, role: 'ADMIN' })).toContain('ENGINEERING_LEAD')
    expect(newUserRoles({ ...actor, role: 'ADMIN' })).not.toContain('ADMIN')
  })
  it('超管可新建管理员，普通管理员构造请求仍被前端拒绝', async () => {
    const fetch = sequence(target)
    await createUser({ displayName: '新管理员', role: 'ADMIN', preferredProvider: 'wecom' }, actor)
    await expect(createUser({ displayName: '新管理员', role: 'ADMIN', preferredProvider: 'wecom' }, { ...actor, role: 'ADMIN' })).rejects.toMatchObject({ code: 'INVALID_USER_INPUT' })
    expect(fetch).toHaveBeenCalledTimes(1)
  })
  it('新增单角色档案带当前 CSRF，同源无缓存', async () => {
    const fetch = sequence(target)
    await createUser({ displayName: '测试', phone: '', role: 'WORKER', preferredProvider: 'wecom' }, actor)
    const options = fetch.mock.calls[0]?.[1] as RequestInit
    expect(options.method).toBe('POST'); expect(options.credentials).toBe('same-origin'); expect(options.cache).toBe('no-store')
    expect(new Headers(options.headers).get('X-CSRF-Token')).toBe(actor.csrfToken)
    expect(JSON.parse(String(options.body))).toEqual({ displayName: '测试', phone: '', role: 'WORKER', preferredProvider: 'wecom' })
  })
  it('编辑、状态及删除携带已读取版本与对应确认', async () => {
    const fetch = sequence(target, target, response(undefined, 204))
    await updateUser(target.id, { displayName: '更新', role: 'ADMIN' }, target.version, true, actor)
    await changeUserStatus(target, actor); await deleteUser(target, actor)
    expect(JSON.parse(String(fetch.mock.calls[0]?.[1].body))).toMatchObject({ expectedVersion: 4, confirmHighPrivilege: true, role: 'ADMIN' })
    expect(JSON.parse(String(fetch.mock.calls[1]?.[1].body))).toEqual({ expectedVersion: 4, status: 'DISABLED' })
    expect(fetch.mock.calls[2]?.[0]).toBe('/api/v1/admin/users/person-id?expectedVersion=4&confirm=true')
    expect(fetch.mock.calls.map(call => new Headers(call[1].headers).get('X-CSRF-Token'))).toEqual([actor.csrfToken, actor.csrfToken, actor.csrfToken])
  })
  it('版本冲突清除过时档案及凭证，阻止继续盲目写入', async () => {
    const fetch = sequence(actor, target, { items: [] }, actor, response({ code: 'VERSION_CONFLICT', message: '版本已变化' }, 409))
    const model = usePersonnelProfile(target.id); await model.load()
    model.issuedInvite.value = invitation
    expect(await model.mutate(changeUserStatus)).toBe(false)
    expect(model.error.value?.code).toBe('VERSION_CONFLICT'); expect(model.profile.value).toBeNull(); expect(model.issuedInvite.value).toBeNull()
    await model.mutate(changeUserStatus); expect(fetch).toHaveBeenCalledTimes(5)
  })
  it('写入前重新读取真实会话，停用/降权失败不发写请求', async () => {
    const fetch = sequence(actor, target, { items: [] }, response({ code: 'ACCOUNT_DISABLED', message: '已停用' }, 401))
    const model = usePersonnelProfile(target.id); await model.load()
    expect(await model.mutate(changeUserStatus)).toBe(false)
    expect(fetch).toHaveBeenCalledTimes(4); expect(model.profile.value).toBeNull()
  })
  it.each(['停用', '编辑角色'] as const)('%s成功后重新获取邀请，将已撤销邀请从待用状态更新', async action => {
    const pending = { id: invitation.id, provider: 'wechat', status: 'PENDING', expiresAt: invitation.expiresAt, createdAt: target.createdAt }
    const changed = action === '停用' ? { ...target, status: 'DISABLED', version: 5 } : { ...target, role: 'ADMIN', version: 5 }
    const fetch = sequence(actor, target, { items: [pending] }, actor, changed, { items: [{ ...pending, status: 'REVOKED' }] })
    const model = usePersonnelProfile(target.id); await model.load()
    expect(model.invites.value[0]?.status).toBe('PENDING')
    const operation = action === '停用' ? changeUserStatus : (person: PersonnelUser, session: ManagementSession) =>
      updateUser(person.id, { displayName: person.displayName, role: 'ADMIN', preferredProvider: person.preferredProvider }, person.version, true, session)
    expect(await model.mutate(operation)).toBe(true)
    expect(model.profile.value).toMatchObject(changed)
    expect(model.invites.value[0]?.status).toBe('REVOKED')
    expect(fetch.mock.calls.map(call => call[0])).toEqual(['/api/v1/me', '/api/v1/admin/users/person-id', '/api/v1/admin/users/person-id/invites',
      '/api/v1/me', action === '停用' ? '/api/v1/admin/users/person-id/status' : '/api/v1/admin/users/person-id', '/api/v1/admin/users/person-id/invites'])
  })
  it('人员变更已成功但邀请刷新失败时清除旧摘要，保留新档案和真实错误', async () => {
    sequence(actor, target, { items: [{ id: invitation.id, provider: 'wechat', status: 'PENDING', expiresAt: invitation.expiresAt, createdAt: target.createdAt }] },
      actor, { ...target, status: 'DISABLED', version: 5 }, response({ code: 'DATABASE_UNAVAILABLE', message: '暂不可用' }, 503))
    const model = usePersonnelProfile(target.id); await model.load(); model.issuedInvite.value = invitation
    expect(await model.mutate(changeUserStatus)).toBe(false)
    expect(model.profile.value).toMatchObject({ status: 'DISABLED', version: 5 })
    expect(model.invites.value).toEqual([]); expect(model.issuedInvite.value).toBeNull()
    expect(model.error.value).toMatchObject({ code: 'DATABASE_UNAVAILABLE', status: 503 })
  })
  it('可授予角色符合当前本人、经理、成员及真实绑定约束', () => {
    expect(roleChoices({ ...actor, role: 'ADMIN' }, target)).not.toContain('SUPER_ADMIN')
    expect(roleChoices(actor, { ...target, bound: false, boundProviders: [] })).not.toContain('ADMIN')
    expect(roleChoices(actor, { ...target, boundProviders: ['wechat'] })).not.toContain('SUPER_ADMIN')
    expect(roleChoices(actor, { ...target, status: 'DISABLED' })).not.toContain('ADMIN')
    expect(roleChoices(actor, { ...target, id: actor.userId })).toEqual(['DESIGNER'])
    expect(roleChoices(actor, { ...target, role: 'PROJECT_MANAGER', managedProjectCount: 1 })).toEqual(['PROJECT_MANAGER'])
    expect(roleChoices(actor, { ...target, memberProjectCount: 1 })).not.toContain('AFTERSALES_REVIEWER')
    expect(roleChoices(actor, target)).toContain('SUPER_ADMIN')
  })
  it('停用当前账号、在任经理及管理员操作超管均被界面守卫阻止', () => {
    expect(statusChangeBlocked(actor, { ...target, id: actor.userId })).toBeTruthy()
    expect(statusChangeBlocked(actor, { ...target, managedProjectCount: 2 })).toBeTruthy()
    expect(statusChangeBlocked({ ...actor, role: 'ADMIN' }, { ...target, role: 'SUPER_ADMIN' })).toBeTruthy()
    expect(statusChangeBlocked(actor, target)).toBeNull()
  })
  it.each([{ ...target, role: 'MEMBER' }, { ...target, version: -1 }, { ...target, boundProviders: ['fake'] }])('拒绝无法解释的人员数据 %j', async value => {
    sequence(value); await expect(getUser(target.id)).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })
  it('允许旧档案来源和电话为空，不虚构默认来源', async () => {
    sequence({ ...target, preferredProvider: null, phone: null })
    const result = await getUser(target.id)
    expect(result.preferredProvider).toBeUndefined(); expect(result.phone).toBeUndefined()
  })
  it('拒绝未知分页响应，保留错误语义', async () => {
    sequence({ items: [], total: -1, page: 1, pageSize: 20 })
    await expect(getUsers({ q: '', role: '', status: '', page: 1, pageSize: 20 })).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })
})

describe('邀请明文生命周期', () => {
  it('签发凭证仅存当前页面内存，关闭后销毁且不写URL/浏览器存储', async () => {
    const storage = { setItem: vi.fn(), getItem: vi.fn(), removeItem: vi.fn() }; vi.stubGlobal('localStorage', storage); vi.stubGlobal('sessionStorage', storage)
    const fetch = sequence(actor, target, { items: [] }, actor, invitation, { items: [{ id: invitation.id, provider: 'wechat', status: 'PENDING', expiresAt: invitation.expiresAt, createdAt: target.createdAt }] })
    const model = usePersonnelProfile(target.id); await model.load(); expect(await model.issue('wechat', 60)).toBe(true)
    expect(model.issuedInvite.value?.verificationCode).toBe('12345678')
    expect(fetch.mock.calls.map(call => String(call[0])).some(url => url.includes(invitation.token) || url.includes(invitation.verificationCode))).toBe(false)
    expect(storage.setItem).not.toHaveBeenCalled()
    const body = JSON.parse(String(fetch.mock.calls[4]?.[1].body)); expect(body).toEqual({ provider: 'wechat', expiresInMinutes: 60 })
    expect(fetch).toHaveBeenCalledTimes(6)
    model.clearCredentials(); expect(model.issuedInvite.value).toBeNull()
  })
  it('重取档案清除上次凭证，历史邀请不接受明文字段', async () => {
    sequence(actor, target, { items: [{ ...invitation, status: 'PENDING', createdAt: target.createdAt }] }, actor, target, { items: [] })
    const model = usePersonnelProfile(target.id); await model.load()
    expect(model.invites.value[0]).not.toHaveProperty('token'); expect(model.invites.value[0]).not.toHaveProperty('verificationCode')
    model.issuedInvite.value = invitation; await model.load(); expect(model.issuedInvite.value).toBeNull()
  })
  it('签发失败清除旧凭证，不回退上一次邀请', async () => {
    sequence(actor, target, { items: [] }, actor, response({ code: 'INVITE_SOURCE_MISMATCH', message: '来源不匹配' }, 409))
    const model = usePersonnelProfile(target.id); await model.load(); model.issuedInvite.value = invitation
    expect(await model.issue('wechat', 60)).toBe(false); expect(model.issuedInvite.value).toBeNull(); expect(model.error.value?.code).toBe('INVITE_SOURCE_MISMATCH')
  })
  it('撤销使用POST和当前CSRF，随后只读取摘要', async () => {
    const fetch = sequence(actor, target, { items: [] }, actor, response(undefined, 204), { items: [] })
    const model = usePersonnelProfile(target.id); await model.load(); expect(await model.revoke('invite-id')).toBe(true)
    expect(fetch.mock.calls[4]?.[0]).toBe('/api/v1/admin/invites/invite-id/revoke')
    expect(fetch.mock.calls[4]?.[1].method).toBe('POST')
    expect(new Headers(fetch.mock.calls[4]?.[1].headers).get('X-CSRF-Token')).toBe(actor.csrfToken)
    expect(fetch).toHaveBeenCalledTimes(6)
  })
  it('无效签发响应不作为可用凭证展示', async () => {
    sequence({ ...invitation, verificationCode: 'bad' })
    await expect(issueUserInvite(target.id, 'wechat', 60, actor)).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })
  it('摘要来源错误被拒绝，不显示伪造渠道', async () => {
    sequence({ items: [{ id: 'test', provider: 'other', status: 'PENDING', expiresAt: target.createdAt, createdAt: target.createdAt }] })
    await expect(getUserInvites(target.id)).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })
  it('缺少有效管理会话不会通过会话断言', async () => {
    sequence({ ...actor, role: 'WORKER' }); await expect(requireManagementSession()).rejects.toMatchObject({ status: 403 })
  })
})
