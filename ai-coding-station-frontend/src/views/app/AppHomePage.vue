<script setup lang="ts">
import { computed, getCurrentInstance, onBeforeUnmount, onMounted, ref } from 'vue'
import { message } from 'ant-design-vue'

import AppCard from '@/components/app/AppCard.vue'
import { createApp } from '@/api/appController'
import { getDeployUrl } from '@/config/env'
import { useAppList } from '@/hooks/useAppList'
import { useLoginUserStore } from '@/stores/loginUser'
import { getErrorMessage } from '@/utils/error'
import { CODE_GEN_HTML, CODE_GEN_MULTI_FILE, type CodeGenTypeValue } from '@/constants/codeGen'
import ReasoningToggle from '@/components/chat/ReasoningToggle.vue'
import { useReasoningPreference } from '@/features/chat/reasoningPreference'
import {
  featuredExamples,
  placeholderFor,
  promptToCreate,
  rotatingAt,
  rotatingExamples,
  type SiteExample,
} from '@/features/app-home/siteExamples'

const vm = getCurrentInstance()
const router = vm?.proxy?.$router as any
const loginUserStore = useLoginUserStore()

const promptText = ref('')
const creating = ref(false)
/** 默认不选中，创建走单页。点选后确认只用多文件。 */
const multiFileOn = ref(false)
const createCodeGenType = computed<CodeGenTypeValue>(() =>
  multiFileOn.value ? CODE_GEN_MULTI_FILE : CODE_GEN_HTML,
)
const reasoningOn = useReasoningPreference()
const exampleIndex = ref(0)
const currentExample = computed(() => rotatingAt(exampleIndex.value))
const composerPlaceholder = computed(() => placeholderFor(currentExample.value))
let exampleTimer: ReturnType<typeof setInterval> | undefined

const stopExamples = () => {
  if (exampleTimer != null) {
    clearInterval(exampleTimer)
    exampleTimer = undefined
  }
}

const startExamples = () => {
  stopExamples()
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return
  exampleTimer = setInterval(() => {
    if (promptText.value.trim() || creating.value) return
    exampleIndex.value = (exampleIndex.value + 1) % rotatingExamples.length
  }, 3600)
}

const myList = useAppList('my')
const featuredList = useAppList('featured')

const isLoggedIn = computed(() => loginUserStore.isLoggedIn)

const applySuggestion = (example: SiteExample) => {
  promptText.value = example.prompt
}

const toggleMultiFile = () => {
  multiFileOn.value = !multiFileOn.value
}

const onComposerEnter = (e: Event) => {
  const ke = e as KeyboardEvent
  if (ke.shiftKey) {
    return
  }
  ke.preventDefault()
  void onCreate()
}

const onCreate = async () => {
  const typed = promptText.value.trim()
  const t = promptToCreate(promptText.value, currentExample.value)
  if (!typed) {
    promptText.value = t
  }
  if (!isLoggedIn.value) {
    message.info('请先登录')
    await router.push({ path: '/user/login', query: { redirect: '/app' } })
    return
  }
  creating.value = true
  try {
    const res = await createApp({
      appName: '',
      initPrompt: t,
      codeGenType: createCodeGenType.value,
    })
    const id = res.data?.data
    if (id === undefined || id === null) {
      message.error('创建失败')
      return
    }
    await router.push(`/app/${String(id)}`)
  } catch (e) {
    message.error(getErrorMessage(e, '创建失败'))
  } finally {
    creating.value = false
  }
}

const goDetail = (appId: string) => {
  void router.push({ path: `/app/${appId}`, query: { view: '1' } })
}

const viewWork = (deployKey: string) => {
  const key = deployKey.trim()
  if (!key) return
  window.open(getDeployUrl(key), '_blank', 'noopener,noreferrer')
}

onMounted(() => {
  startExamples()
  void featuredList.fetchList()
  if (isLoggedIn.value) {
    void myList.fetchList()
  }
})

onBeforeUnmount(stopExamples)
</script>

