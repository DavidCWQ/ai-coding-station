<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { workflowTrace, type AgentName, type RunTrace, type RunTraceView } from '@/api/siteWorkflow'
import { stageLabel } from '@/features/app-editor/useSiteRun'
import { getErrorMessage } from '@/utils/error'

const props = defineProps<{
  open: boolean
  title: string
  appId: string
  messageId?: string
  requestId?: string
  /** 当前任务的实时过程；不传则按版本或任务读取 */
  live?: RunTrace
  running?: boolean
  stage?: string
}>()
const emit = defineEmits<{ 'update:open': [value: boolean] }>()

const agentNames: Record<AgentName, string> = {
  router: '意图识别', lead: '主 agent · 制定方案', search: '搜索 agent', site: '页面生成',
  html: 'HTML agent', css: 'CSS agent', js: 'JavaScript agent',
}
const agentStates = { running: '进行中', done: '完成', failed: '未通过', cancelled: '已停止' }
const intents: Record<string, string> = {
  GENERATE: '新建网站', MODIFY: '修改网站', DEPLOY: '准备发布', CHAT: '回答问题', CLARIFY: '确认需求',
}
const checkNames = { structure: '页面结构', build: '打包', smoke: '浏览器冒烟测试' }
const results = { RUNNING: '进行中', SUCCEEDED: '已完成', FAILED: '未完成', CANCELLED: '已停止' }

const loaded = ref<RunTraceView>()
const loading = ref(false)
const failure = ref('')
let request: AbortController | undefined
let timer: ReturnType<typeof setTimeout> | undefined

function stop() {
  request?.abort()
  clearTimeout(timer)
}

async function load() {
  stop()
  const target = props.messageId ? { messageId: props.messageId } : props.requestId ? { requestId: props.requestId } : undefined
  if (!props.open || !target || (props.running && props.live)) return
  const current = new AbortController()
  request = current
  loading.value = !loaded.value
  try {
    const view = await workflowTrace(props.appId, target, current.signal)
    if (current.signal.aborted) return
    loaded.value = view
    failure.value = ''
    // 断线后没有实时推送，运行中的任务改为定时读取。
    if (view.status === 'RUNNING') timer = setTimeout(() => void load(), 2500)
  } catch (e) {
    if (!current.signal.aborted) failure.value = getErrorMessage(e, '执行过程加载失败')
  } finally {
    if (request === current) loading.value = false
  }
}

watch(() => [props.appId, props.messageId, props.requestId], () => {
  loaded.value = undefined
  failure.value = ''
})
watch(() => [props.open, props.appId, props.messageId, props.requestId, props.running, !!props.live], () => void load(),
  { immediate: true })
onBeforeUnmount(stop)

const trace = computed(() => (props.running && props.live) || loaded.value?.trace || props.live)
const status = computed(() => props.running ? 'RUNNING' : loaded.value?.status)
const assets = computed(() => trace.value?.assets ?? loaded.value?.assets ?? [])
const checks = computed(() => {
  const legacy = loaded.value?.validation
  return (Object.keys(checkNames) as (keyof typeof checkNames)[]).flatMap((key) => {
    const passed = trace.value ? trace.value.checks?.[key] : legacy?.[key] === undefined ? undefined : legacy[key] ? 'passed' : 'failed'
    return passed ? [{ name: checkNames[key], passed: passed === 'passed' }] : []
  })
})
const longest = computed(() => Math.max(1, ...(trace.value?.stages ?? []).map(item => item.ms)))
const facts = computed(() => {
  const view = trace.value
  const items: [string, string][] = []
  const intent = view?.intent ?? loaded.value?.intent
  if (status.value) items.push(['状态', results[status.value]])
  if (intent) items.push(['意图', intents[intent] ?? intent])
  if (view?.agents.some(item => item.agent !== 'router')) {
    items.push(['方式', view.mode === 'team' ? '多 agent 分工' : '单次生成'])
  }
  if (view?.stages.length) items.push(['总耗时', duration(view.stages.reduce((sum, item) => sum + item.ms, 0))])
  const tokens = (view?.agents ?? []).reduce((sum, item) => sum + (item.inputTokens ?? 0) + (item.outputTokens ?? 0), 0)
  if (tokens) items.push(['token', tokens.toLocaleString()])
  const attempts = loaded.value?.attempt ?? loaded.value?.validation?.attempts
  if (!props.running && attempts) items.push(['生成轮次', `${attempts} 轮`])
  return items
})

