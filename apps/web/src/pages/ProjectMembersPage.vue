<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Button as VanButton, Loading as VanLoading, showConfirmDialog } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import ProjectInviteCredentials from '../components/ProjectInviteCredentials.vue'
import { addProjectMembers, createExternalMember, directoryReturn, getMemberCandidates, getProjectInvites, issueProjectInvite, projectInviteProviders, projectMemberLimit, removeProjectMember, revokeProjectInvite } from '../lib/projects'
import type { Candidate, ExternalInput, ProjectMember } from '../lib/projects'
import type { Provider } from '../lib/api'
import { providerLabels, roleLabels } from '../lib/personnel'
import { useProjectWorkspace } from '../lib/useProjects'
const route=useRoute(),id=String(route.params.id),back=directoryReturn(route.query.from)
const model=useProjectWorkspace(id,true),{session,project,members,issuedInvite,invites,loading,saving,error,load,mutate,clearCredentials,dispose}=model
const candidates=ref<Candidate[]>([]),query=ref(''),page=ref(1),total=ref(0),searching=ref(false),selected=ref<Record<string,Candidate>>({}),notice=ref('')
const inviteTarget=ref(''),inviteSource=ref<Provider|''>(''),inviteMinutes=ref(60),inviteLoading=ref(false)
const blankExternal=():ExternalInput=>({displayName:'',phone:'',role:'CUSTOMER',preferredProvider:'wechat',expiresInMinutes:60})
const external=ref<ExternalInput>(blankExternal()),externalOpen=ref(false)
const selectedCount=computed(()=>Object.keys(selected.value).length)
const target=computed(()=>members.value.find(member=>member.id===inviteTarget.value))
const availableSources=computed(()=>target.value?projectInviteProviders(target.value):[])
const inviteStates:Record<string,string>={PENDING:'待使用',ACTIVE:'有效',REVOKED:'已撤销',CONSUMED:'已使用',EXPIRED:'已过期',LOCKED:'已锁定'}
let alive=true,sequence=0,inviteSequence=0
watch(project,value=>{if(!value){sequence++;inviteSequence++;candidates.value=[];selected.value={};inviteTarget.value='';external.value=blankExternal();notice.value=''}})
function choose(person:Candidate,event:Event){
  const input=event.target as HTMLInputElement
  if(input.checked){if(selectedCount.value>=projectMemberLimit){input.checked=false;notice.value='每次最多添加100名成员。';return}selected.value={...selected.value,[person.id]:person}}
  else{const values={...selected.value};delete values[person.id];selected.value=values}
}
async function search(next=1){
  if(!project.value?.capabilities.manageMembers)return
  const current=++sequence;searching.value=true;candidates.value=[];page.value=next
  try{const data=await getMemberCandidates(id,query.value,next);if(alive&&current===sequence){candidates.value=data.items;total.value=data.total}}
  catch(failure){if(alive&&current===sequence)model.failed(failure)}finally{if(alive&&current===sequence)searching.value=false}
}
async function start(){await load();if(project.value?.capabilities.manageMembers)await search()}
async function confirm(title:string,message:string){try{await showConfirmDialog({title,message});return true}catch{return false}}
async function add(){
  const ids=Object.keys(selected.value);if(!ids.length||!await confirm('确认添加项目成员','将所选 '+ids.length+' 人加入当前项目授权范围。'))return
  notice.value=''
  const ok=await mutate('manageMembers',async(value,actor)=>{const data=await addProjectMembers(id,ids,value.version,actor);members.value=data.items;value.version=data.version;selected.value={};candidates.value=[]})
  if(ok){notice.value='项目成员已添加。';await search(page.value)}
}
async function remove(person:ProjectMember){
  if(person.currentManager||!await confirm('确认移除项目成员','移除“'+person.displayName+'”后不再授予本项目成员权限，历史记录保留。'))return
  notice.value=''
  if(await mutate('manageMembers',async(value,actor)=>{const data=await removeProjectMember(id,person.id,value.version,actor);members.value=data.items;value.version=data.version;if(inviteTarget.value===person.id)closeInvites()})){notice.value='成员已从项目移除。';await search(page.value)}
}
function closeInvites(){inviteSequence++;inviteTarget.value='';invites.value=[];inviteSource.value='';clearCredentials()}
async function openInvites(person:ProjectMember){
  if(!projectInviteProviders(person).length){closeInvites();notice.value='已绑定或不符合首次绑定条件的成员，请由人员管理员在人员管理中核验处理。';return}
  closeInvites();inviteTarget.value=person.id;inviteSource.value=person.bound?'':person.preferredProvider||''
  const current=++inviteSequence;inviteLoading.value=true
  try{const data=await getProjectInvites(id,person.id);if(alive&&current===inviteSequence)invites.value=data}
  catch(failure){if(alive&&current===inviteSequence)model.failed(failure)}finally{if(alive&&current===inviteSequence)inviteLoading.value=false}
}
async function issue(){
  if(!target.value||!inviteSource.value||!availableSources.value.includes(inviteSource.value)){clearCredentials();notice.value='该成员不能通过项目入口追加身份来源，请由人员管理员核验。';return}
  notice.value=''
  const targetId=target.value.id,source=inviteSource.value
  if(await mutate('manageMembers',async(value,actor)=>{const issued=await issueProjectInvite(id,targetId,source,inviteMinutes.value,value.version,actor);issuedInvite.value=issued;invites.value=await getProjectInvites(id,targetId)}))notice.value='邀请已签发，请分别交付链接与核验码。'
}
async function revoke(inviteId:string){
  if(!await confirm('确认撤销邀请','该邀请将立即失效，不解除已绑定身份。'))return
  await mutate('manageMembers',async(value,actor)=>{await revokeProjectInvite(id,inviteId,value.version,actor);invites.value=[];if(inviteTarget.value)invites.value=await getProjectInvites(id,inviteTarget.value)})
}
async function createExternal(){
  notice.value=''
  if(!await confirm('确认新增外部成员','将创建普通人员档案、加入本项目并签发一次身份邀请，不授予管理角色。'))return
  if(await mutate('manageMembers',async(value,actor)=>{const result=await createExternalMember(id,{...external.value,displayName:external.value.displayName.trim(),phone:external.value.phone?.trim()},value.version,actor);members.value=[...members.value,result.member];value.version=result.version;closeInvites();issuedInvite.value=result.invitation;external.value=blankExternal();externalOpen.value=false}))notice.value='外部人员档案和项目授权已创建，邀请尚待本人真实绑定。'
}
onMounted(start);onBeforeUnmount(()=>{alive=false;sequence++;inviteSequence++;selected.value={};external.value=blankExternal();dispose()})
</script>
<template><div class="page-heading"><RouterLink :to="{path:'/projects/'+id,query:{from:back}}">返回项目首页</RouterLink><h1 class="personnel-title">项目成员</h1><p v-if="project">{{ project.name }} · 成员关系只表示项目授权，不授予额外全局角色。</p></div>
<ErrorNotice v-if="error" :error="error" :retry="!saving&&!loading?start:undefined" /><RouterLink v-if="error?.status===401" to="/p0">前往登录</RouterLink><p v-if="error?.status===409" class="notice notice--warning">项目版本或成员状态已变化，旧资料与邀请明文已清除，请重新获取。</p><p v-if="notice" class="notice notice--success" role="status">{{ notice }}</p><div v-if="loading" class="loading-state"><van-loading>正在读取项目成员</van-loading></div>
<template v-if="session&&project">
<section class="panel"><h2>已授权成员</h2><ul v-if="members.length" class="project-members"><li v-for="person in members" :key="person.id"><div><strong>{{ person.displayName }}</strong><p class="muted">{{ roleLabels[person.role] }} · {{ person.status==='ACTIVE'?'正常':'已停用' }} · {{ person.bound?'已绑定':'待绑定' }}<span v-if="person.currentManager"> · 当前项目经理</span></p><p v-if="project.capabilities.manageMembers&&person.bound&&['DESIGNER','WORKER','CUSTOMER'].includes(person.role)" class="muted">已绑定成员新增身份来源须由人员管理员在人员管理中核验处理。</p></div><div v-if="project.capabilities.manageMembers" class="project-member-actions"><van-button v-if="projectInviteProviders(person).length" size="small" plain :disabled="saving" @click="openInvites(person)">首次绑定邀请</van-button><van-button v-if="!person.currentManager" size="small" plain :disabled="saving" @click="remove(person)">移除</van-button></div></li></ul><p v-else class="empty-state">暂无项目成员，项目经理按当前负责人单独授权。</p></section>
<ProjectInviteCredentials v-if="issuedInvite" :value="issuedInvite" @close="clearCredentials" />
<template v-if="project.capabilities.manageMembers">
<section class="panel"><h2>搜索并添加成员</h2><p>仅列出启用的设计师、工程队 / 工人与客户；未绑定人员可以先加入，绑定后才能访问业务。每次最多添加100人，切换搜索页保留已选人员。</p><form class="project-inline-form" @submit.prevent="search(1)"><label>成员姓名<input v-model="query" type="search" maxlength="100" class="personnel-input" :disabled="saving||searching" /></label><van-button native-type="submit" plain :disabled="saving||searching">搜索</van-button></form><div v-if="searching" class="loading-state"><van-loading>正在查询可添加成员</van-loading></div><ul v-else-if="candidates.length" class="project-choice-list"><li v-for="person in candidates" :key="person.id"><label><input type="checkbox" :checked="!!selected[person.id]" :disabled="saving||(!selected[person.id]&&selectedCount>=projectMemberLimit)" @change="choose(person,$event)" /><span>{{ person.displayName }}<small>{{ roleLabels[person.role] }} · {{ person.bound?'已绑定':'待绑定' }}</small></span></label></li></ul><p v-else-if="!error" class="empty-state">没有匹配的可添加成员。</p><nav v-if="total>20" class="personnel-pagination"><van-button size="small" plain :disabled="page<=1||searching||saving" @click="search(page-1)">上一页</van-button><span>第 {{ page }} 页</span><van-button size="small" plain :disabled="page*20>=total||searching||saving" @click="search(page+1)">下一页</van-button></nav><div v-if="Object.keys(selected).length" class="project-selected"><span v-for="person in selected" :key="person.id">{{ person.displayName }}<button type="button" :disabled="saving" :aria-label="'取消选择'+person.displayName" @click="delete selected[person.id]">×</button></span></div><div class="personnel-actions"><van-button type="primary" :disabled="saving||!Object.keys(selected).length" :loading="saving" @click="add">添加所选 {{ Object.keys(selected).length }} 人</van-button><van-button plain :disabled="saving" @click="externalOpen=!externalOpen;clearCredentials()">{{ externalOpen?'收起外部人员表单':'新增外部人员并邀请' }}</van-button></div></section>
<form v-if="externalOpen" class="panel" @submit.prevent="createExternal"><h2>新增外部项目成员</h2><p>仅创建本项目普通成员，不调用全局人员管理接口。</p><fieldset class="project-fieldset" :disabled="saving"><div class="project-form-grid"><label>姓名<input v-model="external.displayName" class="personnel-input" maxlength="50" required /></label><label>电话（可选）<input v-model="external.phone" class="personnel-input" type="tel" maxlength="32" autocomplete="off" /></label><label>单一全局角色<select v-model="external.role" class="personnel-input"><option value="DESIGNER">设计师</option><option value="WORKER">工程队 / 工人</option><option value="CUSTOMER">客户</option></select></label><label>真实绑定来源<select v-model="external.preferredProvider" class="personnel-input"><option value="wechat">微信</option><option value="wecom">企业微信</option></select></label><label>邀请有效期<select v-model="external.expiresInMinutes" class="personnel-input"><option :value="5">5 分钟</option><option :value="60">1 小时</option><option :value="1440">24 小时</option></select></label></div></fieldset><van-button type="primary" native-type="submit" :loading="saving" :disabled="saving||!external.displayName.trim()">创建成员并签发邀请</van-button></form>
<section v-if="target" class="panel"><div class="panel-heading"><h2>{{ target.displayName }}的身份邀请</h2><van-button size="small" plain :disabled="saving" @click="closeInvites">关闭</van-button></div><form v-if="availableSources.length" class="project-inline-form" @submit.prevent="issue"><label>绑定来源<select v-model="inviteSource" class="personnel-input" :disabled="saving"><option value="">请选择来源</option><option v-for="source in availableSources" :key="source" :value="source">{{ providerLabels[source] }}</option></select></label><label>有效期<select v-model="inviteMinutes" class="personnel-input" :disabled="saving"><option :value="5">5 分钟</option><option :value="60">1 小时</option><option :value="1440">24 小时</option></select></label><van-button native-type="submit" plain :disabled="saving||!inviteSource">签发邀请</van-button></form><p v-else class="muted">该成员不能从项目入口追加身份来源，或尚未明确首次绑定来源；请由人员管理员在人员管理中核验处理。</p><div v-if="inviteLoading" class="loading-state"><van-loading>正在读取邀请摘要</van-loading></div><ul v-else-if="invites.length" class="personnel-invites"><li v-for="invite in invites" :key="invite.id"><div><strong>{{ providerLabels[invite.provider] }} · {{ inviteStates[invite.status]||'状态待确认' }}</strong><p class="muted">有效至 {{ new Date(invite.expiresAt).toLocaleString('zh-CN') }}</p></div><van-button v-if="['ACTIVE','PENDING'].includes(invite.status)" size="small" plain :disabled="saving" @click="revoke(invite.id)">撤销</van-button></li></ul><p v-else-if="!error" class="empty-state">暂无邀请摘要。</p></section>
</template></template></template>
