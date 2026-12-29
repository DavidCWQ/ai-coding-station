import { beforeEach, describe, expect, it, vi } from 'vitest'

describe('思考开关偏好', () => {
  beforeEach(() => {
    const storage = new Map<string, string>()
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => storage.get(key) ?? null,
      setItem: (key: string, value: string) => storage.set(key, value),
      removeItem: (key: string) => storage.delete(key),
    })
    vi.resetModules()
  })

  it('没有记录时默认关闭，打开后写入浏览器', async () => {
    const { useReasoningPreference } = await import('./reasoningPreference')
    const reasoning = useReasoningPreference()
    expect(reasoning.value).toBe(false)
    reasoning.value = true
    await vi.waitFor(() => expect(localStorage.getItem('acs-site-reasoning')).toBe('1'))
  })

  it('刷新后沿用上次打开的选择', async () => {
    localStorage.setItem('acs-site-reasoning', '1')
    const { useReasoningPreference } = await import('./reasoningPreference')
    expect(useReasoningPreference().value).toBe(true)
  })
})
