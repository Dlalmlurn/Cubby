<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ApiError, session } from '../../api'
import type { InboundCarrier, InboundLedger, InboundParcel, InboundRequest, PickupLabel } from '../../generated'
import PickupTicket from '../../print/PickupLabel.vue'
import { api, carriers, inbound, mask, status, localTime } from './service'
import './inbound.css'

const ledger = ref<InboundLedger>()
const stats = computed(() => ledger.value?.statistics)
const query = reactive({ keyword: '', date: '', carrier: '' as InboundCarrier | '', pending: false })
const page = ref(1)
const busy = ref(false)
const hint = ref('')
const problem = ref(false)
const scan = ref<HTMLInputElement>()
const file = ref<HTMLInputElement>()
const label = ref<PickupLabel>()
const current = ref<InboundParcel>()
const selected = ref<InboundParcel>()
const code = ref('')
const actual = reactive({ shelf: '', layer: '' })
const location = ref<{ shelfNo: string, layerNo: number, storedCount: number }>()
const form = reactive({
  bill: '', mobile: '', carrier: '' as InboundCarrier | '', packaging: undefined as 0 | 1 | undefined,
  photos: [] as string[],
})
const detail = ref<InboundParcel>()
const photos = ref<string[]>([])
const modal = ref<HTMLDialogElement>()

function notify(message: string, error = false) {
  hint.value = message
  problem.value = error
}

async function run(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  try { await work() }
  catch (error) { notify(error instanceof Error ? error.message : '提交失败，请重试！', true) }
  finally { busy.value = false }
}

async function load(number = page.value): Promise<void> {
  const result = await inbound(() => api.parcelsGet({
    page: number, pageSize: 10, waybillKeyword: query.keyword || undefined, inboundDate: query.date || undefined,
    carrierName: query.carrier || undefined, pendingShelving: query.pending,
  }))
  if (!result.items.length && number > 1) return load(1)
  ledger.value = result
  page.value = number
  if (location.value) location.value = result.statistics.byLayer.find(item =>
    item.shelfNo === location.value?.shelfNo && item.layerNo === location.value?.layerNo)
}

function scanned() {
  if (!form.bill.trim()) return notify('请重新扫描快递单号！', true)
  notify('运单扫描成功，快递单号：' + form.bill.trim())
  document.getElementById('recipient')?.focus()
}

function editBill() {
  current.value = label.value = undefined
}

async function upload() {
  const files = Array.from(file.value?.files ?? [])
  if (file.value) file.value.value = ''
  await run(async () => {
    for (const photo of files) {
      const result = await inbound(() => api.inboundPhotosPost({ photo }))
      form.photos.push(result.photoRef)
    }
    notify('已上传 ' + form.photos.length + ' 张照片')
  })
}

function reset() {
  form.bill = form.mobile = ''
  form.packaging = undefined
  form.photos = []
  if (file.value) file.value.value = ''
}

function reject() {
  reset()
  label.value = current.value = undefined
  notify('该包裹不属于本站，已退回快递员（未扫描入库）')
  scan.value?.focus()
}

async function register() {
  if (!form.bill.trim()) return notify('请重新扫描快递单号！', true)
  if (!form.carrier) return notify('请从列表中选择快递公司！', true)
  if (!location.value) return notify('请先选择货架号和层号！', true)
  if (form.packaging == null) return notify('请选择外包装状况！', true)
  const input: InboundRequest = {
    carrierName: form.carrier, waybillNo: form.bill, recipientMobile: form.mobile,
    packagingStatus: form.packaging, photoRefs: form.photos,
    shelfNo: location.value.shelfNo, layerNo: location.value.layerNo,
  }
  let success = false
  await run(async () => {
    const post = () => inbound(() => api.parcelsPost({ inboundRequest: input }))
    let result
    try { result = await post() }
    catch (error) {
      if (!(error instanceof ApiError)) throw error
      if (error.code === 'DUPLICATE_WAYBILL') {
        const item = error.data.parcel as InboundParcel
        current.value = item
        label.value = { pickupCode: item.pickupCode, shelfNo: item.shelfNo, layerNo: item.layerNo }
      }
      if (error.code !== 'RETURNED_BEFORE') throw error
      if (!window.confirm(error.message)) return notify('已取消再次到件登记')
      input.redeliveryConfirmed = true
      result = await post()
    }
    current.value = result.parcel
    label.value = result.label
    const { pickupCode, shelfNo, layerNo } = result.label
    notify(`包裹已登记入库，取件码：${pickupCode}，货架位置：${shelfNo} 号货架第 ${layerNo} 层`)
    reset()
    success = true
    try { await load(1) } catch { notify(hint.value + '。台账刷新失败，请重新查询。', true) }
  })
  if (success) { await nextTick(); scan.value?.focus() }
}

