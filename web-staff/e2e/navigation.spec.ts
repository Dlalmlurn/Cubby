import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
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
  await page.route('**/api/retention/parcels*', route => route.fulfill({ json: {
    page: 1, pageSize: 20, total: 0, items: [], pendingCount: 0, remindedCount: 0,
    overdueOnShelf: 0, overdueMoved: 0, overdueUnshelved: 0, todaySupplemented: 0,
  } }))
})

test('TC-E01-02 Bug #25 侧栏导航与真实服务隔离，可切换业务页面和打印模板', async ({ page }) => {
  await page.route('**/api/pickups*', route => route.fulfill({ json: {
    page: 1, pageSize: 10, total: 0, items: [], pickedUpCount: 0, supplementCount: 0, unknownCount: 0,
  } }))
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

test('TC-C02-02 出库页手动输入包裹编号补登后刷新台账和统计', async ({ page }) => {
  let saved = false
  const pickup = {
    parcelId: 'P11', pickupId: 11, method: 3, registerTime: '2026-06-01T10:00:00+08:00',
    confirmedLost: false, smsResult: 'SENT', appResult: 'SKIPPED',
  }
  await page.route('**/api/pickups*', route => {
    const items = saved ? [{ ...pickup, pickupCode: '01-1-0011', carrierName: 'EMS', waybillNo: 'WB-P11' }] : []
    return route.fulfill({ json: {
      page: 1, pageSize: 10, total: items.length, items, pickedUpCount: items.length,
      supplementCount: items.length, unknownCount: items.length,
    } })
  })
  await page.route('**/api/parcels/P11/supplemental-pickup', route => {
    expect(route.request().postDataJSON()).toEqual({ result: 'TAKEN' })
    saved = true
    return route.fulfill({ status: 201, json: { result: 'SUPPLEMENTED', parcelId: 'P11', pickup } })
  })
  await page.goto('/pickup')
  await page.getByLabel('经办人编号').fill('OP01')
  await page.getByLabel('口令').fill('test')
  await page.getByRole('button', { name: '登录上岗' }).click()
  await expect(page.getByText('暂无匹配出库记录')).toBeVisible()
  await page.getByLabel('包裹编号').fill(' P11 ')
  await page.getByRole('button', { name: /确认包裹已取走/ }).click()
  await expect(page.locator('.recheck .receipt')).toContainText('短信 已发送')
  await expect(page.getByRole('row').filter({ hasText: 'WB-P11' })).toContainText('工作人员补登')
  await expect(page.locator('.overview div').filter({ hasText: '漏扫补登' })).toContainText('1 件')
})
