<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { Popup as VanPopup, Button as VanButton } from 'vant'
import type { FileView } from '../lib/fileUploads'
import { formatBytes } from '../lib/media'
const props=defineProps<{files:FileView[];label?:string}>(),preview=ref<FileView|null>(null),failed=ref<Record<string,boolean>>({})
watch(()=>props.files,()=>{preview.value=null;failed.value={}},{deep:false})
onBeforeUnmount(()=>{preview.value=null})
</script>
<template><div v-if="files.length" class="business-photo-grid"><figure v-for="file in files" :key="file.id"><button type="button" class="business-photo-button" :aria-label="'预览'+file.fileName" @click="preview=file"><img v-if="!failed[file.id]" :src="file.thumbnailUrl" :alt="(label||'业务照片')+'：'+file.fileName" loading="lazy" @error="failed[file.id]=true" /><span v-else>缩略图暂不可用，点击打开原图入口</span></button><figcaption>{{ file.fileName }}<small>{{ formatBytes(file.bytes) }}</small></figcaption></figure></div><p v-else class="muted">暂无照片。</p><van-popup :show="!!preview" position="bottom" round close-on-popstate @update:show="value=>{if(!value)preview=null}"><section v-if="preview" class="business-preview" aria-label="照片预览"><div class="panel-heading"><h2>{{ preview.fileName }}</h2><van-button size="small" plain @click="preview=null">关闭</van-button></div><img :src="preview.previewUrl" :alt="preview.fileName" /><p class="muted">预览无法解码时可下载原图；预览与下载均由本站进行权限检查。</p><a :href="preview.originalUrl" target="_blank" rel="noopener noreferrer">查看 / 下载原图</a></section></van-popup></template>
