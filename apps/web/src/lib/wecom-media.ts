import { requestJson } from './api'
import { MAX_FILE_BYTES, validateImage } from './media'

type Failure = { fail: () => void; cancel: () => void }
export interface WecomImageSdk {
  config(options: Record<string, unknown>): void
  ready(callback: () => void): void
  error(callback: () => void): void
  chooseImage(options: Failure & { count: number; sourceType: string[]; sizeType: string[]; success: (result: { localIds: unknown }) => void }): void
  getLocalImgData(options: Failure & { localId: string; success: (result: { localData: unknown }) => void }): void
}
declare global { interface Window { wx?: WecomImageSdk } }
export const inWecom = (ua: string) => /wxwork/i.test(ua)
let loading: Promise<WecomImageSdk> | undefined
function loadSdk(): Promise<WecomImageSdk> {
  if (window.wx) return Promise.resolve(window.wx)
  if (loading) return loading
  loading = new Promise<WecomImageSdk>((resolve, reject) => {
    const script = document.createElement('script')
    const fail = () => { clearTimeout(timer); script.remove(); reject(new Error('相册组件加载失败，请重试。')) }
    const timer = setTimeout(fail, 12_000)
    script.src = '/assets/vendor/jweixin-1.2.0.js'
    script.onload = () => { clearTimeout(timer); if (window.wx) resolve(window.wx); else fail() }
    script.onerror = fail
    document.head.append(script)
  }).catch((error) => { loading = undefined; throw error })
  return loading
}
export async function connectWecomAlbum(): Promise<WecomImageSdk> {
  // 每次页面路由改变都以SDK配置当时的页面URL签名（去掉hash）。
  const url = window.location.href.split('#')[0]!
  const [sdk, config] = await Promise.all([loadSdk(), requestJson('/api/v1/p0/media/wecom-config?url=' + encodeURIComponent(url))])
  if (!config || typeof config !== 'object') throw new Error('相册授权信息无效，请重新登录。')
  const c = config as Record<string, unknown>
  if (typeof c.appId !== 'string' || typeof c.timestamp !== 'number' || typeof c.nonceStr !== 'string' || typeof c.signature !== 'string') throw new Error('相册授权信息无效，请重新登录。')
  await new Promise<void>((resolve, reject) => {
    let settled = false
    const finish = (success: boolean) => {
      if (settled) return
      settled = true; clearTimeout(timer)
      if (success) resolve(); else reject(new Error('企业微信相册授权失败，请重新打开照片验证页后重试。'))
    }
    const timer = setTimeout(() => finish(false), 12_000)
    sdk.error(() => finish(false))
    sdk.config({ beta: true, debug: false, appId: c.appId, timestamp: c.timestamp, nonceStr: c.nonceStr, signature: c.signature, jsApiList: ['chooseImage', 'getLocalImgData'] })
    sdk.ready(() => finish(true))
  })
  return sdk
}
const FORBIDDEN_LOCAL_ID_SCHEME = /^(?:https?:|data:|javascript:|vbscript:|blob:|file:|ftp:|wss?:|\/\/)/i

/** 企业微信不同版本可能把 localIds 作为数组或 JSON 字符串返回。 */
export function normalizeLocalIds(value: unknown): string[] | null {
  let candidate: unknown = value
  if (typeof candidate === 'string') {
    const text = candidate.trim()
    if (!text || text.length > 40_000) return null
    if (text.startsWith('[')) {
      try { candidate = JSON.parse(text) } catch { return null }
    } else {
      if (/^[{"']/.test(text)) return null
      candidate = [text]
    }
  }
  if (!Array.isArray(candidate) || candidate.length === 0 || candidate.length > 9) return null
  const ids = candidate.map((id) => typeof id === 'string' ? id.trim() : '')
  if (ids.some((id) => !id || id.length > 4096 || /[\u0000-\u001f\u007f]/.test(id) || FORBIDDEN_LOCAL_ID_SCHEME.test(id))) return null
  return ids
}

export function chooseAlbum(sdk: WecomImageSdk): Promise<string[]> {
  return new Promise((resolve, reject) => {
    let settled = false
    const finish = (ids?: string[], message = '相册选择失败，请检查企业微信的照片权限后重试。') => {
      if (settled) return
      settled = true; clearTimeout(timer)
      if (ids) resolve(ids); else reject(new Error(message))
    }
    const timer = setTimeout(() => finish(undefined, '相册选择超时，请重新选择。'), 180_000)
    sdk.chooseImage({ count: 9, sizeType: ['original'], sourceType: ['album'],
      success: ({ localIds }) => {
        const ids = normalizeLocalIds(localIds)
        if (!ids) finish(undefined, '企业微信返回的相册数据格式无法识别，请重新选择。')
        else finish(ids)
      }, fail: () => finish(), cancel: () => finish([]),
    })
  })
}
export function localImageData(sdk: WecomImageSdk, localId: string): Promise<Blob> {
  return new Promise((resolve, reject) => {
    let settled = false
    const finish = (blob?: Blob) => {
      if (settled) return
      settled = true; clearTimeout(timer)
      if (blob) resolve(blob); else reject(new Error('此照片无法读取或超过50 MiB，请重新选择。'))
    }
    const timer = setTimeout(() => finish(), 15_000)
    sdk.getLocalImgData({ localId, success: ({ localData }) => {
      try { finish(decodeLocalImage(localData)) } catch { finish() }
    }, fail: () => finish(), cancel: () => finish() })
  })
}
export function decodeLocalImage(value: unknown): Blob {
  if (typeof value !== 'string' || value.length > Math.ceil(MAX_FILE_BYTES / 3) * 4 + 256) throw new Error('INVALID_LOCAL_IMAGE')
  const normalized = value.replace(/^data:image\/(?:jpe?g|jgp);/i, 'data:image/jpeg;').replace(/[\r\n]/g, '')
  const match = /^data:(image\/[a-z0-9.+-]+);base64,([A-Za-z0-9+/]*={0,2})$/i.exec(normalized)
  const encoded = match ? match[2]! : normalized
  const type = match ? match[1]!.toLowerCase() : 'image/jpeg'
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(encoded)) throw new Error('INVALID_LOCAL_IMAGE')
  const bytes = Uint8Array.from(atob(encoded), c => c.charCodeAt(0))
  if (validateImage({ name: '相册照片', type, size: bytes.byteLength })) throw new Error('INVALID_LOCAL_IMAGE')
  return new Blob([bytes], { type })
}
