import { AApi, InboundCarrier, type InboundParcel } from '../../generated'
import { config, request } from '../../api'

export const api = new AApi(config)
export const carriers = Object.values(InboundCarrier)
export const mask = (phone: string) => phone.replace(/^(\d{3})\d{4}/, '$1****')
export const status = (p: InboundParcel) => {
  if (p.parcelStatus === 2) return '已出库'
  if (p.parcelStatus === 3) return '已退回'
  return p.shelvedTime ? '在库待取' : '待上架'
}
export const localTime = (date: string) => date.slice(0, 19).replace('T', ' ')
export const inbound = <T>(call: () => Promise<T>) => request(call, {
  UNAUTHORIZED: '请先登录工作人员账户！',
  STAFF_ONLY: '当前账户无权办理到件业务！',
  INVALID_QUERY: '请核对筛选条件和分页参数！',
  INVALID_PHOTO: '照片不可用，请重新上传！',
  UPLOAD_FAILED: '照片不可用，请重新上传！',
  PHOTO_REQUIRED: '请补拍并上传破损照片！',
  LOCATION_REQUIRED: '请先选择货架号和层号！',
  COMMIT_FAILED: '提交失败，请重试！',
})
