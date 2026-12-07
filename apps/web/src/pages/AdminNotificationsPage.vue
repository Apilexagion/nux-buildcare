<script setup lang="ts">
import { computed,onBeforeUnmount,onMounted,ref,watch } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { Button as VanButton,Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { useBusinessResource } from '../lib/business'
import { requireBusinessSession } from '../lib/aftersales'
import { attemptStages,getNotificationView,newNotificationOperationKey,notificationFilters,notificationStatuses,retryNotification } from '../lib/adminNotifications'
import type { NotificationSummary } from '../lib/adminNotifications'

const route=useRoute(),router=useRouter(),filters=ref(notificationFilters(route.query))
const model=useBusinessResource(()=>getNotificationView(filters.value),()=>requireBusinessSession('super'))
const {session,data,loading,saving,error}=model
const reason=ref(''),confirmed=ref(false),operationId=ref(newNotificationOperationKey()),outcome=ref<{id:string;nextAttemptNumber:number;deliveryEnabled:boolean}|null>(null)
const selected=computed<NotificationSummary|null>(()=>data.value?.notifications.items.find(row=>row.id===filters.value.id)||null)
const canRetry=computed(()=>selected.value?.status==='FAILED')
function resetForm(){reason.value='';confirmed.value=false;outcome.value=null;operationId.value=newNotificationOperationKey()}
async function load(){resetForm();await model.load()}
async function navigate(page=1,status=filters.value.status,id=''){const query={page:String(page),status:status||undefined,id:id||undefined};const next=router.resolve({path:'/admin/notifications',query});if(next.fullPath===route.fullPath)await load();else await router.push(next.fullPath)}
async function retry(){if(!selected.value)return;let result:Awaited<ReturnType<typeof retryNotification>>|undefined;const ok=await model.mutate(async(_,actor)=>{result=await retryNotification(selected.value!,{confirm:confirmed.value,reason:reason.value,idempotencyKey:operationId.value},actor);return getNotificationView(filters.value)});if(ok&&result){const queued={id:result.id,nextAttemptNumber:result.nextAttemptNumber,deliveryEnabled:result.deliveryEnabled};resetForm();outcome.value=queued}}
function time(value?:string){if(!value)return '无记录';const date=new Date(value);return Number.isNaN(date.valueOf())?'时间未核实':new Intl.DateTimeFormat('zh-CN',{dateStyle:'medium',timeStyle:'short'}).format(date)}
watch(()=>route.query,()=>{filters.value=notificationFilters(route.query);void load()})
watch(error,value=>{if(value&&[401,403,409].includes(value.status||0))resetForm()})
watch([reason,confirmed],()=>{operationId.value=newNotificationOperationKey()})
onMounted(load);onBeforeUnmount(model.dispose)
</script>

<template>
  <div class="page-heading"><h1>通知队列管理</h1><p>仅超级管理员可查阅本项目通知尝试记录。排队状态不表示已发送或平台已接收。</p><p class="notify-admin-warning">发送调度状态以系统响应为准。UNKNOWN 或发送中的记录结果不确定，禁止盲目重发。</p></div>
  <ErrorNotice v-if="error" :error="error" :retry="!loading&&!saving?load:undefined" />
  <div v-if="loading" class="loading-state"><van-loading>正在核对超管权限并读取通知记录</van-loading></div>
  <section v-if="session&&data" class="panel">
    <form class="project-filters" @submit.prevent="navigate(1)">
      <label>队列状态<select v-model="filters.status" class="personnel-input" :disabled="loading||saving"><option value="">全部状态</option><option v-for="(label,status) in notificationStatuses" :key="status" :value="status">{{ label }}</option></select></label>
      <van-button plain native-type="submit" :disabled="loading||saving">查询</van-button>
    </form>
    <p class="muted">共 {{ data.notifications.total }} 项；不显示收件人或企微身份。</p>
    <ul v-if="data.notifications.items.length" class="business-record-list">
      <li v-for="item in data.notifications.items" :key="item.id">
        <button class="notify-admin-row" type="button" :aria-current="filters.id===item.id?'true':undefined" :disabled="saving" @click="navigate(filters.page,filters.status,item.id)">
          <span class="notify-admin-row-head"><strong>{{ notificationStatuses[item.status] }}</strong><code>{{ item.id }}</code></span>
          <span>尝试 {{ item.attempts }} / {{ item.maxAttempts }} 次 · 创建 {{ time(item.createdAt) }}</span>
          <span v-if="item.nextAttemptAt">计划时间：{{ time(item.nextAttemptAt) }}</span>
          <span v-if="item.lastErrorCode" class="notify-admin-error">安全错误码：{{ item.lastErrorCode }}</span>
        </button>
      </li>
    </ul>
    <div v-else class="empty-state"><h2>暂无通知记录</h2><p>没有队列记录不代表外部发送能力已配置。</p></div>
    <nav v-if="data.notifications.total>20" class="personnel-pagination" aria-label="通知记录分页"><van-button size="small" plain :disabled="filters.page<=1||saving" @click="navigate(filters.page-1)">上一页</van-button><span>第 {{ filters.page }} / {{ Math.max(1,Math.ceil(data.notifications.total/20)) }} 页 · 共 {{ data.notifications.total }} 项</span><van-button size="small" plain :disabled="filters.page*20>=data.notifications.total||saving" @click="navigate(filters.page+1)">下一页</van-button></nav>
  </section>
  <section v-if="session&&data&&filters.id&&data.history" class="panel notify-admin-history">
    <div class="panel-heading"><h2>尝试历史</h2><van-button size="small" plain :disabled="saving" @click="navigate(filters.page,filters.status)">关闭</van-button></div>
    <p class="business-wrap">通知编号：{{ data.history.outboxId }}</p>
    <p class="notify-admin-warning">历史记录只保留尝试阶段与安全错误码，不提供接收人、实际消息或外部身份信息。</p>
    <ol v-if="data.history.items.length" class="notify-admin-attempts"><li v-for="(attempt,index) in data.history.items" :key="attempt.attemptNumber+'-'+attempt.stage+'-'+index"><strong>第 {{ attempt.attemptNumber }} 次 · {{ attemptStages[attempt.stage] }}</strong><time>{{ time(attempt.createdAt) }}</time><span v-if="attempt.errorCode">错误码：{{ attempt.errorCode }}</span><span>平台消息编号：{{ attempt.platformMessageIdPresent?'曾记录（不显示原值）':'未记录' }}</span></li></ol>
    <div v-else class="empty-state"><h3>暂无尝试历史</h3><p>当前记录没有可展示的历史阶段。</p></div>
    <form v-if="canRetry&&selected" class="notify-admin-retry" @submit.prevent="retry"><h3>确定失败记录的受控重排</h3><p>仅服务端仍认定 FAILED 时可提交；人工确认会追加一次审计尝试，不受自动重试次数上限限制。重排仅入队；是否自动调度以系统实际配置/响应为准，不代表已发送。</p><label>操作理由（必填，最多200字）<textarea v-model="reason" class="personnel-input" maxlength="200" rows="3" required :disabled="saving" /></label><label class="notify-admin-confirm"><input v-model="confirmed" type="checkbox" :disabled="saving" />我已查看完整历史，确认这条记录仍为确定失败且可以重排</label><van-button type="primary" native-type="submit" :loading="saving" :disabled="saving||!confirmed||!reason.trim()">确认重排</van-button></form>
    <p v-else-if="selected?.status==='UNKNOWN'||selected?.status==='SENDING'" class="notice notice--error">结果不确定或仍在发送状态。为避免重复发送，不提供重排；请先核查平台侧状态。</p>
    <p v-else-if="selected" class="notice">当前状态不允许人工重排。状态变更以服务端复核为准。</p>
    <p v-if="outcome&&outcome.id===filters.id" class="notice" role="status">已提交重排，待尝试序号 {{ outcome.nextAttemptNumber }}。当前响应明确为已排队，发送调度{{ outcome.deliveryEnabled?'已启用':'已关闭' }}，不代表消息已发送。</p>
  </section>
</template>

<style scoped>
.notify-admin-warning{padding:12px;border:1px solid var(--line);border-radius:6px;background:var(--subtle);overflow-wrap:anywhere}.notify-admin-row{display:grid;gap:8px;width:100%;padding:12px 4px;border:0;text-align:left;background:transparent;color:var(--ink);cursor:pointer;font:inherit;overflow-wrap:anywhere}.notify-admin-row:disabled{cursor:wait}.notify-admin-row[aria-current=true]{border-left:3px solid var(--brand);padding-left:9px}.notify-admin-row-head{display:flex;justify-content:space-between;gap:12px;align-items:flex-start}.notify-admin-row-head code{font-size:12px;color:var(--muted);overflow-wrap:anywhere}.notify-admin-error{color:var(--brand)}.notify-admin-attempts{list-style:none;margin:16px 0;padding:0}.notify-admin-attempts li{display:grid;gap:6px;padding:14px 0;border-top:1px solid var(--line);overflow-wrap:anywhere}.notify-admin-attempts time,.notify-admin-attempts span{color:var(--secondary);font-size:12px}.notify-admin-retry{display:grid;gap:12px;margin-top:20px;padding-top:16px;border-top:1px solid var(--line)}.notify-admin-retry label:not(.notify-admin-confirm){display:grid;gap:8px}.notify-admin-confirm{display:flex;align-items:flex-start;gap:8px}.notify-admin-confirm input{flex-shrink:0;margin-top:4px;accent-color:var(--brand)}
</style>
