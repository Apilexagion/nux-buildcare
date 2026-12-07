<script setup lang="ts">
import { ref } from 'vue'
import { Button as VanButton } from 'vant'
import type { IssuedInvite } from '../lib/personnel'
const props = defineProps<{ value: IssuedInvite }>()
defineEmits<{ close: [] }>()
const notice = ref('')
const link = () => window.location.origin + '/bind?token=' + encodeURIComponent(props.value.token)
async function copy(code: boolean) {
  try { await navigator.clipboard.writeText(code ? props.value.verificationCode : link()); notice.value = code ? '核验码已复制，请通过另一渠道交付。' : '邀请链接已复制，请单独交付。' }
  catch { notice.value = '复制不可用，请在只读输入框中选择复制。' }
}
</script>
<template><section class="notice notice--warning personnel-credentials"><h2>本次邀请只显示一次</h2><p>{{ value.deliveryInstruction }}</p><p>有效至 {{ new Date(value.expiresAt).toLocaleString('zh-CN') }}，离开、刷新或关闭后清除明文。</p>
  <p>项目邀请仅用于尚未绑定、仅授权当前项目的普通人员首次绑定；已绑定或多项目人员须由人员管理员在人员管理中核验处理。</p>
  <label>邀请链接<input class="personnel-input" :value="link()" readonly autocomplete="off" spellcheck="false" /></label><van-button size="small" plain @click="copy(false)">只复制链接</van-button>
  <label>独立核验码<input class="personnel-input" :value="value.verificationCode" readonly autocomplete="off" spellcheck="false" /></label><van-button size="small" plain @click="copy(true)">只复制核验码</van-button><p>核验码必须通过另一渠道或当面交付，不与链接合并发送。</p><p v-if="notice" role="status">{{ notice }}</p><van-button size="small" plain @click="$emit('close')">关闭并清除明文</van-button>
</section></template>
