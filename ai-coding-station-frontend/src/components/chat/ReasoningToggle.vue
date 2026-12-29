<script setup lang="ts">
defineProps<{
  modelValue: boolean
  disabled?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()
</script>

<template>
  <button
    type="button"
    class="reason-toggle"
    :class="{ 'reason-toggle--on': modelValue }"
    :aria-pressed="modelValue"
    :disabled="disabled"
    :title="modelValue ? '思考已开启' : '思考已关闭'"
    @click="emit('update:modelValue', !modelValue)"
  >
    <span class="reason-toggle__dot" aria-hidden="true" />
    思考
  </button>
</template>

<style scoped>
.reason-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 10px;
  border: 1px solid rgba(5, 5, 5, 0.12);
  border-radius: 999px;
  background: #fff;
  color: rgba(0, 0, 0, 0.65);
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
}

.reason-toggle:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.reason-toggle--on {
  border-color: rgba(22, 119, 255, 0.35);
  background: rgba(22, 119, 255, 0.08);
  color: #1677ff;
}

.reason-toggle__dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: rgba(0, 0, 0, 0.25);
}

.reason-toggle--on .reason-toggle__dot {
  background: #1677ff;
}

@media (max-width: 768px) {
  .reason-toggle {
    height: 40px;
  }
}
</style>
