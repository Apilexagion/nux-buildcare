<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import { ImagePreview as VanImagePreview } from 'vant'
import { useRoute, useRouter } from 'vue-router'

const props = defineProps<{ photos: { url: string; name: string; originalUrl?: string }[] }>()
const route = useRoute(), router = useRouter()
const hash = '#business-photo-' + useId().replace(/[^A-Za-z0-9_-]/g, '')
const active = ref(false), start = ref(0), index = ref(0)
let disposed = false
const visible = computed({
  get: () => active.value && route.hash === hash,
  set: (value: boolean) => { if (!value) close() },
})
const urls = computed(() => props.photos.map(photo => photo.url))
const current = computed(() => props.photos[index.value])
async function open(position: number) {
  if (disposed || active.value || !props.photos[position]) return
  start.value = position; index.value = position; active.value = true
  try {
    if (await router.push({ path: route.path, query: route.query, hash })) active.value = false
  } catch { active.value = false }
}
function close() {
  const wasActive = active.value
  active.value = false
  if (!disposed && wasActive && route.hash === hash) router.back()
}
watch(() => route.hash, value => { if (value !== hash) active.value = false })
watch(() => props.photos.map(photo => photo.url).join('\n'), () => { if (active.value) close() })
onMounted(() => { if (route.hash === hash) void router.replace({ path: route.path, query: route.query, hash: '' }) })
onBeforeUnmount(() => { disposed = true; active.value = false })
defineExpose({ open, close })
</script>

<template>
  <van-image-preview v-model:show="visible" :images="urls" :start-position="start" :loop="false" :close-on-popstate="false" closeable close-icon-position="top-right" @change="index = $event">
    <template #cover><div v-if="current" class="photo-preview-caption"><span>{{ current.name }}</span><a v-if="current.originalUrl" :href="current.originalUrl" target="_blank" rel="noopener noreferrer" @click.stop>查看 / 下载原图</a></div></template>
  </van-image-preview>
</template>

<style scoped>
.photo-preview-caption { position: absolute; bottom: 24px; left: 16px; right: 16px; display: flex; gap: 12px; justify-content: space-between; color: #fff; pointer-events: none; }
.photo-preview-caption span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.photo-preview-caption a { color: #fff; flex-shrink: 0; pointer-events: auto; }
</style>
