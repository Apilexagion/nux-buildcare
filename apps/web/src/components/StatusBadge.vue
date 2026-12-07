<script setup lang="ts">
import type { CheckStatus } from '../lib/api'
defineProps<{ status: CheckStatus }>()
const labels: Record<CheckStatus, string> = {
  LOCAL_VERIFIED: '本地已验证',
  CONFIGURED_UNVERIFIED: '已配置 · 待验证',
  NOT_CONFIGURED: '未配置',
  BLOCKED: '受阻',
  NOT_RUN: '尚未执行',
}
</script>

<template><span class="status-badge" :class="`status-badge--${status.toLowerCase()}`">{{ labels[status] }}</span></template>
