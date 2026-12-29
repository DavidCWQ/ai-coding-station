<script setup lang="ts">
import { ref, watch } from 'vue'
import { PaperClipOutlined, CloseCircleOutlined } from '@ant-design/icons-vue'
import ReasoningToggle from '@/components/chat/ReasoningToggle.vue'

const props = defineProps<{
  modelValue: string
  loading?: boolean
  disabled?: boolean
  placeholder?: string
  imageUploading?: boolean
  replaceLoading?: boolean
  canReplaceImage?: boolean
  selectedImageName?: string
  reasoning?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [v: string]
  submit: []
  cancel: []
  'choose-image': [file: File]
  'replace-image': []
  'clear-image': []
  'update:reasoning': [value: boolean]
}>()

const local = ref(props.modelValue)

watch(
  () => props.modelValue,
  (v) => {
    local.value = v
  },
)

const onInput = (v: string) => {
  local.value = v
  emit('update:modelValue', v)
}

const onSubmit = () => {
  emit('submit')
}

const onCancel = () => {
  emit('cancel')
}

const fileInput = ref<HTMLInputElement | null>(null)

const openFilePicker = () => {
  if (props.loading || props.disabled || props.imageUploading || props.replaceLoading) return
  fileInput.value?.click()
}

const onFileChange = (e: Event) => {
  const target = e.target as HTMLInputElement
  const file = target.files?.[0]
  if (!file) return
  emit('choose-image', file)
  target.value = ''
}

const onReplaceImage = () => {
  emit('replace-image')
}

const onClearImage = () => {
  emit('clear-image')
}

const onPressEnter = (e: Event) => {
  const ke = e as KeyboardEvent
  if (!ke.shiftKey) {
    ke.preventDefault()
    onSubmit()
  }
}
</script>

<template>
  <div class="chat-input" :class="{ 'chat-input--locked': loading || disabled }">
    <div v-if="selectedImageName" class="chat-input__attachment chat-input__attachment--top">
      <span class="chat-input__attachment-name">已选图片：{{ selectedImageName }}</span>
      <button
        type="button"
        class="chat-input__attachment-clear"
        :disabled="imageUploading || replaceLoading"
        @click="onClearImage"
      >
        <CloseCircleOutlined />
      </button>
    </div>
    <a-textarea
      :value="local"
      :rows="3"
      :placeholder="placeholder ?? '描述越详细，页面越具体，可以一步一步完善生成效果'"
      :disabled="loading || disabled"
      class="chat-input__area"
      @update:value="onInput"
      @press-enter="onPressEnter"
    />
    <div class="chat-input__bar">
      <div class="chat-input__hints">
        <span class="chat-input__hint">Enter 发送 · Shift+Enter 换行</span>
      </div>
      <div class="chat-input__tools">
        <ReasoningToggle
          :model-value="!!reasoning"
          :disabled="loading || disabled"
          @update:model-value="emit('update:reasoning', $event)"
        />
        <input
          ref="fileInput"
          type="file"
          accept="image/png,image/jpeg,image/jpg,image/webp,image/gif,image/svg+xml"
          style="display: none"
          @change="onFileChange"
        />
        <a-button
          aria-label="上传图片"
          :loading="imageUploading"
          :disabled="loading || disabled || replaceLoading"
          @click="openFilePicker"
        >
          <template #icon><PaperClipOutlined /></template>
          <span class="chat-input__label">上传图片</span>
        </a-button>
        <a-tooltip :title="!canReplaceImage ? '进入编辑后，选中图片替换' : ''">
          <a-button
            aria-label="替换图片"
            :loading="replaceLoading"
            :disabled="!canReplaceImage || loading || disabled || imageUploading"
            @click="onReplaceImage"
          >
            <span class="chat-input__label">替换图片</span>
            <span class="chat-input__icon-only" aria-hidden="true">替换</span>
          </a-button>
        </a-tooltip>
        <a-button v-if="loading" class="chat-input__action" danger @click="onCancel">
          <template #icon><span class="chat-input__stop" aria-hidden="true" /></template>
          停止
        </a-button>
        <a-button v-else class="chat-input__action" type="primary" :disabled="disabled" @click="onSubmit">发送</a-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.chat-input {
  container-type: inline-size;
  border: 1px solid rgba(5, 5, 5, 0.12);
  border-radius: 12px;
  padding: 10px 12px;
  background: #fff;
}

.chat-input--locked {
  background: rgba(0, 0, 0, 0.04);
  transition: none;
}

.chat-input--locked :deep(textarea.ant-input) {
  background: transparent !important;
  transition: none !important;
}

.chat-input__area {
  border: none !important;
  box-shadow: none !important;
  padding: 4px 0 !important;
  resize: none;
}

.chat-input__bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 4px;
}

.chat-input__hints {
  flex: 1;
  min-width: 0;
}

.chat-input__hint {
  font-size: 12px;
  color: rgba(0, 0, 0, 0.45);
}

.chat-input__tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  margin-left: auto;
}

.chat-input__tools :deep(.ant-btn) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.chat-input__tools .chat-input__action {
  margin-left: auto;
  min-width: 72px;
}

.chat-input__stop {
  display: inline-block;
  width: 9px;
  height: 9px;
  margin-right: 6px;
  border-radius: 2px;
  background: currentColor;
}

.chat-input__icon-only {
  display: none;
}

/* 按输入框自身宽度收起，兼顾窄屏和桌面端较窄的对话栏。 */
@container (max-width: 520px) {
  .chat-input__hints {
    display: none;
  }

  .chat-input__bar {
    margin-top: 2px;
  }

  .chat-input__tools {
    width: 100%;
  }

  .chat-input__label {
    display: none;
  }

  .chat-input__icon-only {
    display: inline;
  }

  .chat-input__tools :deep(.reason-toggle) {
    padding: 0 8px;
  }
}

@media (max-width: 768px) {
  .chat-input {
    padding: 8px 10px;
  }

  .chat-input__tools :deep(.ant-btn) {
    min-height: 40px;
  }
}

.chat-input__attachment {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border-radius: 12px;
  padding: 2px 8px;
  background: rgba(22, 119, 255, 0.08);
}

.chat-input__attachment--top {
  margin-bottom: 8px;
}

.chat-input__attachment-name {
  font-size: 12px;
  color: #1677ff;
}

.chat-input__attachment-clear {
  border: none;
  background: transparent;
  color: rgba(0, 0, 0, 0.45);
  padding: 0;
  line-height: 1;
  cursor: pointer;
}
</style>
