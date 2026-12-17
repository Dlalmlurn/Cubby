import { expect, test } from '@playwright/test'

test('侧栏可切换业务页面和打印模板', async ({ page }) => {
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
  const menu = page.getByRole('menuitem')
  await expect(menu).toHaveCount(11)
  for (const name of await menu.allTextContents()) {
    await page.getByRole('menuitem', { name }).click()
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(name)
    await expect(page.locator('aside .is-active')).toHaveText(name)
  }
})
