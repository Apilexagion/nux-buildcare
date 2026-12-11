<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { getSession } from '../lib/api'
import type { Session } from '../lib/api'
import { cachedSession, rememberSession } from '../lib/sessionCache'
import { navigationCapabilities } from '../lib/navigation'

const HOME_SCROLL_KEY = 'buildcare-home-scroll'
const session = ref<Session | null>(cachedSession())
onMounted(() => {
  // 会话来自缓存时首帧即完整；待 DOM 稳定后再补一次滚动恢复，避免异步渲染截断位置。
  void nextTick(() => {
    try {
      const saved = Number(sessionStorage.getItem(HOME_SCROLL_KEY) || '0')
      if (Number.isFinite(saved) && saved > 0 && window.scrollY < saved) window.scrollTo({ top: saved })
    } catch { /* 存储不可用时忽略。 */ }
  })
  void getSession().then((value) => { session.value = value; rememberSession(value) }).catch(() => { /* 页面本身不负责错误提示。 */ })
})

const capabilities = computed(() => navigationCapabilities(session.value))
const isAdmin = computed(() => capabilities.value.isAdmin)
const isSuper = computed(() => capabilities.value.isSuper)
const canDirectory = computed(() => capabilities.value.canDirectory)
const canTodos = computed(() => capabilities.value.canTodos)
const canAftersale = computed(() => capabilities.value.canAftersale)
const canVerify = computed(() => capabilities.value.canVerify)

const icons: Record<string, string> = {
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
  home: 'm3 11 9-8 9 8v9H3Zm6 9v-6h6v6',
}

type Tile = { to: string; label: string; description: string; icon: string; links?: { to: string; label: string }[] }
type Group = { title: string; tiles: Tile[] }

const groups = computed<Group[]>(() => [
  {
    title: '常用',
    tiles: [
      ...(isAdmin.value ? [{ to: '/admin/users', label: '人员管理', description: '员工档案、角色与一次性邀请', icon: 'users', links: [{ to: '/admin/users', label: '人员列表' }, { to: '/admin/users/new', label: '新增人员' }] }] : []),
      ...(canDirectory.value ? [{ to: '/projects', label: '项目目录', description: '授权项目、经理与成员、项目交接', icon: 'folder', links: [{ to: '/projects', label: '项目列表' }, { to: '/projects/new', label: '新增项目' }] }] : []),
      ...(canTodos.value ? [{ to: '/todos', label: '我的待办', description: '整改、售后与待处理事项', icon: 'check', links: [{ to: '/todos', label: '打开待办' }] }] : []),
    ],
  },
  {
    title: '业务审核',
    tiles: [
      ...(isAdmin.value ? [{ to: '/rectification-review-center', label: '整改审核', description: '整改完成照片、人工审核与核销', icon: 'clipboard', links: [{ to: '/rectification-review-center', label: '审核中心' }] }] : []),
      ...(canAftersale.value ? [{ to: '/aftersale-review-center', label: '售后审核', description: '独立售后审核，与整改审核分离', icon: 'shield', links: [{ to: '/aftersale-review-center', label: '审核中心' }] }] : []),
      ...(isSuper.value ? [{ to: '/admin/data', label: '数据管理', description: '超管只读快照与 typed 修订', icon: 'db', links: [{ to: '/admin/data', label: '数据修订' }, { to: '/admin/deleted-records', label: '删除留档' }] }] : []),
    ],
  },
  {
    title: '运维与接入验证',
    tiles: [
      ...(isSuper.value ? [{ to: '/admin/storage', label: '存储管理', description: '文件状态、归档与存储管理入口', icon: 'archive', links: [{ to: '/admin/storage', label: '存储管理' }] }, { to: '/admin/notifications', label: '通知队列', description: '受控通知分发与人工重试', icon: 'bell', links: [{ to: '/admin/notifications', label: '通知队列' }] }] : []),
      ...(canVerify.value ? [{ to: '/bind', label: '邀请绑定', description: '一次性邀请与真实身份绑定', icon: 'link', links: [{ to: '/bind', label: '邀请绑定' }, { to: '/auth/result', label: '身份验证' }] }, { to: '/p0/media', label: '照片验证', description: '移动端拍照、相册与预览验证', icon: 'image', links: [{ to: '/p0/media', label: '照片验证' }] }, { to: '/p0/storage', label: '归档验证', description: '归档对象与回读状态验证', icon: 'archive', links: [{ to: '/p0/storage', label: '归档验证' }] }] : []),
      { to: '/p0', label: '登录与身份', description: '入口状态、登录与企业微信身份回读', icon: 'home', links: [{ to: '/p0', label: '入口状态' }, { to: '/auth/result', label: '身份结果' }] },
    ],
  },
].filter((group) => group.tiles.length > 0))
</script>

<template>
  <div class="home-page">
    <div class="home-hero">
      <div><h1>工作台</h1><p>按当前身份显示可用应用；点击卡片进入</p></div>
      <span class="home-pill">受控联调 · 非上线</span>
    </div>
    <section v-for="group in groups" :key="group.title" class="home-section">
      <h2 class="home-section-title">{{ group.title }}</h2>
      <div class="home-grid">
        <article v-for="tile in group.tiles" :key="tile.to" class="home-tile">
          <RouterLink class="home-tile-main" :to="tile.to">
            <span class="home-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path :d="icons[tile.icon]" /></svg></span>
            <strong>{{ tile.label }}</strong>
            <span class="home-desc">{{ tile.description }}</span>
          </RouterLink>
          <div v-if="tile.links?.length" class="home-links">
            <RouterLink v-for="link in tile.links" :key="link.to" :to="link.to" class="home-link">{{ link.label }}</RouterLink>
          </div>
        </article>
      </div>
    </section>
  </div>
</template>
