import { expect, test } from '@playwright/test'

// 默认使用契约响应。联调时在专用库直接预置 E17、JS00000017、资费 #17 和本人会话，提供服务 /api 地址与凭据。
// 扫码枪、纸质打印和学生端真机操作留给系统测试。
test('TC-E01-03 TC-E02-01 TC-E03-01 TC-E04-01 扫码、核价、支付、补打、揽收', async ({ page, request }) => {
  const backend = process.env.CUBBY_E_API
  const order = {
    orderId: 'E17', sendCode: 'JS00000017', orderStatus: 0, carrierName: '中通快递', itemType: '文件',
    senderName: '甲', senderMobile: '13800000000', receiverName: '丙', receiverMobile: '13900000000',
    receiverAddress: '浙江省杭州市西湖区1号', tariffId: 17, estimatedFee: '8.00', orderTime: '2026-06-01T10:00:00+08:00',
  }
  const bill = 'MOCK-E17'
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname.slice(4)
    const send = (json: unknown) => route.fulfill({ json })
    if (path === '/tariffs/17') return send({ tariffId: 17, enabled: false, billingRule: {
      mode: 'STEP', firstKg: '1.000', stepKg: '1.000', firstPrice: '8.00', stepPrice: '2.00',
    } })
    if (backend) return route.fulfill({ response: await route.fetch({ url: backend + route.request().url().split('/api')[1] }) })
    switch (path) {
      case '/operator-sessions': return send({ operator: { operName: '值班员' }, accessToken: 'test', expiresAt: '2099-01-01T00:00:00Z' })
      case '/station': return send({ name: '东区驿站' })
      case '/send-orders/daily': return send({ arrived: 1, income: '12.00', rejectRate: 0, timelyRate: 1 })
      case '/send-orders/ledger': return send({ page: 1, pageSize: 20, items: [order], total: 1 })
      case '/send-orders/arrivals':
        expect(route.request().postDataJSON()).toEqual({ sendCode: order.sendCode })
        return send(Object.assign(order, { arrivalTime: '2026-06-01T11:00:00+08:00' }))
      case '/send-orders/E17/inspection':
        expect(route.request().postDataJSON()).toEqual({ identityResult: 1, inspectionResult: 1, actualWeight: '2.35', actualFee: '12.00' })
        return send(Object.assign(order, route.request().postDataJSON()))
      case '/send-orders/E17/label':
        expect(order.orderStatus).toBe(1)
        return send(Object.assign(order, { waybillNo: bill }))
      case '/send-orders/E17/collection':
        expect(route.request().postDataJSON()).toEqual({ carrierName: '中通快递', waybillNo: bill, received: true })
        Object.assign(order, { orderStatus: 2, collectTime: '2026-06-01T12:00:00+08:00' })
        return send({ ...order, sms: 'SENT', repeated: false })
      default: throw new Error(path)
    }
  })
  await page.goto('/send-handle')
  const button = (name: string) => page.getByRole('button', { name, exact: true })
  const notice = page.getByRole('status')
  await page.getByLabel('经办人编号').fill('OP01')
  await page.getByLabel('口令').fill(process.env.CUBBY_DEV_OPER_PASSWORD || 'test')
  await button('登录上岗').click()
  const scan = page.getByLabel('寄件码', { exact: true })
  await scan.fill(order.sendCode)
  await scan.press('Enter')
  await expect(notice).toContainText('已定位寄件订单：E17')
  await page.getByLabel('实名核验').selectOption({ label: '通过' })
  await page.getByLabel('物品验视').selectOption({ label: '通过' })
  await page.getByLabel('实重（千克）').fill('2.35')
  await button('采用原版核价 12.00 元').click()
  await button('保存核验并推送线上支付').click()
  await expect(notice).toHaveText('运费已确认：12.00元，已通知寄件人线上支付')
  await expect(button('获取快递单号')).toHaveCount(0)
  if (backend) {
    const response = await request.post(backend + '/send-orders/E17/payment', {
      headers: { Authorization: 'Bearer ' + process.env.CUBBY_E_USER_TOKEN },
    })
    expect(response.status()).toBe(200)
    expect((await response.json()).orderStatus).toBe(1)
  } else order.orderStatus = 1
  await button('刷新支付结果').click()
  await button('获取快递单号').click()
  await expect(page.getByRole('img', { name: bill }).locator('rect').first()).toBeVisible()
  await page.evaluate(() => { window.print = () => { document.body.dataset.printed = 'yes' } })
  page.once('dialog', dialog => dialog.dismiss())
  await button('打印面单').click()
  await expect(notice).toHaveText('打印失败，请用原单号补打！')
  await page.getByRole('row').filter({ hasText: bill }).getByText('办理').click()
  await button('补打原面单').click()
  await expect(page.locator('.waybill')).toContainText(bill)
  await expect(page.locator('.waybill')).toContainText(order.receiverAddress)
  page.once('dialog', dialog => dialog.accept())
  await button('打印面单').click()
  await expect(page.locator('body')).toHaveAttribute('data-printed', 'yes')
  await expect(notice).toHaveText('快递面单已打印')
  await page.getByLabel('交接公司').selectOption('中通快递')
  await page.getByLabel('面单运单号').fill(bill)
  await expect(button('揽收登记')).toBeDisabled()
  await page.getByLabel('快递员已确认接收实物').check()
  await button('揽收登记').click()
  await expect(notice).toHaveText('揽收登记成功，订单已置为已揽收，已发送揽收短信')
  await expect(page.locator('tbody')).toContainText('已揽收')
})

