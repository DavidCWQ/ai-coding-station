import request from '@/request'

/** 把已经下载好的头像交给服务器保存，返回本站地址。 */
export async function uploadMyAvatar(file: Blob, options?: { [key: string]: any }) {
  const formData = new FormData()
  formData.append('file', file, 'avatar')
  return request<API.BaseResponseString>('/user/avatar', {
    method: 'POST',
    data: formData,
    ...(options || {}),
  })
}
