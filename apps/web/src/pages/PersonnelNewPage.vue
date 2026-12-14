<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import PersonnelFields from '../components/PersonnelFields.vue'
import { ApiError, asApiError } from '../lib/api'
import { createUser, newUserRoles, requireManagementSession } from '../lib/personnel'
import type { ManagementSession, UserInput } from '../lib/personnel'

const router = useRouter()
const session = ref<ManagementSession | null>(null)
const loading = ref(true)
const saving = ref(false)
const error = ref<ApiError | null>(null)
const form = ref<UserInput>({ displayName: '', phone: '', role: 'DESIGNER' })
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
  <form v-if="session" class="panel" @submit.prevent="save"><h2>人员资料</h2><PersonnelFields v-model="form" :roles="newUserRoles(session)" :disabled="saving" new-user /><div class="personnel-actions"><van-button type="primary" native-type="submit" :loading="saving" :disabled="saving">创建档案</van-button><van-button plain to="/admin/users" :disabled="saving">取消</van-button></div></form>
</template>
