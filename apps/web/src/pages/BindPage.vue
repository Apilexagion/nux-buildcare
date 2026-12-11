<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button as VanButton, Field as VanField, Form as VanForm, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { ApiError, asApiError, consumeAuthReturn, consumeInvite, getSession } from '../lib/api'
import type { Session } from '../lib/api'

const route = useRoute()
const router = useRouter()
const token = ref(typeof route.query.token === 'string' ? route.query.token : '')
const verificationCode = ref('')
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
    await consumeInvite(token.value.trim(), verificationCode.value.trim(), session.value.csrfToken)
    token.value = ''
    verificationCode.value = ''
    completed.value = true
    const verified = await getSession()
    session.value = verified
    // 绑定完成即进入工作台，不停在邀请页等待手动跳转。
    if (verified.authenticated && verified.bound) { consumeAuthReturn(); void router.replace('/home') }
  } catch (failure) { error.value = asApiError(failure) }
  finally { submitting.value = false }
}
onMounted(() => {
  // 邀请值只保留于当前页面内存；移除地址中的查询参数，避免后续分享时带出。
  if (route.query.token !== undefined) void router.replace({ path: '/bind', query: {} })
  void load()
})
</script>

<template>
  <div class="page-heading"><span class="eyebrow">人员接入</span><h1>绑定邀请身份</h1><p>使用邀请链接中的凭证和单独收到的验证码，关联内部人员档案。</p></div>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在确认登录状态</van-loading></div>
  <ErrorNotice v-if="error" :error="error" :retry="!submitting ? load : undefined" />
  <section v-if="completed" class="notice notice--success" role="status"><strong>邀请已提交并完成消费</strong><p>人员身份以最新会话返回的绑定状态为准。</p><van-button size="small" to="/auth/result">查看身份结果</van-button></section>
  <section v-if="session && !session.authenticated" class="panel"><h2>请先登录</h2><p>身份绑定需要有效登录会话。请先完成微信或企业微信登录，再重新打开邀请链接。</p><van-button type="primary" block to="/p0">前往身份接入</van-button></section>
  <section v-else-if="session?.authenticated && session.bound" class="panel"><h2>当前身份已绑定</h2><p>无需重复消费邀请，请在身份结果页确认当前人员信息。</p><van-button block plain to="/auth/result">查看身份结果</van-button></section>
  <section v-else-if="session?.authenticated && !completed" class="panel"><h2>邀请信息</h2><p class="muted">验证码由项目负责人单独提供，请勿使用登录授权码。</p>
    <van-form @submit="submit">
      <van-field v-model="token" name="token" label="邀请凭证" type="textarea" rows="2" maxlength="1024" autocomplete="off" placeholder="从邀请链接自动读取，或粘贴邀请凭证" :disabled="submitting" :rules="[{ required: true, message: '请填写邀请凭证' }, { validator: (value: string) => value.trim().length > 0, message: '邀请凭证不能为空' }]" />
      <van-field v-model="verificationCode" name="verificationCode" label="独立验证码" maxlength="128" autocomplete="off" placeholder="输入单独收到的验证码" :disabled="submitting" :rules="[{ required: true, message: '请填写验证码' }, { validator: (value: string) => value.trim().length > 0, message: '验证码不能为空' }]" />
      <van-button class="form-submit" type="primary" block native-type="submit" :loading="submitting" :disabled="submitting">验证并绑定</van-button>
    </van-form>
  </section>
</template>
