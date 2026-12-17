import { expect, test } from '@playwright/test'

test('侧栏可切换业务页面和打印模板', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('heading')).toHaveText('登录')
  const menu = page.getByRole('menuitem')
  await expect(menu).toHaveCount(11)
  for (const name of await menu.allTextContents()) {
    await page.getByRole('menuitem', { name }).click()
    await expect(page.getByRole('heading')).toHaveText(name)
    await expect(page.locator('aside .is-active')).toHaveText(name)
  }
})
