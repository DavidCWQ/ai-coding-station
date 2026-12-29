import { uploadMyAvatar } from '@/api/userAvatar'

const MAX_AVATAR_BYTES = 2 * 1024 * 1024

export function isExternalAvatarUrl(url?: string | null): boolean {
  return /^https?:\/\//i.test((url ?? '').trim())
}

/** 外链头像由浏览器取回再交给本站保存。服务器访问不了原图床时，这一步仍然能落盘。 */
export async function cacheRemoteAvatar(url: string): Promise<string> {
  const response = await fetch(url.trim(), {
    mode: 'cors',
    credentials: 'omit',
    referrerPolicy: 'no-referrer',
  })
  if (!response.ok) {
    throw new Error('头像下载失败')
  }
  const blob = await response.blob()
  if (blob.size <= 0 || blob.size > MAX_AVATAR_BYTES) {
    throw new Error('头像不能超过 2MB')
  }
  const uploaded = await uploadMyAvatar(blob)
  const stored = uploaded.data?.data
  if (!stored) {
    throw new Error('头像保存失败')
  }
  return stored
}
