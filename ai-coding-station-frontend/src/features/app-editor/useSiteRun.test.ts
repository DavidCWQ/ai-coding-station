import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { confirmDeploy, prepareDeploy, workflowInfo, workflowTrace } from '@/api/siteWorkflow'
import { joinDrafts, stageLabel, useSiteRun } from './useSiteRun'
import { appendCommittedVersion } from './utils/appPreview'

const request = vi.hoisted(() => vi.fn())
vi.mock('@/request', () => ({ default: request }))

const app = '999999999999999991'
const sid = '999999999999999992'
const base = '999999999999999993'
const success = {
  runId: 'run', attempt: 2, stage: 'COMMIT', status: 'SUCCEEDED' as const,
  userMessageId: '999999999999999994', messageId: '999999999999999995',
  baseMessageId: base, previewUrl: '/api/site/preview', content: '已完成',
}
const task = { message: '改成绿色', baseMessageId: base, selectedElement: { tag: 'h1' } }
const fetchMock = vi.fn()
const api = (data: unknown) => ({ data: { code: 0, data } })
const start = (ctl = new AbortController(), appId = app) => useSiteRun(appId, ctl.signal, vi.fn())
const frame = (event: string, seq: number, data = {}) =>
  `event: ${event}\r\ndata: ${JSON.stringify({ runId: 'run', attempt: 1, seq, ...data })}\r\n\r\n`

function response(text: string) {
  const bytes = new TextEncoder().encode(text)
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      // 故意把中文、事件名、CRLF 都拆到不同的读取块。
      for (const byte of bytes) controller.enqueue(Uint8Array.of(byte))
      controller.close()
    },
  })
  return new Response(body, { headers: { 'Content-Type': 'text/event-stream' } })
}

beforeEach(() => {
  const storage = new Map<string, string>()
  vi.stubGlobal('sessionStorage', {
    getItem: (key: string) => storage.get(key) ?? null,
    setItem: (key: string, value: string) => storage.set(key, value),
    removeItem: (key: string) => storage.delete(key),
  })
  vi.stubGlobal('fetch', fetchMock)
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.resetAllMocks()
  vi.useRealTimers()
})

