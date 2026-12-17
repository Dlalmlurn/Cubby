import { expect, test } from '@playwright/test'

test('TC-E01-02 Bug #25 侧栏导航与真实服务隔离，可切换业务页面和打印模板', async ({ page }) => {
  // Playwright 后注册的路由优先。仅本页的导航测试兜底，新增页面也不能将模拟登录令牌发往服务端。
  await page.route('**/api/**', route => route.fulfill({
    status: 503, json: { code: 'UNAVAILABLE', message: '仅测试导航，业务数据暂不可用' },
  }))
  await page.route('**/api/station', route => route.fulfill({ json: { name: '导航测试站' } }))
  await page.route('**/api/send-orders/ledger*', route => route.fulfill({
    json: { page: 1, pageSize: 20, total: 0, items: [] },
  }))
  await page.route('**/api/send-orders/daily*', route => route.fulfill({
    json: { arrived: 0, income: '0.00', rejectRate: null, timelyRate: null },
  }))
  await page.route("**/api/operator-sessions", route => route.fulfill({ json: {
    accessToken: "test", expiresAt: "2099-01-01T00:00:00Z", operator: { operId: "OP01", operName: "值班员" },
  } }))
  await page.route('**/api/parcels*', route => route.fulfill({ json: { items: [], total: 0, statistics: { byLayer: [] } } }))
  await page.goto('/')
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('登录')
  await page.getByRole("menuitem", { name: "到件入库" }).click()
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("登录")
  await page.getByLabel("经办人编号").fill("OP01")
  await page.getByLabel("口令").fill("test")
  await page.getByRole("button", { name: "登录上岗" }).click()
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("到件入库")
  const station = await page.evaluate(async () => {
    const response = await fetch('/api/station', { headers: { Authorization: 'Bearer test' } })
    return response.json()
  })
  expect(station.name).toBe('导航测试站')
  const menu = page.getByRole('menuitem')
  await expect(menu).toHaveCount(11)
  for (const name of await menu.allTextContents()) {
    await page.getByRole('menuitem', { name }).click()
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(name)
    await expect(page.locator('aside .is-active')).toHaveText(name)
  }
})
