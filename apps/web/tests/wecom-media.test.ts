import { afterEach, describe, expect, it, vi } from 'vitest'
import { chooseAlbum, decodeLocalImage, inWecom, localImageData, normalizeLocalIds } from '../src/lib/wecom-media'
import type { WecomImageSdk } from '../src/lib/wecom-media'

function sdk(): WecomImageSdk { return { config: vi.fn(), ready: vi.fn(), error: vi.fn(), chooseImage: vi.fn(), getLocalImgData: vi.fn() } }
afterEach(() => vi.useRealTimers())
describe('企微相册', () => {
  it('仅在企微启用原生相册', () => {
    expect(inWecom('Android MicroMessenger wxwork/4.1')).toBe(true)
    expect(inWecom('iPhone MicroMessenger')).toBe(false)
  })
  it('只打开相册并一次接收多张原图', async () => {
    const wx = sdk()
    vi.mocked(wx.chooseImage).mockImplementation(options => {
      expect(options.sourceType).toEqual(['album']); expect(options.count).toBe(9)
      expect(options.sizeType).toEqual(['original'])
      options.success({ localIds: ['wxlocalresource://one', 'wxlocalresource://two'] })
    })
    expect(await chooseAlbum(wx)).toHaveLength(2)
  })
  it('兼容企微把 localIds 返回为 JSON 字符串或单个本地 ID', async () => {
    const wx = sdk()
    vi.mocked(wx.chooseImage).mockImplementation(options => options.success({ localIds: '["local-id-a", "local-id-b"]' }))
    expect(await chooseAlbum(wx)).toEqual(['local-id-a', 'local-id-b'])
    expect(normalizeLocalIds('weixin://one')).toEqual(['weixin://one'])
  })
  it('取消无错误也不增加图片', async () => {
    const wx = sdk(); vi.mocked(wx.chooseImage).mockImplementation(options => options.cancel())
    expect(await chooseAlbum(wx)).toEqual([])
  })
  it('原生失败与超时可重试，拒绝远程链接', async () => {
    const wx = sdk(); vi.mocked(wx.chooseImage).mockImplementation(options => options.fail())
    await expect(chooseAlbum(wx)).rejects.toThrow('相册')
    vi.mocked(wx.chooseImage).mockImplementation(options => options.success({ localIds: ['https://example.invalid/photo.jpg'] }))
    await expect(chooseAlbum(wx)).rejects.toThrow('相册')
    vi.useFakeTimers(); vi.mocked(wx.chooseImage).mockImplementation(() => {})
    const pending = expect(chooseAlbum(wx)).rejects.toThrow('相册'); await vi.advanceTimersByTimeAsync(180_000); await pending
  })
  it.each([
    { value: [] },
    { value: '' },
    { value: '[' },
    { value: '{"localIds":[]}' },
    { value: '["https://example.invalid/photo.jpg"]' },
    { value: ['data:image/jpeg;base64,AQID'] },
    { value: ['javascript:alert(1)'] },
    { value: ['//example.invalid/photo.jpg'] },
    { value: ['local\nvalue'] },
    { value: [null] },
    { value: ['a'.repeat(4097)] },
    { value: Array(10).fill('local-id') },
  ])('拒绝空、非法 JSON、超限或危险/远程 localId：$value', ({ value }) => {
    expect(normalizeLocalIds(value)).toBeNull()
  })
  it('保留本地不透明ID、content协议和单斜线weixin格式', () => {
    expect(normalizeLocalIds(['local-id-a', 'content://media/external/images/media/1', 'weixin:/resourceid/one']))
      .toEqual(['local-id-a', 'content://media/external/images/media/1', 'weixin:/resourceid/one'])
  })
  it('格式错误不会误报为照片权限不足', async () => {
    const wx = sdk()
    vi.mocked(wx.chooseImage).mockImplementation(options => options.success({ localIds: null }))
    await expect(chooseAlbum(wx)).rejects.toThrow('数据格式无法识别')
  })
  it('iOS原始base64和非标准jgp均转成受控blob', async () => {
    for (const value of ['AQID', 'data:image/jgp;base64,AQID', 'data:image/jpg;base64,AQID', 'data:image/jpeg;base64,AQID\n']) {
      const blob = decodeLocalImage(value)
      expect(blob.type).toBe('image/jpeg'); expect(blob.size).toBe(3)
      expect([...new Uint8Array(await blob.arrayBuffer())]).toEqual([1, 2, 3])
    }
  })
  it.each(['data:image/svg+xml;base64,AQID', 'data:text/html;base64,AQID', 'data:image/jpeg;base64,', '!!!!'])('拒绝不支持或空内容 %s', value => {
    expect(() => decodeLocalImage(value)).toThrow()
  })
  it('iOS读取错误、取消和无回调有明确结果', async () => {
    const wx = sdk()
    vi.mocked(wx.getLocalImgData).mockImplementation(options => options.success({ localData: 'data:image/png;base64,AQID' }))
    expect((await localImageData(wx, 'weixin://one')).type).toBe('image/png')
    vi.mocked(wx.getLocalImgData).mockImplementation(options => options.cancel())
    await expect(localImageData(wx, 'weixin://one')).rejects.toThrow('无法读取')
    vi.useFakeTimers(); vi.mocked(wx.getLocalImgData).mockImplementation(() => {})
    const pending = expect(localImageData(wx, 'weixin://one')).rejects.toThrow('无法读取')
    await vi.advanceTimersByTimeAsync(15_000); await pending
  })
})
