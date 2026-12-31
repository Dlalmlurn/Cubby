import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from 'vitest'

const src = fileURLToPath(new URL('../src/', import.meta.url))
const read = (file: string) => readFileSync(join(src, file), 'utf8')

test('TC-B01-01 / Bug #71 入口加载 16px 基准和统一的标题、表格字号', () => {
  expect(read('main.ts')).toMatch(/import\s+['"]\.\/theme\.css['"]/)
  const theme = read('theme.css')
  expect(theme).toMatch(/html\s*\{[^}]*font-size:\s*16px\b/)
  expect(theme).toMatch(/h1\s*\{[^}]*font-size:\s*28px\b/)
  expect(theme).toMatch(/h2\s*\{[^}]*font-size:\s*20px\b/)
  expect(theme).toMatch(/h3\s*\{[^}]*font-size:\s*17px\b/)
  expect(theme).toMatch(/--font-table:\s*15px\b/)
  expect(theme).toMatch(/--font-small:\s*14px\b/)
})

test('TC-B01-01 / Bug #72 总览使用暖橙主题和标题前强调竖条', () => {
  const theme = read('theme.css')
  expect(theme).toMatch(/--bg-canvas:\s*#F5F3EE\b/i)
  expect(theme).toMatch(/--accent:\s*#A8551A\b/i)
  expect(theme).toMatch(/--accent-tint:\s*#F8EFE3\b/i)
  expect(theme).toMatch(/\.overview\s+h1::before\s*\{[^}]*background:\s*var\(--accent\)/)
  expect(theme).toMatch(/td\.problem\s*\{[^}]*color:\s*var\(--danger-ink\)/)
  expect(theme).not.toMatch(/\[role=alert\],\s*\.problem,/)
})

test('TC-B01-01 / Bug #72 工作人员端清除旧冷绿色主题与粗左边框卡片', () => {
  const oldColors = [
    '133f38', '156455', '155e52', '176758', '126150', '056455', '2e907e', 'e3f2ed',
    'e1f3ed', 'c3dcd3', 'f3f7f5', 'f5f8f7', 'f6f9f8', 'dfe9e6', 'd9e5e1', 'cad9d5',
    'b2c9c4', '98b7b0', '172f32', '1e3534', '2b4b46', '48605b', '576f6a', '5b716d',
  ]
  const legacy = new RegExp(`#(?:${oldColors.join('|')})`, 'i')
  for (const file of readdirSync(src, { recursive: true, encoding: 'utf8' })) {
    if (/\.(css|vue|ts)$/.test(file)) {
      const content = read(file)
      expect(content, file).not.toMatch(legacy)
      expect(content, file).not.toMatch(/border-left:\s*[2-9]\d*px/i)
    }
  }
})

test('TC-B01-01 / Bug #73 现场扫码卡片按内容高度排列，定位按钮与输入区相隔 16px', () => {
  const pickup = read('pages/pickup/pickup.css')
  expect(pickup).toMatch(/\.pickup\s+\.work\s*\{[^}]*align-items:\s*start\b/)
  expect(pickup).toMatch(/\.pickup\s+fieldset\s*\+\s*\.actions\s*\{[^}]*margin-top:\s*16px\b/)
})

test('TC-E01-02 / Bug #77 打印模板独立访问时展示样例票据预览并保持打印隔离', () => {
  const pickupLabel = read('print/PickupLabel.vue')
  expect(pickupLabel).toMatch(/const\s+sample:\s*PickupLabel\b/)
  expect(pickupLabel).toMatch(/<h1>取件标签<\/h1>/)
  expect(pickupLabel).toMatch(/@media\s+print\s*\{[^}]*\.preview-actions\s*\{\s*display:\s*none/)

  const waybill = read('pages/sendhandle/Waybill.vue')
  expect(waybill).toMatch(/const\s+sample:\s*SendLabel\b/)
  expect(waybill).toMatch(/<h1>快递面单<\/h1>/)
  expect(waybill).toMatch(/@media\s+print\s*\{[^}]*\.preview-actions\s*\{\s*display:\s*none/)
})
