<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button as VanButton, Field as VanField, Form as VanForm, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { ApiError, asApiError, consumeAuthReturn, consumeInvite, getSession } from '../lib/api'
import type { Session } from '../lib/api'
import { forgetInviteCode, readInviteCode } from '../lib/invite'

const route = useRoute()
const router = useRouter()
const inviteCode = ref(readInviteCode(route.query.code))
const session = ref<Session | null>(null)
const error = ref<ApiError | null>(null)
const loading = ref(false)
const submitting = ref(false)
const completed = ref(false)
async function load() {
  loading.value = true
  error.value = null
  session.value = null
  try { session.value = await getSession() } catch (failure) { error.value = asApiError(failure) }
  finally { loading.value = false }
}
async function submit() {
  if (!session.value?.authenticated || session.value.bound || submitting.value) return
  submitting.value = true
  error.value = null
  try {
    await consumeInvite(inviteCode.value.trim(), session.value.csrfToken)
    inviteCode.value = ''
    forgetInviteCode()
    completed.value = true
    const verified = await getSession()
    session.value = verified
    // 绑定完成即进入工作台，不停在邀请页等待手动跳转。
    if (verified.authenticated && verified.bound) { consumeAuthReturn(); void router.replace('/home') }
  } catch (failure) { error.value = asApiError(failure) }
  finally { submitting.value = false }
}
onMounted(load)
</script>

<template>
  <div class="page-heading"><span class="eyebrow">人员接入</span><h1>绑定邀请身份</h1><p>输入管理员提供的六位验证码，或通过邀请链接自动填入，关联内部人员档案。</p></div>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在确认登录状态</van-loading></div>
  <ErrorNotice v-if="error" :error="error" :retry="!submitting ? load : undefined" />
  <section v-if="completed" class="notice notice--success" role="status"><strong>邀请已提交并完成消费</strong><p>人员身份以最新会话返回的绑定状态为准。</p><van-button size="small" to="/auth/result">查看身份结果</van-button></section>
  <section v-if="session && !session.authenticated" class="panel"><h2>请先登录</h2><p>身份绑定需要有效登录会话。请先完成微信或企业微信登录；验证码已保留，登录后会继续填入。</p><van-button type="primary" block :to="{ path: '/p0', query: inviteCode ? { code: inviteCode } : {} }">前往身份接入</van-button></section>
  <section v-else-if="session?.authenticated && session.bound" class="panel"><h2>当前身份已绑定</h2><p>无需重复消费邀请，请在身份结果页确认当前人员信息。</p><van-button block plain to="/auth/result">查看身份结果</van-button></section>
  <section v-else-if="session?.authenticated && !completed" class="panel"><h2>邀请信息</h2><p class="muted">邀请码由人员管理员单独提供，请勿使用登录授权码。</p>
    <van-form @submit="submit">
      <van-field v-model="inviteCode" name="code" label="邀请码" type="digit" maxlength="6" autocomplete="off" placeholder="输入六位邀请码" :disabled="submitting" :rules="[{ required: true, message: '请填写六位邀请码' }, { pattern: /^\d{6}$/, message: '邀请码应为六位数字' }]" />
      <van-button class="form-submit" type="primary" block native-type="submit" :loading="submitting" :disabled="submitting">验证并绑定</van-button>
    </van-form>
  </section>
</template>
