<script setup lang="ts">
import { Button as VanButton } from 'vant'
defineProps<{ savedAt: number }>()
const emit = defineEmits<{ restore: []; discard: [] }>()
</script>
<template>
  <div class="notice notice--warning form-draft-prompt" role="status">
    <strong>检测到上次未提交的填写内容</strong>
    <p>是否自动加载上次填写的内容？（照片请在下方照片区域单独恢复或重新选择）</p>
    <div class="personnel-actions"><VanButton type="primary" size="small" @click="emit('restore')">恢复填写</VanButton><VanButton plain size="small" @click="emit('discard')">丢弃草稿</VanButton></div>
  </div>
</template>