function duration(ms?: number) {
  if (ms === undefined) return ''
  return ms < 1000 ? `${ms} 毫秒` : `${(ms / 1000).toFixed(1)} 秒`
}

function tokens(item: RunTrace['agents'][number]) {
  if (item.inputTokens === undefined && item.outputTokens === undefined) return ''
  return `输入 ${(item.inputTokens ?? 0).toLocaleString()} · 输出 ${(item.outputTokens ?? 0).toLocaleString()} token`
}

/** 来源地址来自搜索和图库，只允许普通网页链接。 */
const web = (url?: string) => url && /^https?:\/\//.test(url) ? url : undefined
</script>

<template>
  <a-drawer
    :open="open" :title="title" placement="right" width="min(480px, 100vw)" :body-style="{ padding: '16px' }"
    @update:open="emit('update:open', $event)"
  >
    <a-spin v-if="loading" class="trace__loading" />
    <div v-else-if="failure && !trace" class="trace__empty">
      <p>{{ failure }}</p>
      <a-button size="small" @click="load">重新加载</a-button>
    </div>
    <div v-else class="trace">
      <dl class="trace__facts">
        <div v-for="[name, value] in facts" :key="name"><dt>{{ name }}</dt><dd>{{ value }}</dd></div>
      </dl>
      <p v-if="!running && loaded?.error" class="trace__note is-bad">{{ loaded.error }}</p>
      <p v-if="loaded && !trace" class="trace__note">这个版本生成时还没有过程记录，只能显示当时保存的素材和校验结果。</p>
      <p v-if="trace?.fallback" class="trace__note">{{ trace.fallback }}</p>

      <section v-if="trace?.agents.length">
        <h3>分工</h3>
        <ul class="trace__list">
          <li v-for="(item, index) in trace.agents" :key="index" class="trace__agent">
            <i class="trace__dot" :class="`is-${item.status}`" />
            <div>
              <div class="trace__row">
                <strong>{{ agentNames[item.agent] ?? item.agent }}<em v-if="item.attempt > 1">第 {{ item.attempt }} 轮</em></strong>
                <span>{{ item.status === 'done' ? duration(item.ms) : agentStates[item.status] }}</span>
              </div>
              <small v-if="tokens(item)">{{ tokens(item) }}</small>
              <small v-if="item.note && item.status !== 'cancelled'" class="is-bad">{{ item.note }}</small>
            </div>
          </li>
        </ul>
      </section>

      <section v-if="trace?.repairs.length">
        <h3>修复</h3>
        <ul class="trace__list">
          <li v-for="item in trace.repairs" :key="item.attempt">
            <div>第 {{ item.attempt }} 轮：{{ item.reason }}</div>
            <small>{{ item.agents.length ? `只重做 ${item.agents.map(name => agentNames[name]).join('、')}` : '整体修复' }}</small>
          </li>
        </ul>
      </section>

      <section v-if="checks.length">
        <h3>校验</h3>
        <div class="trace__chips">
          <span v-for="item in checks" :key="item.name" :class="item.passed ? 'is-good' : 'is-bad'">
            {{ item.name }}{{ item.passed ? '通过' : '未通过' }}
          </span>
        </div>
      </section>

      <section v-if="trace?.plan">
        <h3>页面方案</h3>
        <p>{{ trace.plan.summary }}</p>
        <p class="trace__muted">{{ trace.plan.style }}</p>
        <div class="trace__chips">
          <span v-for="name in trace.plan.sections" :key="name">{{ name }}</span>
        </div>
        <div v-if="trace.plan.palette?.length" class="trace__palette">
          <i v-for="color in trace.plan.palette" :key="color" :style="{ background: color }" :title="color" />
        </div>
        <ul v-if="trace.plan.interactions?.length" class="trace__list trace__muted">
          <li v-for="item in trace.plan.interactions" :key="item">{{ item }}</li>
        </ul>
      </section>

      <section v-if="trace?.search">
        <h3>搜索资料</h3>
        <div v-if="trace.search.queries.length" class="trace__chips">
          <span v-for="query in trace.search.queries" :key="query">{{ query }}</span>
        </div>
        <p v-if="trace.search.status === 'unavailable'" class="trace__note">未取得资料：{{ trace.search.note }}</p>
        <template v-if="trace.search.sources.length">
          <h3>搜索结果</h3>
          <ul class="trace__list">
            <li v-for="item in trace.search.sources" :key="item.url">
              <a :href="web(item.url)" target="_blank" rel="noopener noreferrer">{{ item.title || item.url }}</a>
              <small v-if="item.site">{{ item.site }}</small>
            </li>
          </ul>
        </template>
      </section>

      <section v-if="assets.length">
        <h3>素材</h3>
        <ul class="trace__list">
          <li v-for="(item, index) in assets" :key="index">
            <div class="trace__row">
              <span>{{ item.purpose.split('|')[0] }}</span>
              <a v-if="web(item.page)" :href="item.page" target="_blank" rel="noopener noreferrer">{{ item.source }}</a>
              <span v-else>{{ ({ builtin: '内置插画', upload: '用户上传', baseline: '沿用原版本' } as Record<string, string>)[item.source] ?? item.source }}</span>
            </div>
            <small v-if="web(item.page)">作者 {{ item.author }}，{{ item.license }}</small>
          </li>
        </ul>
      </section>

      <section v-if="trace?.stages.length || running">
        <h3>阶段耗时</h3>
        <ul class="trace__list">
          <li v-for="(item, index) in trace?.stages" :key="index">
            <div class="trace__row">
              <span>{{ stageLabel(item.stage) }}<em v-if="item.attempt > 1">第 {{ item.attempt }} 轮</em></span>
              <span>{{ duration(item.ms) }}</span>
            </div>
            <i class="trace__bar" :style="{ width: `${Math.max(1, item.ms / longest * 100)}%` }" />
          </li>
          <li v-if="running && stage" class="trace__row"><span>{{ stageLabel(stage) }}</span><span>进行中</span></li>
        </ul>
      </section>
    </div>
  </a-drawer>
