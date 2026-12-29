<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import FormDraftPrompt from '../components/FormDraftPrompt.vue'
import ProjectRegionFields from '../components/ProjectRegionFields.vue'
import { ApiError, asApiError } from '../lib/api'
import { clearFormDraft, peekFormDraft, saveFormDraft } from '../lib/formDraft'
import { canCreateProject, createProject, directoryReturn, getManagerCandidates, getProject, projectAreaPattern, projectEditPayload, projectStatuses, requireProjectSession, updateProject, validProjectArea } from '../lib/projects'
import type { Candidate, ProjectInput, ProjectSession, ProjectStatus, Region } from '../lib/projects'
import { emptyRegion, getRegions, regionLabel } from '../lib/regions'
import type { RegionCatalog } from '../lib/regions'
const route=useRoute(),router=useRouter(),id=typeof route.params.id==='string'?route.params.id:'',editing=!!id,back=directoryReturn(route.query.from)
const session=ref<ProjectSession|null>(null),catalog=ref<RegionCatalog|null>(null),region=ref<Region>(emptyRegion()),originalRegion=ref<Region|null>(null)
const loading=ref(false),saving=ref(false),error=ref<ApiError|null>(null),version=ref(0),replaceRegion=ref(!editing)
const empty=()=>({name:'',code:'',detailAddress:'',projectDate:'',clientOrg:'',contactName:'',contactPhone:'',areaSquareMeters:'',projectType:'',note:''})
const form=ref(empty()),status=ref<ProjectStatus>('PREPARING'),managerId=ref(''),managerQuery=ref(''),candidates=ref<Candidate[]>([]),managerPage=ref(1),managerTotal=ref(0),searching=ref(false)
const draftScope='project-new:'+id,draftKeys=['name','code','detailAddress','projectDate','clientOrg','contactName','contactPhone','areaSquareMeters','projectType','note'] as const
const draft=ref<{fields:Record<string,string>;savedAt:number}|null>(null),draftCheckedFor=ref('')
let alive=true,sequence=0
const returnTo=computed(()=>editing?{path:'/projects/'+encodeURIComponent(id),query:{from:back}}:back)
function clear(){session.value=null;form.value=empty();region.value=emptyRegion();originalRegion.value=null;catalog.value=null;managerId.value='';candidates.value=[];version.value=0}
function failed(failure:unknown){error.value=asApiError(failure);if([401,403,409].includes(error.value.status||0))clear()}
async function searchManagers(page=1){
  const current=++sequence;searching.value=true;candidates.value=[];managerId.value='';managerPage.value=page
  try{const data=await getManagerCandidates(managerQuery.value,page);if(alive&&current===sequence){candidates.value=data.items;managerTotal.value=data.total}}
  catch(failure){if(alive&&current===sequence)failed(failure)}finally{if(alive&&current===sequence)searching.value=false}
}
async function load(){
  if(saving.value)return
  loading.value=true;error.value=null;clear()
  try{
    const actor=await requireProjectSession()
    if(!canCreateProject(actor))throw new ApiError('PROJECT_EDIT_FORBIDDEN','项目新增仅管理员开放，基础资料编辑仅超级管理员开放。',undefined,403)
    const target=editing?await getProject(id):null
    if(target&&!target.capabilities.editBase)throw new ApiError('PROJECT_EDIT_FORBIDDEN','项目基础资料仅超级管理员可编辑。',undefined,403)
    const data=await getRegions();if(!alive)return
    session.value=actor;catalog.value=data;replaceRegion.value=!editing
    if(target){version.value=target.version;originalRegion.value=target.region;region.value={...target.region};form.value={name:target.name,code:target.code,detailAddress:target.detailAddress,projectDate:target.projectDate,clientOrg:target.clientOrg||'',contactName:target.contactName||'',contactPhone:target.contactPhone||'',areaSquareMeters:target.areaSquareMeters||'',projectType:target.projectType||'',note:target.note||''}}
    else{region.value=emptyRegion(data.dataVersion);await searchManagers()}
  }catch(failure){if(alive)failed(failure)}finally{if(alive)loading.value=false}
}
function resetRegion(){replaceRegion.value=true;region.value=emptyRegion(catalog.value?.dataVersion||'')}
watch(session,value=>{const user=value?.userId;if(!user||editing||draftCheckedFor.value===user)return;draftCheckedFor.value=user;draft.value=peekFormDraft(user,draftScope,draftKeys)})
watch(form,value=>{const user=session.value?.userId;if(user&&!editing&&!draft.value)saveFormDraft(user,draftScope,value,draftKeys)},{deep:true})
function restoreDraft(){if(!draft.value)return;form.value={...empty(),...draft.value.fields};draft.value=null}
function discardDraft(){const user=session.value?.userId;if(user)clearFormDraft(user,draftScope);draft.value=null}
async function submit(){
  if(!session.value||!catalog.value||saving.value||loading.value)return
  saving.value=true;error.value=null
  try{
    const actor=await requireProjectSession()
    if(actor.userId!==session.value.userId)throw new ApiError('IDENTITY_CHANGED','登录身份已变化，请重新获取。',undefined,401)
    if(!canCreateProject(actor)||(editing&&actor.role!=='SUPER_ADMIN'))throw new ApiError('PROJECT_EDIT_FORBIDDEN','当前身份不能保存该项目。',undefined,403)
    const input:ProjectInput={...Object.fromEntries(Object.entries(form.value).map(([key,value])=>[key,value.trim()])),region:region.value} as ProjectInput
    if(!input.name||!input.detailAddress||!input.projectDate||((!editing||replaceRegion.value)&&!region.value.provinceCode))throw new ApiError('FORM_REQUIRED','请补全项目名称、日期、地区和详细地址。')
    if(!validProjectArea(input.areaSquareMeters||''))throw new ApiError('AREA_INVALID','建筑面积须为非负数，整数最多12位，小数最多2位。')
    if(!editing&&!managerId.value)throw new ApiError('MANAGER_REQUIRED','请选择已启用且完成真实身份绑定的项目经理。')
    const data=editing?await updateProject(id,projectEditPayload(input,replaceRegion.value),version.value,actor):await createProject({...input,status:status.value,managerId:managerId.value},actor)
    if(!editing)clearFormDraft(actor.userId,draftScope)
    if(alive)await router.replace({path:'/projects/'+encodeURIComponent(data.id),query:{from:back}})
  }catch(failure){if(alive)failed(failure)}finally{if(alive)saving.value=false}
}
onMounted(load);onBeforeUnmount(()=>{alive=false;sequence++;clear()})
</script>
<template><div class="page-heading"><RouterLink :to="returnTo">{{ editing?'返回项目首页':'返回项目目录' }}</RouterLink><h1 class="personnel-title">{{ editing?'编辑项目资料':'新增项目' }}</h1><p>{{ editing?'仅超级管理员可修改基础资料，经理和状态使用独立入口。':'创建后直接进入项目首页。项目经理必须为已启用且真实绑定的项目经理。' }}</p></div>
<ErrorNotice v-if="error" :error="error" :retry="!saving&&!loading?load:undefined" /><RouterLink v-if="error?.status===401" to="/p0">前往登录</RouterLink><p v-if="error?.status===409" class="notice notice--warning">项目或地区版本已变化，旧表单已清除，请重新获取后核对。</p><div v-if="loading" class="loading-state"><van-loading>正在准备项目表单</van-loading></div>
<form v-if="session&&catalog" class="panel" @submit.prevent="submit"><FormDraftPrompt v-if="draft" :saved-at="draft.savedAt" @restore="restoreDraft" @discard="discardDraft" /><fieldset class="project-fieldset" :disabled="saving"><legend>基础资料</legend><div class="project-form-grid">
<label>项目名称<input v-model="form.name" class="personnel-input" required maxlength="100" /></label><label>项目编号<input v-model="form.code" class="personnel-input" maxlength="40" placeholder="留空由系统生成" /></label>
<label>项目日期<input v-model="form.projectDate" class="personnel-input" type="date" min="1000-01-01" max="9999-12-31" required /></label><label>项目类型<input v-model="form.projectType" class="personnel-input" maxlength="80" placeholder="按实际填写" /></label><label>甲方单位<input v-model="form.clientOrg" class="personnel-input" maxlength="100" /></label><label>项目面积（平方米）<input v-model="form.areaSquareMeters" class="personnel-input" inputmode="decimal" maxlength="15" :pattern="projectAreaPattern" title="非负数，整数最多12位，小数最多2位" placeholder="可不填，最多两位小数" /></label>
<label>甲方联系人<input v-model="form.contactName" class="personnel-input" maxlength="80" autocomplete="off" /></label><label>甲方联系电话<input v-model="form.contactPhone" class="personnel-input" type="tel" maxlength="40" autocomplete="off" /></label></div><p class="muted">联系人及电话仅超级管理员、管理员和当前项目经理可见。</p></fieldset>
<section v-if="editing&&!replaceRegion" class="project-existing-region"><h2>保留原地区快照</h2><p v-if="originalRegion">{{ regionLabel(originalRegion) }}</p><p v-if="originalRegion?.manualCity || originalRegion?.manualDistrict" class="muted">含人工补录地区，保留原始填写标识。</p><p class="muted">数据版本：{{ originalRegion?.dataVersion }}。不修改地区时保留原快照，不自动替换历史编码。</p><van-button plain size="small" :disabled="saving" @click="resetRegion">重新选择地区</van-button></section>
<ProjectRegionFields v-else v-model="region" :catalog="catalog" :disabled="saving" /><p class="muted project-coverage">{{ catalog.coverage }}</p>
<label class="project-block-label">详细地址<textarea v-model="form.detailAddress" class="personnel-input" rows="2" required maxlength="300" :disabled="saving" /></label><label class="project-block-label">项目备注<textarea v-model="form.note" class="personnel-input" rows="4" maxlength="500" :disabled="saving" /></label>
<fieldset v-if="!editing" class="project-fieldset" :disabled="saving"><legend>初始状态与负责人</legend><label>项目状态<select v-model="status" class="personnel-input"><option v-for="(name,key) in projectStatuses" :key="key" :value="key">{{ name }}</option></select></label><div class="project-inline-form"><label>搜索项目经理<input v-model="managerQuery" class="personnel-input" type="search" maxlength="100" :disabled="searching" /></label><van-button plain :disabled="searching" @click="searchManagers(1)">搜索</van-button></div><div v-if="searching" class="loading-state"><van-loading>正在读取经理候选</van-loading></div><ul v-else-if="candidates.length" class="project-choice-list"><li v-for="person in candidates" :key="person.id"><label><input v-model="managerId" type="radio" :value="person.id" required />{{ person.displayName }}</label></li></ul><p v-else class="empty-state">暂无匹配的启用且已绑定项目经理，请先完善人员资料。</p><nav v-if="managerTotal>20" class="personnel-pagination"><van-button size="small" plain :disabled="managerPage<=1||searching" @click="searchManagers(managerPage-1)">上一页</van-button><span>第 {{ managerPage }} 页</span><van-button size="small" plain :disabled="managerPage*20>=managerTotal||searching" @click="searchManagers(managerPage+1)">下一页</van-button></nav></fieldset>
<div class="personnel-actions"><van-button type="primary" native-type="submit" :disabled="saving||searching" :loading="saving">{{ editing?'保存项目资料':'创建并进入项目' }}</van-button><van-button plain :disabled="saving" :to="returnTo">取消</van-button></div></form></template>
