<script setup lang="ts">
import { computed,onBeforeUnmount,onMounted,ref,watch } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { Button as VanButton,Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import FormDraftPrompt from '../components/FormDraftPrompt.vue'
import PhotoUploadQueue from '../components/PhotoUploadQueue.vue'
import { ApiError } from '../lib/api'
import { clearFormDraft,peekFormDraft,saveFormDraft } from '../lib/formDraft'
import { directoryReturn,getProject } from '../lib/projects'
import { businessReturn,createHidden,createRectification,operationKey,useBusinessResource } from '../lib/business'
import { clearUploadReferences } from '../lib/fileUploads'
import type { FileView } from '../lib/fileUploads'
const route=useRoute(),router=useRouter(),projectId=String(route.params.id),hidden=route.path.endsWith('/hidden-records/new'),back=directoryReturn(route.query.from)
const returnTo=businessReturn(route.query.returnTo,projectId,hidden),model=useBusinessResource(()=>getProject(projectId)),{session,data,loading,saving,error,load,mutate,failed,dispose}=model
const allowed=computed(()=>hidden?data.value?.capabilities.canUploadHidden:data.value?.capabilities.canCreateRectification),files=ref<FileView[]>([]),pending=ref(false),key=ref('')
const blank=()=>({title:'',area:'',requirement:'',description:'',dueDate:'',capturedAt:''}),form=ref(blank())
const draftScope=(hidden?'hidden:':'rectification:')+projectId,draftKeys=['title','area','requirement','description','dueDate','capturedAt'] as const
const draft=ref<{fields:Record<string,string>;savedAt:number}|null>(null),draftCheckedFor=ref('')
watch(data,value=>{if(!value){form.value=blank();files.value=[];pending.value=false}})
watch([session,data],()=>{const user=session.value?.userId;const ready=!!user&&!!data.value&&!!allowed.value;if(!ready||draftCheckedFor.value===user)return;draftCheckedFor.value=user!;draft.value=peekFormDraft(user!,draftScope,draftKeys)})
watch(form,value=>{const user=session.value?.userId;if(user&&data.value&&allowed.value&&!draft.value)saveFormDraft(user,draftScope,value,draftKeys)},{deep:true})
function restoreDraft(){if(!draft.value)return;form.value={...blank(),...draft.value.fields};draft.value=null}
function discardDraft(){const user=session.value?.userId;if(user)clearFormDraft(user,draftScope);draft.value=null}
async function submit(){if(!allowed.value||pending.value||!files.value.length)return
  if(await mutate(async(_value,actor)=>{if(!(hidden?data.value?.capabilities.canUploadHidden:data.value?.capabilities.canCreateRectification))throw new ApiError('BUSINESS_CREATE_FORBIDDEN','当前身份不能发布该业务。',undefined,403);key.value||=operationKey();if(hidden){const capturedAt=form.value.capturedAt?new Date(form.value.capturedAt).toISOString():undefined;await createHidden(projectId,{area:form.value.area.trim()||undefined,description:form.value.description.trim(),capturedAt},files.value,key.value,actor)}else await createRectification(projectId,{title:form.value.title.trim(),area:form.value.area.trim(),requirement:form.value.requirement.trim(),dueDate:form.value.dueDate||undefined},files.value,key.value,actor);clearUploadReferences(actor.userId,projectId,hidden?'HIDDEN':'RECTIFICATION_BEFORE');clearFormDraft(actor.userId,draftScope)}))await router.replace({path:'/projects/'+encodeURIComponent(projectId)+'/'+(hidden?'hidden-records':'rectifications'),query:{from:back}})
}
onMounted(load);onBeforeUnmount(dispose)
</script>
<template><div class="page-heading"><RouterLink :to="returnTo">返回{{ hidden?'隐蔽照片':'整改' }}列表</RouterLink><h1>{{ hidden?'上传隐蔽工程照片':'发布项目整改' }}</h1><p v-if="data">{{ data.name }}</p></div><ErrorNotice v-if="error" :error="error" :retry="!loading&&!saving?load:undefined" /><p v-if="error?.status===409" class="notice notice--warning">业务、权限或上传状态已变化，旧内容已清除；请先核对列表再重新操作，不能将网络超时当作未发布。</p><div v-if="loading" class="loading-state"><van-loading>正在核对发布权限</van-loading></div><p v-if="session&&data&&!allowed" class="notice">当前身份没有该项目的{{ hidden?'隐蔽照片上传':'整改发布' }}权限。</p><form v-if="session&&data&&allowed" class="panel" @submit.prevent="submit"><FormDraftPrompt v-if="draft" :saved-at="draft.savedAt" @restore="restoreDraft" @discard="discardDraft" /><fieldset class="project-fieldset" :disabled="saving"><legend>{{ hidden?'照片信息':'整改要求' }}</legend><label v-if="!hidden" class="project-block-label">整改标题<input v-model="form.title" class="personnel-input" required maxlength="80" /></label><label class="project-block-label">区域 / 部位<input v-model="form.area" class="personnel-input" :required="!hidden" maxlength="100" /></label><label class="project-block-label">{{ hidden?'照片说明':'整改要求' }}<textarea v-if="hidden" v-model="form.description" class="personnel-input" rows="4" required maxlength="500" /><textarea v-else v-model="form.requirement" class="personnel-input" rows="4" required maxlength="500" /></label><label v-if="!hidden" class="project-block-label">要求完成日期（可选）<input v-model="form.dueDate" class="personnel-input" type="date" min="1000-01-01" max="9999-12-31" /></label><label v-else class="project-block-label">拍摄时间（可选，本地时区）<input v-model="form.capturedAt" class="personnel-input" type="datetime-local" /></label></fieldset><PhotoUploadQueue :project-id="projectId" :purpose="hidden?'HIDDEN':'RECTIFICATION_BEFORE'" :actor="session" :disabled="saving" @update:files="files=$event" @update:pending="pending=$event" @fatal="failed" /><p class="notice">{{ hidden?'每张照片将形成一条隐蔽记录；工人可上传但无说明编辑权限。':'整改前照片必须先写入公司 NAS；无需接单，完成照片直接进入人工审核。' }}</p><p v-if="pending" class="muted" role="status">存在尚未完成两段上传的照片，请等待、续传或明确移出选择后再发布。</p><div class="personnel-actions"><van-button type="primary" native-type="submit" :loading="saving" :disabled="saving||pending||!files.length">{{ hidden?'发布隐蔽照片':'发布整改并返回列表' }}</van-button><van-button plain :to="returnTo" :disabled="saving">取消</van-button></div><p class="muted">发生网络结果不确定时，同一表单复用幂等键；先核对列表，避免重复发布。</p></form></template>
