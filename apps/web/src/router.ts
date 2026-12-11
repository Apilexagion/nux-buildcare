import { createRouter, createWebHistory } from 'vue-router'

const HOME_SCROLL_KEY = 'buildcare-home-scroll'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/home' },
    { path: '/home', component: () => import('./pages/HomePage.vue'), meta: { title: '工作台' } },
    { path: '/p0', component: () => import('./pages/StatusPage.vue'), meta: { title: '登录' } },
    { path: '/auth/result', component: () => import('./pages/IdentityPage.vue'), meta: { title: '身份验证' } },
    { path: '/bind', component: () => import('./pages/BindPage.vue'), meta: { title: '邀请绑定' } },
    { path: '/p0/media', component: () => import('./pages/MediaPage.vue'), meta: { title: '照片验证' } },
    { path: '/p0/storage', component: () => import('./pages/StoragePage.vue'), meta: { title: '归档验证' } },
    { path: '/admin/storage', component: () => import('./pages/AdminStoragePage.vue'), meta: { title: '存储管理' } },
    { path: '/admin/notifications', component: () => import('./pages/AdminNotificationsPage.vue'), meta: { title: '通知队列管理' } },
    { path: '/admin/users', component: () => import('./pages/PersonnelListPage.vue'), meta: { title: '人员管理' } },
    { path: '/admin/users/new', component: () => import('./pages/PersonnelNewPage.vue'), meta: { title: '新增人员' } },
    { path: '/admin/users/:id', component: () => import('./pages/PersonnelProfilePage.vue'), meta: { title: '人员档案' } },
    { path: '/projects', component: () => import('./pages/ProjectListPage.vue'), meta: { title: '项目目录' } },
    { path: '/projects/new', component: () => import('./pages/ProjectFormPage.vue'), meta: { title: '新增项目' } },
    { path: '/projects/:id', component: () => import('./pages/ProjectHomePage.vue'), meta: { title: '项目首页' } },
    { path: '/projects/:id/edit', component: () => import('./pages/ProjectFormPage.vue'), meta: { title: '编辑项目资料' } },
    { path: '/projects/:id/members', component: () => import('./pages/ProjectMembersPage.vue'), meta: { title: '项目成员' } },
    { path: '/projects/:id/transfer', component: () => import('./pages/ProjectTransferPage.vue'), meta: { title: '经理交接' } },
    { path: '/projects/:id/rectifications', component: () => import('./pages/RectificationListPage.vue'), meta: {title:'项目整改'} },
    { path: '/projects/:id/rectifications/new', component: () => import('./pages/BusinessNewPage.vue'), meta: {title:'发布项目整改'} },
    { path: '/rectifications/:id', component: () => import('./pages/RectificationDetailPage.vue'), meta: {title:'整改详情'} },
    { path: '/rectification-review-center', component: () => import('./pages/RectificationListPage.vue'), meta: {title:'整改人工审核'} },
    { path: '/projects/:id/hidden-records', component: () => import('./pages/HiddenListPage.vue'), meta: {title:'隐蔽工程照片'} },
    { path: '/projects/:id/hidden-records/new', component: () => import('./pages/BusinessNewPage.vue'), meta: {title:'上传隐蔽照片'} },
    { path: '/hidden-records/:id', component: () => import('./pages/HiddenDetailPage.vue'), meta: {title:'隐蔽照片说明历史'} },
    { path: '/projects/:id/aftersales', component: () => import('./pages/AftersaleListPage.vue'), meta: {title:'项目售后'} },
    { path: '/projects/:id/aftersales/new', component: () => import('./pages/AftersaleNewPage.vue'), meta: {title:'新增报修'} },
    { path: '/aftersales/:id', component: () => import('./pages/AftersaleDetailPage.vue'), meta: {title:'售后详情'} },
    { path: '/aftersale-review-center', component: () => import('./pages/AftersaleListPage.vue'), meta: {title:'独立售后审核'} },
    { path: '/aftersale-review-center/:id', component: () => import('./pages/AftersaleDetailPage.vue'), meta: {title:'售后审核详情'} },
    { path: '/admin/data', component: () => import('./pages/SuperDataListPage.vue'), meta: {title:'超管数据管理'} },
    { path: '/admin/data/:kind/:id', component: () => import('./pages/SuperDataDetailPage.vue'), meta: {title:'数据修订'} },
    { path: '/admin/deleted-records', component: () => import('./pages/SuperDataListPage.vue'), meta: {title:'删除留档'} },
    { path: '/admin/deleted-records/:id', component: () => import('./pages/DeletedRecordPage.vue'), meta: {title:'只读留档'} },
    { path: '/todos', component: () => import('./pages/TodoPage.vue'), meta: {title:'我的待办'} },
    { path: '/:pathMatch(.*)*', component: () => import('./pages/NotFoundPage.vue'), meta: { title: '页面不存在' } },
  ],
  scrollBehavior: (to, _from, savedPosition) => {
    // 优先用浏览器保存的位置；返回工作台时用离开前持久化的位置兜底，避免高度未就绪导致位置丢失。
    if (savedPosition && savedPosition.top !== 0) return savedPosition
    if (to.path === '/home') {
      try {
        const saved = Number(sessionStorage.getItem(HOME_SCROLL_KEY) || '0')
        if (Number.isFinite(saved) && saved > 0) return { top: saved }
      } catch { /* 存储不可用时退回默认行为。 */ }
    }
    return savedPosition || { top: 0 }
  },
})

router.afterEach((to, from) => {
  document.title = `${String(to.meta.title || '接入验证')} · 工程整改与售后`
  // 离开工作台时记住滚动位置，供返回时恢复。
  if (from.path === '/home' && to.path !== '/home') {
    try { sessionStorage.setItem(HOME_SCROLL_KEY, String(window.scrollY)) } catch { /* 存储不可用时忽略。 */ }
  }
})
