import {
  CApi,
  PickupReceiptAppResultEnum,
  PickupReceiptMethodEnum,
  PickupReceiptRelationEnum,
  PickupReceiptSmsResultEnum,
  RetentionParcelsGetCategoryEnum,
  RetentionRowReminderEnum,
  type PickupReceipt,
  type RetentionParcelsGetRequest,
  type RetentionRow,
} from '../../generated'
import { config, request } from '../../api'

export const api = new CApi(config)

const hints: Record<string, string> = {
  UNAUTHORIZED: '请先登录工作人员账户！',
  RETENTION_FORBIDDEN: '当前账户无权办理滞留或补登业务！',
  OUTSIDE_WINDOW: '当前不在提醒时段内！',
  SMS_FAILED: '短信发送失败，请核实后人工催领！',
  SMS_SAVE_FAILED: '请先核实短信发送情况，避免重复催领！',
  INVALID_MOVE: '请核对超期时间并确认实物已移架！',
  PARCEL_NOT_READY: '请核对包裹编号和在库状态！',
  RETENTION_BLOCKED: '请先核查拒收申请或调查记录！',
  INVALID_REVIEW: '请选择核实结果！',
  INVALID_PICKER_MOBILE: '请核对取件手机号，未知时留空！',
  INVALID_RELATION: '请核对取件人和取件关系！',
  DESCRIPTION_REQUIRED: '请填写现场核查经过！',
  REFERRAL_FAILED: '异常受理失败，请核对后重试！',
  COUNT_MISMATCH: '库位件数不符，请在盘点页按占用记录重算本层存量！',
  RETENTION_FAILED: '提交失败，请重试！',
  INVALID_QUERY: '请核对筛选条件和分页参数！',
  EXPORT_FAILED: '清单导出失败，请重试！',
}

export const retentionRequest = <T>(call: () => Promise<T>) => request(call, hints)

export const categories: { value: RetentionParcelsGetCategoryEnum; label: string }[] = [
  { value: RetentionParcelsGetCategoryEnum.AllInStock, label: '全部在库' },
  { value: RetentionParcelsGetCategoryEnum.NotSent, label: '待发提醒' },
  { value: RetentionParcelsGetCategoryEnum.Sent, label: '已提醒待取' },
  { value: RetentionParcelsGetCategoryEnum.OnShelfOverdue, label: '超期未移架' },
  { value: RetentionParcelsGetCategoryEnum.Moved, label: '超期堆在库' },
  { value: RetentionParcelsGetCategoryEnum.UnshelvedOverdue, label: '超期未上架' },
  { value: RetentionParcelsGetCategoryEnum.Retention, label: '滞留' },
  { value: RetentionParcelsGetCategoryEnum.Overdue, label: '超期' },
]

export const localTime = (value?: string | null) => value ? value.slice(0, 19).replace('T', ' ') : '—'

export const reminderLabel = (reminder: RetentionRowReminderEnum) =>
  reminder === RetentionRowReminderEnum.Sent ? '已发送'
    : reminder === RetentionRowReminderEnum.NotSent ? '未发送' : '未尝试'

export const methodLabel = (method: PickupReceipt['method']) =>
  method === PickupReceiptMethodEnum.NUMBER_0 ? '自助出库'
    : method === PickupReceiptMethodEnum.NUMBER_1 ? '工作人员扫码出库' : '补登出库'

export const relationLabel = (relation?: PickupReceiptRelationEnum | null) =>
  relation === PickupReceiptRelationEnum.NUMBER_0 ? '本人'
    : relation === PickupReceiptRelationEnum.NUMBER_1 ? '非本人' : '未知'

export const receiptSmsLabel = (result: PickupReceiptSmsResultEnum) =>
  result === PickupReceiptSmsResultEnum.Sent ? '已发送'
    : result === PickupReceiptSmsResultEnum.Failed ? '发送失败' : '未发送'

export const receiptAppLabel = (result: PickupReceiptAppResultEnum) =>
  result === PickupReceiptAppResultEnum.Recorded ? '已写入' : '未写入'

export function stage(row: RetentionRow, now = Date.now()): string {
  const expire = Date.parse(row.expireTime)
  if (now > expire) {
    if (row.location === '待上架') return '超期未上架'
    return row.occupied ? '超期占架 · 待移堆' : '超期堆在库'
  }
  if (now >= Date.parse(row.remindTime)) {
    return row.reminder === RetentionRowReminderEnum.Sent ? '已提醒待取' : '已达提醒时点'
  }
  return '未到提醒时点'
}

export function canRemind(row: RetentionRow, now = Date.now()): boolean {
  return row.location !== '待上架' && row.reminder !== RetentionRowReminderEnum.Sent
    && now >= Date.parse(row.remindTime) && now <= Date.parse(row.expireTime)
}

export function canMove(row: RetentionRow, now = Date.now()): boolean {
  return row.occupied && now > Date.parse(row.expireTime)
}

export function canReview(row: RetentionRow): boolean {
  return row.location !== '待上架'
}

export async function fetchAllLedger(filter: RetentionParcelsGetRequest): Promise<RetentionRow[]> {
  const items: RetentionRow[] = []
  for (let page = 1; page <= 100; page++) {
    const data = await retentionRequest(() => api.retentionParcelsGet({ ...filter, page, pageSize: 100 }))
    items.push(...data.items)
    if (items.length >= data.total || data.items.length === 0) break
  }
  return items
}

export async function downloadLedger(filter: RetentionParcelsGetRequest) {
  const blob = await retentionRequest(async () => {
    const response = await api.retentionParcelsGetRaw({ ...filter, exportCsv: true })
    return await response.raw.blob()
  })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = '滞留与超期清单.csv'
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
