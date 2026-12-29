import { describe, expect, it } from 'vitest'
import { createChatMarkdown } from './chatMarkdown'

const md = createChatMarkdown({ html: false })

describe('聊天 Markdown', () => {
  it('紧贴段落的分隔线保持为分隔线', () => {
    const html = md.render('**响应式处理**\n在移动端，导航变成汉堡菜单。\n---\n\n优化建议')
    expect(html).not.toContain('<h2>')
    expect(html).toContain('<hr>')
    expect(html).toContain('<strong>响应式处理</strong>')
  })

  it('保留常规标题和代码块中的分隔线', () => {
    expect(md.render('## 标题')).toContain('<h2>标题</h2>')
    expect(md.render('```css\na\n---\n```')).not.toContain('<hr>')
  })
})
