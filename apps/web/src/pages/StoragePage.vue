<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import StatusBadge from '../components/StatusBadge.vue'
import { ApiError, asApiError } from '../lib/api'
import { loadAdminDiagnostics } from '../lib/diagnostics'
import type { AdminDiagnostics } from '../lib/diagnostics'
import { formatBytes } from '../lib/media'

const diagnostics = ref<AdminDiagnostics | null>(null)
const status = computed(() => diagnostics.value?.details)
const error = ref<ApiError | null>(null)
const loading = ref(false)
const checks = computed(() => status.value?.checks.filter((check) => /storage|wedrive|quota|archive|nas|cleanup|retention|微盘|配额|归档|清理|存储/i.test(`${check.id} ${check.name}`)) || [])
async function load() {
  if (loading.value) return
  loading.value = true
  error.value = null
  diagnostics.value = null
  try { diagnostics.value = await loadAdminDiagnostics() } catch (failure) { error.value = asApiError(failure) }
  finally { loading.value = false }
}
onMounted(load)
</script>

<template>
  <div class="page-heading"><span class="eyebrow">管理员工具</span><h1>归档与清理验证</h1><p>此页面仅供已绑定的超级管理员查看。</p></div>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在确认访问权限</van-loading></div>
  <ErrorNotice v-if="error" :error="error" :retry="!loading ? load : undefined" />
  <section v-if="diagnostics && !diagnostics.session.authenticated" class="panel"><h2>请先登录</h2><p>登录后，系统将根据当前账号权限决定是否开放此页面。</p><van-button class="form-submit" type="primary" block to="/p0">前往登录</van-button></section>
  <section v-else-if="diagnostics && !status" class="panel"><h2>当前账号无权查看</h2><p>如需核对归档结果，请联系超级管理员。</p><div class="stack-actions"><van-button block plain to="/auth/result">查看当前身份</van-button><van-button block plain @click="load">重新确认权限</van-button></div></section>
  <template v-if="status">
    <section class="panel"><div class="panel-heading"><h2>当前存储策略</h2><van-button size="small" plain :disabled="loading" @click="load">刷新</van-button></div><dl class="description-list"><div><dt>单文件上限</dt><dd>{{ formatBytes(status.storage.maxFileBytes) }}</dd></div><div><dt>自动清理</dt><dd>{{ status.storage.autoCleanupEnabled ? '服务报告已启用' : '未启用' }}</dd></div></dl><div class="notice" :class="status.storage.autoCleanupEnabled ? 'notice--warning' : ''"><p>{{ status.storage.autoCleanupEnabled ? '服务当前报告自动清理已启用，请由负责人核对执行条件与审计记录。' : '服务当前未启用自动清理。归档验证完成前，原始照片的保留状态由实际存储结果确认。' }}</p></div></section>
    <section class="panel"><h2>归档相关检查</h2><ul v-if="checks.length" class="check-list"><li v-for="check in checks" :key="check.id"><div class="check-heading"><h3>{{ check.name }}</h3><StatusBadge :status="check.status" /></div><p>{{ check.detail }}</p></li></ul><p v-else class="empty-state">服务尚未返回归档相关检查项，当前无法确认归档验证结果。</p></section>
    <section class="panel"><h2>验证说明</h2><p>归档需要确认原始文件可写入、可读取，且对应记录可以追溯。清理需要独立确认归档完成、保留策略和审计记录。</p><p class="muted">本页只读取服务状态，不触发文件归档或删除。照片本地预览不代表已经上传或归档。</p><RouterLink class="text-link" to="/p0/media">前往照片能力验证</RouterLink></section>
  </template>
</template>
