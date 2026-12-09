<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { FileView } from '../lib/fileUploads'
import { formatBytes } from '../lib/media'
import BusinessPhotoPreview from './BusinessPhotoPreview.vue'
const props = defineProps<{ files: FileView[]; label?: string }>()
const preview = ref<InstanceType<typeof BusinessPhotoPreview> | null>(null)
const failed = ref<Record<string, boolean>>({})
const photos = computed(() => props.files.map(file => ({ url: file.previewUrl || file.originalUrl, name: file.fileName, originalUrl: file.originalUrl })))
watch(() => props.files, () => { failed.value = {} })
</script>
<template>
  <div v-if="files.length" class="business-photo-grid"><figure v-for="(file, index) in files" :key="file.id">
    <button type="button" class="business-photo-button" :aria-label="'预览' + file.fileName" @click="preview?.open(index)">
      <img v-if="!failed[file.id]" :src="file.thumbnailUrl || file.previewUrl || file.originalUrl" :alt="(label || '业务照片') + '：' + file.fileName" loading="lazy" @error="failed[file.id] = true" />
      <span v-else>缩略图暂不可用，点击查看大图</span>
    </button><figcaption>{{ file.fileName }}<small>{{ formatBytes(file.bytes) }}</small></figcaption>
  </figure></div><p v-else class="muted">暂无照片。</p>
  <BusinessPhotoPreview ref="preview" :photos="photos" />
</template>
