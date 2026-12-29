<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

import GlobalHeader from '@/components/GlobalHeader.vue'
import GlobalFooter from '@/components/GlobalFooter.vue'

const route = useRoute()
const showHeader = computed(() => route.meta?.showHeader === true)
const hideFooter = computed(() => route.meta?.hideFooter === true)
</script>

<template>
  <div class="blank-layout">
    <GlobalHeader v-if="showHeader" />
    <div class="blank-layout__main">
      <!-- 每个应用独立持有流、会话、版本与发布确认，切换时销毁旧实例。 -->
      <router-view :key="route.name === 'app-detail' ? String(route.params.appId) : undefined" />
    </div>
    <GlobalFooter v-if="!hideFooter" />
  </div>
</template>

<style scoped>
.blank-layout {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--color-background);
}

.blank-layout__main {
  flex: 1 0 auto;
}
</style>
