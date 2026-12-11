<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ConfigProvider as VanConfigProvider } from 'vant'
import { consumeAuthReturn, getSession } from './lib/api'
import type { Session } from './lib/api'
import { cachedSession, rememberSession } from './lib/sessionCache'
import { sidebarNavigationGroups } from './lib/navigation'
import IdentityGate from './components/IdentityGate.vue'

const dark = ref(false)
const collapsed = ref(false)
const drawerOpen = ref(false)
const route = useRoute()
const router = useRouter()
const navigationSession = ref<Session | null>(cachedSession())
let navigationGeneration = 0

const identityReady = computed(() => {
  const session = navigationSession.value
  return !!session && session.authenticated && session.bound
})

async function refreshNavigation() {
  const current = ++navigationGeneration
  try {
    const value = await getSession()
    if (current === navigationGeneration) { navigationSession.value = value; rememberSession(value) }
  } catch { /* 验证卡片与业务页各自显示可重试错误。 */ }
}
const identityRoutes = ['/p0', '/auth/result', '/bind']
function onSession(value: Session) {
  navigationSession.value = value
  rememberSession(value)
  consumeAuthReturn()
  // 绑定完成那一刻进入工作台；已验证用户主动访问身份页时保留当前位置。
  if (value.authenticated && value.bound) void router.replace('/home')
}
onMounted(() => {
  try { dark.value = localStorage.getItem('buildcare-theme') === 'dark' } catch { /* 浏览器禁用存储时仍可切换主题。 */ }
  void refreshNavigation()
})
watch(() => route.path, () => { drawerOpen.value = false; void refreshNavigation() })
watch(identityReady, (ready) => {
  // 授权回调整页重载后带标记且落在身份页才进入工作台；主动浏览身份页不跳转。
  if (ready && identityRoutes.includes(route.path) && consumeAuthReturn()) void router.replace('/home')
})
watch(dark, (value) => {
  document.documentElement.dataset.theme = value ? 'dark' : 'light'
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', value ? '#111418' : '#F8F9FA')
  try { localStorage.setItem('buildcare-theme', value ? 'dark' : 'light') } catch { /* 不影响页面。 */ }
})

const icons: Record<string, string> = {
  home: 'm3 11 9-8 9 8v9H3Zm6 9v-6h6v6',
  status: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Zm0 4v5l3 2',
  id: 'M4 5h16v14H4zM8 10h4m-4 4h8',
  users: 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8M22 21v-2a4 4 0 0 0-3-3.87M16 3.13a4 4 0 0 1 0 7.75',
  folder: 'M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z',
  check: 'm5 12 4 4L19 6',
  clipboard: 'M9 4h6v4H9zM6 6H4v14h16V6h-2M9 14h6m-6 3h4',
  shield: 'M12 2 4 5v6c0 5 3.4 9.4 8 11 4.6-1.6 8-6 8-11V5Zm-3 10 2 2 4-4',
  db: 'M4 5c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3Zm0 0v14c0 1.7 3.6 3 8 3s8-1.3 8-3V5M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3',
  archive: 'M3 4h18v4H3zM5 8v12h14V8M9 12h6',
  bell: 'M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9M10 21h4',
  link: 'M10 13a5 5 0 0 0 7.5.5l2-2a5 5 0 0 0-7-7l-1 1M14 11a5 5 0 0 0-7.5-.5l-2 2a5 5 0 0 0 7 7l1-1',
  image: 'M3 5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2ZM8.5 9.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3ZM4 18l5-5 4 4 3-3 4 4',
  menu: 'M4 6h16M4 12h16M4 18h16',
}

const navigationGroups = computed(() => sidebarNavigationGroups(navigationSession.value))
</script>

<template>
  <van-config-provider :theme="dark ? 'dark' : 'light'">
    <IdentityGate v-if="!identityReady" :session="navigationSession" @session="onSession" @refresh="refreshNavigation" />
    <template v-else>
    <a class="skip-link" href="#main">跳转到正文</a>
    <header class="app-header">
      <div class="header-inner">
        <button class="drawer-button" :aria-expanded="drawerOpen" aria-label="打开导航" @click="drawerOpen = !drawerOpen">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="icons.menu" /></svg>
        </button>
        <RouterLink class="brand" to="/home" aria-label="工程整改与售后，前往工作台"><span class="brand-mark" aria-hidden="true">工</span><span>工程整改与售后</span></RouterLink>
        <div class="header-spacer"></div>
        <button class="theme-button" :aria-pressed="dark" :aria-label="dark ? '切换浅色主题' : '切换深色主题'" @click="dark = !dark">
          <svg v-if="dark" viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="4" /><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19m0-14-1.5 1.5m-11 11L5 19" /></svg>
          <svg v-else viewBox="0 0 24 24" aria-hidden="true"><path d="M20.5 14.5A9 9 0 0 1 9.5 3.5a9 9 0 1 0 11 11Z" /></svg>
        </button>
      </div>
    </header>
    <div class="app-shell">
      <div v-if="drawerOpen" class="nav-backdrop" @click="drawerOpen = false"></div>
      <aside class="app-sidebar" :class="{ collapsed, open: drawerOpen }" aria-label="应用导航">
        <div class="sidebar-head">
          <strong>应用导航</strong>
          <button class="sidebar-toggle" :aria-label="collapsed ? '展开侧边栏' : '收起侧边栏'" :aria-pressed="collapsed" @click="collapsed = !collapsed">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="icons.menu" /></svg>
          </button>
        </div>
        <nav>
          <div v-for="group in navigationGroups" :key="group.title" class="side-group">
            <h2>{{ group.title }}</h2>
            <RouterLink v-for="item in group.items" :key="item.to" class="side-link" :to="item.to" :title="item.label">
              <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="icons[item.icon]" /></svg><span>{{ item.label }}</span>
            </RouterLink>
          </div>
        </nav>
      </aside>
      <div class="app-content">
        <main id="main" class="page-shell" :class="{ 'page-shell--wide': route.path === '/home' }" tabindex="-1"><RouterView :key="$route.path" /></main>
        <footer class="app-footer">{{ route.path.startsWith('/admin/') || route.path.startsWith('/projects') || route.path.startsWith('/rectifications') || route.path.startsWith('/aftersales') || route.path.startsWith('/aftersale-review-center') || route.path.startsWith('/hidden-records') || route.path === '/rectification-review-center' || route.path === '/todos' || route.path === '/home' ? '工程整改与售后' : 'P0 接入验证 · 状态以服务实际返回为准' }}</footer>
      </div>
    </div>
    </template>
  </van-config-provider>
</template>
