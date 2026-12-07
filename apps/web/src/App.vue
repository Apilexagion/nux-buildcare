<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ConfigProvider as VanConfigProvider } from 'vant'
import { getSession } from './lib/api'
import type { Session } from './lib/api'
import { directoryAllowed } from './lib/projects'
import { aftersaleReviewAllowed } from './lib/aftersales'

const dark = ref(false)
const route = useRoute(), navigationSession = ref<Session | null>(null)
let navigationGeneration = 0
async function refreshNavigation() {
  const current = ++navigationGeneration
  navigationSession.value = null
  try { const value = await getSession(); if (current === navigationGeneration) navigationSession.value = value } catch { /* 页面本身显示可重试错误。 */ }
}
onMounted(() => {
  try { dark.value = localStorage.getItem('buildcare-theme') === 'dark' } catch { /* 浏览器禁用存储时仍可切换主题。 */ }
  void refreshNavigation()
})
watch(() => route.path, refreshNavigation)
watch(dark, (value) => {
  document.documentElement.dataset.theme = value ? 'dark' : 'light'
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', value ? '#111418' : '#F8F9FA')
  try { localStorage.setItem('buildcare-theme', value ? 'dark' : 'light') } catch { /* 不影响页面。 */ }
})
const navigation = computed(() => [
  ...(directoryAllowed(navigationSession.value) ? [{ to: '/projects', label: '项目目录' }] : []),
  ...((directoryAllowed(navigationSession.value)||aftersaleReviewAllowed(navigationSession.value)) ? [{to:'/todos',label:'我的待办'}] : []),
  ...(aftersaleReviewAllowed(navigationSession.value)?[{to:'/aftersale-review-center',label:'售后审核'}]:[]),
  ...(navigationSession.value?.authenticated&&navigationSession.value.bound&&navigationSession.value.role==='SUPER_ADMIN'?[{to:'/admin/data',label:'数据管理'},{to:'/admin/deleted-records',label:'删除留档'},{to:'/admin/storage',label:'存储管理'},{to:'/admin/notifications',label:'通知队列'}]:[]),
  ...(navigationSession.value?.authenticated && navigationSession.value.bound && ['SUPER_ADMIN','ADMIN'].includes(navigationSession.value.role||'') ? [{to:'/rectification-review-center',label:'整改审核'}] : []),
  { to: '/p0', label: '登录' },
  { to: '/auth/result', label: '身份验证' },
  ...(navigationSession.value?.authenticated&&navigationSession.value.bound&&navigationSession.value.role==='AFTERSALES_REVIEWER'?[]:[
    { to: '/bind', label: '邀请绑定' },
    { to: '/p0/media', label: '照片验证' },
    { to: '/p0/storage', label: '归档验证' },
  ]),
])
</script>

<template>
  <van-config-provider :theme="dark ? 'dark' : 'light'">
    <a class="skip-link" href="#main">跳转到正文</a>
    <header class="app-header">
      <div class="header-inner">
        <RouterLink class="brand" to="/p0" aria-label="工程整改与售后，前往登录"><span class="brand-mark" aria-hidden="true">工</span><span>工程整改与售后</span></RouterLink>
        <button class="theme-button" :aria-pressed="dark" :aria-label="dark ? '切换浅色主题' : '切换深色主题'" @click="dark = !dark">
          <svg v-if="dark" viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="4" /><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19m0-14-1.5 1.5m-11 11L5 19" /></svg>
          <svg v-else viewBox="0 0 24 24" aria-hidden="true"><path d="M20.5 14.5A9 9 0 0 1 9.5 3.5a9 9 0 1 0 11 11Z" /></svg>
        </button>
      </div>
    </header>
    <nav class="app-nav" aria-label="应用导航"><div class="nav-inner"><RouterLink v-for="item in navigation" :key="item.to" :to="item.to">{{ item.label }}</RouterLink></div></nav>
    <main id="main" class="page-shell" tabindex="-1"><RouterView :key="$route.path" /></main>
    <footer class="app-footer">{{ $route.path.startsWith('/admin/') || $route.path.startsWith('/projects') || $route.path.startsWith('/rectifications') || $route.path.startsWith('/aftersales') || $route.path.startsWith('/aftersale-review-center') || $route.path.startsWith('/hidden-records') || $route.path==='/rectification-review-center' || $route.path==='/todos' ? '工程整改与售后' : 'P0 接入验证 · 状态以服务实际返回为准' }}</footer>
  </van-config-provider>
</template>