async function print(item: InboundParcel) {
  await run(async () => {
    label.value = await inbound(() => api.parcelsParcelIdLabelGet({ parcelId: item.parcelId }))
    current.value = item
    await nextTick()
    if (!document.querySelector('.ticket svg rect')) return notify('条形码生成失败，请核对取件码！', true)
    window.print()
    if (window.confirm('请确认标签是否打印成功')) notify('取件码标签已打印')
  })
}

function choose(item: InboundParcel) {
  selected.value = item
  code.value = item.pickupCode
  actual.shelf = actual.layer = ''
  document.getElementById('actual')?.focus()
}

async function lookup() {
  selected.value = undefined
  if (!code.value.trim()) return notify('请扫描完整取件码！', true)
  await run(async () => {
    const result = await inbound(() => api.parcelsGet({ pickupCode: code.value.trim(), pendingShelving: true }))
    if (result.items.length !== 1) return notify('未找到待上架包裹，请核对取件码！', true)
    choose(result.items[0])
  })
}

async function shelve() {
  const item = selected.value
  if (!item) return notify('请先扫描取件码或选择待上架包裹！', true)
  if (!actual.shelf || !Number.isInteger(Number(actual.layer)) || Number(actual.layer) < 1)
    return notify('请先选择货架号和层号！', true)
  await run(async () => {
    const result = await inbound(() => api.parcelsParcelIdShelvingPost({
      parcelId: item.parcelId,
      parcelsParcelIdShelvingPostRequest: { actualShelfNo: actual.shelf, actualLayerNo: Number(actual.layer) },
    }))
    notify(result.result === 'ALREADY_SHELVED' ? '该包裹已上架，无需重复确认！' :
      '包裹已上架，库位占用已登记' + (result.smsResult === 'SENT' ? '。取件通知已发送至收件人' : ''))
    selected.value = undefined
    code.value = actual.shelf = actual.layer = ''
    try { await load() } catch { notify(hint.value + "。台账刷新失败，请重新查询。", true) }
  })
}

function clearPhotos() {
  photos.value.forEach(url => URL.revokeObjectURL(url))
  photos.value = []
  detail.value = undefined
}
async function show(item: InboundParcel) {
  await run(async () => {
    clearPhotos()
    const images = await Promise.all(item.photoRefs.map(photoRef =>
      inbound(() => api.parcelsParcelIdInboundPhotosPhotoRefGet({ parcelId: item.parcelId, photoRef }))))
    if (!modal.value) return
    photos.value = images.map(image => URL.createObjectURL(image))
    detail.value = item
    modal.value.showModal()
  })
}

onMounted(() => run(() => load()))
onUnmounted(clearPhotos)
</script>

