<script setup lang="ts">
import { ref } from 'vue'
import { Button as VanButton } from 'vant'
import type { IssuedInvite } from '../lib/personnel'
const props = defineProps<{ value: IssuedInvite }>()
defineEmits<{ close: [] }>()
const notice = ref('')
async function copy() {
  try { await navigator.clipboard.writeText(props.value.verificationCode); notice.value = '六位邀请码已复制，请通过单独渠道交付本人。' }
  catch { notice.value = '复制不可用，请在只读输入框中选择复制。' }
}
</script>
<template><section class="notice notice--warning personnel-credentials"><h2>本次邀请码只显示一次</h2><p>{{ value.deliveryInstruction }}</p><p>有效至 {{ new Date(value.expiresAt).toLocaleString('zh-CN') }}，离开、刷新或关闭后清除明文。</p>
  <p>项目邀请仅用于尚未绑定、仅授权当前项目的普通人员首次绑定；已绑定或多项目人员须由人员管理员在人员管理中核验处理。</p>
  <label>六位邀请码<input class="personnel-input" :value="value.verificationCode" readonly autocomplete="off" spellcheck="false" /></label><van-button size="small" plain @click="copy">复制邀请码</van-button><p v-if="notice" role="status">{{ notice }}</p><van-button size="small" plain @click="$emit('close')">关闭并清除明文</van-button>
</section></template>
