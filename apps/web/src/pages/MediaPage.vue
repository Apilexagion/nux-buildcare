<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Button as VanButton, ImagePreview as VanImagePreview } from 'vant'
import { onBeforeRouteLeave } from 'vue-router'
import { ACCEPTED_IMAGES, formatBytes, validateImage } from '../lib/media'
import { chooseAlbum, connectWecomAlbum, inWecom, localImageData } from '../lib/wecom-media'
import type { WecomImageSdk } from '../lib/wecom-media'

interface Preview { id: number; name: string; size: number | null; url: string; failed: boolean; owned: boolean }
const cameraInput = ref<HTMLInputElement | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)
const previews = ref<Preview[]>([])
const errors = ref<string[]>([])
const showPreview = ref(false), previewIndex = ref(0)
const previewable = computed(() => previews.value.filter(item => !item.failed))
const previewUrls = computed(() => previewable.value.map(item => item.url))
const wecom = inWecom(navigator.userAgent), ios = /iPhone|iPad|iPod/i.test(navigator.userAgent)
const connecting = ref(false), choosing = ref(false), albumReady = ref(false), albumError = ref('')
let sdk: WecomImageSdk | undefined, disposed = false
let sequence = 0
async function connectAlbum() {
  if (!wecom || connecting.value) return
  connecting.value = true; albumError.value = ''; albumReady.value = false
  try { sdk = await connectWecomAlbum(); if (!disposed) albumReady.value = true }
  catch (error) { if (!disposed) albumError.value = error instanceof Error ? error.message : '相册连接失败，请重试。' }
  finally { if (!disposed) connecting.value = false }
}
async function selectAlbum() {
  if (!wecom) { fileInput.value?.click(); return }
  if (!sdk || !albumReady.value || choosing.value) return
  choosing.value = true; errors.value = []
  try {
    const ids = await chooseAlbum(sdk)
    for (const id of ids) {
      if (disposed) break
      try {
        const blob = ios ? await localImageData(sdk, id) : null
        if (disposed) break
        const number = ++sequence
        previews.value.push({ id: number, name: '相册照片 ' + number, size: blob?.size ?? null,
          url: blob ? URL.createObjectURL(blob) : id, failed: false, owned: blob !== null })
      } catch (error) { if (!disposed) errors.value.push(error instanceof Error ? error.message : '此照片无法读取，请重新选择。') }
    }
  } catch (error) { if (!disposed) errors.value.push(error instanceof Error ? error.message : '相册选择失败，请重试。') }
  finally { if (!disposed) choosing.value = false }
}
function openPreview(id: number) {
  const index = previewable.value.findIndex(item => item.id === id)
  if (index >= 0) { previewIndex.value = index; showPreview.value = true }
}
function selectFiles(event: Event) {
  const input = event.target as HTMLInputElement
  errors.value = []
  for (const file of Array.from(input.files || [])) {
    const issue = validateImage(file)
    if (issue) { errors.value.push(`${file.name}：${issue}`); continue }
    try { previews.value.push({ id: ++sequence, name: file.name, size: file.size, url: URL.createObjectURL(file), failed: false, owned: true }) }
    catch { errors.value.push(`${file.name}：无法创建本地预览，请重新选择。`) }
  }
  input.value = ''
}
function remove(id: number) {
  showPreview.value = false
  const preview = previews.value.find((item) => item.id === id)
  if (preview?.owned) URL.revokeObjectURL(preview.url)
  previews.value = previews.value.filter((item) => item.id !== id)
}
function clear() {
  showPreview.value = false
  for (const preview of previews.value) if (preview.owned) URL.revokeObjectURL(preview.url)
  previews.value = []
  errors.value = []
}
onMounted(connectAlbum)
onBeforeRouteLeave(() => {
  if (showPreview.value) {
    showPreview.value = false
    return false
  }
})
onBeforeUnmount(() => { disposed = true; clear() })
</script>

<template>
  <div class="page-heading"><span class="eyebrow">照片能力验证</span><h1>拍摄与本地预览</h1><p>检查当前设备的拍照、多选与图片预览能力。</p></div>
  <section class="notice" role="status"><strong>照片尚未上传</strong><p>所选照片仅保留在当前页面内存，刷新或离开页面后清除。</p></section>
  <section class="panel"><h2>选择现场照片</h2><p>每张最大 50 MiB。支持 JPG、PNG、WebP、GIF、BMP、HEIC、HEIF、AVIF、TIFF。</p>
    <div class="split-actions"><van-button type="primary" @click="cameraInput?.click()">拍照</van-button><van-button plain :loading="connecting || choosing" :disabled="wecom && !albumReady" @click="selectAlbum">从相册选择</van-button></div>
    <input ref="cameraInput" class="native-file-input" type="file" :accept="ACCEPTED_IMAGES" capture="environment" aria-label="拍摄现场照片" @change="selectFiles" />
    <input ref="fileInput" class="native-file-input" type="file" accept="image/*" multiple aria-label="从相册选择多张图片" @change="selectFiles" />
    <p v-if="wecom" class="muted" role="status">{{ connecting ? '正在连接企业微信相册…' : albumReady ? '相册已连接，每次可选最多9张。点缩略图可放大，左右滑动切换。' : '相册尚未连接；拍照仍可使用。' }}</p>
    <div v-if="albumError" class="notice notice--error" role="alert"><p>{{ albumError }}</p><RouterLink class="text-link" to="/p0">前往企业微信登录</RouterLink><van-button size="small" plain @click="connectAlbum">重试连接相册</van-button></div>
    <p class="muted">点缩略图查看大图，支持双指缩放。部分 HEIC、HEIF 或 TIFF 图片可能无法预览。Android企微相册不提供文件大小；此页仅预览，正式上传时仍须校验50 MiB上限。</p>
  </section>
  <section v-if="errors.length" class="notice notice--error" role="alert"><strong>部分文件未添加</strong><ul class="error-list"><li v-for="(issue, index) in errors" :key="index">{{ issue }}</li></ul></section>
  <section class="panel"><div class="panel-heading"><h2>本地照片 <span class="muted">{{ previews.length }} 张</span></h2><van-button v-if="previews.length" size="small" plain @click="clear">清空</van-button></div>
    <p v-if="!previews.length" class="empty-state">尚未选择照片。请选择图片或使用设备拍照。</p>
    <ul v-else class="preview-list"><li v-for="preview in previews" :key="preview.id" class="preview-card"><button v-if="!preview.failed" type="button" class="preview-image preview-open" :aria-label="'放大查看 ' + preview.name" @click="openPreview(preview.id)"><img :src="preview.url" :alt="preview.name" @error="preview.failed = true" /></button><div v-else class="preview-image preview-unavailable"><strong>此设备无法预览</strong><span>文件已选中，尚未上传</span></div><div class="preview-info"><strong>{{ preview.name }}</strong><span>{{ preview.size === null ? '本地相册' : formatBytes(preview.size) }} · 未上传</span><van-button size="small" plain :aria-label="'移除 ' + preview.name" @click="remove(preview.id)">移除</van-button></div></li></ul>
  </section>
  <van-image-preview v-model:show="showPreview" :images="previewUrls" :start-position="previewIndex" :loop="false" :close-on-popstate="false" closeable close-icon-position="top-right" />
</template>
