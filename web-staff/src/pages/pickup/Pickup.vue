<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, reactive, ref } from 'vue'
import { session } from '../../api'
import type { InboundCarrier, PickupLedger, PickupReceipt, PickupRow, PickupTarget } from '../../generated'
import { api, carriers, evidence, localTime, methodLabel, pickup, ratio, relationLabel } from './service'
import SupplementPanel from '../retention/SupplementPanel.vue'
import './pickup.css'

function today(): string {
  return new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
}

const ledger = ref<PickupLedger>()
const page = ref(1)
const busy = ref(false)
const hint = ref('')
const problem = ref(false)
const codeInput = ref<HTMLInputElement>()
const idInput = ref<HTMLInputElement>()
const preview = ref('')

const form = reactive({ code: '', carrier: '' as InboundCarrier | '', waybill: '', identity: '' })
const target = ref<PickupTarget>()
const matched = ref(false)
const photoRef = ref('')
const receipt = ref<PickupReceipt>()

const query = reactive({
  date: today(), waybillNo: '', pickupCode: '', carrier: '' as InboundCarrier | '',
  method: '' as '' | 0 | 1 | 3, relation: '' as '' | 0 | 1,
})

const detail = ref<PickupRow>()
const photos = ref<string[]>([])
const photoProblem = ref('')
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

let ledgerRequest = 0
async function load(number = page.value): Promise<void> {
  const request = ++ledgerRequest
  const result = await pickup(() => api.pickupsGet({
    page: number, pageSize: 10,
    date: query.date || undefined,
    waybillNo: query.waybillNo.trim() || undefined,
    pickupCode: query.pickupCode.trim() || undefined,
    carrierName: query.carrier || undefined,
    method: query.method === '' ? undefined : query.method,
    relation: query.relation === '' ? undefined : query.relation,
  }))
  if (request !== ledgerRequest) return
  if (!result.items.length && number > 1) return load(1)
  ledger.value = result
  page.value = number
}

async function afterSupplement() {
  try { await load(1) }
  catch { notify('台账刷新失败，请重新查询。', true) }
}

function clearPreview() {
  if (preview.value) URL.revokeObjectURL(preview.value)
  preview.value = ''
}

function reset() {
  target.value = undefined
  matched.value = false
  photoRef.value = ''
  form.identity = ''
  form.code = ''
  form.carrier = ''
  form.waybill = ''
  clearPreview()
}

async function restart() {
  reset()
  notify('')
  await nextTick()
  codeInput.value?.focus()
}

async function locate() {
  if (busy.value) return
  const code = form.code.trim()
  const waybill = form.waybill.trim()
  if (!code && (!form.carrier || !waybill)) return notify('请重扫取件码或到柜台核对运单！', true)
  await run(async () => {
    const result = await pickup(() => api.pickupLookupPost({
      pickupLookup: code ? { pickupCode: code } : { carrierName: form.carrier as InboundCarrier, waybillNo: waybill },
    }))
    receipt.value = undefined
    target.value = result
    matched.value = false
    photoRef.value = ''
    form.identity = ''
    clearPreview()
    notify(`已定位 ${result.carrierName} 尾号 ${result.waybillTail}，当前位置：${result.location}，请核对面单与实物`)
  })
}

function accept() {
  matched.value = true
  notify('面单核对一致，请拍摄并上传现场照片')
}

function reject() {
  reset()
  notify('取件码与包裹不匹配，请联系工作人员处理', true)
}

async function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  const item = target.value
  if (!file || !item) return
  await run(async () => {
    const ref = await pickup(() => api.parcelsParcelIdPickupPhotoPost({ parcelId: item.parcelId, photo: file }))
    clearPreview()
    photoRef.value = ref
    preview.value = URL.createObjectURL(file)
    notify('照片已保存，请扫描取件人身份码')
    await nextTick()
    idInput.value?.focus()
  })
}

async function submitPickup() {
  const item = target.value
  if (!item) return notify('请重扫取件码或到柜台核对运单！', true)
  if (!matched.value) return notify('请先核对面单并确认相符！', true)
  if (!photoRef.value) return notify('出库照片未保存，请重新拍摄并上传！', true)
  if (!form.identity.trim()) return notify('身份信息识别失败，请重新出示身份码！', true)
  await run(async () => {
    const saved = await pickup(() => api.pickupsPost({
      pickup: {
        parcelId: item.parcelId, pickupCode: item.pickupCode, identityCode: form.identity.trim(),
        matched: true, photoRef: photoRef.value,
      },
    }))
    receipt.value = saved
    let message = (saved.smsResult === 'SKIPPED' ? '该包裹已登记出库，返回原回执。' : '出库成功，请带走包裹。')
      + `${methodLabel(saved.method)}，${relationLabel(saved.relation)}，登记时间 ${localTime(saved.registerTime)}`
    if (saved.smsResult === 'SENT') message += '；出库短信已发送'
    if (saved.smsResult === 'FAILED') message += '；出库短信发送失败，已记录'
    if (saved.appResult === 'RECORDED') message += '；已写入 App 出库消息'
    else if (saved.smsResult !== 'SKIPPED') message += '；收件人未绑定账户，未写入 App 消息'
    reset()
    notify(message)
    try { await load(1) } catch { notify(hint.value + '。台账刷新失败，请重新查询。', true) }
  })
  await nextTick()
  codeInput.value?.focus()
}