test('TC-E03-03 100 张首打中模拟一张失败，补打不计入首打记录', async ({ page }) => {
  test.setTimeout(90000)
  const orders = Array.from({ length: 100 }, (_, i) => ({
    orderId: 'S' + i, sendCode: 'JS' + String(i).padStart(8, '0'), carrierName: 'EMS', waybillNo: 'X' + i,
    orderStatus: 1, senderName: '甲', senderMobile: '13800000000', receiverName: '乙', receiverMobile: '13900000000',
    receiverAddress: '浙江省杭州市', arrivalTime: '2026-06-01T11:00:00+08:00',
  }))
  await page.route('**/api/**', route => {
    const url = new URL(route.request().url())
    const send = (json: unknown) => route.fulfill({ json })
    switch (url.pathname) {
      case '/api/operator-sessions': return send({ operator: { operName: '值班员' }, accessToken: 'test', expiresAt: '2099-01-01T00:00:00Z' })
      case '/api/station': return send({ name: '东区驿站' })
      case '/api/send-orders/daily': return send({ arrived: 100, income: '1200.00', rejectRate: 0, timelyRate: 0 })
      case '/api/send-orders/ledger': {
        const page = Number(url.searchParams.get('page'))
        return send({ page, pageSize: 20, items: orders.slice((page - 1) * 20, page * 20), total: 100 })
      }
      default: {
        const order = orders.find(item => url.pathname === '/api/send-orders/' + item.orderId + '/label')
        if (!order) throw new Error(url.pathname)
        return send(order)
      }
    }
  })
  await page.goto('/send-handle')
  await page.getByLabel('经办人编号').fill('OP01')
  await page.getByLabel('口令').fill('test')
  await page.getByRole('button', { name: '登录上岗' }).click()
  await expect(page.locator('tbody tr')).toHaveCount(20)
  await page.evaluate(() => { window.print = () => {} })
  const record = new Map<string, boolean>()
  const button = (name: string) => page.getByRole('button', { name, exact: true })
  for (const [index, order] of [...orders, orders[99]].entries()) {
    if (index > 0 && index < 100 && index % 20 === 0) await button('下一页').click()
    const row = page.getByRole('row').filter({ hasText: order.sendCode })
    await row.getByText('办理').click()
    await button('补打原面单').click()
    await expect(page.locator('.waybill svg')).toHaveAttribute('aria-label', order.waybillNo)
    page.once('dialog', dialog => index === 99 ? dialog.dismiss() : dialog.accept())
    await button('打印面单').click()
    const success = await page.getByRole('status').innerText() === '快递面单已打印'
    if (!record.has(order.orderId)) record.set(order.orderId, success)
    else expect(success).toBe(true)
  }
  expect(record.size).toBe(100)
  expect([...record.values()].filter(Boolean).length).toBe(99)
  await expect(page.locator('.send-stats')).not.toContainText('打印')
})
