import { BApi, FApi, InboundCarrier } from '../../generated'
import { config, request } from '../../api'

export const api = new BApi(config)
export const evidence = new FApi(config)
export const carriers = Object.values(InboundCarrier)

export const pickup = <T>(call: () => Promise<T>) => request(call, {
  UNAUTHORIZED: '请先登录工作人员账户！',
  PICKUP_FORBIDDEN: '当前账户或终端无权办理此项业务！',
  INVALID_LOOKUP: '请重扫取件码或到柜台核对运单！',
  NOT_PICKABLE: '该包裹不在库待取状态，请联系工作人员！',
  PICKUP_BLOCKED: '包裹正在办理拒收或调查，请联系工作人员！',
  PARCEL_MISMATCH: '取件码与包裹不匹配，请联系工作人员处理',
  INVALID_IDENTITY_CODE: '身份信息识别失败，请重新出示身份码！',
  INVALID_PHOTO: '出库照片未保存，请重新拍摄并上传！',
  INVALID_PICKUP: '出库资料不完整，请重新核验！',
  KIOSK_COUNT_MISMATCH: '暂时无法办理，请到柜台处理！',
  COUNT_MISMATCH: '库位件数不符，请在盘点页按占用记录重算本层存量！',
  PICKUP_FAILED: '出库登记失败，请重试！',
  PICKUP_NOT_FOUND: '无法查看该出库记录！',
  INVALID_QUERY: '请核对筛选条件和分页参数！',
})

export const localTime = (date?: string | null) => date ? date.slice(0, 19).replace('T', ' ') : '—'
export const methodLabel = (method?: number | null) =>
  method === 0 ? '自助扫码' : method === 1 ? '工作人员扫码' : method === 3 ? '工作人员补登' : '—'
export const relationLabel = (relation?: number | null) =>
  relation === 0 ? '本人取件' : relation === 1 ? '非本人代取' : '关系未知'
export const ratio = (value?: number | null) =>
  value == null ? '—' : (value * 100).toFixed(1).replace(/\.0$/, '') + '%'
