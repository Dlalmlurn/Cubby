<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import { FApi, type ExceptionCase, type ExceptionsGet200Response, type ExceptionsExportGetRequest,
  type Investigation } from '../../generated'
import { config, request } from '../../api'

const api = new FApi(config)
const types = ['丢失','错拿','破损','去向无法确认','其他']
const progress = ['待调查','处理中','已找回','已结案']
const actions: Record<string,string> = { REPORT:'登记', CLASSIFY:'分类', REOPEN:'继续调查', UPHOLD:'维持结论', INVESTIGATE:'续记调查', CLOSE:'办结' }
const handling: Record<string,string> = { ONLY:'仅结案', SUPPLEMENT:'补登出库', LOST:'确认丢失', RETURN:'登记退件' }
const search = reactive({ parcelId:'', waybillNo:'', fromDate:'', toDate:'', exceptionType:'', exceptionStatus:'', pending:'', todoOnly:true })
let filter: ExceptionsExportGetRequest = { todoOnly:true }
const ledger = ref<ExceptionsGet200Response>()
const detail = ref<ExceptionCase>()
const entry = reactive({ id:'', type:3, text:'', file:undefined as File | undefined })
const fileInput = ref<HTMLInputElement>()
const form = ref<Investigation>({})
const image = ref('')
const busy = ref(false)
const error = ref('')
const info = ref('')

async function run(task: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = info.value = ''
  try { await task() }
  catch (e) { error.value = (e as Error).message }
  finally { busy.value = false }
}
async function load(page = 1, query = filter) {
  ledger.value = await request(() => api.exceptionsGet({ ...query, page }))
  filter = query
}
function find() {
  const query = Object.fromEntries(Object.entries(search).filter(([,v]) => v !== '')
    .map(([k,v]) => [k, k.startsWith('exception') ? Number(v) : v]))
  return run(() => load(1,query))
}
function clearImage() {
  if (image.value) URL.revokeObjectURL(image.value)
  image.value = ''
}
onUnmounted(clearImage)
function open(data: ExceptionCase) {
  clearImage()
  detail.value = data
  form.value = { lastEventId:data.eventId, action:data.pending === 'CLASSIFY' ? 'CLASSIFY' :
    data.pending === 'REVIEW' ? 'UPHOLD' : 'INVESTIGATE', exceptionType:data.exceptionType ?? undefined,
    exceptionStatus:3, handling:'ONLY', returnReason:0 }
}
function inspect(parcelId: string) {
  return run(async () => open(await request(() => api.parcelsParcelIdExceptionsGet({ parcelId }))))
}
function report() {
  return run(async () => {
    const parcelId = entry.id.trim()
    const refs = entry.file ? [(await request(() => api.parcelsParcelIdExceptionsPhotosPost({ parcelId, file:entry.file }))).evidenceRef] : []
    await request(() => api.staffParcelsParcelIdExceptionsPost({ parcelId, feedback:{
      description:entry.text, exceptionType:entry.type, evidenceRefs:refs } }))
    entry.text = ''
    entry.file = undefined
    if (fileInput.value) fileInput.value.value = ''
    info.value = '现场问题已登记'
    open(await request(() => api.parcelsParcelIdExceptionsGet({ parcelId })))
    await load()
  })
}
function save() {
  return run(async () => {
    const { action, lastEventId, text, exceptionType, exceptionStatus, responsibleParty, handling:mode,
      pickerMobile, pickerRelation, pickupConfirmed, carrierName, returnReason, handedOver, returnTime } = form.value
    const investigation: Investigation = { action, lastEventId, text }
    if (action === 'CLOSE') {
      Object.assign(investigation,{ exceptionStatus, responsibleParty, handling:mode })
      if (mode === 'SUPPLEMENT') Object.assign(investigation,{ pickerMobile, pickerRelation, pickupConfirmed })
      if (mode === 'RETURN') Object.assign(investigation,{ carrierName, returnReason, handedOver, returnTime })
    } else if (action !== 'INVESTIGATE') investigation.exceptionType = exceptionType
    const result = await request(() => api.parcelsParcelIdExceptionsInvestigationsPost({ parcelId:detail.value!.parcelId, investigation }))
    open(result)
    info.value = result.result === 'NOTIFIED' ? '处理结果已登记，并已通知反馈用户' :
      result.result === 'CLOSED' ? '处理结果已登记' : '调查记录已保存'
    await load(ledger.value?.page)
  })
}
function show(photoRef: string) {
  return run(async () => {
    clearImage()
    image.value = URL.createObjectURL(await request(() => api.parcelsParcelIdExceptionsPhotosPhotoRefGet({
      parcelId:detail.value!.parcelId, photoRef })))
  })
}
function download() {
  return run(async () => {
    const url = URL.createObjectURL(await request(() => api.exceptionsExportGet(filter)))
    const a = document.createElement('a')
    a.href = url
    a.download = '异常件明细.csv'
    a.click()
    setTimeout(() => URL.revokeObjectURL(url),1000)
  })
}
function state(c: ExceptionCase) {
  const status = progress[c.exceptionStatus ?? -1] || ''
  return c.pending === 'CLASSIFY' ? '待分类 ' + status : c.pending === 'REVIEW' ? '待复核 · ' + status : status
}
onMounted(() => run(() => load()))
</script>