<template>
  <div class="inbound">
    <header class="overview">
      <div><h1>到件入库</h1><small>经办人 · {{ session()?.operator.operName }}</small></div>
      <div v-for="(value, name) in { 今日入库: stats?.inboundToday, 当前在库: stats?.inStock, 今日破损: stats?.damagedToday }" :key="name">
        <span>{{ name }}</span><b>{{ value ?? '—' }}<small> 件</small></b>
      </div>
    </header>
    <p role="status" :class="{ problem }">{{ hint || '扫描快递单号，按面单核对收件人和库位。' }}</p>
    <div class="work">
      <section>
        <h2>入库登记</h2>
        <form @submit.prevent="register">
          <fieldset :disabled="busy">
            <label>快递单号<input ref="scan" v-model="form.bill" maxlength="80" @input="editBill" autofocus placeholder="扫描或输入单号" @keydown.enter.prevent="scanned"></label>
            <label>快递公司<select aria-label="快递公司" v-model="form.carrier"><option value="">请选择</option><option v-for="c in carriers" :key="c">{{ c }}</option></select></label>
            <label>收件人手机号<input id="recipient" v-model="form.mobile" type="tel" maxlength="20" placeholder="11 位手机号"></label>
            <label>外包装状况<select aria-label="外包装状况" v-model="form.packaging"><option :value="undefined">请选择</option><option :value="0">包装完好</option><option :value="1">外包装破损</option></select></label>
            <label class="wide">现场照片{{ form.packaging === 1 ? '（破损必传）' : '' }}
              <span class="file-button">拍照或选择照片</span>
              <input class="file-input" ref="file" type="file" accept="image/jpeg,image/png" capture="environment" multiple @change="upload">
            </label>
            <div v-if="form.photos.length" class="wide actions">
              <button v-for="(refId, i) in form.photos" :key="refId" type="button" @click="form.photos.splice(i, 1)">移除照片 {{ i+1 }}</button>
            </div>
            <div class="wide chosen">{{ location ? location.shelfNo+' 号货架 · 第 '+location.layerNo+' 层' : '请在货架图选择库位' }}</div>
            <div class="wide actions">
              <button class="primary">确认入库</button><button type="button" @click="reject">错投退回</button>
              <button v-if="current" type="button" @click="print(current)">打印标签</button>
            </div>
          </fieldset>
        </form>
        <PickupTicket v-if="label" :label="label" />
      </section>
      <section>
        <h2>货架实时图 <small>选择实际货架层</small></h2>
        <div class="shelves">
          <button v-for="l in stats?.byLayer" :key="l.shelfNo+'-'+l.layerNo" :disabled="busy"
            :aria-pressed="location?.shelfNo===l.shelfNo && location?.layerNo===l.layerNo" @click="location=l">
            {{ l.shelfNo }} 号架 · 第 {{ l.layerNo }} 层 <b>{{ l.storedCount }} 件</b>
          </button>
          <p v-if="stats && !stats.byLayer.length">尚未配置货架层，请先维护库位。</p>
        </div>
        <p v-if="location">该层当前存放 {{ location.storedCount }} 件</p>
        <h2>确认上架</h2>
        <form @submit.prevent="lookup" class="actions">
          <input aria-label="取件码" v-model="code" placeholder="扫描完整取件码" :disabled="busy" @input="selected=undefined">
          <button :disabled="busy">查找待上架件</button>
        </form>
        <p v-if="selected" class="chosen">{{ selected.carrierName }} · {{ selected.waybillNo }} · {{ mask(selected.recipientMobile) }}</p>
        <form @submit.prevent="shelve">
          <fieldset :disabled="busy">
            <label>实际货架号<input id="actual" v-model="actual.shelf" maxlength="20"></label>
            <label>实际层号<input v-model="actual.layer" inputmode="numeric"></label>
            <button class="primary wide" :disabled="!selected">确认上架</button>
          </fieldset>
        </form>
      </section>
    </div>
    <section class="records">
      <h2>到件台账 <small>共 {{ ledger?.total ?? 0 }} 件</small></h2>
      <form class="actions" @submit.prevent="run(() => load(1))">
        <input aria-label="单号关键词" placeholder="快递单号片段" v-model="query.keyword" maxlength="64">
        <input aria-label="入库日期" type="date" v-model="query.date">
        <select aria-label="筛选公司" v-model="query.carrier"><option value="">全部公司</option><option v-for="c in carriers" :key="c">{{ c }}</option></select>
        <label><input v-model="query.pending" type="checkbox"> 待上架</label>
        <button :disabled="busy" class="primary">查询</button>
      </form>
      <div class="scroll">
        <table>
          <thead><tr><th>取件码</th><th>快递公司 / 单号</th><th>收件人手机号</th><th>库位</th><th>包装</th><th>入库时间</th><th>状态</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="p in ledger?.items" :key="p.parcelId">
              <td><b>{{ p.pickupCode }}</b></td><td>{{ p.carrierName }}<br>{{ p.waybillNo }}</td>
              <td>{{ mask(p.recipientMobile) }}</td><td>{{ p.shelfNo }} / {{ p.layerNo }}</td>
              <td :class="{problem:p.packagingStatus===1}">{{ p.packagingStatus ? '破损' : '完好' }}</td>
              <td>{{ localTime(p.inboundTime) }}</td><td>{{ status(p) }}</td>
              <td><button :disabled="busy" @click="show(p)">详情</button>
                <button :disabled="busy" v-if="p.parcelStatus===0" @click="print(p)">补打</button>
                <button :disabled="busy" v-if="status(p)==='待上架'" @click="choose(p)">上架</button></td>
            </tr>
          </tbody>
        </table>
        <p v-if="ledger && !ledger.items.length">暂无匹配包裹</p>
      </div>
      <div class="actions pager">
        <button :disabled="page<=1 || busy" @click="run(() => load(page-1))">上一页</button>
        第 {{ page }} 页
        <button :disabled="!ledger || page*10>=ledger.total || busy" @click="run(() => load(page+1))">下一页</button>
      </div>
    </section>
    <dialog ref="modal" @close="clearPhotos">
      <template v-if="detail">
        <h2>{{ detail.pickupCode }} · {{ status(detail) }}</h2>
        <p>{{ detail.carrierName }} · {{ detail.waybillNo }} · {{ mask(detail.recipientMobile) }}</p>
        <p>入库 {{ localTime(detail.inboundTime) }} · 经办人 {{ detail.inboundOperId }}</p>
        <p>保管至 {{ localTime(detail.expireTime) }}</p>
        <img v-for="(image,i) in photos" :key="image" :src="image" :alt="'入库照片 '+(i+1)">
        <p v-if="!photos.length">无入库照片</p>
        <button @click="modal?.close()">关闭</button>
      </template>
    </dialog>
  </div>
</template>
