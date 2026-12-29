import { computed, ref, shallowRef } from 'vue'
import {
  cancelWorkflow, workflowStatus, type AgentName, type RunTrace, type SiteResult, type SiteTask,
} from '@/api/siteWorkflow'
import { SiteRequestRejected, streamSiteRun, type SiteFrame } from '@/hooks/useSSEChat'
import { getErrorMessage } from '@/utils/error'

const stages: Record<string, string> = {
  STARTED: '任务已开始', PENDING: '等待执行', QUEUED: '排队中', ROUTE: '分析需求',
  ROUTING: '分析需求', INTENT: '识别意图', PLAN: '规划页面', CONTEXT: '读取基线版本',
  RESEARCH: '搜索资料',
  ASSETS: '收集素材', COLLECT_ASSETS: '收集素材', ASSET: '收集素材',
  GENERATE: '生成代码', GENERATING: '生成代码', MODIFY: '修改页面', REPLACE_IMAGE: '替换图片',
  ANSWER: '组织回复', REPLY: '组织回复', CLARIFY: '确认需求', PARSE: '解析代码',
  STRUCTURE: '检查页面结构', VALIDATE: '校验页面', VALIDATION: '校验页面',
  BUILD: '打包站点', BUILDING: '打包站点', SMOKE: '浏览器冒烟测试', SMOKE_TEST: '浏览器冒烟测试',
  REPAIR: '修复问题', RETRY: '正在重试', COMMIT: '保存版本', COMMITTING: '保存版本',
  ASSET_COLLECTION: '收集素材', STRUCTURE_CHECK: '检查页面结构', CODEGEN: '生成代码',
  VALIDATE_STRUCTURE: '检查页面结构', CHECK: '校验页面', PACKAGE: '打包站点',
  VALIDATE_BUILD: '校验打包结果', VALIDATE_SMOKE: '浏览器冒烟测试', PERSIST: '保存版本',
  DEPLOY: '准备发布', PREVIEW: '准备预览', DONE: '执行完成', SUCCEEDED: '执行完成',
  FAILED: '执行失败', CANCELLED: '已停止', RECOVER: '正在同步任务状态',
}

export function stageLabel(stage: string) {
  return stages[stage?.toUpperCase()] ?? '执行任务'
}

const draftOrder: AgentName[] = ['site', 'html', 'css', 'js']
type Draft = { content: string; reasoning: string }

/** 并行 agent 的草稿各自累积，按固定顺序拼接。未写完的代码块先补上结尾，避免吞掉后面的文件。 */
export function joinDrafts(drafts: Partial<Record<AgentName, Draft>>): Draft {
  const pick = (field: keyof Draft) => draftOrder.map(agent => drafts[agent]?.[field] ?? '').filter(Boolean)
  const parts = pick('content')
  const content = parts.map((text, index) =>
    index < parts.length - 1 && text.split('```').length % 2 === 0 ? text + '\n```' : text)
  return { content: content.join('\n\n'), reasoning: pick('reasoning').join('\n\n') }
}

function newRequestId() {
  // 局域网 HTTP 开发环境可能没有 randomUUID。
  if (crypto.randomUUID) return crypto.randomUUID()
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
}

function waitForPoll(signal: AbortSignal) {
  return new Promise<void>((resolve) => {
    const finish = () => {
      clearTimeout(timer)
      signal.removeEventListener('abort', finish)
      resolve()
    }
    const timer = setTimeout(finish, 2000)
    signal.addEventListener('abort', finish, { once: true })
  })
}

// 仅保留任务标识，不把提示词、选区或源码写入浏览器存储。
function stored(key: string, value?: string) {
  try {
    if (value === '') sessionStorage.removeItem(key)
    else if (value) sessionStorage.setItem(key, value)
    return sessionStorage.getItem(key) ?? ''
  } catch {
    return ''
  }
}

