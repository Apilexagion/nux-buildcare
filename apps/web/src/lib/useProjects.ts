import { ref } from 'vue'
import { ApiError, asApiError } from './api'
import { getProject, getProjectMembers, getProjects, requireProjectSession } from './projects'
import type { ProjectCapabilities, ProjectDetail, ProjectFilters, ProjectMember, ProjectSession, ProjectSummary } from './projects'
import type { InviteSummary, IssuedInvite } from './personnel'

export function useProjectList(initial: ProjectFilters) {
  const session = ref<ProjectSession | null>(null), items = ref<ProjectSummary[]>([])
  const filters = ref<ProjectFilters>({ ...initial }), total = ref(0), loading = ref(false), error = ref<ApiError | null>(null)
  let generation = 0
  async function load() {
    const current = ++generation
    loading.value = true; session.value = null; items.value = []; total.value = 0; error.value = null
    try {
      const actor = await requireProjectSession()
      const data = await getProjects({ ...filters.value })
      if (current !== generation) return
      session.value = actor; items.value = data.items; total.value = data.total; filters.value.page = data.page
    } catch (failure) { if (current === generation) error.value = asApiError(failure) }
    finally { if (current === generation) loading.value = false }
  }
  function dispose() { generation++; session.value = null; items.value = []; total.value = 0 }
  return { session, items, filters, total, loading, error, load, dispose }
}
export function useProjectWorkspace(id: string, withMembers = false) {
  const session = ref<ProjectSession | null>(null), project = ref<ProjectDetail | null>(null)
  const members = ref<ProjectMember[]>([]), issuedInvite = ref<IssuedInvite | null>(null), invites = ref<InviteSummary[]>([])
  const loading = ref(false), saving = ref(false), error = ref<ApiError | null>(null)
  let generation = 0
  let disposed = false
  function clearCredentials() { issuedInvite.value = null }
  function clearData() { project.value = null; members.value = []; invites.value = []; clearCredentials() }
  function failed(failure: unknown) {
    error.value = asApiError(failure)
    if ([401,403,409].includes(error.value.status || 0)) { clearData(); if (error.value.status !== 409) session.value = null }
  }
  async function load() {
    if (saving.value) return
    const current = ++generation
    loading.value = true; clearData(); session.value = null; error.value = null
    try {
      const actor = await requireProjectSession(), data = await getProject(id)
      const set = withMembers ? await getProjectMembers(id) : null
      if (current !== generation) return
      if (set && set.version !== data.version) throw new ApiError('VERSION_CONFLICT', '项目已变化，请重新获取后操作。', undefined, 409)
      session.value = actor; project.value = data; members.value = set?.items || []
    } catch (failure) { if (current === generation) failed(failure) }
    finally { if (current === generation) loading.value = false }
  }
  async function mutate(capability: keyof ProjectCapabilities, operation: (value: ProjectDetail, actor: ProjectSession) => Promise<void | ProjectDetail>) {
    if (disposed || !project.value || loading.value || saving.value) return false
    const current = generation
    saving.value = true; error.value = null; clearCredentials()
    try {
      const actor = await requireProjectSession()
      if (actor.userId !== session.value?.userId) throw new ApiError('IDENTITY_CHANGED', '登录身份已变化，请重新获取项目。', undefined, 401)
      session.value = actor
      if (!project.value.capabilities[capability]) throw new ApiError('PROJECT_OPERATION_FORBIDDEN', '当前身份不能执行该项目操作。', undefined, 403)
      const result = await operation(project.value, actor)
      if (disposed || current !== generation) { clearData(); return false }
      if (result) project.value = result
      return true
    } catch (failure) { failed(failure); return false }
    finally { if (disposed) clearData(); saving.value = false }
  }
  function dispose() { disposed = true; generation++; session.value = null; clearData() }
  return { session, project, members, issuedInvite, invites, loading, saving, error, load, mutate, failed, clearCredentials, dispose }
}