function clearPhotos() {
  photos.value.forEach(url => URL.revokeObjectURL(url))
  photos.value = []
  photoProblem.value = ''
  detail.value = undefined
}

async function show(item: PickupRow) {
  await run(async () => {
    clearPhotos()
    const row = await pickup(() => api.parcelsParcelIdPickupGet({ parcelId: item.parcelId }))
    detail.value = row
    if (row.photoRef) {
      try {
        const image = await evidence.parcelsParcelIdExceptionsPhotosPhotoRefGet({
          parcelId: row.parcelId, photoRef: row.photoRef,
        })
        photos.value = [URL.createObjectURL(image)]
      } catch { photoProblem.value = '照片读取失败，请复核！' }
    }
    modal.value?.showModal()
  })
}

onMounted(() => run(() => load()))
onUnmounted(() => { clearPreview(); clearPhotos() })
</script>

<template>
  <div class="pickup">
    <header class="overview">
      <div>
        <h1>取件与出库登记</h1>
        <small>经办人 · {{ session()?.operator.operName }}</small>
      </div>
      <div><span>今日出库</span><b>{{ ledger?.pickedUpCount ?? '—' }}<small> 件</small></b></div>
      <div><span>漏扫补登</span><b>{{ ledger?.supplementCount ?? '—' }}<small> 件</small></b></div>
      <div><span>关系未知</span><b>{{ ledger?.unknownCount ?? '—' }}<small> 件</small></b></div>
    </header>
    <p role="status" :class="{ problem }">
      {{ hint || '重新扫取件码（或按公司和单号查件），核对面单并拍照，再扫身份码提交。' }}
    </p>
    <div class="work">
      <section>
        <h2>现场扫码出库</h2>
        <form @submit.prevent="locate">
          <fieldset :disabled="busy || !!target">
            <label class="wide">取件码
              <input ref="codeInput" v-model="form.code" maxlength="32" autofocus
                placeholder="扫描或输入完整取件码" @keydown.enter.prevent="locate">
            </label>
            <label>快递公司（按运单查件）
              <select aria-label="快递公司" v-model="form.carrier" :disabled="!!form.code.trim()">
                <option value="">请选择</option>
                <option v-for="c in carriers" :key="c">{{ c }}</option>
              </select>
            </label>
            <label>快递单号（按运单查件）
              <input v-model="form.waybill" maxlength="80" :disabled="!!form.code.trim()"
                placeholder="标签读不出时按公司和单号查件">
            </label>
          </fieldset>
          <div class="actions">
            <button v-if="!target" class="primary" :disabled="busy">定位包裹</button>
            <button v-else type="button" :disabled="busy" @click="restart">重新开始</button>
          </div>
        </form>
        <template v-if="target">
          <p class="chosen">{{ target.pickupCode }} · {{ target.carrierName }} · 尾号 {{ target.waybillTail }}</p>
          <p>当前位置：{{ target.location }}，请核对面单与实物</p>
          <div class="actions">
            <button :disabled="busy || matched" @click="accept">面单相符</button>
            <button :disabled="busy" @click="reject">面单不符</button>
          </div>
          <div class="step">
            <h3>② 现场拍照</h3>
            <label>现场照片
              <span class="file-button">{{ photoRef ? '已保存，重拍或重新上传' : '拍照或选择照片' }}</span>
              <input class="file-input" type="file" accept="image/jpeg,image/png" capture="environment"
                :disabled="busy || !matched" @change="upload">
            </label>
            <img v-if="preview" class="preview" :src="preview" alt="现场照片预览">
            <p v-if="photoRef" class="note">照片已保存，请扫描取件人身份码；同一终端继续办理本件时照片可继续使用。</p>
          </div>
          <div class="step">
            <h3>③ 扫身份码并提交</h3>
            <form @submit.prevent="submitPickup">
              <label>身份码
                <input ref="idInput" v-model="form.identity" maxlength="300" :disabled="busy || !photoRef || !matched"
                  placeholder="扫描手机上的短时身份码">
              </label>
              <button class="primary" :disabled="busy || !matched || !photoRef || !form.identity.trim()">提交出库</button>
            </form>
          </div>
        </template>
        <div v-if="receipt" class="result">
          <b>登记回执 #{{ receipt.pickupId }}</b>
          取件关系：{{ relationLabel(receipt.relation) }} · 出库方式：{{ methodLabel(receipt.method) }}
          · 登记时间：{{ localTime(receipt.registerTime) }}<br>
          短信：{{ receipt.smsResult === 'SENT' ? '已发送' : receipt.smsResult === 'FAILED' ? '发送失败' : '重复登记未重发' }}
          · App 消息：{{ receipt.appResult === 'RECORDED' ? '已写入' : '未写入' }}
          <template v-if="receipt.confirmedLost"><br>该件已确认丢失，不记实际交付。</template>
        </div>
      </section>
      <SupplementPanel class="recheck" @done="afterSupplement" />
    </div>
    <section class="records">
      <h2>出库台账 <small>共 {{ ledger?.total ?? 0 }} 条</small></h2>
      <form class="actions" @submit.prevent="run(() => load(1))">
        <input aria-label="出库日期" type="date" v-model="query.date">
        <input aria-label="取件码" v-model="query.pickupCode" maxlength="32" placeholder="完整取件码">
        <input aria-label="快递单号" v-model="query.waybillNo" maxlength="80" placeholder="完整运单号">
        <select aria-label="筛选公司" v-model="query.carrier">
          <option value="">全部公司</option>
          <option v-for="c in carriers" :key="c">{{ c }}</option>
        </select>
        <select aria-label="筛选方式" v-model="query.method">
          <option value="">全部方式</option>
          <option :value="0">自助扫码</option>
          <option :value="1">工作人员扫码</option>
          <option :value="3">工作人员补登</option>
        </select>
        <select aria-label="筛选关系" v-model="query.relation">
          <option value="">全部关系</option>
          <option :value="0">本人取件</option>
          <option :value="1">非本人代取</option>
        </select>
        <button :disabled="busy" class="primary">查询</button>
      </form>
      <div v-if="ledger" class="stats">
        <span>实际出库 <b>{{ ledger.pickedUpCount }}</b> 件（匹配 <b>{{ ledger.total }}</b> 条，含确认丢失）</span>
        <span>取件关系：本人 <b>{{ ratio(ledger.selfRatio) }}</b> · 非本人 <b>{{ ratio(ledger.proxyRatio) }}</b></span>
        <span>渠道：自助 <b>{{ ratio(ledger.kioskRatio) }}</b> · 柜台 <b>{{ ratio(ledger.counterRatio) }}</b></span>
        <span>关系未知 <b>{{ ledger.unknownCount }}</b> 件 · 漏扫补登 <b>{{ ledger.supplementCount }}</b> 件</span>
      </div>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>出库编号</th><th>快递公司 / 单号</th><th>取件码</th><th>方式</th><th>关系</th>
              <th>经办人</th><th>登记时间</th><th>说明</th><th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in ledger?.items" :key="row.pickupId">
              <td>#{{ row.pickupId }}</td>
              <td>{{ row.carrierName }}<br>{{ row.waybillNo }}</td>
              <td><b>{{ row.pickupCode }}</b></td>
              <td>{{ methodLabel(row.method) }}</td>
              <td>{{ relationLabel(row.relation) }}</td>
              <td>{{ row.operId ?? '—' }}</td>
              <td>{{ localTime(row.registerTime) }}</td>
              <td :class="{ problem: row.confirmedLost }">{{ row.confirmedLost ? '确认丢失' : '—' }}</td>
              <td><button :disabled="busy" @click="show(row)">详情</button></td>
            </tr>
          </tbody>
        </table>
        <p v-if="ledger && !ledger.items.length">暂无匹配出库记录</p>
      </div>
      <div class="actions pager">
        <button :disabled="page <= 1 || busy" @click="run(() => load(page - 1))">上一页</button>
        第 {{ page }} 页
        <button :disabled="!ledger || page * 10 >= ledger.total || busy" @click="run(() => load(page + 1))">下一页</button>
      </div>
    </section>
    <dialog ref="modal" @close="clearPhotos">
      <template v-if="detail">
        <h2>出库详情 · {{ detail.confirmedLost ? '确认丢失' : '已出库' }}</h2>
        <p>{{ detail.pickupCode }} · {{ detail.carrierName }} · {{ detail.waybillNo }}</p>
        <p>取件关系：{{ relationLabel(detail.relation) }} · 出库方式：{{ methodLabel(detail.method) }}</p>
        <p>经办人：{{ detail.operId ?? '—' }} · 取件账户：{{ detail.pickerId ?? '—' }}</p>
        <p>登记时间：{{ localTime(detail.registerTime) }}</p>
        <p v-if="detail.confirmedLost" class="note">该件确认丢失，台账保留记录并从出库统计排除。</p>
        <img v-for="(image, i) in photos" :key="image" :src="image" :alt="'出库照片 ' + (i + 1)">
        <p v-if="!detail.photoRef" class="note">无出库照片</p>
        <p v-if="photoProblem" class="note">{{ photoProblem }}</p>
        <button @click="modal?.close()">关闭</button>
      </template>
    </dialog>
  </div>
</template>