describe('建站流和任务恢复', () => {
  it('从 V1 续改追加 V4，重放、问答和失败不影响 V1 至 V3', () => {
    const original = [base, '2', '3'].map(messageId => ({ messageId, previewUrl: `/api/${messageId}` }))
    const versions = [...original]
    expect(appendCommittedVersion(versions, success)).toBe(3)
    expect(appendCommittedVersion(versions, success)).toBe(3)
    expect(appendCommittedVersion(versions, { ...success, messageId: '5', previewUrl: undefined })).toBe(-1)
    expect(appendCommittedVersion(versions, { ...success, messageId: '6', status: 'FAILED' })).toBe(-1)
    expect(versions).toEqual([...original, {
      messageId: success.messageId, baseMessageId: base, previewUrl: success.previewUrl,
    }])
  })

  it('拆分 UTF-8 与 CRLF，忽略心跳、重复帧、其他任务与旧尝试，修复仅替换临时内容', async () => {
    fetchMock.mockResolvedValue(response(
      frame('started', 1) + frame('delta', 2, { d: '错误代码' }) + ': ping\r\n\r\n' +
      frame('retry', 3, { error: '语法错误' }) + frame('reset', 1, { attempt: 2 }) +
      frame('stage', 2, { attempt: 2, stage: 'BUILD', d: '阶段说明' }) +
      frame('delta', 3, { attempt: 2, d: '新代码', r: '新推理' }) +
      frame('delta', 3, { attempt: 2, d: '重复' }) + frame('delta', 4, { d: '迟到' }) +
      frame('delta', 5, { runId: 'other', attempt: 2, d: '串流' }) +
      frame('result', 6, success) + frame('done', 7),
    ))
    const run = start()
    const result = await run.execute(sid, task)
    expect(JSON.parse(fetchMock.mock.calls[0]![1].body)).toMatchObject({
      appId: app, sessionId: sid, protocolVersion: 2, ...task, requestId: expect.any(String),
    })
    expect(result?.result).toMatchObject(success)
    expect(run.draft.value).toEqual({ content: '新代码', reasoning: '新推理' })
    expect(run.attempt.value).toBe(2)
    expect(request).not.toHaveBeenCalled()
  })

  it('并行 agent 的草稿不串文件，重试只清空要重做的部分，过程随帧更新', async () => {
    const trace = { stages: [], repairs: [], assets: [], agents: [{ agent: 'css', attempt: 2, status: 'running' }] }
    fetchMock.mockResolvedValue(response(
      frame('delta', 1, { agent: 'html', d: '```html\n<p>\n```' }) +
      frame('delta', 2, { agent: 'js', d: '```js\nlet' }) + frame('delta', 3, { agent: 'css', d: '```css\nbo' }) +
      frame('delta', 4, { agent: 'js', d: ' x\n```' }) + frame('delta', 5, { agent: 'css', d: 'dy{' }) +
      frame('retry', 6, { reason: 'style.css：截断' }) + frame('reset', 1, { attempt: 2, agents: ['css'] }) +
      frame('agent', 2, { attempt: 2, agent: 'css', trace }) +
      frame('delta', 3, { attempt: 2, agent: 'css', d: '```css\np{}\n```' }) +
      frame('failed', 4, { attempt: 2, stage: 'BUILD', error: '停止' }),
    ))
    const run = start()
    await run.execute(sid, task)
    expect(run.draft.value.content).toBe('```html\n<p>\n```\n\n```css\np{}\n```\n\n```js\nlet x\n```')
    expect(run.trace.value).toEqual(trace)
    expect(run.traceId.value).toBe(JSON.parse(fetchMock.mock.calls[0]![1].body).requestId)
    expect(joinDrafts({ css: { content: '```css\nbody{', reasoning: '样式' }, js: { content: '```js', reasoning: '脚本' } }))
      .toEqual({ content: '```css\nbody{\n```\n\n```js', reasoning: '样式\n\n脚本' })
  })

  it('断线恢复时仍能按同一任务查看过程', async () => {
    request.mockResolvedValueOnce(api(success)).mockResolvedValueOnce(api({ runId: 'run', status: 'SUCCEEDED' }))
    sessionStorage.setItem(`site-run:${app}:${sid}`, 'saved-id')
    const run = start()
    await run.execute(sid)
    expect(run.traceId.value).toBe('saved-id')
    await workflowTrace(app, { requestId: run.traceId.value }, new AbortController().signal)
    expect(request).toHaveBeenLastCalledWith('/app/workflow/trace', expect.objectContaining({
      params: { appId: app, requestId: 'saved-id' },
    }))
  })

  it('兼容字符串序号的事件帧', async () => {
    fetchMock.mockResolvedValue(response(
      frame('stage', 1, { seq: '1', attempt: 2, stage: 'REPAIR' }) + frame('delta', 2, { seq: '2', attempt: 2, r: '思考' }) +
      frame('result', 3, { ...success, seq: '3' }),
    ))
    const run = start()
    expect((await run.execute(sid, task))?.result).toMatchObject(success)
    expect(run.draft.value.reasoning).toBe('思考')
    expect(request).not.toHaveBeenCalled()
  })

  it.each(['', frame('done', 3)])('流结束没有 result 时只查状态，不重发或依赖临时正文 %s', async end => {
    vi.useFakeTimers()
    fetchMock.mockResolvedValue(response(frame('delta', 1, { d: '<html>' }) + end))
    request.mockResolvedValueOnce(api({ ...success, status: 'RUNNING', stage: 'SMOKE' }))
      .mockResolvedValueOnce(api(success))
    const run = start()
    const result = run.execute(sid, task)
    await vi.advanceTimersByTimeAsync(0)
    expect(run.busy.value).toBe(true)
    expect(stageLabel(run.stage.value)).toBe('浏览器冒烟测试')
    await vi.advanceTimersByTimeAsync(2000)
    expect((await result)?.result).toEqual(success)
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(request).toHaveBeenCalledTimes(2)
    expect(request).toHaveBeenCalledWith('/app/workflow/status', expect.objectContaining({
      params: { appId: app, requestId: JSON.parse(fetchMock.mock.calls[0]![1].body).requestId },
    }))
    expect(run.pendingId(sid)).toBe('')
  })

  it('切换应用后隔离迟到结果，刷新只恢复同一应用、会话的任务', async () => {
    const ctl = new AbortController()
    const run = start(ctl)
    fetchMock.mockResolvedValue(response(frame('result', 1, success)))
    const old = run.execute(sid, task, true)
    const id = run.pendingId(sid)
    ctl.abort()
    expect(await old).toBeUndefined()
    expect(start(undefined, '42').pendingId(sid)).toBe('')
    const resumed = start()
    expect(resumed.pendingId('42')).toBe('')
    expect(resumed.pendingId(sid)).toBe(id)
    request.mockResolvedValue(api(success))
    expect((await resumed.execute(sid))?.result).toEqual(success)
    expect(resumed.initialAttempted(sid)).toBe(true)
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('停止请求与提交竞争时以终态为准', async () => {
    fetchMock.mockImplementation((_url, { signal }) => new Promise((_resolve, reject) => {
      signal.addEventListener('abort', () => reject(new Error('aborted')))
    }))
    request.mockResolvedValueOnce(api(true)).mockResolvedValueOnce(api(success))
    const run = start()
    const pending = run.execute(sid, task)
    const requestId = run.pendingId(sid)
    await run.cancel()
    expect(request).toHaveBeenCalledWith('/app/workflow/cancel', expect.objectContaining({
      method: 'POST', data: { appId: app, requestId },
    }))
    expect((await pending)?.result).toEqual(success)
    expect(run.busy.value).toBe(false)
  })

  it('失败只保留手动重试入口，重试使用新请求 ID 并沿用 retryOf', async () => {
    const run = start()
    const retry = { message: '换颜色', retryOf: base }
    fetchMock.mockResolvedValueOnce(response(frame('failed', 1, { stage: 'BUILD', error: '语法错误' })))
      .mockResolvedValueOnce(response(frame('result', 1, success)))
    expect((await run.execute(sid, retry))?.result.status).toBe('FAILED')
    expect(run.error.value).toBe('打包站点：语法错误')
    expect(run.failedTask.value).toEqual(retry)
    expect(run.pendingTask.value).toBeUndefined()
    await run.execute(sid, run.failedTask.value)
    const bodies = fetchMock.mock.calls.map(call => JSON.parse(call[1].body))
    expect(bodies[1]).toMatchObject(retry)
    expect(bodies[1].requestId).not.toBe(bodies[0].requestId)
    expect(request).not.toHaveBeenCalled()
  })
})

describe('工作流分流和确认发布', () => {
  const signal = new AbortController().signal
  const prepared = { messageId: base, confirmationId: 'confirm', deployUrl: 'https://example.org', previewUrl: '/api/site/v1' }

  it('仅明确的 enabled=false 允许旧路径；缺失标志或只读状态不回退', async () => {
    request.mockResolvedValueOnce(api({})).mockResolvedValueOnce(api({ enabled: true, versions: [] }))
      .mockResolvedValueOnce(api({ enabled: false }))
    await expect(workflowInfo(app, sid, signal)).rejects.toThrow()
    await expect(workflowInfo(app, sid, signal)).rejects.toThrow()
    expect((await workflowInfo(app, sid, signal)).enabled).toBe(false)
  })

  it('准备只返回预览，确认才调用发布，确认 ID 与目标版本绑定', async () => {
    request.mockResolvedValueOnce(api(prepared)).mockResolvedValueOnce(api(prepared.deployUrl))
    const target = await prepareDeploy(app, base, signal)
    expect(request).toHaveBeenCalledTimes(1)
    expect(request.mock.calls[0]![0]).toBe('/app/deploy/prepare')
    expect(await confirmDeploy(app, target, signal)).toBe(prepared.deployUrl)
    expect(request).toHaveBeenLastCalledWith('/app/deploy', expect.objectContaining({
      method: 'POST', data: { appId: app, messageId: base, confirmationId: 'confirm' },
    }))
  })

  it('目标错位时拒绝确认', async () => {
    request.mockResolvedValueOnce(api(prepared))
    await expect(prepareDeploy(app, '42', signal)).rejects.toThrow('发布目标')
    expect(request).toHaveBeenCalledTimes(1)
  })
})
