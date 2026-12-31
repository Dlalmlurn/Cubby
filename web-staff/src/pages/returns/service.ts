import { IApi, InboundCarrier } from '../../generated'
import type { ReturnsGetRequest } from '../../generated'
import { ApiError, config, request, session } from '../../api'

export const api = new IApi(config)
export const carriers = Object.values(InboundCarrier)

export const returns = <T>(call: () => Promise<T>) => request(call, {
  UNAUTHORIZED: '请先登录工作人员账户！',
  STAFF_ONLY: '仅工作人员可办理退件交接！',
  RETURN_NOT_FOUND: '未找到可办理的包裹，请核对包裹编号！',
  INVALID_CONSENT: '请先核实收件人身份和本次办理意愿！',
  ALREADY_PICKED_UP: '该包裹已出库，无法拒收！',
  ALREADY_RETURNED: '该包裹已退回，无法拒收！',
  STAFF_ASSISTANCE_REQUIRED: '包裹尚未上架，请联系工作人员代办！',
  INVALID_WITHDRAWAL: '无法撤回，请刷新包裹详情核对！',
  UNDER_INVESTIGATION: '包裹正在调查，请先核实去向！',
  RETURN_AFTER_PICKUP: '该包裹已出库，无法登记退回！',
  HANDOVER_REQUIRED: '尚未完成实物交接，请保留待办！',
  CARRIER_MISMATCH: '承运商不符，请核对面单和交接单！',
  INVALID_REASON: '请选择超期或拒收！',
  REASON_MISMATCH: '退件依据不符，请刷新清单核对！',
  INVALID_RETURN_TIME: '请核对签收单上的实际交接时间！',
  COUNT_MISMATCH: '库位件数不符，请在盘点页按占用记录重算本层存量！',
  RETURN_FAILED: '提交失败，请重试！',
  INVALID_QUERY: '请核对筛选条件和分页参数！',
  EXPORT_FAILED: '交接单生成或打印失败，请重试！',
})

export const localTime = (value?: string | null) => value ? value.slice(0, 19).replace('T', ' ') : '—'

export const reasonLabel = (reason?: number | null) =>
  reason === 0 ? '超期' : reason === 1 ? '拒收' : '—'

export const statusLabel = (status?: string | null) =>
  status === 'PENDING' ? '待交接'
    : status === 'INVESTIGATING' ? '调查中'
      : status === 'RETURNED' ? '已退回' : '—'

export const sourceLabel = (source?: number | null) =>
  source === 0 ? '本人申请' : source === 1 ? '工作人员代办' : '—'

export const ratio = (value?: number | null) =>
  value == null ? '—' : (value * 100).toFixed(1).replace(/\.0$/, '') + '%'

export const duration = (seconds?: number | null) => {
  if (seconds == null) return '—'
  const total = Math.round(seconds)
  if (total < 60) return `${total} 秒`
  const hours = Math.floor(total / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  const rest = total % 60
  return [hours ? `${hours} 小时` : '', minutes ? `${minutes} 分` : '', rest ? `${rest} 秒` : '']
    .filter(Boolean).join(' ')
}

/** 契约把清单与导出放在同一路径，导出时按 text/csv 读取完整筛选结果。 */
export async function downloadCsv(filter: Omit<ReturnsGetRequest, 'exportCsv' | 'page' | 'pageSize'>) {
  const params = new URLSearchParams()
  if (filter.status) params.set('status', filter.status)
  if (filter.carrierName) params.set('carrierName', filter.carrierName)
  if (filter.waybillNo) params.set('waybillNo', filter.waybillNo)
  if (filter.reason != null) params.set('reason', String(filter.reason))
  if (filter.returnDate) params.set('returnDate', filter.returnDate)
  params.set('exportCsv', 'true')
  const response = await fetch('/api/returns?' + params.toString(), {
    headers: { Authorization: 'Bearer ' + (session()?.accessToken ?? ''), Accept: 'text/csv' },
  })
  if (!response.ok) {
    const body = await response.json().catch(() => ({} as Record<string, unknown>))
    const data = body as { code?: string, message?: string }
    throw new ApiError(data.code ?? 'EXPORT_FAILED', data.message ?? '交接单生成或打印失败，请重试！', body as Record<string, unknown>)
  }
  return response.blob()
}

export const shanghaiNow = () =>
  new Intl.DateTimeFormat('sv-SE', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  }).format(new Date()).replace(' ', 'T')

/** datetime-local 的上海时间转为带时区的契约时间。 */
export const contractTime = (value: string) => {
  const text = (value || '').trim()
  if (!text) return undefined
  return text.length === 16 ? `${text}:00+08:00` : `${text}+08:00`
}
