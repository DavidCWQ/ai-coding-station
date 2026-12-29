// Only loaded by preview responses. No platform cookies or app state are needed.
;(() => {
  'use strict'
  const origin = document.currentScript?.dataset.parentOrigin
  if (!origin || window.parent === window) return
  let parentOrigin
  try {
    const url = new URL(origin)
    if (!['https:', 'http:'].includes(url.protocol)) return
    parentOrigin = url.origin
  } catch {
    return
  }

  let active = false
  let hovered = null
  let selected = null
  const outlines = new WeakMap()

  function highlight(el, style) {
    if (!el) return
    if (style) {
      if (!outlines.has(el)) outlines.set(el, [el.style.outline, el.style.outlineOffset])
      el.style.outline = `2px ${style} #1677ff`
      el.style.outlineOffset = '0px'
    } else if (outlines.has(el)) {
      const [outline, offset] = outlines.get(el)
      el.style.outline = outline
      el.style.outlineOffset = offset
      outlines.delete(el)
    }
  }

  function describe(el) {
    const tagPath = []
    const parts = []
    for (let node = el; node && tagPath.length < 512; node = node.parentElement) {
      const tag = node.tagName.toLowerCase()
      tagPath.unshift(tag)
      if (node === document.body || node === document.documentElement) continue
      let index = 1
      for (let sib = node.previousElementSibling; sib; sib = sib.previousElementSibling) {
        if (sib.tagName === node.tagName) index++
      }
      parts.unshift(`${tag}[${index}]`)
    }
    return {
      tag: el.tagName.toLowerCase(),
      tagPath,
      id: el.id || undefined,
      classList: Array.from(el.classList),
      text: el.innerText?.trim().slice(0, 300),
      xpath: el.id && !el.id.includes('"') ? `//*[@id="${el.id}"]` : `/${parts.join('/')}`,
      bounding: el.getBoundingClientRect().toJSON(),
    }
  }

  function clearHover() {
    if (hovered !== selected) highlight(hovered, '')
    hovered = null
  }

  function move(event) {
    const el = event.target
    if (hovered === el) return
    clearHover()
    if (!(el instanceof Element) || el === selected || el === document.documentElement || el === document.body) return
    hovered = el
    highlight(el, 'dashed')
  }

  function select(event) {
    const el = event.target
    if (!(el instanceof Element)) return
    event.preventDefault()
    event.stopImmediatePropagation()
    clearHover()
    highlight(selected, '')
    selected = el
    highlight(el, 'solid')
    window.parent.postMessage({ type: 'element-selected', payload: describe(el) }, parentOrigin)
  }

  window.addEventListener('message', (event) => {
    if (event.source !== window.parent || event.origin !== parentOrigin) return
    const command = event.data
    if (command?.type !== 'visual-editor-command' || typeof command.active !== 'boolean') return
    if (active === command.active) return
    active = command.active
    if (active) {
      document.addEventListener('mousemove', move, true)
      document.addEventListener('mouseleave', clearHover, true)
      document.addEventListener('click', select, true)
    } else {
      document.removeEventListener('mousemove', move, true)
      document.removeEventListener('mouseleave', clearHover, true)
      document.removeEventListener('click', select, true)
      clearHover()
      highlight(selected, '')
      selected = null
    }
  })
})()
