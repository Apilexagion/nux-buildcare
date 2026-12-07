<script setup lang="ts">
import { onBeforeUnmount,onMounted } from 'vue'
import ErrorNotice from './ErrorNotice.vue'
import { getStatistics,useBusinessResource } from '../lib/business'
import type { ApiError } from '../lib/api'
const props=defineProps<{projectId:string;from:string}>(),emit=defineEmits<{fatal:[error:ApiError]}>()
const {session,data,loading,error,load,dispose}=useBusinessResource(()=>getStatistics(props.projectId))
async function refresh(){await load();if(error.value&&[401,403,409].includes(error.value.status||0))emit('fatal',error.value)}
const target=(section:string,filter?:string)=>({path:'/projects/'+encodeURIComponent(props.projectId)+'/'+section,query:{from:props.from,...(filter?{filter}:{})}})
onMounted(refresh);onBeforeUnmount(dispose)
</script>
<template><section class="panel"><h2>业务统计与工作入口</h2><p v-if="loading" role="status">正在读取当前授权范围内的业务统计</p><ErrorNotice v-if="error" :error="error" :retry="!loading?refresh:undefined" /><div v-if="session&&data" class="project-module-grid business-stat-grid"><RouterLink :to="target('rectifications','all')" class="project-module"><h3>全部整改</h3><strong>{{ data.rectifications.total }}</strong><p>查看本项目整改列表</p></RouterLink><RouterLink :to="target('rectifications','open')" class="project-module"><h3>未核销整改</h3><strong>{{ data.rectifications.open }}</strong><p>包含待人工审核 {{ data.rectifications.review }} 项</p></RouterLink><RouterLink :to="target('rectifications','review')" class="project-module"><h3>待人工审核</h3><strong>{{ data.rectifications.review }}</strong><p>按当前审核权限办理</p></RouterLink><RouterLink :to="target('rectifications','done')" class="project-module"><h3>已核销整改</h3><strong>{{ data.rectifications.closed }}</strong><p>保留照片与审核历史</p></RouterLink><RouterLink :to="target('hidden-records')" class="project-module"><h3>隐蔽工程照片</h3><strong>{{ data.hidden.photos }}</strong><p>按照片张数统计</p></RouterLink><div class="project-module" aria-disabled="true"><h3>售后维修</h3><p class="muted">尚未接通，不提供数量或办理入口</p></div></div><p v-if="session&&data" class="muted">以上数量来自业务接口；任务可到“我的待办”查看，消息发送结果不由待办状态替代。</p></section></template>
