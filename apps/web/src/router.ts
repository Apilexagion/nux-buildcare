import { createRouter, createWebHistory } from 'vue-router'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/p0' },
    { path: '/p0', component: () => import('./pages/StatusPage.vue'), meta: { title: '登录' } },
    { path: '/auth/result', component: () => import('./pages/IdentityPage.vue'), meta: { title: '身份验证' } },
    { path: '/bind', component: () => import('./pages/BindPage.vue'), meta: { title: '邀请绑定' } },
    { path: '/p0/media', component: () => import('./pages/MediaPage.vue'), meta: { title: '照片验证' } },
    { path: '/p0/storage', component: () => import('./pages/StoragePage.vue'), meta: { title: '归档验证' } },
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
    { path: '/todos', component: () => import('./pages/TodoPage.vue'), meta: {title:'我的待办'} },
    { path: '/:pathMatch(.*)*', component: () => import('./pages/NotFoundPage.vue'), meta: { title: '页面不存在' } },
  ],
  scrollBehavior: () => ({ top: 0 }),
})

router.afterEach((to) => { document.title = `${String(to.meta.title || '接入验证')} · 工程整改与售后` })
