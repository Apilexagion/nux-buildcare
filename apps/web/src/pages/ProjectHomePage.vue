<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Button as VanButton, Loading as VanLoading, showConfirmDialog } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { directoryReturn, projectStatuses, setProjectStatus } from '../lib/projects'
import type { ProjectStatus } from '../lib/projects'
import { regionLabel } from '../lib/regions'
import { useProjectWorkspace } from '../lib/useProjects'
const route = useRoute(), id = String(route.params.id), back = directoryReturn(route.query.from)
const { session, project, loading, saving, error, load, mutate, dispose } = useProjectWorkspace(id)
const status = ref<ProjectStatus>('PREPARING'), notice = ref('')
watch(project, value => { status.value = value?.status || 'PREPARING'; if (!value) notice.value = '' })
const child = (section: string) => ({ path: '/projects/' + encodeURIComponent(id) + '/' + section, query: { from: back } })
async function changeStatus() {
  if (!project.value || status.value === project.value.status || saving.value) return
  try { await showConfirmDialog({ title: '确认变更项目状态', message: '将“' + project.value.name + '”变更为' + projectStatuses[status.value] + '。目录和项目首页会同步显示。' }) } catch { return }
  notice.value = ''
  if (await mutate('changeStatus', (value, actor) => setProjectStatus(value,status.value,actor))) notice.value = '项目状态已更新。'
}
onMounted(load); onBeforeUnmount(dispose)
</script>
<template>
  <div class="page-heading"><RouterLink :to="back">返回项目目录</RouterLink><span class="eyebrow project-eyebrow">项目首页</span><h1>{{ project?.name || '项目工作台' }}</h1><p v-if="project">{{ project.code }} · {{ projectStatuses[project.status] }}</p></div>
  <ErrorNotice v-if="error" :error="error" :retry="!saving && !loading ? load : undefined" /><RouterLink v-if="error?.status === 401" to="/p0">前往登录</RouterLink><p v-if="error?.status === 409" class="notice notice--warning">项目或权限已发生变化，旧资料已清除，请重新获取。</p>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在读取项目</van-loading></div><p v-if="notice" class="notice notice--success" role="status">{{ notice }}</p>
  <template v-if="session && project">
    <section class="panel"><div class="panel-heading"><h2>项目资料</h2><RouterLink v-if="project.capabilities.editBase" :to="child('edit')">编辑资料</RouterLink></div><dl class="description-list project-descriptions"><div><dt>项目经理</dt><dd>{{ project.managerName }}</dd></div><div><dt>所在地区</dt><dd>{{ regionLabel(project.region) }}</dd></div><div><dt>详细地址</dt><dd>{{ project.detailAddress }}</dd></div><div><dt>项目日期</dt><dd>{{ project.projectDate }}</dd></div><div v-if="project.clientOrg"><dt>甲方单位</dt><dd>{{ project.clientOrg }}</dd></div><template v-if="project.capabilities.viewContacts"><div><dt>甲方联系人</dt><dd>{{ project.contactName || '未填写' }}</dd></div><div><dt>联系电话</dt><dd>{{ project.contactPhone || '未填写' }}</dd></div></template><div v-if="project.areaSquareMeters !== undefined"><dt>面积</dt><dd>{{ project.areaSquareMeters }} 平方米</dd></div><div v-if="project.projectType"><dt>项目类型</dt><dd>{{ project.projectType }}</dd></div><div v-if="project.note"><dt>备注</dt><dd class="project-prewrap">{{ project.note }}</dd></div></dl><div class="personnel-actions"><van-button plain :to="child('members')">{{ project.capabilities.manageMembers ? '管理项目成员' : '查看项目成员' }}</van-button><van-button v-if="project.capabilities.transferManager" plain :to="child('transfer')">经理交接</van-button></div></section>
    <form v-if="project.capabilities.changeStatus" class="panel" @submit.prevent="changeStatus"><h2>项目状态</h2><p>状态变更会同步目录与项目首页，不代表业务验收通过。</p><div class="project-inline-form"><label>当前状态<select v-model="status" class="personnel-input" :disabled="saving"><option v-for="(name,key) in projectStatuses" :key="key" :value="key">{{ name }}</option></select></label><van-button native-type="submit" type="primary" :disabled="saving || status === project.status" :loading="saving">保存状态</van-button></div></form>
    <p v-if="project.region.manualCity || project.region.manualDistrict" class="notice">项目地址含人工补录地区，名称按原始快照显示。</p>
    <section class="panel"><h2>业务统计与工作入口</h2><p>整改、隐蔽工程、售后及待办业务模块尚未接通，当前不提供业务数量、统计钻取或办理入口。</p><div class="project-module-grid"><div v-for="name in ['整改与隐蔽工程','售后维修','待办事项']" :key="name" class="project-module" aria-disabled="true"><h3>{{ name }}</h3><p class="muted">待对应业务模块接通</p></div></div></section>
  </template>
</template>