</template>

<style scoped>
.trace {
  display: flex;
  flex-direction: column;
  gap: 20px;
  color: rgba(0, 0, 0, 0.78);
  font-size: 13px;
  overflow-wrap: anywhere;
}

.trace__loading {
  display: block;
  margin: 48px auto;
}

.trace__empty {
  padding: 48px 0;
  text-align: center;
  color: rgba(0, 0, 0, 0.55);
}

.trace__facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(110px, 1fr));
  gap: 10px;
  margin: 0;
}

.trace__facts div {
  padding: 10px 12px;
  border-radius: 10px;
  background: #f5f8ff;
}

.trace__facts dt,
.trace small,
.trace__muted {
  color: rgba(0, 0, 0, 0.5);
  font-size: 12px;
}

.trace__facts dd {
  margin: 2px 0 0;
  font-weight: 600;
}

.trace h3 {
  margin: 0 0 8px;
  font-size: 14px;
  font-weight: 600;
}

.trace p {
  margin: 0 0 8px;
}

.trace__note {
  padding: 8px 12px;
  border-radius: 8px;
  background: #fafafa;
}

.trace .is-bad {
  color: #ad4e00;
}

.trace .is-good {
  color: #237804;
}

.trace__list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.trace__list small {
  display: block;
}

.trace__row {
  display: flex;
  justify-content: space-between;
  gap: 12px;
}

.trace__row > :last-child {
  flex-shrink: 0;
}

.trace__row em {
  margin-inline-start: 6px;
  color: #ad4e00;
  font-size: 12px;
  font-style: normal;
  font-weight: 400;
}

.trace__agent {
  display: grid;
  grid-template-columns: 8px minmax(0, 1fr);
  gap: 10px;
}

.trace__dot {
  width: 8px;
  height: 8px;
  margin-top: 6px;
  border-radius: 50%;
  background: #bfbfbf;
}

.trace__dot.is-done {
  background: #52c41a;
}

.trace__dot.is-failed {
  background: #fa8c16;
}

.trace__dot.is-running {
  background: #1677ff;
  animation: trace-pulse 1.2s ease-in-out infinite;
}

.trace__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 8px;
}

.trace__chips span {
  padding: 2px 10px;
  border-radius: 999px;
  background: #f5f5f5;
}

.trace__palette {
  display: flex;
  gap: 6px;
  margin-bottom: 8px;
}

.trace__palette i {
  width: 28px;
  height: 20px;
  border: 1px solid rgba(0, 0, 0, 0.1);
  border-radius: 6px;
}

.trace__bar {
  display: block;
  height: 3px;
  margin-top: 4px;
  border-radius: 2px;
  background: #91caff;
}

@keyframes trace-pulse {
  50% { opacity: 0.35; }
}

@media (prefers-reduced-motion: reduce) {
  .trace__dot.is-running {
    animation: none;
  }
}
</style>
