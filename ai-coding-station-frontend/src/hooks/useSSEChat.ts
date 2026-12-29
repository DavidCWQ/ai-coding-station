import { apiLongId, assertValidId } from '@/utils/id'
import { getApiUrl } from '@/config/env'
import type { AgentName, RunTrace, SiteResult, SiteRunRequest } from '@/api/siteWorkflow'

export type ChatStreamDelta = { kind: 'content' | 'reasoning'; text: string }

function emitSseData(raw: string, onDelta: (delta: ChatStreamDelta) => void) {
  if (!raw || raw === '[DONE]') return
  try {
    const j = JSON.parse(raw) as { d?: string; r?: string }
    if (typeof j.r === 'string' && j.r.length > 0) {
      onDelta({ kind: 'reasoning', text: j.r })
      return
    }
    if (typeof j.d === 'string' && j.d.length > 0) {
      onDelta({ kind: 'content', text: j.d })
    }
  } catch {
    onDelta({ kind: 'content', text: raw })
  }
}

async function readErrorMessage(res: Response): Promise<string> {
  const text = (await res.text().catch(() => '')).trim()
  if (text.startsWith('{')) {
    try {
      const body = JSON.parse(text) as { message?: unknown }
      if (typeof body.message === 'string' && body.message.trim()) {
        return body.message.trim()
      }
    } catch {
      // 响应不是 JSON 时沿用原文
    }
  }
  return text || `请求失败 ${res.status}`
}

function buildChatGenCodeUrl(): string {
  return getApiUrl('/app/chat/genCode')
}

export type SiteFrame = {
  event: 'started' | 'stage' | 'agent' | 'delta' | 'retry' | 'reset' | 'result' | 'done' | 'failed' | 'cancelled'
  runId: string
  attempt: number
  seq: number
  stage?: string
  error?: string
  d?: string
  r?: string
  agent?: AgentName
  /** reset 帧：只清空这些 agent 的草稿，为空则全部清空 */
  agents?: AgentName[]
  trace?: RunTrace
} & Partial<SiteResult>

function parseSiteFrame(block: string): SiteFrame | undefined {
  let event = ''
  const data: string[] = []
  for (const line of block.split(/\r?\n/)) {
    if (line.startsWith('event:')) event = line.slice(6).trim()
    if (line.startsWith('data:')) data.push(line.slice(5).trimStart())
  }
  if (!data.length || !/^(started|stage|agent|delta|retry|reset|result|done|failed|cancelled)$/.test(event)) return
  const frame = JSON.parse(data.join('\n'))
  for (const key of ['attempt', 'seq']) {
    if (typeof frame?.[key] === 'string' && /^\d+$/.test(frame[key])) frame[key] = Number(frame[key])
  }
  if (typeof frame?.runId !== 'string' || !frame.runId ||
    !Number.isInteger(frame.attempt) || !Number.isInteger(frame.seq)) return
  return { ...frame, event }
}

/** 业务拒绝可直接提示；传输错误、无 result 的 done 和 EOF 均须按 requestId 查终态。 */
export class SiteRequestRejected extends Error {}

export async function streamSiteRun(
  request: SiteRunRequest,
  onFrame: (frame: SiteFrame) => void,
  signal: AbortSignal,
): Promise<SiteResult | undefined> {
  const res = await fetch(buildChatGenCodeUrl(), {
    method: 'POST', credentials: 'include', signal,
    headers: { Accept: 'text/event-stream', 'Content-Type': 'application/json' },
    body: JSON.stringify({ ...request, protocolVersion: 2 }),
  })
  if (!res.ok || res.headers.get('content-type')?.includes('application/json')) {
    const error = await readErrorMessage(res)
    if (res.status >= 500 || res.status === 408) throw new Error(error)
    throw new SiteRequestRejected(error)
  }
  const reader = res.body?.getReader()
  if (!reader) return
  const decoder = new TextDecoder()
  let buffer = ''
  let runId = ''
  let attempt = -1
  let seq = -1
  try {
    while (!signal.aborted) {
      const { done, value } = await reader.read()
      buffer += decoder.decode(value, { stream: !done })
      const blocks = buffer.split(/\r?\n\r?\n/)
      buffer = done ? '' : blocks.pop() ?? ''
      for (const block of blocks) {
        if (signal.aborted) return
        const frame = parseSiteFrame(block)
        if (!frame) continue
        runId ||= frame.runId
        if (frame.runId !== runId || frame.attempt < attempt ||
          (frame.attempt === attempt && frame.seq <= seq)) continue
        attempt = frame.attempt
        seq = frame.seq
        onFrame(frame)
        if (frame.event === 'done') return
        if (frame.event === 'result' && frame.status === 'SUCCEEDED') {
          return { ...frame, status: 'SUCCEEDED', stage: frame.stage ?? '' }
        }
        if (frame.event === 'failed' || frame.event === 'cancelled') {
          return { ...frame, status: frame.event === 'failed' ? 'FAILED' : 'CANCELLED', stage: frame.stage ?? '' }
        }
      }
      if (done) return
    }
  } finally {
    void reader.cancel().catch(() => {})
  }
}

