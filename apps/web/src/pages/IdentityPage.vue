<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { ApiError, asApiError, consumeAuthReturn, getSession } from '../lib/api'
import type { Session } from '../lib/api'
import { directoryAllowed } from '../lib/projects'
import { aftersaleReviewAllowed } from '../lib/aftersales'

const router = useRouter()
const session = ref<Session | null>(null)
const loading = ref(false)
const error = ref<ApiError | null>(null)
const providerLabels: Record<string, string> = { wecom: '企业微信', wechat: '微信' }
const providerName = (provider: string) => providerLabels[provider] || '身份渠道'
async function load() {
  loading.value = true
  error.value = null
  session.value = null
  try {
    const value = await getSession()
    session.value = value
    // 授权回调落地此页：验证完成即进工作台；主动浏览身份结果页则停留。
    if (value.authenticated && value.bound && consumeAuthReturn()) void router.replace('/home')
  } catch (failure) { error.value = asApiError(failure) }
  finally { loading.value = false }
}
onMounted(load)
</script>

<template>
  <div class="page-heading"><span class="eyebrow">身份接入</span><h1>身份验证结果</h1><p>读取当前会话，确认登录与内部人员绑定状态。</p></div>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在确认身份</van-loading></div>
  <ErrorNotice v-if="error" :error="error" :retry="load" />
  <section v-if="session" class="panel">
    <template v-if="!session.authenticated"><h2>当前尚未登录</h2><p>尚未取得有效登录会话，请从接入页选择身份入口。若已完成授权，请重试确认。</p><div class="stack-actions"><van-button type="primary" block to="/p0">前往身份接入</van-button><van-button block plain @click="load">重新确认</van-button></div></template>
    <template v-else><div class="panel-heading"><h2>{{ session.bound ? '身份已绑定' : '已登录，等待人员绑定' }}</h2><span class="status-badge" :class="session.bound ? 'status-badge--local_verified' : 'status-badge--configured_unverified'">{{ session.bound ? '已绑定' : '待绑定' }}</span></div>
      <dl class="description-list"><div><dt>身份来源</dt><dd>{{ providerName(session.provider) }}</dd></div><div v-if="session.displayName"><dt>人员姓名</dt><dd>{{ session.displayName }}</dd></div><div v-if="session.role"><dt>系统角色</dt><dd>{{ session.role }}</dd></div><div><dt>人员绑定</dt><dd>{{ session.bound ? '已完成' : '尚未完成' }}</dd></div></dl>
      <p v-if="!session.bound">请打开项目负责人发送的邀请链接，使用单独提供的验证码完成绑定。</p>
      <div class="notice"><p>{{ session.bound ? '业务功能按角色与项目授权开放，访问时会重新确认权限。' : '完成内部人员绑定后，系统才能确认业务角色与授权项目。' }}</p></div>
      <RouterLink v-if="session.bound && ['ADMIN', 'SUPER_ADMIN'].includes(session.role || '')" class="text-link" to="/admin/users">进入人员管理</RouterLink>
      <div v-if="directoryAllowed(session)" class="personnel-actions"><van-button type="primary" to="/projects">进入项目目录</van-button></div>
      <div v-if="aftersaleReviewAllowed(session)" class="personnel-actions"><van-button type="primary" to="/aftersale-review-center">进入独立售后审核中心</van-button></div><div class="stack-actions"><van-button v-if="!session.bound" type="primary" block to="/bind">输入邀请信息</van-button><van-button block plain @click="load">刷新身份状态</van-button></div>
    </template>
  </section>
</template>
