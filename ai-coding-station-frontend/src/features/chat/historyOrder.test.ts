import { describe, expect, it } from 'vitest'
import { sortHistoryAscending } from './historyOrder'

describe('sortHistoryAscending', () => {
  it('puts the user message before the assistant reply from the same second', () => {
    const ordered = sortHistoryAscending([
      { id: '2', createTime: '2026-12-30T14:01:11', messageType: 'ai' },
      { id: '1', createTime: '2026-12-30T14:01:11', messageType: 'user' },
    ])
    expect(ordered.map((row) => row.messageType)).toEqual(['user', 'ai'])
  })

  it('keeps earlier seconds ahead of later ones', () => {
    const ordered = sortHistoryAscending([
      { id: '3', createTime: '2026-12-30T14:02:00' },
      { id: '1', createTime: '2026-12-30T14:01:11' },
    ])
    expect(ordered.map((row) => row.id)).toEqual(['1', '3'])
  })
})
