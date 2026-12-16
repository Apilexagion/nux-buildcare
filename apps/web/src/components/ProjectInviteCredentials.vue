<script setup lang="ts">
import { ref } from 'vue'
import { Button as VanButton } from 'vant'
import type { IssuedInvite } from '../lib/personnel'
import { inviteDeliveryText, inviteUrl } from '../lib/invite'
const props = defineProps<{ value: IssuedInvite }>()
defineEmits<{ close: [] }>()
const notice = ref('')
async function copy() {
  try { await navigator.clipboard.writeText(props.value.verificationCode); notice.value = '六位验证码已复制，请通过单独渠道交付本人。' }
  catch { notice.value = '复制不可用，请在只读输入框中选择复制。' }
}
async function copyAll() {
  try { await navigator.clipboard.writeText(inviteDeliveryText(props.value.verificationCode)); notice.value = '已复制邀请链接与验证码，请一次性交付本人。' }
  catch { notice.value = '复制不可用，请分别选择下方只读输入框手动复制。' }
}
</script>
<template><section class="notice notice--warning personnel-credentials"><h2>本次邀请链接与验证码只显示一次</h2><p>{{ value.deliveryInstruction }}</p><p>有效至 {{ new Date(value.expiresAt).toLocaleString('zh-CN') }}，离开、刷新或关闭后清除明文。</p>
  <p>项目邀请仅用于尚未绑定、仅授权当前项目的普通人员首次绑定；已绑定或多项目人员须由人员管理员在人员管理中核验处理。</p>
  <label>邀请链接（打开自动填入验证码）<input class="personnel-input" :value="inviteUrl(value.verificationCode)" readonly autocomplete="off" spellcheck="false" /></label>
  <label>六位验证码<input class="personnel-input" :value="value.verificationCode" readonly autocomplete="off" spellcheck="false" /></label>
  <div class="personnel-actions"><van-button size="small" plain @click="copyAll">一键复制邀请链接+验证码</van-button><van-button size="small" plain @click="copy">只复制验证码</van-button><van-button size="small" plain @click="$emit('close')">关闭并清除明文</van-button></div>
  <p v-if="notice" role="status">{{ notice }}</p>
</section></template>
