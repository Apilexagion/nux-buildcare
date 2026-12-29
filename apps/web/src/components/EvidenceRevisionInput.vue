<script setup lang="ts">
import { computed,ref,watch } from 'vue'
import type { ProjectSession } from '../lib/projects'
import type { FileView,UploadPurpose } from '../lib/fileUploads'
import { evidenceIds } from '../lib/superData'
import type { ApiError } from '../lib/api'
import PhotoUploadQueue from './PhotoUploadQueue.vue'
const props=defineProps<{label:string;projectId:string;purpose:UploadPurpose;actor:ProjectSession;existingIds:string[];disabled?:boolean;single?:boolean}>(),emit=defineEmits<{update:[value:{changed:boolean;ids?:string[];valid:boolean;pending:boolean}];fatal:[error:ApiError]}>()
const active=ref(false),retained=ref([...props.existingIds]),added=ref<FileView[]>([]),pending=ref(false)
const result=computed(()=>{if(!active.value)return {changed:false,valid:true,pending:false};try{const ids=evidenceIds(retained.value,added.value);return {changed:true,ids,valid:!props.single||ids.length===1,pending:pending.value}}catch{return {changed:true,valid:false,pending:pending.value}}})
watch(result,value=>emit('update',value),{immediate:true});watch(()=>props.existingIds,ids=>{active.value=false;retained.value=[...ids];added.value=[];pending.value=false})
</script>
<template><section class="p4-evidence-revision"><label class="p4-check"><input v-model="active" type="checkbox" :disabled="disabled" />修订{{ label }}（不勾选则保留原证据）</label><template v-if="active"><p class="notice notice--warning">{{ single?'保留原照片或改用一张新照片。':'可保留已有照片、移除本版引用或加入新照片。' }}原件及历史关联不会删除；关键证据变化将按服务端规则新增版本并重新进入人工审核。</p><ul class="p4-retained-files"><li v-for="id in existingIds" :key="id"><label class="p4-check"><input v-model="retained" type="checkbox" :value="id" :disabled="disabled" /><span class="business-wrap">保留 {{ id }}</span></label><a :href="'/api/v1/files/'+encodeURIComponent(id)+'/preview'" target="_blank" rel="noopener noreferrer">查看既有证据</a></li></ul><PhotoUploadQueue :project-id="projectId" :purpose="purpose" :actor="actor" :max="single?1:20" :disabled="disabled" @update:files="added=$event" @update:pending="pending=$event" @fatal="emit('fatal',$event)" /><p v-if="!result.valid" class="notice notice--warning">{{ single?'本版必须且只能选择一张照片。':'本版须选择1至20张唯一且安全就绪的照片。' }}</p><p v-if="result.pending" class="muted">新增照片尚未完成 NAS 持久化确认。</p></template></section></template>
