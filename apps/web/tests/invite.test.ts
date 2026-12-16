import { beforeEach, describe, expect, it, vi } from 'vitest'
import { forgetInviteCode, inviteDeliveryText, inviteUrl, readInviteCode } from '../src/lib/invite'

describe('邀请链接与验证码交付', () => {
  beforeEach(() => {
    vi.unstubAllGlobals()
    const values = new Map<string, string>()
    vi.stubGlobal('sessionStorage', {
      getItem: (key: string) => values.get(key) ?? null,
      setItem: (key: string, value: string) => { values.set(key, value) },
      removeItem: (key: string) => { values.delete(key) },
    })
    vi.stubGlobal('window', { location: { origin: 'https://gczg.mmjai.cn' } })
  })

  it('邀请链接携带六位验证码，一键复制文本同时包含链接与验证码', () => {
    expect(inviteUrl('123456')).toBe('https://gczg.mmjai.cn/bind?code=123456')
    expect(inviteDeliveryText('123456')).toBe('邀请链接：https://gczg.mmjai.cn/bind?code=123456\n验证码：123456')
  })

  it('地址栏验证码优先并保留到 OAuth 返回，绑定后清除', () => {
    expect(readInviteCode('654321')).toBe('654321')
    expect(readInviteCode(undefined)).toBe('654321')
    expect(readInviteCode('not-a-code')).toBe('654321')
    expect(readInviteCode('12345')).toBe('654321')
    forgetInviteCode()
    expect(readInviteCode(undefined)).toBe('')
  })

  it('非法地址栏参数不会覆盖已有验证码', () => {
    expect(readInviteCode('111111')).toBe('111111')
    expect(readInviteCode('0000000')).toBe('111111')
    expect(readInviteCode(null)).toBe('111111')
  })
})