/**
 * 调用 POST /app/chat/genCode (SSE)，解析 Spring 下发的 data: {"d":"..."} 或 {"r":"..."}
 */
export async function streamChatGenCode(
  appId: string,
  sessionId: string,
  message: string,
  onDelta: (delta: ChatStreamDelta) => void,
  options?: { signal?: AbortSignal; reasoning?: boolean },
): Promise<void> {
  assertValidId(appId)
  assertValidId(sessionId)
  const url = buildChatGenCodeUrl()

  const res = await fetch(url, {
    method: 'POST',
    credentials: 'include',           // 携带 Cookie（保持登录状态）
    signal: options?.signal,
    headers: {
      Accept: 'text/event-stream',
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({
      appId,
      sessionId,
      message,
      reasoning: options?.reasoning === true,
    }),
  })

  if (!res.ok) {
    throw new Error(await readErrorMessage(res))
  }

  const reader = res.body?.getReader()
  if (!reader) {
    throw new Error('无法读取响应流')
  }

  const decoder = new TextDecoder()
  let buffer = ''

  const processBlock = (block: string) => {
    const lines = block.split(/\r?\n/)
    for (const line of lines) {
      if (!line.startsWith('data:')) continue
      emitSseData(line.slice(5).trim(), onDelta)
    }
  }

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const parts = buffer.split(/\n\n/)
    buffer = parts.pop() ?? ''
    for (const p of parts) {
      processBlock(p)
    }
  }
  if (buffer.trim()) {
    processBlock(buffer)
  }
}

function buildAgentChatStreamUrl(): string {
  return getApiUrl('/agent/chat/stream')
}

/**
 * 调用 POST /agent/chat/stream (SSE)，解析 Spring 下发的 data: {"d":"..."} 或 {"r":"..."}，直至流结束（含 event: done）
 */
export async function streamAgentChat(
  agentCode: string,
  sessionId: string,
  message: string,
  onDelta: (delta: ChatStreamDelta) => void,
  options?: { signal?: AbortSignal; rewriteUserMessageId?: string },
): Promise<void> {
  assertValidId(sessionId)
  const code = String(agentCode || '').trim()
  if (!code) {
    throw new Error('智能体编码无效')
  }
  const url = buildAgentChatStreamUrl()

  const res = await fetch(url, {
    method: 'POST',
    credentials: 'include',
    signal: options?.signal,
    headers: {
      Accept: 'text/event-stream',
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({
      agentCode: code,
      sessionId: apiLongId(sessionId),
      message,
      rewriteUserMessageId: options?.rewriteUserMessageId
        ? apiLongId(options.rewriteUserMessageId)
        : undefined,
    }),
  })

  if (!res.ok) {
    throw new Error(await readErrorMessage(res))
  }

  const reader = res.body?.getReader()
  if (!reader) {
    throw new Error('无法读取响应流')
  }

  const decoder = new TextDecoder()
  let buffer = ''

  const processBlock = (block: string) => {
    const lines = block.split(/\r?\n/)
    for (const line of lines) {
      if (!line.startsWith('data:')) continue
      emitSseData(line.slice(5).trim(), onDelta)
    }
  }

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const parts = buffer.split(/\n\n/)
    buffer = parts.pop() ?? ''
    for (const p of parts) {
      processBlock(p)
    }
  }
  if (buffer.trim()) {
    processBlock(buffer)
  }
}
