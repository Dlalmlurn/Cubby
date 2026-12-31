import { readFileSync } from 'node:fs'
import { expect, test, vi } from 'vitest'
import { contractTime, duration, shanghaiNow } from '../src/pages/returns/service'

test('TC-I02-02 TC-I02-06 Bug #84 单件和整批交接均保留上海时间的秒数', () => {
  vi.useFakeTimers()
  try {
    vi.setSystemTime(new Date('2026-06-01T16:00:37Z'))
    expect(shanghaiNow()).toBe('2026-06-02T00:00:37')
  } finally {
    vi.useRealTimers()
  }
  expect(contractTime('2026-06-02T00:00:37')).toBe('2026-06-02T00:00:37+08:00')
  expect(contractTime('2026-06-02T00:00')).toBe('2026-06-02T00:00:00+08:00')
  expect(contractTime('')).toBeUndefined()

  const page = readFileSync(new URL('../src/pages/returns/Returns.vue', import.meta.url), 'utf8')
  const inputs = page.match(/<input\b[^>]*type="datetime-local"[^>]*>/g) ?? []
  expect(inputs).toHaveLength(2)
  for (const input of inputs) expect(input).toContain('step="1"')
})

test.each([
  [30160, '8 小时 22 分 40 秒'],
  [3605, '1 小时 5 秒'],
  [3600, '1 小时'],
  [125, '2 分 5 秒'],
  [45, '45 秒'],
  [0, '0 秒'],
  [null, '—'],
] as const)('TC-I02-05 Bug #89 平均处理时长 %s 显示为 %s', (seconds, expected) => {
  expect(duration(seconds)).toBe(expected)
})
