export type HistoryOrderRow = {
  id?: string | number | null
  createTime?: string
}

const timeValue = (value?: string) => {
  if (!value) return 0
  const parsed = Date.parse(value)
  return Number.isNaN(parsed) ? 0 : parsed
}

const idValue = (value?: string | number | null) => {
  // 雪花 id 超出 JS 安全整数。只有完整的数字字符串才能拿来比较；数字型 id 可能已经丢精度。
  if (typeof value === 'string' && /^\d+$/.test(value)) return BigInt(value)
  return null
}

/** 先按创建时间，再按消息 id。同一秒里用户发言应排在随后的 AI 回复前面。 */
export const sortHistoryAscending = <T extends HistoryOrderRow>(rows: T[]): T[] =>
  [...rows].sort((left, right) => {
    const timeDiff = timeValue(left.createTime) - timeValue(right.createTime)
    if (timeDiff !== 0) return timeDiff
    const leftId = idValue(left.id)
    const rightId = idValue(right.id)
    if (leftId == null || rightId == null || leftId === rightId) return 0
    return leftId < rightId ? -1 : 1
  })
