<script setup lang="ts">
import { onMounted } from 'vue'
import { Button as VanButton, Loading as VanLoading } from 'vant'
import ErrorNotice from '../components/ErrorNotice.vue'
import { providerLabels, roleLabels } from '../lib/personnel'
import { usePersonnelList } from '../lib/usePersonnel'

const { session, users, total, loading, error, filters, load } = usePersonnelList()
async function search() { filters.value.page = 1; await load() }
async function page(offset: number) { filters.value.page += offset; await load() }
onMounted(load)
</script>

<template>
  <div class="page-heading personnel-heading"><div><span class="eyebrow">人员与权限</span><h1>人员管理</h1><p>维护人员档案、身份绑定与账号状态。</p></div><van-button v-if="session" type="primary" to="/admin/users/new" :disabled="loading">新增人员</van-button></div>
  <ErrorNotice v-if="error" :error="error" :retry="!loading ? load : undefined" />
  <section v-if="!loading && !session && error?.status === 401" class="panel"><h2>需要登录</h2><p>完成企业微信或微信身份授权及人员绑定后，再使用人员管理。</p><RouterLink class="text-link" to="/p0">前往登录</RouterLink></section>
  <section v-if="session" class="panel">
    <form class="personnel-filters" @submit.prevent="search">
      <label for="personnel-query">搜索人员<input id="personnel-query" v-model="filters.q" class="personnel-input" type="search" maxlength="100" placeholder="姓名或联系电话" :disabled="loading" /></label>
      <label for="personnel-role">角色<select id="personnel-role" v-model="filters.role" class="personnel-input" :disabled="loading"><option value="">全部角色</option><option v-for="(label, role) in roleLabels" :key="role" :value="role">{{ label }}</option></select></label>
      <label for="personnel-status">账号状态<select id="personnel-status" v-model="filters.status" class="personnel-input" :disabled="loading"><option value="">全部状态</option><option value="ACTIVE">正常</option><option value="DISABLED">停用</option></select></label>
      <van-button native-type="submit" plain :disabled="loading">查询</van-button>
    </form>
    <p class="muted personnel-total" aria-live="polite">共 {{ total }} 人</p>
    <div v-if="users.length" class="personnel-table-scroll"><table class="personnel-table"><caption class="visually-hidden">人员档案查询结果</caption><thead><tr><th scope="col">人员</th><th scope="col">角色</th><th scope="col">身份绑定</th><th scope="col">账号状态</th><th scope="col">操作</th></tr></thead><tbody><tr v-for="person in users" :key="person.id"><td><strong>{{ person.displayName }}</strong><span v-if="person.phone" class="personnel-cell-note">{{ person.phone }}</span></td><td>{{ roleLabels[person.role] }}</td><td>{{ person.bound ? '已绑定' : '待绑定' }}<span class="personnel-cell-note">{{ person.boundProviders.length ? person.boundProviders.map(value => providerLabels[value]).join('、') : person.preferredProvider ? providerLabels[person.preferredProvider] : '来源待明确' }}</span></td><td><span class="status-badge" :class="person.status === 'ACTIVE' ? 'status-badge--local_verified' : 'status-badge--blocked'">{{ person.status === 'ACTIVE' ? '正常' : '停用' }}</span></td><td><RouterLink v-if="session.role === 'SUPER_ADMIN' || person.role !== 'SUPER_ADMIN'" :to="`/admin/users/${person.id}`">查看档案</RouterLink><span v-else class="muted">受保护</span></td></tr></tbody></table></div>
    <div v-else-if="!loading && !error" class="empty-state"><h2>{{ filters.q || filters.role || filters.status ? '未找到匹配人员' : '暂无人员档案' }}</h2><p>{{ filters.q || filters.role || filters.status ? '调整搜索或筛选条件后重试。' : '使用上方新增入口建立人员档案。' }}</p></div>
    <nav v-if="total > filters.pageSize" class="personnel-pagination" aria-label="人员分页"><van-button plain size="small" :disabled="loading || filters.page <= 1" @click="page(-1)">上一页</van-button><span>第 {{ filters.page }} / {{ Math.max(1, Math.ceil(total / filters.pageSize)) }} 页</span><van-button plain size="small" :disabled="loading || filters.page * filters.pageSize >= total" @click="page(1)">下一页</van-button></nav>
  </section>
  <div v-if="loading" class="loading-state" role="status"><van-loading>正在读取人员</van-loading></div>
</template>
