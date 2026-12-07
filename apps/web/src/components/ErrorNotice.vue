<script setup lang="ts">
import { Button as VanButton } from 'vant'
import type { ApiError } from '../lib/api'
defineProps<{ error: ApiError; retry?: () => void }>()
</script>

<template>
  <section class="notice notice--error" role="alert">
    <strong>暂时无法完成</strong>
    <p>{{ error.message }}</p>
    <p v-if="error.requestId" class="muted request-id">请求编号：{{ error.requestId }}</p>
    <van-button v-if="retry" size="small" plain @click="retry">重新获取</van-button>
  </section>
</template>
