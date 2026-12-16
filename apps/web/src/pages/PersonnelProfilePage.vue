<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button as VanButton, Loading as VanLoading, showConfirmDialog } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import PersonnelFields from '../components/PersonnelFields.vue'
import { ApiError } from '../lib/api'
import type { Provider } from '../lib/api'
import { changeUserStatus, deleteUser, providerLabels, roleChoices, roleLabels, statusChangeBlocked, updateUser } from '../lib/personnel'
import type { UserInput } from '../lib/personnel'
import { usePersonnelProfile } from '../lib/usePersonnel'
import { inviteDeliveryText, inviteUrl } from '../lib/invite'

const router = useRouter()
const id = String(useRoute().params.id)
const { session, profile, invites, issuedInvite, loading, saving, error, load, mutate, issue, revoke, clearCredentials } = usePersonnelProfile(id)
const form = ref<UserInput>({ displayName: '', phone: '', role: 'DESIGNER' })
const notice = ref('')
const inviteSource = ref<Provider | ''>('')
const inviteMinutes = ref(60)
const roles = computed(() => session.value ? roleChoices(session.value, profile.value || undefined) : [])
const roleLocked = computed(() => !!profile.value && (profile.value.id === session.value?.userId || profile.value.managedProjectCount > 0))
const statusBlock = computed(() => session.value && profile.value ? statusChangeBlocked(session.value, profile.value) : '尚未读取人员')
const deleteBlock = computed(() => !session.value || !profile.value || session.value.role !== 'SUPER_ADMIN'
  || profile.value.id === session.value.userId || profile.value.managedProjectCount > 0)
const availableProviders = computed(() => {
  if (!profile.value) return []
  if (!profile.value.bound) return profile.value.preferredProvider ? [profile.value.preferredProvider] : []
  return (['wecom', 'wechat'] as Provider[]).filter(source => !profile.value?.boundProviders.includes(source))
})
const inviteAllowed = computed(() => profile.value?.status === 'ACTIVE' && profile.value.role !== 'SUPER_ADMIN' && availableProviders.value.length > 0)
const inviteLabels: Record<string, string> = { ACTIVE: '有效', PENDING: '待使用', EXPIRED: '已过期', CONSUMED: '已使用', REVOKED: '已撤销', LOCKED: '已锁定' }
const formatTime = (value: string) => {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '时间暂不可用' : date.toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false })
}
watch(profile, (value) => {
  if (!value) return
  form.value = { displayName: value.displayName, phone: value.phone || '', role: value.role, preferredProvider: value.preferredProvider || undefined }
  inviteSource.value = value.preferredProvider && !value.boundProviders.includes(value.preferredProvider) ? value.preferredProvider : ''
})
async function confirm(title: string, message: string) {
  try { await showConfirmDialog({ title, message, confirmButtonText: '确认操作', cancelButtonText: '取消' }); return true }
  catch { return false }
}
async function save() {
  if (!profile.value || saving.value) return
  notice.value = ''
  const input: UserInput = { ...form.value, displayName: form.value.displayName.trim(), phone: form.value.phone?.trim() }
  if (!input.displayName) { error.value = new ApiError('FORM_REQUIRED', '请填写人员姓名。'); return }
  const high = input.role !== profile.value.role && ['ADMIN', 'SUPER_ADMIN'].includes(input.role)
  if (!await confirm(high ? '确认授予管理权限' : '确认保存人员资料', high
    ? `将“${profile.value.displayName}”设为${roleLabels[input.role]}。管理权限会扩大可访问范围，请确认身份与职责。`
    : `确认保存“${input.displayName}”的人员资料，角色为${roleLabels[input.role]}。`)) return
  if (await mutate((target, actor) => updateUser(target.id, input, target.version, high, actor))) notice.value = '人员资料已保存。'
}
async function toggleStatus() {
  if (!profile.value || statusBlock.value || saving.value) return
  notice.value = ''
  const disabling = profile.value.status === 'ACTIVE'
  if (!await confirm(disabling ? '确认停用账号' : '确认恢复账号', disabling ? `停用“${profile.value.displayName}”后，其会话及新请求将失效，历史记录保留。` : `确认恢复“${profile.value.displayName}”的访问资格。`)) return
  if (await mutate(changeUserStatus)) notice.value = disabling ? '账号已停用。' : '账号已恢复。'
}
async function remove() {
  if (!profile.value || deleteBlock.value || saving.value) return
  notice.value = ''
  if (!await confirm('确认删除人员档案', `“${profile.value.displayName}”将从正常人员列表移除，原记录与审计保留。此操作仅超级管理员可执行。`)) return
  if (await mutate(deleteUser)) await router.replace('/admin/users')
}
async function createInvite() {
  notice.value = ''
  if (!inviteAllowed.value || !inviteSource.value || saving.value) return
  if (await issue(inviteSource.value, Number(inviteMinutes.value))) notice.value = '邀请已签发。可一键复制邀请链接与验证码交付本人。'
}
async function revokeInvite(inviteId: string) {
  if (saving.value || !await confirm('确认撤销邀请', '撤销后该邀请立即失效，已绑定身份不会因此解除。')) return
  if (await revoke(inviteId)) notice.value = '邀请已撤销。'
}
async function copyCode() {
  if (!issuedInvite.value) return
  try {
    await navigator.clipboard.writeText(issuedInvite.value.verificationCode)
    notice.value = '已复制六位邀请码，请通过单独渠道交付本人。'
  } catch { notice.value = '当前环境不支持复制，请在下方只读输入框中手动选择复制。' }
}
async function copyLinkAndCode() {
  if (!issuedInvite.value) return
  try {
    await navigator.clipboard.writeText(inviteDeliveryText(issuedInvite.value.verificationCode))
    notice.value = '已复制邀请链接与验证码，请一次性交付本人。'
  } catch { notice.value = '当前环境不支持复制，请分别选择下方只读输入框手动复制。' }
}
onMounted(load)
onBeforeUnmount(clearCredentials)
</script>

