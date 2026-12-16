import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import type { Session } from '../src/lib/api'
import { navigationCapabilities } from '../src/lib/navigation'

const source = (path: string) => readFileSync(new URL('../src/' + path, import.meta.url), 'utf8')

describe('未验证身份只显示验证卡片', () => {
  it('身份就绪要求已登录且已完成人员绑定', () => {
    expect(navigationCapabilities(null).authenticated).toBe(false)
    expect(navigationCapabilities({ authenticated: false }).authenticated).toBe(false)
    expect(navigationCapabilities({ authenticated: true, bound: false, provider: 'wecom' }).bound).toBe(false)
    const ready: Session = { authenticated: true, bound: true, provider: 'wecom', role: 'SUPER_ADMIN', userId: 'u', csrfToken: 'c' }
    expect(navigationCapabilities(ready).authenticated && navigationCapabilities(ready).bound).toBe(true)
  })

  it('未验证时外层只渲染验证卡片，导航与页脚在工作台分支内', () => {
    const app = source('App.vue')
    expect(app).toContain('<IdentityGate v-if="!identityReady"')
    expect(app).toContain('<template v-else>')
    expect(app.indexOf('IdentityGate')).toBeLessThan(app.indexOf('<a class="skip-link"'))
    expect(app.indexOf('IdentityGate')).toBeLessThan(app.indexOf('class="app-sidebar"'))
    expect(app.indexOf('IdentityGate')).toBeLessThan(app.indexOf('class="app-footer"'))
  })

  it('验证卡片本身不渲染任何应用导航，登录与绑定在同一张卡片内', () => {
    const gate = source('components/IdentityGate.vue')
    for (const word of ['app-sidebar', 'app-footer', 'side-link', 'RouterLink']) expect(gate).not.toContain(word)
    for (const word of ["authorize('wecom')", "authorize('wechat')", 'consumeInvite(', "emit('session'"]) expect(gate).toContain(word)
  })

  it('验证完成后回到工作台，且仅身份路由触发该跳转', () => {
    const app = source('App.vue')
    expect(app).toContain("const identityRoutes = ['/p0', '/auth/result', '/bind']")
    expect(app).toContain("void router.replace('/home')")
    const router = source('router.ts')
    expect(router).toContain("{ path: '/', redirect: '/home' }")
    expect(router).toContain("path: '/home'")
  })
})

