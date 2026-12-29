import { beforeEach, describe, expect, it, vi } from 'vitest'
import { clearFormDraft, formDraftKey, peekFormDraft, saveFormDraft } from '../src/lib/formDraft'

const store = new Map<string, string>()
vi.stubGlobal('sessionStorage', {
  getItem: (key: string) => store.get(key) ?? null,
  setItem: (key: string, value: string) => { store.set(key, value) },
  removeItem: (key: string) => { store.delete(key) },
})

beforeEach(() => { store.clear() })

describe('表单草稿', () => {
  const keys = ['title', 'area'] as const
  it('按身份与作用域隔离并只保留白名单文本字段', () => {
    saveFormDraft('u1', 'rect:p1', { title: ' 瓷砖空鼓 ', area: 'A区', secret: 'token', role: 'ADMIN' }, keys)
    expect(peekFormDraft('u1', 'rect:p1', keys)?.fields).toEqual({ title: ' 瓷砖空鼓 ', area: 'A区' })
    expect(peekFormDraft('u2', 'rect:p1', keys)).toBeNull()
    expect(peekFormDraft('u1', 'rect:p2', keys)).toBeNull()
    expect(store.has(formDraftKey('u1', 'rect:p1'))).toBe(true)
  })
  it('全空草稿自动清除，不产生恢复提示', () => {
    saveFormDraft('u1', 'rect:p1', { title: 'x', area: 'y' }, keys)
    saveFormDraft('u1', 'rect:p1', { title: '', area: '  ' }, keys)
    expect(peekFormDraft('u1', 'rect:p1', keys)).toBeNull()
    expect(store.size).toBe(0)
  })
  it('丢弃草稿后不再可读，损坏或超长字段失败关闭', () => {
    saveFormDraft('u1', 'rect:p1', { title: 'x' }, keys)
    clearFormDraft('u1', 'rect:p1')
    expect(peekFormDraft('u1', 'rect:p1', keys)).toBeNull()
    store.set(formDraftKey('u1', 'rect:p1'), '{bad json')
    expect(peekFormDraft('u1', 'rect:p1', keys)).toBeNull()
    saveFormDraft('u1', 'rect:p1', { title: 'a'.repeat(3000) }, keys)
    expect(peekFormDraft('u1', 'rect:p1', keys)).toBeNull()
  })
})
