<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button as VanButton, Field as VanField, Form as VanForm, Loading as VanLoading } from 'vant'
import ErrorNotice from './ErrorNotice.vue'
import { ApiError, asApiError, consumeInvite, getAuthorizationUrl, getLoginCapabilities, getSession } from '../lib/api'
import type { LoginCapabilities, Provider, Session } from '../lib/api'

const props = defineProps<{ session?: Session | null }>()
const emit = defineEmits<{ (event: 'session', session: Session): void; (event: 'refresh'): void }>()

const route = useRoute()
const router = useRouter()
const checking = computed(() => !props.session)
const active = computed(() => props.session?.authenticated ? props.session : null)
const login = ref<LoginCapabilities | null>(null)
const token = ref(typeof route.query.token === 'string' ? route.query.token : '')
const verificationCode = ref('')
const error = ref<ApiError | null>(null)
const authorizing = ref<Provider | null>(null)
const submitting = ref(false)

async function loadLogin() {
  error.value = null
  login.value = null
  try { login.value = await getLoginCapabilities() } catch (failure) { error.value = asApiError(failure) }
}

async function authorize(provider: Provider) {
  if (!login.value?.capabilities[provider] || authorizing.value !== null) return
  authorizing.value = provider
  error.value = null
  try { window.location.assign(await getAuthorizationUrl(provider)) }
  catch (failure) { error.value = asApiError(failure); authorizing.value = null }
}

async function bind() {
  const current = active.value
  if (!current || submitting.value) return
  submitting.value = true
  error.value = null
  try {
    await consumeInvite(token.value.trim(), verificationCode.value.trim(), current.csrfToken)
    token.value = ''
    verificationCode.value = ''
    emit('session', await getSession())
  } catch (failure) { error.value = asApiError(failure) }
  finally { submitting.value = false }
}

onMounted(() => {
  // 邀请凭证只在当前页面内存中保留，清除地址参数避免分享时带出。
  if (route.query.token !== undefined) void router.replace({ path: route.path, query: {} })
  if (!active.value) void loadLogin()
})
</script>

<template>
  <div class="identity-gate">
    <section class="identity-card" aria-label="身份验证">
      <span class="identity-mark" aria-hidden="true">工</span>
      <h1 class="identity-title">{{ checking ? '身份验证' : active ? '完成人员绑定' : '身份验证' }}</h1>
      <p class="identity-hint">{{ checking ? '正在确认当前身份' : active ? '输入邀请凭证与单独提供的验证码' : '选择身份入口，确认内部人员身份' }}</p>
      <ErrorNotice v-if="error" :error="error" :retry="!active && !authorizing && !submitting ? loadLogin : undefined" />
      <div v-if="checking" class="loading-state" role="status"><van-loading>正在确认身份</van-loading></div>
      <template v-else-if="!active">
        <div v-if="!login" class="loading-state" role="status"><van-loading>正在读取登录方式</van-loading></div>
        <div v-else class="stack-actions">
          <van-button type="primary" block :disabled="!login.capabilities.wecom || authorizing !== null" :loading="authorizing === 'wecom'" @click="authorize('wecom')">企业微信验证</van-button>
          <van-button block plain :disabled="!login.capabilities.wechat || authorizing !== null" :loading="authorizing === 'wechat'" @click="authorize('wechat')">微信验证</van-button>
        </div>
      </template>
      <van-form v-else class="identity-form" @submit="bind">
        <van-field v-model="token" name="token" label="邀请凭证" type="textarea" rows="2" maxlength="1024" autocomplete="off" placeholder="从邀请链接自动读取，或粘贴邀请凭证" :disabled="submitting" :rules="[{ required: true, message: '请填写邀请凭证' }]" />
        <van-field v-model="verificationCode" name="verificationCode" label="验证码" maxlength="128" autocomplete="off" placeholder="单独提供的验证码" :disabled="submitting" :rules="[{ required: true, message: '请填写验证码' }]" />
        <van-button class="form-submit" type="primary" block native-type="submit" :loading="submitting" :disabled="submitting">完成绑定</van-button>
      </van-form>
      <button class="identity-refresh" type="button" @click="emit('refresh')">身份已更新？重新确认</button>
    </section>
  </div>
</template>
