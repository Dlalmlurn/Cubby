import { config, request } from '../../api'
import { EApi, GApi, HApi, InboundCarrier, JApi, type SendOrder, type TariffInputBillingRule } from '../../generated'

export const api = new EApi(config)
export const tariffs = new GApi(config)
export const cancellations = new HApi(config)
export const station = new JApi(config)
export const carriers = Object.values(InboundCarrier)
export const statuses = ['待寄出', '已支付', '已揽收', '已取消', '已拒收']
export const call = <T>(work: () => Promise<T>) => request(work, { UNAUTHORIZED: '请先登录！' })
export const time = (value?: string) => value ? value.slice(0, 19).replace('T', ' ') : '—'
export const rate = (value?: number | null) => value == null ? '暂无数据' : (value * 100).toFixed(1) + '%'
export function progress(order: SendOrder) {
  if (order.orderStatus === 1) return order.waybillNo ? '待揽收' : '已支付 · 待取号'
  if (order.orderStatus !== 0) return statuses[order.orderStatus]
  if (order.actualFee) return '待支付'
  if (!order.arrivalTime) return '待到站'
  return order.identityResult === 0 ? '实名中止' : '办理中'
}

// 整数克和分，续重向上取整，超出契约范围不提供报价。
function units(value: string | undefined, scale: 2 | 3) {
  if (!value || !(scale === 2 ? /^\d{1,8}(\.\d{1,2})?$/ : /^\d{1,7}(\.\d{1,3})?$/).test(value)) return
  const [whole, fraction = ''] = value.split('.')
  return BigInt(whole + fraction.padEnd(scale, '0'))
}

export function quote(rule: TariffInputBillingRule | undefined, weight: string) {
  const grams = units(weight, 3)
  if (!grams || !rule) return
  let amount = units(rule.price, 2)
  if (rule.mode === 'STEP') {
    const base = units(rule.firstKg, 3)
    const step = units(rule.stepKg, 3)
    const price = units(rule.firstPrice, 2)
    const extra = units(rule.stepPrice, 2)
    if (!base || !step || !price || extra === undefined) return
    amount = price + (grams <= base ? 0n : (grams - base + step - 1n) / step * extra)
  } else if (rule.mode !== 'FIXED') return
  if (!amount || amount > 9999999999n) return
  return String(amount / 100n) + '.' + String(amount % 100n).padStart(2, '0')
}
