import { describe, expect, it } from 'vitest'

import { isExternalAvatarUrl } from './avatarCache'

describe('头像地址', () => {
  it('只把 http 和 https 外链当成需要落到本站的头像', () => {
    expect(isExternalAvatarUrl('https://cdn.example/a.png')).toBe(true)
    expect(isExternalAvatarUrl(' http://cdn.example/a.png ')).toBe(true)
    expect(isExternalAvatarUrl('/api/avatars/12.png?v=abc')).toBe(false)
    expect(isExternalAvatarUrl('')).toBe(false)
    expect(isExternalAvatarUrl(null)).toBe(false)
  })
})
