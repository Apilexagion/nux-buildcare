import { createRouter, createWebHistory } from 'vue-router'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/p0' },
    { path: '/p0', component: () => import('./pages/StatusPage.vue'), meta: { title: '接入状态' } },
    { path: '/auth/result', component: () => import('./pages/IdentityPage.vue'), meta: { title: '身份验证' } },
    { path: '/bind', component: () => import('./pages/BindPage.vue'), meta: { title: '邀请绑定' } },
    { path: '/p0/media', component: () => import('./pages/MediaPage.vue'), meta: { title: '照片验证' } },
    { path: '/p0/storage', component: () => import('./pages/StoragePage.vue'), meta: { title: '归档验证' } },
    { path: '/:pathMatch(.*)*', component: () => import('./pages/NotFoundPage.vue'), meta: { title: '页面不存在' } },
  ],
  scrollBehavior: () => ({ top: 0 }),
})

router.afterEach((to) => { document.title = `${String(to.meta.title || '接入验证')} · 工程整改与售后` })
