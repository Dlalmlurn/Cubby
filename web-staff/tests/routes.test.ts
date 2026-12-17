import { expect, test } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { pages, routes, templates } from '../src/routes'

test('九个页面和两个打印模板使用独立路由', async () => {
  const router = createRouter({ history: createMemoryHistory(), routes })
  expect(pages).toHaveLength(9)
  expect(templates).toHaveLength(2)
  expect(new Set([...pages, ...templates].map(item => item.path)).size).toBe(11)
  await router.push('/')
  expect(router.currentRoute.value.path).toBe('/login')
})