describe('工作台四列紧凑布局', () => {
  it('卡片默认四列且留白与尺寸收紧', () => {
    const css = source('styles/meiui.css')
    expect(css).toContain('.home-grid { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:10px; }')
    expect(css).toContain('.home-page { max-width:none;')
    expect(css).toContain('padding:8px 4px 24px;')
    expect(css).toContain('.home-icon { width:32px; height:32px;')
    expect(css).toContain('.home-tile { border:1px solid var(--line); background:var(--surface); border-radius:8px; padding:12px;')
  })

  it('手机端保持两列且入口按钮做大做方', () => {
    const css = source('styles/meiui.css')
    expect(css).toContain('@media(max-width:520px) { .home-grid { grid-template-columns:repeat(2,minmax(0,1fr)); gap:8px; }')
    expect(css).not.toContain('@media(max-width:520px) { .home-grid { grid-template-columns:1fr;')
    expect(css).toContain('.home-link { display:inline-flex; align-items:center; justify-content:center; min-height:38px; padding:8px 12px; font-size:13px;')
    expect(css).toContain('border-radius:6px; background:var(--surface); text-decoration:none; }')
    expect(css).not.toContain('home-link--accent')
  })

  it('工作台入口按钮样式统一，无单独强调色', () => {
    const page = source('pages/HomePage.vue')
    expect(page).not.toContain('accent')
    expect(page).toContain('class="home-link"')
  })

  it('同一行卡片的入口按钮贴底对齐', () => {
    const css = source('styles/meiui.css')
    expect(css).toContain('min-width:0; flex:1; }')
    expect(css).toContain('.home-links { display:flex; flex-wrap:wrap; gap:8px; margin-top:auto; }')
  })

  it('返回时恢复原滚动位置，不强制回到顶部', () => {
    const router = source('router.ts')
    expect(router).toContain('if (savedPosition && savedPosition.top !== 0) return savedPosition')
    expect(router).toContain("const saved = Number(sessionStorage.getItem(HOME_SCROLL_KEY) || '0')")
    expect(router).toContain("if (from.path === '/home' && to.path !== '/home')")
    expect(router).toContain("sessionStorage.setItem(HOME_SCROLL_KEY, String(window.scrollY))")
  })

  it('会话在导航间复用，返回工作台首帧即为完整内容', () => {
    const cache = source('lib/sessionCache.ts')
    expect(cache).toContain('export function cachedSession()')
    expect(cache).toContain('export function rememberSession(')
    const app = source('App.vue')
    expect(app).toContain('const navigationSession = ref<Session | null>(cachedSession())')
    expect(app).toContain('rememberSession(value)')
    const home = source('pages/HomePage.vue')
    expect(home).toContain('const session = ref<Session | null>(cachedSession())')
    expect(home).toContain('void nextTick(() => {')
    expect(home).toContain('window.scrollTo({ top: saved })')
  })

  it('已验证用户主动访问身份页不被弹回工作台', () => {
    const app = source('App.vue')
    expect(app).not.toContain('enterWorkbench(')
    expect(app).toContain("watch(() => route.path, () => { drawerOpen.value = false; void refreshNavigation() })")
    expect(app).toContain('if (ready && identityRoutes.includes(route.path) && consumeAuthReturn()) void router.replace(\'/home\')')
  })

  it('授权回调带标记才进入工作台，主动浏览不跳转', () => {
    const api = source('lib/api.ts')
    expect(api).toContain('export function markAuthReturn()')
    expect(api).toContain('export function consumeAuthReturn()')
    expect(api).toContain('sessionStorage.setItem(AUTH_RETURN_KEY, \'1\')')
    expect(api).toContain('sessionStorage.removeItem(AUTH_RETURN_KEY)')
    expect(api).toContain('  markAuthReturn()\n  return url.href')
    const identity = source('pages/IdentityPage.vue')
    expect(identity).toContain('if (value.authenticated && value.bound && consumeAuthReturn()) void router.replace(\'/home\')')
    const bind = source('pages/BindPage.vue')
    expect(bind).toContain("if (verified.authenticated && verified.bound) { consumeAuthReturn(); void router.replace('/home') }")
  })
})

describe('绑定只使用六位邀请码', () => {
  it('消费接口只提交 code，不再提交邀请凭证', () => {
    const api = source('lib/api.ts')
    expect(api).toContain('export async function consumeInvite(code: string, csrfToken?: string)')
    expect(api).toContain("JSON.stringify({ code })")
    expect(api).not.toContain('verificationCode')
  })

  it('身份门禁与绑定页只有单个六位邀请码输入', () => {
    for (const path of ['components/IdentityGate.vue', 'pages/BindPage.vue']) {
      const page = source(path)
      expect(page).toContain('name="code"')
      expect(page).toContain('maxlength="6"')
      expect(page).not.toContain('name="token"')
      expect(page).not.toContain('邀请凭证')
      expect(page).not.toContain('独立验证码')
    }
  })

  it('签发展示邀请链接与验证码，并可一键复制组合文本', () => {
    for (const path of ['pages/PersonnelProfilePage.vue', 'components/ProjectInviteCredentials.vue']) {
      const page = source(path)
      expect(page).not.toContain('bind?token=')
      expect(page).not.toContain('只复制链接')
      expect(page).toContain('六位验证码')
      expect(page).toContain('inviteUrl(')
      expect(page).toContain('inviteDeliveryText(')
      expect(page).toContain('一键复制邀请链接+验证码')
    }
  })

  it('邀请链接打开后自动预填验证码，绑定成功即清除', () => {
    for (const path of ['pages/BindPage.vue', 'components/IdentityGate.vue']) {
      const page = source(path)
      expect(page).toContain('readInviteCode(route.query.code)')
      expect(page).toContain('forgetInviteCode()')
    }
    expect(source('pages/BindPage.vue')).toContain("query: inviteCode ? { code: inviteCode } : {}")
  })
})
