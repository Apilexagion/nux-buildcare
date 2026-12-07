<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { Button as VanButton } from 'vant'
import { ACCEPTED_IMAGES, formatBytes, validateImage } from '../lib/media'

interface Preview { id: number; name: string; size: number; url: string; failed: boolean }
const cameraInput = ref<HTMLInputElement | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)
const previews = ref<Preview[]>([])
const errors = ref<string[]>([])
let sequence = 0
function selectFiles(event: Event) {
  const input = event.target as HTMLInputElement
  errors.value = []
  for (const file of Array.from(input.files || [])) {
    const issue = validateImage(file)
    if (issue) { errors.value.push(`${file.name}：${issue}`); continue }
    try { previews.value.push({ id: ++sequence, name: file.name, size: file.size, url: URL.createObjectURL(file), failed: false }) }
    catch { errors.value.push(`${file.name}：无法创建本地预览，请重新选择。`) }
  }
  input.value = ''
}
function remove(id: number) {
  const preview = previews.value.find((item) => item.id === id)
  if (preview) URL.revokeObjectURL(preview.url)
  previews.value = previews.value.filter((item) => item.id !== id)
}
function clear() {
  for (const preview of previews.value) URL.revokeObjectURL(preview.url)
  previews.value = []
  errors.value = []
}
onBeforeUnmount(clear)
</script>

<template>
  <div class="page-heading"><span class="eyebrow">照片能力验证</span><h1>拍摄与本地预览</h1><p>检查当前设备的拍照、多选与图片预览能力。</p></div>
  <section class="notice" role="status"><strong>照片尚未上传</strong><p>所选照片仅保留在当前页面内存，刷新或离开页面后清除。</p></section>
  <section class="panel"><h2>选择现场照片</h2><p>每张最大 50 MiB。支持 JPG、PNG、WebP、GIF、BMP、HEIC、HEIF、AVIF、TIFF。</p>
    <div class="split-actions"><van-button type="primary" @click="cameraInput?.click()">拍照</van-button><van-button plain @click="fileInput?.click()">多选本地图片</van-button></div>
    <input ref="cameraInput" class="native-file-input" type="file" :accept="ACCEPTED_IMAGES" capture="environment" aria-label="拍摄现场照片" @change="selectFiles" />
    <input ref="fileInput" class="native-file-input" type="file" :accept="ACCEPTED_IMAGES" multiple aria-label="选择多张本地图片" @change="selectFiles" />
    <p class="muted">拍照入口由当前浏览器和设备决定。部分 HEIC、HEIF 或 TIFF 图片可被选择，但浏览器可能无法预览。</p>
  </section>
  <section v-if="errors.length" class="notice notice--error" role="alert"><strong>部分文件未添加</strong><ul class="error-list"><li v-for="(issue, index) in errors" :key="index">{{ issue }}</li></ul></section>
  <section class="panel"><div class="panel-heading"><h2>本地照片 <span class="muted">{{ previews.length }} 张</span></h2><van-button v-if="previews.length" size="small" plain @click="clear">清空</van-button></div>
    <p v-if="!previews.length" class="empty-state">尚未选择照片。请选择图片或使用设备拍照。</p>
    <ul v-else class="preview-list"><li v-for="preview in previews" :key="preview.id" class="preview-card"><div class="preview-image"><img v-if="!preview.failed" :src="preview.url" :alt="preview.name" @error="preview.failed = true" /><div v-else class="preview-unavailable"><strong>此设备无法预览</strong><span>文件已选中，尚未上传</span></div></div><div class="preview-info"><strong>{{ preview.name }}</strong><span>{{ formatBytes(preview.size) }} · 未上传</span><van-button size="small" plain :aria-label="`移除 ${preview.name}`" @click="remove(preview.id)">移除</van-button></div></li></ul>
  </section>
</template>
