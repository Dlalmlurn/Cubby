import { expect, test } from 'vitest'
import { carriers, itemTypes, ruleText, scopeText } from '../src/pages/basedata/service'
import type { TariffVersion } from '../src/generated'

test('基础数据服务展示公司、物品和资费文案', () => {
  expect(carriers).toHaveLength(8)
  expect(carriers).toContain('EMS')
  expect(itemTypes).toEqual(['全部', '文件', '衣物', '日用品', '数码', '食品', '其他'])
  expect(ruleText({ mode: 'FIXED', price: '8.00' })).toBe('固定价 8.00 元/件')
  expect(ruleText({
    mode: 'STEP', firstKg: '1.000', firstPrice: '8.00', stepKg: '1.000', stepPrice: '2.00',
  })).toBe('首重 1.000 千克 8.00 元，每续 1.000 千克 2.00 元')
  expect(ruleText(undefined)).toBe('—')
  const version = { region: '浙江省', itemType: '文件' } as TariffVersion
  expect(scopeText(version)).toBe('浙江省 · 文件')
})
