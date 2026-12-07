export const MAX_FILE_BYTES = 50 * 1024 * 1024
export const ACCEPTED_IMAGES = '.jpg,.jpeg,.png,.webp,.gif,.bmp,.heic,.heif,.avif,.tif,.tiff,image/jpeg,image/png,image/webp,image/gif,image/bmp,image/heic,image/heif,image/avif,image/tiff'
const allowedMime = new Set(['image/jpeg', 'image/png', 'image/webp', 'image/gif', 'image/bmp', 'image/x-ms-bmp', 'image/heic', 'image/heif', 'image/avif', 'image/tiff'])
const allowedExtension = /\.(jpe?g|png|webp|gif|bmp|heic|heif|avif|tiff?)$/i

export function validateImage(file: Pick<File, 'name' | 'size' | 'type'>): string | null {
  if (file.size <= 0) return '文件为空，请重新选择。'
  if (file.size > MAX_FILE_BYTES) return '文件超过 50 MiB，请重新选择。'
  if (file.type ? !allowedMime.has(file.type.toLowerCase()) : !allowedExtension.test(file.name)) return '不支持此文件格式，请选择 JPG、PNG、WebP、GIF、BMP、HEIC、HEIF、AVIF 或 TIFF 图片。'
  return null
}

export function formatBytes(bytes: number): string { return `${(bytes / 1024 / 1024).toFixed(2)} MiB` }
