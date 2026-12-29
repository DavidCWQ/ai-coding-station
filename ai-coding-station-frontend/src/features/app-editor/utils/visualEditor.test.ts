import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { describe, expect, it, vi } from 'vitest'
import { getUrlOrigin, isTrustedVisualEditorMessage, parseElementSelectedFromMessage } from './visualEditor'

describe('跨域预览编辑桥', () => {
  const origin = 'https://preview.example.org'
  const parentOrigin = 'https://app.example.org'

  it('父页同时验证当前预览窗口与来源，拒绝不透明来源', () => {
    const source = {} as Window
    const frame = { contentWindow: source } as HTMLIFrameElement
    const event = { origin, source } as MessageEvent
    expect(isTrustedVisualEditorMessage(event, frame, getUrlOrigin(`${origin}/v1`))).toBe(true)
    expect(isTrustedVisualEditorMessage(event, frame, parentOrigin)).toBe(false)
    expect(isTrustedVisualEditorMessage(event, { contentWindow: {} } as HTMLIFrameElement, origin)).toBe(false)
    expect(getUrlOrigin('data:text/html,hello')).toBeNull()
  })

  it('真实静态脚本只接受父窗口指令，回发既有选区格式，退出时清理选区', () => {
    const parent = { postMessage: vi.fn() }
    const listeners = new Map<string, (event: unknown) => void>()
    const addEventListener = listeners.set.bind(listeners)
    const document = {
      currentScript: { dataset: { parentOrigin } },
      addEventListener, removeEventListener: listeners.delete.bind(listeners),
    }
    class Element {
      tagName = 'IMG'
      classList = ['banner']
      style = { outline: 'none' }
      getBoundingClientRect() { return { toJSON: () => ({}) } }
    }
    const source = readFileSync('public/site-editor.js', 'utf8')
    runInNewContext(source, { document, window: { parent, addEventListener }, URL, Element })
    const command = listeners.get('message')!
    const data = { type: 'visual-editor-command', active: true }
    command({ origin, source: parent, data })
    command({ origin: parentOrigin, source: {}, data })
    expect(listeners.has('click')).toBe(false)
    command({ origin: parentOrigin, source: parent, data })
    const target = new Element()
    listeners.get('click')!({ target, preventDefault: vi.fn(), stopImmediatePropagation: vi.fn() })
    const [message, recipient] = parent.postMessage.mock.calls[0]!
    expect(recipient).toBe(parentOrigin)
    expect(parseElementSelectedFromMessage(message)).toEqual({
      tag: 'img', tagPath: ['img'], xpath: '/img[1]', classList: ['banner'],
    })
    command({ origin: parentOrigin, source: parent, data: { ...data, active: false } })
    expect(listeners.has('click')).toBe(false)
    expect(target.style.outline).toBe('none')
  })
})
