import { GApi, InboundCarrier, type TariffInputBillingRule, type TariffVersion } from '../../generated'
import { config, request } from '../../api'

export const api = new GApi(config)
export const carriers: string[] = Object.values(InboundCarrier).map(String)
export const itemTypes = ['全部', '文件', '衣物', '日用品', '数码', '食品', '其他']
export const call = <T>(work: () => Promise<T>) => request(work, {
  UNAUTHORIZED: '请先登录工作人员账户！',
  STAFF_ONLY: '无操作权限',
})

export function ruleText(rule?: TariffInputBillingRule) {
  if (!rule) return '—'
  if (rule.mode === 'FIXED') return `固定价 ${rule.price ?? '—'} 元/件`
  if (rule.mode === 'STEP') {
    return `首重 ${rule.firstKg ?? '—'} 千克 ${rule.firstPrice ?? '—'} 元，每续 ${rule.stepKg ?? '—'} 千克 ${rule.stepPrice ?? '—'} 元`
  }
  return rule.mode || '—'
}

export function scopeText(version: TariffVersion) {
  return `${version.region} · ${version.itemType}`
}