<template>
  <div class="app-home">
    <section class="app-home__hero">
      <h1 class="app-home__title">AI Coding Station</h1>
      <p class="app-home__subtitle">与 AI 对话，把想法做成网页</p>

      <div class="app-home__composer">
        <div class="app-home__field">
          <a-textarea
            v-model:value="promptText"
            :rows="5"
            class="app-home__textarea"
            :aria-label="composerPlaceholder"
            :disabled="creating"
            @press-enter="onComposerEnter"
          />
          <p v-if="!promptText.trim()" :key="currentExample.title" class="app-home__ghost" aria-hidden="true">
            {{ composerPlaceholder }}
          </p>
        </div>
        <div class="app-home__composer-bar">
          <div class="app-home__composer-left">
            <button type="button" class="composer-chip" disabled title="上传即将开放">上传</button>
            <button
              type="button"
              class="composer-chip"
              :class="{ 'composer-chip--on': multiFileOn }"
              :aria-pressed="multiFileOn"
              :disabled="creating"
              @click="toggleMultiFile"
            >
              多文件
            </button>
            <ReasoningToggle v-model="reasoningOn" :disabled="creating" />
          </div>
          <a-button type="primary" shape="circle" :loading="creating" class="app-home__send" @click="onCreate">
            <svg
              v-if="!creating"
              class="app-home__send-icon"
              viewBox="0 0 24 24"
              fill="none"
              xmlns="http://www.w3.org/2000/svg"
              aria-hidden="true"
            >
              <path
                d="M12 19V6.5M6.5 12L12 5.5 17.5 12"
                stroke="currentColor"
                stroke-width="2.25"
                stroke-linecap="round"
                stroke-linejoin="round"
              />
            </svg>
          </a-button>
        </div>
      </div>

      <div class="app-home__pills">
        <button
          v-for="example in featuredExamples"
          :key="example.title"
          type="button"
          class="app-home__pill"
          :aria-label="`${example.kind}：${example.title}`"
          @click="applySuggestion(example)"
        >
          <span class="app-home__pill-kind">{{ example.kind }}</span>
          <span class="app-home__pill-title">{{ example.title }}</span>
        </button>
      </div>
    </section>

    <section v-if="isLoggedIn" class="app-home__section">
      <div class="app-home__section-head">
        <h2 class="app-home__h2">我的应用</h2>
        <form class="app-home__filter" @submit.prevent="myList.doSearch">
          <a-input
            v-model:value="myList.query.appName"
            allow-clear
            placeholder="按名称筛选"
            class="app-home__filter-input"
          />
          <a-button type="primary" html-type="submit">搜索</a-button>
        </form>
      </div>
      <a-spin :spinning="myList.loading">
        <a-empty v-if="!myList.records.length" description="暂无应用，试试上方创建" />
        <a-row v-else :gutter="[18, 22]">
          <a-col v-for="app in myList.records" :key="String(app.id)" :xs="24" :sm="12" :lg="8">
            <AppCard :app="app" mode="mine" @click="goDetail" @view-chat="goDetail" @view-work="viewWork" />
          </a-col>
        </a-row>
        <div v-if="myList.total > 0" class="app-home__pager">
          <a-pagination
            :current="myList.query.pageNum"
            :page-size="myList.query.pageSize"
            :total="myList.total"
            :show-size-changer="true"
            :page-size-options="['6', '12', '18']"
            @change="myList.onPageChange"
          />
        </div>
      </a-spin>
    </section>

    <section class="app-home__section app-home__section--featured">
      <div class="app-home__section-head">
        <h2 class="app-home__h2">精选应用</h2>
        <form class="app-home__filter" @submit.prevent="featuredList.doSearch">
          <a-input
            v-model:value="featuredList.query.appName"
            allow-clear
            placeholder="按名称搜索"
            class="app-home__filter-input"
          />
          <a-button type="primary" html-type="submit">搜索</a-button>
        </form>
      </div>
      <a-spin :spinning="featuredList.loading">
        <a-empty v-if="!featuredList.records.length" description="暂无精选" />
        <a-row v-else :gutter="[18, 22]">
          <a-col v-for="app in featuredList.records" :key="String(app.id)" :xs="24" :sm="12" :lg="8">
            <AppCard :app="app" mode="featured" @click="goDetail" @view-chat="goDetail" @view-work="viewWork" />
          </a-col>
        </a-row>
        <div v-if="featuredList.total > 0" class="app-home__pager">
          <a-pagination
            :current="featuredList.query.pageNum"
            :page-size="featuredList.query.pageSize"
            :total="featuredList.total"
            :show-size-changer="true"
            :page-size-options="['12', '16', '20']"
            @change="featuredList.onPageChange"
          />
        </div>
      </a-spin>
    </section>
  </div>
</template>

<style scoped>
.app-home {
  margin: -24px -24px 0;
  padding-bottom: 32px;
}