<template>
  <h1>异常件调查处理</h1>
  <p v-if="error" role="alert">{{ error }}</p><p v-if="info" role="status">{{ info }}</p>
  <fieldset :disabled="busy">
    <details>
      <summary>登记现场问题</summary>
      <form @submit.prevent="report">
        <input aria-label="现场包裹编号" v-model.trim="entry.id" required placeholder="包裹编号" />
        <select aria-label="现场问题类型" v-model="entry.type"><option v-for="(t,i) in types" :key="i" :value="i">{{ t }}</option></select>
        <textarea aria-label="现场描述" v-model="entry.text" placeholder="问题描述，最多 200 字" required />
        <input type="file" ref="fileInput" accept="image/png,image/jpeg" @change="entry.file = fileInput?.files?.[0]" />
        <button>登记</button>
      </form>
    </details>
    <section>
      <form @submit.prevent="find">
        <input v-model.trim="search.parcelId" placeholder="包裹编号" aria-label="包裹编号" />
        <input v-model.trim="search.waybillNo" placeholder="完整运单号" aria-label="运单号" />
        <input type="date" aria-label="首次登记起日" v-model="search.fromDate" />至
        <input type="date" aria-label="首次登记止日" v-model="search.toDate" />
        <select aria-label="主类型" v-model="search.exceptionType"><option value="">全部类型</option>
          <option v-for="(t,i) in types.slice(0,4)" :key="i" :value="String(i)">{{ t }}</option></select>
        <select aria-label="进度" v-model="search.exceptionStatus"><option value="">全部进度</option>
          <option v-for="(t,i) in progress" :key="i" :value="String(i)">{{ t }}</option></select>
        <select aria-label="待办" v-model="search.pending"><option value="">全部标记</option>
          <option value="CLASSIFY">待分类</option><option value="REVIEW">待复核</option><option value="NONE">无标记</option></select>
        <label><input type="checkbox" v-model="search.todoOnly" />仅待办</label>
        <button>查询</button><button type="button" class="light" @click="download">导出全部匹配件</button>
      </form>
      <template v-if="ledger">
        <p class="summary">异常件 {{ ledger.total }} 件　办结率 {{ ledger.successRate == null ? '—' : (ledger.successRate*100).toFixed(2)+'%' }}
         　平均时长 {{ ledger.avgHours == null ? '—' : ledger.avgHours.toFixed(2)+' 小时' }}
          <span v-for="(n,k) in ledger.byType" :key="k">　{{ types[Number(k)] || '未分类' }} {{ n }}</span></p>
        <table><thead><tr><th>首次登记</th><th>包裹编号 / 运单号</th><th>类型</th><th>进度</th><th>操作</th></tr></thead>
          <tbody><tr v-for="c in ledger.items" :key="c.parcelId">
            <td>{{ String(c.firstRegisteredAt).slice(0,16).replace('T',' ') }}</td><td>{{ c.parcelId }}<br />{{ c.waybillNo }}</td>
            <td>{{ types[c.exceptionType ?? -1] || '未分类' }}</td><td>{{ state(c) }}</td>
            <td><button class="light" @click="inspect(c.parcelId)">完整档案</button></td>
          </tr></tbody>
        </table>
        <p v-if="ledger.total === 0">没有匹配记录</p>
        <nav><button :disabled="ledger.page === 1" @click="run(() => load(ledger!.page-1))">上一页</button>
          第 {{ ledger.page }} 页 <button :disabled="ledger.page*ledger.pageSize >= ledger.total" @click="run(() => load(ledger!.page+1))">下一页</button></nav>
      </template>
    </section>
    <section v-if="detail">
      <h2>{{ detail.parcelId }} · {{ state(detail) }}</h2>
      <p>运单 {{ detail.waybillNo }}　入库经办人 {{ detail.inboundOperId }}
        <button class="light" @click="inspect(detail.parcelId)">刷新档案</button></p>
      <p>入库照片　<span v-if="!detail.inboundPhotoRefs?.length">未留存照片</span>
        <button v-for="(ref,i) in detail.inboundPhotoRefs" :key="ref" @click="show(ref)">照片 {{ i+1 }}</button></p>
      <p v-if="detail.pickupRecord">出库 {{ detail.pickupRecord.registerTime }} · {{ detail.pickupRecord.operId || '自助机' }}
        · 取件人 {{ detail.pickupRecord.pickerId || '未知' }} · 方式 {{ detail.pickupRecord.pickupMethod }}
        <button v-if="detail.pickupRecord.photoRef" @click="show(detail.pickupRecord.photoRef)">出库照片</button>
        <span v-else>未留存照片</span></p>
      <p v-else>无出库记录</p>
      <p v-if="detail.responsibleParty">责任方　{{ detail.responsibleParty }}</p>
      <article v-for="event in detail.events" :key="event.eventId">
        {{ String(event.eventTime).slice(0,19).replace('T',' ') }}　{{ event.userId || event.operId }}
        · {{ actions[event.action || ''] }} · {{ types[event.exceptionType ?? -1] }} {{ handling[event.handling || ''] }}
        <p>{{ event.text }}</p>
        <button v-for="(ref,i) in event.evidenceRefs" :key="ref" @click="show(ref)">反馈照片 {{ i+1 }}</button>
      </article>
      <img v-if="image" :src="image" alt="调查证据原图" />
      <form v-if="detail.pending !== 'NONE' || (detail.exceptionStatus ?? 0)<2" @submit.prevent="save">
        <select v-model="form.action" aria-label="处理操作">
          <option v-for="key in detail.pending==='CLASSIFY' ? ['CLASSIFY'] : detail.pending==='REVIEW' ? ['UPHOLD','REOPEN'] : ['INVESTIGATE','CLOSE']"
            :key="key" :value="key">{{ actions[key] }}</option>
        </select>
        <select v-if="detail.pending !== 'NONE'" v-model="form.exceptionType" aria-label="核定类型" required>
          <option v-for="(t,i) in types.slice(0,4)" :key="i" :value="i">{{ t }}</option></select>
        <template v-if="form.action==='CLOSE'">
          <select v-model="form.exceptionStatus" aria-label="结案进度"><option :value="2">已找回</option><option :value="3">已结案</option></select>
          <select v-model="form.handling" aria-label="处理方式"><option v-for="(t,k) in handling" :key="k" :value="k">{{ t }}</option></select>
          <input v-model="form.responsibleParty" placeholder="责任方（可选，仅后台可见）" />
          <template v-if="form.handling==='SUPPLEMENT'">
            <label><input type="checkbox" v-model="form.pickupConfirmed" required />核实已取走</label>
            <input v-model.trim="form.pickerMobile" placeholder="取件手机号（可选）" />
            <select v-model="form.pickerRelation" aria-label="取件关系"><option :value="undefined">关系未知</option>
              <option :value="0">本人</option><option :value="1">代取</option></select>
          </template>
          <template v-if="form.handling==='RETURN'">
            <select v-model="form.returnReason" aria-label="退件原因"><option :value="0">超期</option><option :value="1">拒收</option></select>
            <input v-model.trim="form.carrierName" placeholder="承运商" required />
            <input type="datetime-local" v-model="form.returnTime" aria-label="实际交接时间（上海）" required />
            <label><input type="checkbox" v-model="form.handedOver" required />已交接</label>
          </template>
        </template>
        <textarea v-model="form.text" required :placeholder="form.action==='CLOSE' ? '向学生公开的结论' : '核实经过或依据（仅后台可见）'" />
        <button>保存处理结果</button>
      </form>
    </section>
  </fieldset>
</template>

<style scoped>
fieldset { border:0; padding:0; min-width:0 }
details,section { background:white; border:1px solid #dfe9e6; border-radius:12px; padding:20px; margin:18px 0; overflow:auto }
summary { cursor:pointer; color:#155e52; font-weight:bold }
h2 { font-size:18px }
form,nav { display:flex; align-items:center; flex-wrap:wrap; gap:10px; margin:12px 0 }
input,select,textarea,button { font:inherit; border:1px solid #cddcd9; padding:9px; border-radius:6px }
textarea { width:100%; min-height:68px }
button { background:#155e52; color:white; border:0; cursor:pointer }
button:disabled { opacity:.45; cursor:default }
.light,.summary { background:#eaf6f2; color:#155e52 }
.summary { padding:16px }
table { width:100%; text-align:left; font-size:14px; border-collapse:collapse }
td,th,article { padding:12px; border-bottom:1px solid #e6eeeb }
article p { white-space:pre-wrap; overflow-wrap:anywhere }
img { max-width:100%; max-height:520px }
[role=alert] { color:#ac3929; position:sticky; top:8px; background:#fff2ea; padding:14px }
</style>
