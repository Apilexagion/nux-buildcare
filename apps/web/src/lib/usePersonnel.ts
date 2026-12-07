import { ref } from 'vue'
import { ApiError, asApiError } from './api'
import { canEditUser, getUser, getUserInvites, getUsers, issueUserInvite, requireManagementSession, revokeUserInvite } from './personnel'
import type { InviteSummary, IssuedInvite, ManagementSession, PersonnelUser, UserFilters } from './personnel'
import type { Provider } from './api'

export function usePersonnelList() {
  const session = ref<ManagementSession | null>(null)
  const users = ref<PersonnelUser[]>([])
  const total = ref(0)
  const loading = ref(false)
  const error = ref<ApiError | null>(null)
  const filters = ref<UserFilters>({ q: '', role: '', status: '', page: 1, pageSize: 20 })
  async function load() {
    if (loading.value) return
    loading.value = true; users.value = []; total.value = 0; session.value = null; error.value = null
    try {
      session.value = await requireManagementSession()
      const page = await getUsers(filters.value)
      users.value = page.items; total.value = page.total; filters.value.page = page.page
    } catch (failure) {
      error.value = asApiError(failure)
      if ([401, 403].includes(error.value.status || 0)) session.value = null
    } finally { loading.value = false }
  }
  return { session, users, total, loading, error, filters, load }
}

export function usePersonnelProfile(id: string) {
  const session = ref<ManagementSession | null>(null)
  const profile = ref<PersonnelUser | null>(null)
  const invites = ref<InviteSummary[]>([])
  const issuedInvite = ref<IssuedInvite | null>(null)
  const loading = ref(false)
  const saving = ref(false)
  const error = ref<ApiError | null>(null)
  function clearCredentials() { issuedInvite.value = null }
  function clearData() { profile.value = null; invites.value = []; clearCredentials() }
  function failed(failure: unknown) {
    error.value = asApiError(failure)
    if ([401, 403, 409].includes(error.value.status || 0)) { clearData(); if (error.value.status !== 409) session.value = null }
  }
  async function load() {
    if (loading.value || saving.value) return
    loading.value = true; clearData(); session.value = null; error.value = null
    try {
      session.value = await requireManagementSession()
      const target = await getUser(id)
      if (!canEditUser(session.value, target)) throw new ApiError('SUPER_ADMIN_PROTECTED', '普通管理员不能访问超级管理员档案。', undefined, 403)
      const records = await getUserInvites(id)
      profile.value = target; invites.value = records
    } catch (failure) { failed(failure) }
    finally { loading.value = false }
  }
  async function mutate(operation: (target: PersonnelUser, actor: ManagementSession) => Promise<PersonnelUser | void>) {
    if (!profile.value || saving.value || loading.value) return false
    saving.value = true; error.value = null; clearCredentials()
    try {
      const actor = await requireManagementSession(); session.value = actor
      if (!canEditUser(actor, profile.value)) throw new ApiError('SUPER_ADMIN_PROTECTED', '当前角色不能修改该人员。', undefined, 403)
      const changed = await operation(profile.value, actor)
      if (changed) {
        profile.value = changed
        invites.value = []
        invites.value = await getUserInvites(id)
      }
      return true
    } catch (failure) { failed(failure); return false }
    finally { saving.value = false }
  }
  async function issue(source: Provider, minutes: number) {
    return mutate(async (target, actor) => {
      const issued = await issueUserInvite(target.id, source, minutes, actor)
      const records = await getUserInvites(id)
      invites.value = records; issuedInvite.value = issued
    })
  }
  async function revoke(inviteId: string) {
    return mutate(async (_target, actor) => { await revokeUserInvite(inviteId, actor); invites.value = await getUserInvites(id) })
  }
  return { session, profile, invites, issuedInvite, loading, saving, error, load, mutate, issue, revoke, clearCredentials }
}
