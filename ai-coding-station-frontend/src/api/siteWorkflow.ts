import request, { type ApiResponse } from '@/request'
import type { VisualEditorSelectedElement } from '@/features/app-editor/utils/visualEditor'

export interface SiteVersion {
  messageId: string
  baseMessageId?: string
  previewUrl: string
}

export interface WorkflowInfo {
  enabled: boolean
  readOnly: boolean
  versions: SiteVersion[]
  publishedMessageId?: string
  deployUrl?: string
}

export interface SiteTask {
  message: string
  baseMessageId?: string
  selectedElement?: VisualEditorSelectedElement
  retryOf?: string
  reasoning?: boolean
  replaceImage?: Omit<API.AppReplaceImageRequest, 'appId' | 'messageId'> & {
    appId: string
    messageId: string
  }
}

export interface SiteRunRequest extends SiteTask {
  appId: string
  sessionId: string
  requestId: string
}

export interface SiteResult {
  status: 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'
  runId: string
  stage: string
  attempt: number
  error?: string
  userMessageId?: string
  messageId?: string
  content?: string
  previewUrl?: string
  baseMessageId?: string
  publishRequested?: boolean
  deployMessageId?: string
  options?: string[]
}

export type AgentName = 'router' | 'lead' | 'search' | 'site' | 'html' | 'css' | 'js'

export interface TraceAsset {
  purpose: string
  source: string
  author?: string
  license?: string
  page?: string
}

/** 服务端记录的执行过程。运行中随 stage、agent 帧推送，结束后从库里读，两处结构相同。 */
export interface RunTrace {
  intent?: string
  mode?: 'team' | 'single'
  fallback?: string
  stages: { stage: string; attempt: number; ms: number }[]
  agents: {
    agent: AgentName
    attempt: number
    status: 'running' | 'done' | 'failed' | 'cancelled'
    ms?: number
    inputTokens?: number
    outputTokens?: number
    note?: string
  }[]
  repairs: { attempt: number; reason: string; agents: AgentName[] }[]
  assets: TraceAsset[]
  plan?: { summary: string; style: string; sections?: string[]; palette?: string[]; interactions?: string[] }
  search?: {
    status: 'ok' | 'unavailable'
    queries: string[]
    sources: { title: string; url: string; site?: string; date?: string }[]
    note?: string
  }
  checks?: Partial<Record<'structure' | 'build' | 'smoke', 'passed' | 'failed'>>
  options?: string[]
}

/** 迁移前的旧版本没有 trace，只有版本自带的 assets 和 validation。 */
export interface RunTraceView {
  runId: string
  status: SiteResult['status']
  stage?: string
  attempt?: number
  error?: string
  intent?: string
  trace?: RunTrace
  assets?: TraceAsset[]
  validation?: { structure?: boolean; build?: boolean; smoke?: boolean; attempts?: number }
}

export interface PreparedDeploy {
  confirmationId: string
  messageId: string
  deployUrl: string
  previewUrl: string
}

export async function workflowInfo(appId: string, sessionId: string, signal: AbortSignal) {
  const { data } = await request<ApiResponse<WorkflowInfo>>('/app/workflow/info', {
    params: { appId, sessionId }, quiet: true, signal,
  })
  const info = data.data
  // 缺失协议标志时不能回退到旧写接口。
  if (typeof info?.enabled !== 'boolean' || (info.enabled &&
    (typeof info.readOnly !== 'boolean' || !Array.isArray(info.versions)))) {
    throw new Error('无法确认应用工作流状态')
  }
  return info
}

export async function workflowStatus(appId: string, requestId: string, signal: AbortSignal) {
  const { data } = await request<ApiResponse<SiteResult>>('/app/workflow/status', {
    params: { appId, requestId }, signal, quiet: true, timeout: 10_000,
  })
  return data.data
}

export async function workflowTrace(
  appId: string, target: { messageId: string } | { requestId: string }, signal: AbortSignal,
) {
  const { data } = await request<ApiResponse<RunTraceView>>('/app/workflow/trace', {
    params: { appId, ...target }, signal, quiet: true, timeout: 10_000,
  })
  if (!data.data) throw new Error('没有可查看的执行过程')
  return data.data
}

export async function cancelWorkflow(appId: string, requestId: string, signal: AbortSignal) {
  await request('/app/workflow/cancel', {
    method: 'POST', data: { appId, requestId }, signal, quiet: true,
  })
}

export async function prepareDeploy(appId: string, messageId: string, signal: AbortSignal) {
  const { data } = await request<ApiResponse<PreparedDeploy>>('/app/deploy/prepare', {
    method: 'POST', data: { appId, messageId }, signal, quiet: true,
  })
  const target = data.data
  if (!messageId || target?.messageId !== messageId || !target.confirmationId ||
    !target.deployUrl || !target.previewUrl) {
    throw new Error('发布目标和所选版本不一致，请重新预览')
  }
  return target
}

export async function confirmDeploy(appId: string, target: PreparedDeploy, signal: AbortSignal) {
  const { confirmationId, messageId } = target
  const { data } = await request<ApiResponse<string>>('/app/deploy', {
    method: 'POST', data: { appId, messageId, confirmationId }, signal, quiet: true,
  })
  if (!data.data) throw new Error('发布结果缺少地址，请刷新后核对线上版本')
  return data.data
}
