<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button as VanButton, Loading as VanLoading, showConfirmDialog } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { ApiError } from '../lib/api'
import { directoryReturn, getManagerCandidates, transferProject } from '../lib/projects'
import type { Candidate } from '../lib/projects'
import { useProjectWorkspace } from '../lib/useProjects'
const route=useRoute(),router=useRouter(), id=String(route.params.id), back=directoryReturn(route.query.from)
const model=useProjectWorkspace(id), { session,project,loading,saving,error,load,mutate,dispose }=model
const candidates=ref<Candidate[]>([]),query=ref(''),page=ref(1),total=ref(0),searching=ref(false),selected=ref(''),reason=ref('')
let sequence=0
watch(project,value=>{if(!value){sequence++;candidates.value=[];selected.value='';reason.value=''}})
async function search(next=1) {
  if (!project.value?.capabilities.transferManager) return
  const current=++sequence; searching.value=true; candidates.value=[]; selected.value=''; page.value=next
  try { const data=await getManagerCandidates(query.value,next); if(current===sequence){candidates.value=data.items.filter(item=>item.id!==project.value?.managerId);total.value=data.total} }
  catch(failure){if(current===sequence)model.failed(failure)} finally{if(current===sequence)searching.value=false}
}
async function start(){ await load(); if(project.value && !project.value.capabilities.transferManager){model.failed(new ApiError('TRANSFER_FORBIDDEN','当前身份不能交接经理。',undefined,403));return} await search() }
async function submit(){
  const manager=candidates.value.find(item=>item.id===selected.value)
  if(!manager||!reason.value.trim()||saving.value)return
  try{await showConfirmDialog({title:'确认项目经理交接',message:'新经理：'+manager.displayName+'。本阶段仅交接当前经理与项目访问权限；整改、售后及待办尚未接通，不能视为未完成事项已交接。'})}catch{return}
  if(await mutate('transferManager',(value,actor)=>transferProject(value,manager.id,reason.value.trim(),actor)))await router.replace({path:'/projects/'+encodeURIComponent(id),query:{from:back}})
}
onMounted(start);onBeforeUnmount(()=>{sequence++;dispose()})
</script>
<template><div class="page-heading"><RouterLink :to="{path:'/projects/'+id,query:{from:back}}">返回项目首页</RouterLink><h1 class="personnel-title">项目经理交接</h1><p v-if="project">当前经理：{{ project.managerName }}</p></div><ErrorNotice v-if="error" :error="error" :retry="!saving ? start : undefined" /><div v-if="loading" class="loading-state"><van-loading>正在核对项目权限</van-loading></div>
<form v-if="session && project?.capabilities.transferManager" class="panel" @submit.prevent="submit"><h2>选择接任经理</h2><p>仅可选启用且完成真实身份绑定的项目经理。</p><div class="project-inline-form"><label>搜索经理<input v-model="query" type="search" maxlength="100" class="personnel-input" :disabled="saving || searching" /></label><van-button plain :disabled="saving || searching" @click="search(1)">搜索</van-button></div><div v-if="searching" class="loading-state"><van-loading>正在读取经理候选</van-loading></div><ul v-else-if="candidates.length" class="project-choice-list"><li v-for="person in candidates" :key="person.id"><label><input v-model="selected" type="radio" :value="person.id" :disabled="saving" />{{ person.displayName }}</label></li></ul><p v-else-if="!error" class="empty-state">暂无匹配的其他有效项目经理。</p><nav v-if="total>20" class="personnel-pagination"><van-button size="small" plain :disabled="page<=1 || searching" @click="search(page-1)">上一页</van-button><span>第 {{ page }} 页</span><van-button size="small" plain :disabled="page*20>=total || searching" @click="search(page+1)">下一页</van-button></nav><label class="project-block-label">交接原因<textarea v-model="reason" class="personnel-input" rows="3" maxlength="500" required :disabled="saving" /></label><p class="notice notice--warning">整改、售后与待办模块尚未接通。本次只更新经理和项目访问权限，不代表历史操作者或尚未实现的业务事项已迁移。</p><van-button type="primary" native-type="submit" :disabled="saving || !selected || !reason.trim()" :loading="saving">确认交接</van-button></form></template>
