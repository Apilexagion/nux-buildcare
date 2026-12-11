import type { Session } from './api'
import { directoryAllowed } from './projects'
import { aftersaleReviewAllowed } from './aftersales'

export type NavigationCapabilities = {
  authenticated: boolean
  bound: boolean
  role: string
  isSuper: boolean
  isAdmin: boolean
  canDirectory: boolean
  canTodos: boolean
  canAftersale: boolean
  canVerify: boolean
}

// Session 在 authenticated:false 分支没有 bound/role，必须先收窄到已认证分支再读取。
export function navigationCapabilities(session: Session | null): NavigationCapabilities {
  const current = session?.authenticated ? session : null
  const authenticated = !!current
  const bound = !!current?.bound
  const role = current?.role || ''
  const isSuper = authenticated && bound && role === 'SUPER_ADMIN'
  const isAdmin = authenticated && bound && ['SUPER_ADMIN', 'ADMIN'].includes(role)
  const canDirectory = directoryAllowed(session)
  const canAftersale = aftersaleReviewAllowed(session)
  return {
    authenticated,
    bound,
    role,
    isSuper,
    isAdmin,
    canDirectory,
    canAftersale,
    canTodos: canDirectory || canAftersale,
    canVerify: !authenticated || !bound || role !== 'AFTERSALES_REVIEWER',
  }
}

export type NavigationItem = { to: string; label: string; icon: string }
export type NavigationGroup = { title: string; items: NavigationItem[] }

// 侧边栏分组的角色门禁集中在这里，App.vue 与测试共用同一份判定。
export function sidebarNavigationGroups(session: Session | null): NavigationGroup[] {
  const c = navigationCapabilities(session)
  const groups: NavigationGroup[] = [
    { title: '工作台', items: [
      { to: '/home', label: '工作台', icon: 'home' },
      { to: '/p0', label: '入口状态', icon: 'status' },
      { to: '/auth/result', label: '身份验证', icon: 'id' },
    ] },
    { title: '人员与项目', items: [
      ...(c.isAdmin ? [
        { to: '/admin/users', label: '人员管理', icon: 'users' },
        { to: '/admin/users/new', label: '新增人员', icon: 'users' },
      ] : []),
      ...(c.canDirectory ? [
        { to: '/projects', label: '项目目录', icon: 'folder' },
        { to: '/projects/new', label: '新增项目', icon: 'folder' },
      ] : []),
      ...(c.canTodos ? [{ to: '/todos', label: '我的待办', icon: 'check' }] : []),
    ] },
    { title: '业务审核', items: [
      ...(c.isAdmin ? [{ to: '/rectification-review-center', label: '整改审核', icon: 'clipboard' }] : []),
      ...(c.canAftersale ? [{ to: '/aftersale-review-center', label: '售后审核', icon: 'shield' }] : []),
    ] },
    { title: '超管与运维', items: c.isSuper ? [
      { to: '/admin/data', label: '数据管理', icon: 'db' },
      { to: '/admin/deleted-records', label: '删除留档', icon: 'db' },
      { to: '/admin/storage', label: '存储管理', icon: 'archive' },
      { to: '/admin/notifications', label: '通知队列', icon: 'bell' },
    ] : [] },
    { title: '接入验证', items: c.canVerify ? [
      { to: '/bind', label: '邀请绑定', icon: 'link' },
      { to: '/p0/media', label: '照片验证', icon: 'image' },
      { to: '/p0/storage', label: '归档验证', icon: 'archive' },
    ] : [] },
  ]
  return groups.filter((group) => group.items.length > 0)
}

export function navigationPaths(session: Session | null): string[] {
  return sidebarNavigationGroups(session).flatMap((group) => group.items.map((item) => item.to))
}
