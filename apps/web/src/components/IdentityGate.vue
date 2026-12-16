<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { Button as VanButton, Field as VanField, Form as VanForm, Loading as VanLoading } from 'vant'
import ErrorNotice from './ErrorNotice.vue'
import { ApiError, asApiError, consumeInvite, getAuthorizationUrl, getLoginCapabilities, getSession } from '../lib/api'
import type { LoginCapabilities, Provider, Session } from '../lib/api'
import { forgetInviteCode, readInviteCode } from '../lib/invite'

const route = useRoute()
const props = defineProps<{ session?: Session | null }>()
const emit = defineEmits<{ (event: 'session', session: Session): void; (event: 'refresh'): void }>()

const checking = computed(() => !props.session)
const active = computed(() => props.session?.authenticated ? props.session : null)
const login = ref<LoginCapabilities | null>(null)
const inviteCode = ref(readInviteCode(route.query.code))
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
    await consumeInvite(inviteCode.value.trim(), current.csrfToken)
    inviteCode.value = ''
    forgetInviteCode()
    emit('session', await getSession())
  } catch (failure) { error.value = asApiError(failure) }
  finally { submitting.value = false }
}

onMounted(() => {
  if (!active.value) void loadLogin()
})
</script>

<template>
  <div class="identity-gate">
    <section class="identity-card" aria-label="身份验证">
      <span class="identity-mark" aria-hidden="true">工</span>
      <h1 class="identity-title">{{ checking ? '身份验证' : active ? '完成人员绑定' : '身份验证' }}</h1>
      <p class="identity-hint">{{ checking ? '正在确认当前身份' : active ? '输入管理员提供的六位邀请码完成绑定' : '选择身份入口，确认内部人员身份' }}</p>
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
        <van-field v-model="inviteCode" name="code" label="邀请码" type="digit" maxlength="6" autocomplete="off" placeholder="输入六位邀请码" :disabled="submitting" :rules="[{ required: true, message: '请填写六位邀请码' }, { pattern: /^\d{6}$/, message: '邀请码应为六位数字' }]" />
        <van-button class="form-submit" type="primary" block native-type="submit" :loading="submitting" :disabled="submitting">完成绑定</van-button>
      </van-form>
      <button class="identity-refresh" type="button" @click="emit('refresh')">身份已更新？重新确认</button>
    </section>
  </div>
</template>
