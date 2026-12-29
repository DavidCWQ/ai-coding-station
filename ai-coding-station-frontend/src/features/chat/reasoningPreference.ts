import { ref, watch } from 'vue'

const KEY = 'acs-site-reasoning'

function read(): boolean {
  try {
    return localStorage.getItem(KEY) === '1'
  } catch {
    return false
  }
}

function write(on: boolean) {
  try {
    localStorage.setItem(KEY, on ? '1' : '0')
  } catch {
    // 隐私模式写不进去时，本次打开期间仍以内存值为准
  }
}

const reasoning = ref(read())

watch(reasoning, (on) => write(on))

/** 应用工坊和编辑页共用。缺省关闭，打开后记在浏览器里。 */
export function useReasoningPreference() {
  return reasoning
}
