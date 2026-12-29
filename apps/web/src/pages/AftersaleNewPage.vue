<script setup lang="ts">
import { onBeforeUnmount,onMounted,ref,watch } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { Button as VanButton,Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import PhotoUploadQueue from '../components/PhotoUploadQueue.vue'
import { ApiError } from '../lib/api'
import { directoryReturn,getProject } from '../lib/projects'
import { operationKey,useBusinessResource } from '../lib/business'
import { aftersaleReturn,createAftersale } from '../lib/aftersales'
import { clearUploadReferences } from '../lib/fileUploads'
import type { FileView } from '../lib/fileUploads'
const route=useRoute(),router=useRouter(),projectId=String(route.params.id),back=directoryReturn(route.query.from),returnTo=aftersaleReturn(route.query.returnTo,projectId)
const {session,data,loading,saving,error,load,mutate,failed,dispose}=useBusinessResource(()=>getProject(projectId)),form=ref({title:'',area:'',description:''}),photos=ref<FileView[]>([]),pending=ref(false),key=ref('')
watch(data,v=>{if(!v){form.value={title:'',area:'',description:''};photos.value=[];pending.value=false}})
async function submit(){if(!data.value?.capabilities.canCreateAftersale||pending.value||!photos.value.length)return;if(await mutate(async(project,actor)=>{if(!project.capabilities.canCreateAftersale)throw new ApiError('AFTERSALE_CREATE_FORBIDDEN','当前身份不能报修。',undefined,403);key.value||=operationKey();await createAftersale(projectId,{title:form.value.title.trim(),area:form.value.area.trim(),description:form.value.description.trim()},photos.value,key.value,actor);clearUploadReferences(actor.userId,projectId,'AFTERSALE_BEFORE')}))await router.replace({path:'/projects/'+encodeURIComponent(projectId)+'/aftersales',query:{from:back}})}
onMounted(load);onBeforeUnmount(dispose)
</script>
<template><div class="page-heading"><RouterLink :to="returnTo">返回售后列表</RouterLink><h1>新增售后报修</h1><p v-if="data">{{ data.name }} · 完工或暂停项目仍可按实际权限报修。</p></div><ErrorNotice v-if="error" :error="error" :retry="!loading&&!saving?load:undefined" /><p v-if="error?.status===409" class="notice notice--warning">版本、权限或证据状态已变化，旧内容已清除，请核对列表后重试。</p><div v-if="loading" class="loading-state"><van-loading>正在核对报修权限</van-loading></div><p v-if="session&&data&&!data.capabilities.canCreateAftersale" class="notice">当前身份没有此项目报修权限。</p><form v-if="session&&data?.capabilities.canCreateAftersale" class="panel" @submit.prevent="submit"><fieldset class="project-fieldset" :disabled="saving"><legend>报修信息</legend><label class="project-block-label">报修标题<input v-model="form.title" class="personnel-input" required maxlength="100" /></label><label class="project-block-label">区域 / 部位<input v-model="form.area" class="personnel-input" required maxlength="100" /></label><label class="project-block-label">问题描述<textarea v-model="form.description" class="personnel-input" required rows="4" maxlength="1000" /></label></fieldset><PhotoUploadQueue :project-id="projectId" purpose="AFTERSALE_BEFORE" :actor="session" :disabled="saving" @update:files="photos=$event" @update:pending="pending=$event" @fatal="failed" /><p class="notice">报修照片写入公司 NAS 后才能发布。责任人由服务端确定为当前项目经理，无接单步骤。</p><van-button type="primary" native-type="submit" :loading="saving" :disabled="saving||pending||!photos.length">发布报修并返回列表</van-button></form></template>
