<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import FormDraftPrompt from '../components/FormDraftPrompt.vue'
import PersonnelFields from '../components/PersonnelFields.vue'
import { ApiError, asApiError } from '../lib/api'
import { clearFormDraft, peekFormDraft, saveFormDraft } from '../lib/formDraft'
import { createUser, newUserRoles, requireManagementSession } from '../lib/personnel'
import type { ManagementSession, UserInput } from '../lib/personnel'

const router = useRouter()
const session = ref<ManagementSession | null>(null)
const loading = ref(true)
const saving = ref(false)
const error = ref<ApiError | null>(null)
const form = ref<UserInput>({ displayName: '', phone: '', role: 'DESIGNER' })
const draftScope = 'personnel-new', draftKeys = ['displayName', 'phone'] as const
const draft = ref<{ fields: Record<string, string>; savedAt: number } | null>(null), draftCheckedFor = ref('')
watch(session, value => {
  const user = value?.userId
  if (!user || draftCheckedFor.value === user) return
  draftCheckedFor.value = user
  draft.value = peekFormDraft(user, draftScope, draftKeys)
})
watch(form, value => {
  const user = session.value?.userId
  if (user && !draft.value) saveFormDraft(user, draftScope, value, draftKeys)
}, { deep: true })
function restoreDraft() {
  if (!draft.value) return
  form.value = { ...form.value, displayName: draft.value.fields.displayName ?? '', phone: draft.value.fields.phone ?? '' }
  draft.value = null
}
function discardDraft() {
  const user = session.value?.userId
  if (user) clearFormDraft(user, draftScope)
  draft.value = null
}
async function load() {
  loading.value = true; session.value = null; error.value = null
  try { session.value = await requireManagementSession() } catch (failure) { error.value = asApiError(failure) }
  finally { loading.value = false }
}
async function save() {
  if (saving.value || !session.value) return
  saving.value = true; error.value = null
  try {
    const actor = await requireManagementSession(); session.value = actor
    const input = { ...form.value, displayName: form.value.displayName.trim(), phone: form.value.phone?.trim() }
    if (!input.displayName || !input.preferredProvider) throw new ApiError('FORM_REQUIRED', '请填写姓名并选择身份来源。')
    const created = await createUser(input, actor)
    clearFormDraft(actor.userId, draftScope)
    await router.replace(`/admin/users/${created.id}`)
  } catch (failure) {
    error.value = asApiError(failure)
    if ([401, 403].includes(error.value.status || 0)) session.value = null
  } finally { saving.value = false }
}
onMounted(load)
</script>

<template>
  <div class="page-heading"><RouterLink to="/admin/users">返回人员管理</RouterLink><h1 class="personnel-title">新增人员</h1><p>创建档案后，在人员详情中签发一次性绑定邀请。</p></div>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在确认权限</van-loading></div>
  <ErrorNotice v-if="error" :error="error" :retry="!loading && !saving ? load : undefined" />
  <RouterLink v-if="error?.status === 401" class="text-link" to="/p0">前往登录</RouterLink>
  <form v-if="session" class="panel" @submit.prevent="save"><FormDraftPrompt v-if="draft" :saved-at="draft.savedAt" @restore="restoreDraft" @discard="discardDraft" /><h2>人员资料</h2><PersonnelFields v-model="form" :roles="newUserRoles(session)" :disabled="saving" new-user /><div class="personnel-actions"><van-button type="primary" native-type="submit" :loading="saving" :disabled="saving">创建档案</van-button><van-button plain to="/admin/users" :disabled="saving">取消</van-button></div></form>
</template>
