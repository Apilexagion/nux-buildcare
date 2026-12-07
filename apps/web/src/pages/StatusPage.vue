<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import StatusBadge from '../components/StatusBadge.vue'
import { ApiError, asApiError, getAuthorizationUrl, getP0Status } from '../lib/api'
import type { P0Status, Provider } from '../lib/api'

const status = ref<P0Status | null>(null)
const error = ref<ApiError | null>(null)
const authError = ref<ApiError | null>(null)
const loading = ref(false)
const authorizing = ref<Provider | null>(null)
async function load() {
  loading.value = true
  error.value = null
  status.value = null
  try { status.value = await getP0Status() } catch (failure) { error.value = asApiError(failure) }
  finally { loading.value = false }
}
async function authorize(provider: Provider) {
  authorizing.value = provider
  authError.value = null
  try { window.location.assign(await getAuthorizationUrl(provider)) }
  catch (failure) { authError.value = asApiError(failure); authorizing.value = null }
}
onMounted(load)
</script>

<template>
  <div class="page-heading"><span class="eyebrow">接入验证</span><h1>技术接入验证</h1><p>查看当前服务与外部接入的实际状态。</p></div>
  <div v-if="loading" class="loading-state" role="status"><van-loading size="24">正在获取接入状态</van-loading></div>
  <ErrorNotice v-if="error" :error="error" :retry="load" />
  <template v-if="status">
    <section class="panel">
      <div class="panel-heading"><h2>当前验证进度</h2><van-button size="small" plain @click="load">刷新</van-button></div>
      <p class="phase-line"><span class="phase-label">{{ status.phase }}</span><strong>{{ status.overall === 'BLOCKED' ? '仍有接入项受阻' : '服务已返回当前状态' }}</strong></p>
      <p class="muted">本地验证、外部配置与真实接入分别记录。已配置的项目仍需完成真实验证。</p>
      <ul v-if="status.checks.length" class="check-list"><li v-for="check in status.checks" :key="check.id"><div class="check-heading"><h3>{{ check.name }}</h3><StatusBadge :status="check.status" /></div><p>{{ check.detail }}</p></li></ul>
      <p v-else class="empty-state">服务尚未返回检查项。</p>
    </section>
    <section class="panel"><h2>身份接入</h2><p>请选择当前使用的身份来源。尚未开放的入口在完成配置后启用。</p>
      <div class="stack-actions"><van-button type="primary" block :disabled="!status.capabilities.wecom || authorizing !== null" :loading="authorizing === 'wecom'" @click="authorize('wecom')">企业微信登录</van-button><van-button block plain :disabled="!status.capabilities.wechat || authorizing !== null" :loading="authorizing === 'wechat'" @click="authorize('wechat')">微信登录</van-button></div>
      <p v-if="!status.capabilities.wecom && !status.capabilities.wechat" class="muted">两个身份入口当前均未开放，请联系项目负责人完成接入配置。</p>
      <ErrorNotice v-if="authError" :error="authError" />
    </section>
  </template>
</template>