export function useSiteRun(appId: string, signal: AbortSignal, onDelta: () => void) {
  const requestId = ref('')
  const pendingTask = shallowRef<SiteTask>()
  const failedTask = shallowRef<SiteTask>()
  const drafts = ref<Partial<Record<AgentName, Draft>>>({})
  const draft = computed(() => joinDrafts(drafts.value))
  const trace = shallowRef<RunTrace>()
  // 任务结束后 requestId 会清空，查看失败或已停止任务的过程仍需要它。
  const traceId = ref('')
  const stage = ref('')
  const attempt = ref(0)
  const error = ref('')
  const cancelling = ref(false)
  const syncing = ref(false)
  const busy = computed(() => !!requestId.value)
  let stream: AbortController | undefined
  const key = (sessionId: string) => `site-run:${appId}:${sessionId}`
  const initialId = (sessionId: string) => `initial-${appId}-${sessionId}`
  const pendingId = (sessionId: string) => requestId.value || stored(key(sessionId))
  const initialAttempted = (sessionId: string) => !!stored(initialId(sessionId))

  function progress(frame: SiteFrame) {
    if (frame.event === 'reset' && frame.agents?.length) {
      for (const agent of frame.agents) delete drafts.value[agent]
    } else if (frame.event === 'reset' || frame.attempt > attempt.value) {
      drafts.value = {}
    }
    attempt.value = frame.attempt
    if (frame.trace) trace.value = frame.trace
    if (frame.stage) stage.value = frame.stage
    if (frame.event === 'delta') {
      const target = (drafts.value[frame.agent ?? 'site'] ??= { content: '', reasoning: '' })
      if (typeof frame.r === 'string') target.reasoning += frame.r
      if (typeof frame.d === 'string') target.content += frame.d
      onDelta()
    }
  }

  async function poll(id: string) {
    let failures = 0
    stage.value = 'RECOVER'
    while (!signal.aborted) {
      try {
        const state = await workflowStatus(appId, id, signal)
        if (signal.aborted) return
        if (['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(state?.status)) return state
        if (state?.status !== 'RUNNING') throw new Error('未收到有效任务状态')
        stage.value = state.stage || 'RECOVER'
        attempt.value = state.attempt
        failures = 0
      } catch (e) {
        if (signal.aborted) return
        if (++failures >= 3) {
          error.value = `暂时无法确认任务结果：${getErrorMessage(e, '连接失败')}`
          return
        }
      }
      await waitForPoll(signal)
    }
  }

  async function execute(sessionId: string, task?: SiteTask, initial = false) {
    if (signal.aborted || syncing.value || (task && busy.value)) return
    const id = task
      ? initial ? initialId(sessionId) : newRequestId()
      : pendingId(sessionId)
    if (!id) return
    syncing.value = true
    requestId.value = id
    traceId.value = id
    trace.value = undefined
    stored(key(sessionId), id)
    if (initial) stored(initialId(sessionId), '1')
    error.value = ''
    failedTask.value = undefined
    try {
      let result: SiteResult | undefined
      if (task) {
        pendingTask.value = task
        drafts.value = {}
        stage.value = 'STARTED'
        attempt.value = 0
        stream = new AbortController()
        const disconnect = () => stream?.abort()
        signal.addEventListener('abort', disconnect, { once: true })
        try {
          result = await streamSiteRun({ ...task, appId, sessionId, requestId: id }, progress, stream.signal)
        } catch (e) {
          if (e instanceof SiteRequestRejected) {
            result = { status: 'FAILED', runId: '', attempt: attempt.value, stage: stage.value, error: e.message }
          }
          // 连接中断（包括取消后主动断开）不等于服务端失败。
        } finally {
          signal.removeEventListener('abort', disconnect)
          stream = undefined
        }
      }
      result ??= await poll(id)
      if (signal.aborted || !result) return
      stored(key(sessionId), '')
      requestId.value = ''
      attempt.value = result.attempt
      error.value = ''
      if (result.status === 'FAILED' || result.status === 'CANCELLED') {
        failedTask.value = pendingTask.value
        const label = stageLabel(result.stage || stage.value)
        error.value = result.status === 'CANCELLED' ? '本次任务已停止' : `${label}：${result.error || '任务未完成'}`
      }
      const submitted = pendingTask.value
      pendingTask.value = undefined
      return { result, submitted }
    } finally {
      syncing.value = false
      cancelling.value = false
    }
  }

  async function cancel() {
    const id = requestId.value
    if (!id || cancelling.value || signal.aborted) return
    cancelling.value = true
    try {
      await cancelWorkflow(appId, id, signal)
      // 服务端提交可能赢得竞争。中断读流后仍查终态，不能本地判定取消。
      if (id === requestId.value) stream?.abort()
    } catch (e) {
      if (id === requestId.value && !signal.aborted) {
        cancelling.value = false
        error.value = getErrorMessage(e, '停止请求失败，请重试')
      }
    }
  }

  return {
    execute, cancel, pendingId, initialAttempted, busy, pendingTask, failedTask,
    draft, stage, attempt, error, cancelling, syncing, trace, traceId,
  }
}