.app-home__hero {
  text-align: center;
  padding: 40px 20px 36px;
  border-radius: 0 0 24px 24px;
  background: linear-gradient(165deg, #e6fffb 0%, #f0f5ff 42%, #ffffff 100%);
}

.app-home__title {
  margin: 0;
  font-size: clamp(22px, 4vw, 30px);
  font-weight: 700;
  letter-spacing: 0.02em;
}

.app-home__subtitle {
  margin: 10px 0 0;
  font-size: 15px;
  color: rgba(0, 0, 0, 0.55);
}

.app-home__composer {
  max-width: 720px;
  margin: 28px auto 0;
  padding: 16px 18px 12px;
  background: #fff;
  border-radius: 18px;
  box-shadow: 0 14px 40px rgba(15, 30, 60, 0.08);
  border: 1px solid rgba(5, 5, 5, 0.06);
}

.app-home__field {
  position: relative;
}

.app-home__textarea {
  border: none !important;
  box-shadow: none !important;
  font-size: 15px;
  resize: none;
}

.app-home__ghost {
  position: absolute;
  inset: 4px 11px auto 11px;
  overflow-wrap: anywhere;
  margin: 0;
  color: rgba(0, 0, 0, 0.35);
  font-size: 15px;
  line-height: 1.6;
  text-align: left;
  pointer-events: none;
  animation: example-in 0.45s ease;
}

@keyframes example-in {
  from {
    opacity: 0;
    transform: translateY(8px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .app-home__ghost {
    animation: none;
  }
}

.app-home__composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 8px;
}

.app-home__composer-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.composer-chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 32px;
  padding: 0 12px;
  border: 1px solid rgba(5, 5, 5, 0.12);
  border-radius: 999px;
  background: #fff;
  color: rgba(0, 0, 0, 0.65);
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
}

.composer-chip:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.composer-chip--on {
  border-color: rgba(22, 119, 255, 0.35);
  background: rgba(22, 119, 255, 0.08);
  color: #1677ff;
}

.app-home__send {
  width: 40px;
  height: 40px;
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.app-home__send-icon {
  width: 1.5rem;
  height: 1.5rem;
  display: block;
}

.app-home__pills {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  max-width: 720px;
  margin: 20px auto 0;
}

.app-home__pill {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  min-height: 84px;
  padding: 14px 14px 12px;
  border: 1px solid rgba(255, 255, 255, 0.8);
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.78);
  backdrop-filter: blur(10px);
  color: rgba(0, 0, 0, 0.82);
  text-align: left;
  cursor: pointer;
  box-shadow: 0 10px 24px rgba(15, 30, 60, 0.06);
  transition:
    transform 0.28s cubic-bezier(0.2, 0.8, 0.2, 1),
    box-shadow 0.28s ease,
    border-color 0.28s ease;
}

.app-home__pill-kind {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  border-radius: 999px;
  background: rgba(22, 119, 255, 0.1);
  color: #1677ff;
  font-size: 12px;
  line-height: 1;
}

.app-home__pill:nth-child(1) .app-home__pill-kind {
  background: rgba(19, 168, 158, 0.12);
  color: #0f8f86;
}

.app-home__pill:nth-child(2) .app-home__pill-kind {
  background: rgba(79, 70, 229, 0.12);
  color: #4338ca;
}

.app-home__pill:nth-child(3) .app-home__pill-kind {
  background: rgba(219, 39, 119, 0.12);
  color: #be185d;
}

.app-home__pill:nth-child(4) .app-home__pill-kind {
  background: rgba(217, 119, 6, 0.14);
  color: #b45309;
}

.app-home__pill-title {
  font-size: 15px;
  font-weight: 650;
  letter-spacing: 0.01em;
}

.app-home__pill:hover {
  border-color: rgba(22, 119, 255, 0.28);
}

@media (hover: hover) {
  .app-home__pill:hover {
    transform: translateY(-3px);
    box-shadow: 0 16px 28px rgba(15, 30, 60, 0.1);
  }
}

@media (prefers-reduced-motion: reduce) {
  .app-home__pill {
    transition: none;
  }

  .app-home__pill:hover {
    transform: none;
  }
}

.app-home__section {
  padding: 32px 24px 0;
  max-width: 1200px;
  margin: 0 auto;
}

.app-home__section--featured {
  padding-bottom: 8px;
}

.app-home__section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 20px;
}

.app-home__filter {
  display: flex;
  gap: 8px;
  min-width: min(100%, 280px);
  justify-content: flex-end;
}

.app-home__filter-input {
  width: 200px;
}

.app-home__h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
}

.app-home__pager {
  margin-top: 24px;
  display: flex;
  justify-content: flex-end;
}

@media (max-width: 768px) {
  .app-home {
    margin: -16px -16px 0;
  }

  .app-home__hero {
    padding: 20px 16px 16px;
  }

  .app-home__composer {
    margin-top: 16px;
    padding: 12px 12px 10px;
    text-align: left;
  }

  .app-home__composer-bar {
    align-items: flex-end;
  }

  .composer-chip {
    height: 40px;
  }

  .app-home__pills {
    display: flex;
    flex-wrap: nowrap;
    justify-content: flex-start;
    overflow-x: auto;
    max-width: none;
    margin: 16px -16px 0;
    padding: 0 16px 6px;
    scrollbar-width: none;
  }

  .app-home__pills::-webkit-scrollbar {
    display: none;
  }

  .app-home__pill {
    flex: 0 0 148px;
    min-height: 78px;
  }

  .app-home__section {
    padding: 24px 16px 0;
  }

  .app-home__section-head {
    align-items: stretch;
    flex-direction: column;
  }

  .app-home__filter {
    width: 100%;
    min-width: 0;
  }

  .app-home__filter-input {
    flex: 1;
    width: auto;
  }

  .app-home__pager {
    justify-content: center;
  }

  .app-home__pager :deep(.ant-pagination-options) {
    display: none;
  }
}

</style>
