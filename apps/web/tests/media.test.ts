import { describe, expect, it } from 'vitest'
import { MAX_FILE_BYTES, validateImage } from '../src/lib/media'

const image = (size: number, type = 'image/jpeg', name = '现场照片.jpg') => ({ size, type, name })
describe('照片选择边界', () => {
  it('允许恰好50MiB，拒绝超过1字节的文件', () => {
    expect(MAX_FILE_BYTES).toBe(52428800)
    expect(validateImage(image(MAX_FILE_BYTES))).toBeNull()
    expect(validateImage(image(MAX_FILE_BYTES + 1))).toContain('超过 50 MiB')
  })
  it('拒绝空文件', () => { expect(validateImage(image(0))).toContain('文件为空') })
  it('系统不提供MIME时允许支持的扩展名', () => {
    expect(validateImage(image(100, '', '现场原图.HEIC'))).toBeNull()
    expect(validateImage(image(100, '', '现场原图.TIFF'))).toBeNull()
  })
  it('明确的非图片MIME不能借助jpg后缀通过', () => { expect(validateImage(image(100, 'application/x-msdownload', '应用.jpg'))).toContain('不支持') })
  it('拒绝SVG与未知格式，避免将任意image类型视为支持格式', () => {
    expect(validateImage(image(100, 'image/svg+xml', '图形.svg'))).toContain('不支持')
    expect(validateImage(image(100, '', '文件.bin'))).toContain('不支持')
  })
  it.each(['image/jpeg', 'image/png', 'image/webp', 'image/gif', 'image/bmp', 'image/heic', 'image/heif', 'image/avif', 'image/tiff'])('允许支持格式 %s', (type) => { expect(validateImage(image(100, type))).toBeNull() })
})
