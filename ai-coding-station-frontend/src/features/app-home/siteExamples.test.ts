import { describe, expect, it } from 'vitest'
import { featuredExamples, placeholderFor, promptToCreate, rotatingExamples } from './siteExamples'

describe('应用工坊示例', () => {
  it('四个按钮和六条轮换示例互不重复，并覆盖网站、幻灯片、游戏、说明和资料来源', () => {
    const all = [...featuredExamples, ...rotatingExamples]
    expect(featuredExamples).toHaveLength(4)
    expect(rotatingExamples).toHaveLength(6)
    expect(new Set(all.map(item => item.title)).size).toBe(10)
    expect(featuredExamples.map(item => item.kind)).toEqual(['官网', '幻灯片', '小游戏', '说明'])
    expect(all.some(item => item.prompt.includes('来源'))).toBe(true)
    expect(all.every(item => item.prompt.length > item.title.length)).toBe(true)
  })

  it('占位文案带上当前示例，空输入回车创建这条示例', () => {
    const current = rotatingExamples[0]!
    expect(placeholderFor(current)).toBe('描述你想做的内容，我会按网页来做，比如：社区花店 ……')
    expect(promptToCreate('   ', current)).toBe(current.prompt)
    expect(promptToCreate(' 做一家面包店 ', current)).toBe('做一家面包店')
  })
})
