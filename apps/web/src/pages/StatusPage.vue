<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import StatusBadge from '../components/StatusBadge.vue'
import { ApiError, asApiError, getAuthorizationUrl, getLoginCapabilities } from '../lib/api'
import type { LoginCapabilities, Provider } from '../lib/api'
import { loadAdminDiagnostics } from '../lib/diagnostics'
import type { AdminDiagnostics } from '../lib/diagnostics'

const login = ref<LoginCapabilities | null>(null)
const diagnostics = ref<AdminDiagnostics | null>(null)
const loginError = ref<ApiError | null>(null)
const sessionError = ref<ApiError | null>(null)
const authError = ref<ApiError | null>(null)
const loading = ref(false)
const authorizing = ref<Provider | null>(null)
async function load() {
  if (loading.value) return
  loading.value = true
  login.value = null
  diagnostics.value = null
  loginError.value = null
  sessionError.value = null
  authError.value = null
  await Promise.all([
    getLoginCapabilities().then((value) => { login.value = value }).catch((failure) => { loginError.value = asApiError(failure) }),
    loadAdminDiagnostics().then((value) => { diagnostics.value = value }).catch((failure) => { sessionError.value = asApiError(failure) }),
  ])
  loading.value = false
}
async function authorize(provider: Provider) {
  if (!login.value?.capabilities[provider] || authorizing.value !== null) return
  authorizing.value = provider
  authError.value = null
  try { window.location.assign(await getAuthorizationUrl(provider)) }
  catch (failure) { authError.value = asApiError(failure); authorizing.value = null }
}
onMounted(load)
</script>

<template>
  <div class="page-heading"><span class="eyebrow">身份接入</span><h1>登录工程整改平台</h1><p>使用企业微信或微信登录，确认当前身份与人员绑定状态。</p></div>
  <div v-if="loading" class="loading-state" role="status"><van-loading size="24">正在读取登录信息</van-loading></div>
  <ErrorNotice v-if="loginError" :error="loginError" :retry="!loading ? load : undefined" />
  <section v-if="login" class="panel">
    <div class="panel-heading"><h2>选择登录方式</h2><van-button size="small" plain :disabled="loading" @click="load">刷新</van-button></div>
    <p>请在对应的微信或企业微信客户端中完成身份授权。</p>
    <div class="stack-actions"><van-button type="primary" block :disabled="!login.capabilities.wecom || authorizing !== null" :loading="authorizing === 'wecom'" @click="authorize('wecom')">企业微信登录</van-button><van-button block plain :disabled="!login.capabilities.wechat || authorizing !== null" :loading="authorizing === 'wechat'" @click="authorize('wechat')">微信登录</van-button></div>
    <p v-if="!login.capabilities.wecom || !login.capabilities.wechat" class="muted">灰色入口当前不可用，请联系项目负责人。</p>
    <ErrorNotice v-if="authError" :error="authError" />
  </section>
  <ErrorNotice v-if="sessionError && !loginError" :error="sessionError" :retry="!loading ? load : undefined" />
  <section v-if="diagnostics?.session.authenticated" class="panel">
    <h2>{{ diagnostics.session.bound ? '当前已登录并绑定' : '当前已登录，等待绑定' }}</h2>
    <p>{{ diagnostics.session.bound ? '可前往身份结果页核对当前人员信息。' : '请使用负责人提供的邀请链接及独立验证码完成绑定。' }}</p>
    <RouterLink class="text-link" :to="diagnostics.session.bound ? '/auth/result' : '/bind'">{{ diagnostics.session.bound ? '查看身份结果' : '前往邀请绑定' }}</RouterLink>
  </section>
  <section v-if="diagnostics?.details" class="panel">
    <div class="panel-heading"><h2>技术接入验证</h2><span class="phase-label">仅超级管理员</span></div>
    <p class="phase-line"><span class="phase-label">{{ diagnostics.details.phase }}</span><strong>{{ diagnostics.details.overall === 'BLOCKED' ? '仍有接入项受阻' : '服务已返回当前状态' }}</strong></p>
    <p class="muted">本地验证、外部配置与真实接入分别记录。已配置的项目仍需完成真实验证。</p>
    <ul v-if="diagnostics.details.checks.length" class="check-list"><li v-for="check in diagnostics.details.checks" :key="check.id"><div class="check-heading"><h3>{{ check.name }}</h3><StatusBadge :status="check.status" /></div><p>{{ check.detail }}</p></li></ul>
    <p v-else class="empty-state">服务尚未返回检查项。</p>
    <RouterLink class="text-link" to="/p0/storage">查看归档与清理验证</RouterLink>
  </section>
</template>
