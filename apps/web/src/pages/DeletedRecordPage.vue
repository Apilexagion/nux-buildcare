<script setup lang="ts">
import { onBeforeUnmount,onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import SnapshotView from '../components/SnapshotView.vue'
import { useBusinessResource } from '../lib/business'
import { requireBusinessSession } from '../lib/aftersales'
import { getDeleted } from '../lib/superData'
const route=useRoute(),back=typeof route.query.returnTo==='string'&&/^\/admin\/deleted-records(?:\?|$)/.test(route.query.returnTo)&&!/[#\\]/.test(route.query.returnTo)?route.query.returnTo:'/admin/deleted-records'
const {session,data,loading,error,load,dispose}=useBusinessResource(()=>getDeleted(String(route.params.id)),()=>requireBusinessSession('super'));onMounted(load);onBeforeUnmount(dispose)
</script>
<template><div class="page-heading"><RouterLink :to="back">返回删除留档列表</RouterLink><h1>逻辑删除只读留档</h1><p>仅超级管理员可读。保留删除时内容、操作者、理由、请求编号及关联影响，不提供恢复或永久擦除操作。</p></div><ErrorNotice v-if="error" :error="error" :retry="!loading?load:undefined" /><div v-if="loading" class="loading-state"><van-loading>正在读取完整留档</van-loading></div><section v-if="session&&data" class="panel"><p class="notice notice--warning">本页是数据库逻辑留档，不代表照片已经通过NAS备份校验；结果未知或已发出的通知不保证召回。</p><SnapshotView :value="data" /></section></template>
