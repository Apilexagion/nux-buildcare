<script setup lang="ts">
import { onBeforeUnmount, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { canCreateProject, projectFilters, projectStatuses } from '../lib/projects'
import { useProjectList } from '../lib/useProjects'
const route = useRoute(), router = useRouter()
const { session, items, filters, total, loading, error, load, dispose } = useProjectList(projectFilters(route.query))
async function navigate(page = 1) {
  filters.value.page = page
  const query = { q: filters.value.q.trim() || undefined, status: filters.value.status || undefined, page: String(page), pageSize: String(filters.value.pageSize) }
  const next = router.resolve({ path: '/projects', query })
  if (next.fullPath === route.fullPath) await load()
  else await router.push(next.fullPath)
}
watch(() => route.query, () => { filters.value = projectFilters(route.query); void load() })
onMounted(load); onBeforeUnmount(dispose)
</script>
<template>
  <div class="page-heading personnel-heading"><div><span class="eyebrow">项目工作台</span><h1>项目目录</h1><p>按项目授权查看；项目经理身份仅开放当前负责的项目。</p></div><van-button v-if="canCreateProject(session)" type="primary" :to="{path:'/projects/new',query:{from:route.fullPath}}">新增项目</van-button></div>
  <ErrorNotice v-if="error" :error="error" :retry="!loading ? load : undefined" /><RouterLink v-if="error?.status === 401" to="/p0">前往登录</RouterLink>
  <section v-if="session" class="panel"><form class="project-filters" @submit.prevent="navigate(1)"><label>搜索项目<input v-model="filters.q" type="search" maxlength="100" placeholder="项目名称或编号" class="personnel-input" :disabled="loading" /></label><label>项目状态<select v-model="filters.status" class="personnel-input" :disabled="loading"><option value="">全部状态</option><option v-for="(name,key) in projectStatuses" :key="key" :value="key">{{ name }}</option></select></label><van-button native-type="submit" plain :disabled="loading">查询</van-button></form>
    <p class="muted personnel-total" aria-live="polite">共 {{ total }} 个授权项目</p>
    <ul v-if="items.length" class="project-cards"><li v-for="item in items" :key="item.id"><RouterLink :to="{path:'/projects/'+encodeURIComponent(item.id),query:{from:route.fullPath}}" class="project-card-link"><div class="panel-heading"><h2>{{ item.name }}</h2><span class="status-badge">{{ projectStatuses[item.status] }}</span></div><p class="project-code">{{ item.code }}</p><p>项目经理：{{ item.managerName }}</p><p v-if="item.projectType" class="muted">{{ item.projectType }}</p><span class="project-card-enter">进入项目 <span aria-hidden="true">→</span></span></RouterLink></li></ul>
    <div v-else-if="!loading && !error" class="empty-state"><h2>{{ filters.q || filters.status ? '没有匹配的项目' : '暂无授权项目' }}</h2><p>{{ filters.q || filters.status ? '请调整搜索或状态筛选。' : '项目建立并获得授权后将在这里显示。' }}</p></div>
    <nav v-if="total > filters.pageSize" class="personnel-pagination" aria-label="项目分页"><van-button size="small" plain :disabled="loading || filters.page <= 1" @click="navigate(filters.page-1)">上一页</van-button><span>第 {{ filters.page }} / {{ Math.max(1,Math.ceil(total/filters.pageSize)) }} 页</span><van-button size="small" plain :disabled="loading || filters.page*filters.pageSize >= total" @click="navigate(filters.page+1)">下一页</van-button></nav>
  </section><div v-if="loading" class="loading-state" role="status"><van-loading>正在读取项目目录</van-loading></div>
</template>