<template>
  <div class="page-heading"><RouterLink to="/admin/users">返回人员管理</RouterLink><h1 class="personnel-title">人员档案</h1><p>人员角色全局统一，项目仅维护成员授权。</p></div>
  <ErrorNotice v-if="error" :error="error" :retry="!loading && !saving ? load : undefined" />
  <RouterLink v-if="error?.status === 401" class="text-link" to="/p0">前往登录</RouterLink>
  <p v-if="error?.status === 409" class="notice notice--warning">资料已发生变化或操作条件不满足。请重新获取档案后核对，避免覆盖他人修改。</p>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在读取人员档案</van-loading></div>
  <p v-if="notice" class="notice notice--success" role="status">{{ notice }}</p>
  <template v-if="session && profile">
    <section class="panel"><div class="panel-heading"><h2>{{ profile.displayName }}</h2><span class="status-badge" :class="profile.status === 'ACTIVE' ? 'status-badge--local_verified' : 'status-badge--blocked'">{{ profile.status === 'ACTIVE' ? '正常' : '停用' }}</span></div>
      <dl class="description-list"><div><dt>当前角色</dt><dd>{{ roleLabels[profile.role] }}</dd></div><div><dt>身份绑定</dt><dd>{{ profile.bound ? '已绑定' : '待绑定' }}{{ profile.boundProviders.length ? ` · ${profile.boundProviders.map(value => providerLabels[value]).join('、')}` : '' }}</dd></div><div><dt>负责项目</dt><dd>{{ profile.managedProjectCount }} 个</dd></div><div><dt>参建项目</dt><dd>{{ profile.memberProjectCount }} 个</dd></div><div><dt>更新时间</dt><dd>{{ formatTime(profile.updatedAt) }}</dd></div></dl>
    </section>
    <form class="panel" @submit.prevent="save"><h2>编辑人员资料</h2><PersonnelFields v-model="form" :roles="roles" :disabled="saving" :role-locked="roleLocked" :source-locked="profile.bound" /><p v-if="profile.memberProjectCount > 0" class="muted">设为专职售后审核员前，须先移除项目成员授权。</p><div class="personnel-actions"><van-button type="primary" native-type="submit" :disabled="saving" :loading="saving">保存资料</van-button><van-button plain :disabled="saving" @click="load">重新获取</van-button></div></form>
    <section class="panel"><h2>账号状态</h2><p>停用立即回收访问资格，保留历史业务与审计记录。</p><p v-if="statusBlock" class="muted">{{ statusBlock }}</p><div class="personnel-actions"><van-button :type="profile.status === 'ACTIVE' ? 'danger' : 'default'" plain :disabled="saving || !!statusBlock" @click="toggleStatus">{{ profile.status === 'ACTIVE' ? '停用账号' : '恢复账号' }}</van-button></div></section>
    <section class="panel"><h2>身份邀请</h2><p>签发后可一键复制邀请链接与验证码，链接打开会自动填入验证码。重新签发会撤销该人员同一来源尚未使用的旧邀请。</p>
      <form v-if="inviteAllowed" class="personnel-invite-form" @submit.prevent="createInvite"><label for="invite-provider">绑定来源<select id="invite-provider" v-model="inviteSource" class="personnel-input" required :disabled="saving"><option value="">请选择来源</option><option v-for="source in availableProviders" :key="source" :value="source">{{ providerLabels[source] }}</option></select></label><label for="invite-expiry">有效期<select id="invite-expiry" v-model="inviteMinutes" class="personnel-input" :disabled="saving"><option :value="5">5 分钟</option><option :value="60">1 小时</option><option :value="1440">24 小时</option></select></label><van-button native-type="submit" plain :disabled="saving || !inviteSource" :loading="saving">签发邀请</van-button></form>
      <p v-else class="muted">{{ profile.role === 'SUPER_ADMIN' ? '超级管理员不能通过邀请绑定身份。' : profile.status !== 'ACTIVE' ? '停用人员不能签发邀请，请先恢复账号。' : !profile.bound && !profile.preferredProvider ? '请先在人员资料中明确身份来源，再签发邀请。' : '所有身份来源均已绑定，无需签发邀请。' }}</p>
      <div v-if="issuedInvite" class="notice notice--warning personnel-credentials"><strong>本次邀请链接与验证码仅显示一次</strong><p>有效至 {{ formatTime(issuedInvite.expiresAt) }}。关闭、刷新或离开页面后不再显示明文。</p><p>{{ issuedInvite.deliveryInstruction }}</p><label for="issued-invite-link">邀请链接（打开自动填入验证码）</label><input id="issued-invite-link" :value="inviteUrl(issuedInvite.verificationCode)" readonly class="personnel-input" autocomplete="off" spellcheck="false" /><label for="issued-invite-code">六位验证码</label><input id="issued-invite-code" :value="issuedInvite.verificationCode" readonly class="personnel-input" autocomplete="off" spellcheck="false" /><div class="personnel-actions"><van-button size="small" plain @click="copyLinkAndCode">一键复制邀请链接+验证码</van-button><van-button size="small" plain @click="copyCode">只复制验证码</van-button><van-button size="small" plain @click="clearCredentials">关闭明文</van-button></div></div>
      <ul v-if="invites.length" class="personnel-invites"><li v-for="invite in invites" :key="invite.id"><div><strong>{{ providerLabels[invite.provider] }} · {{ inviteLabels[invite.status] || '状态待确认' }}</strong><p class="muted">有效至 {{ formatTime(invite.expiresAt) }}</p></div><van-button v-if="['ACTIVE', 'PENDING'].includes(invite.status)" size="small" plain :disabled="saving" @click="revokeInvite(invite.id)">撤销</van-button></li></ul><p v-else class="empty-state">暂无邀请记录。</p>
    </section>
    <section v-if="session.role === 'SUPER_ADMIN'" class="panel"><h2>删除人员档案</h2><p>采用逻辑删除，保留原记录与审计。最后一个有效超管由服务端保护。</p><p v-if="deleteBlock" class="muted">不能删除当前账号或在任项目经理，请先完成交接。</p><div class="personnel-actions"><van-button type="danger" plain :disabled="saving || deleteBlock" @click="remove">删除档案</van-button></div></section>
  </template>
</template>
