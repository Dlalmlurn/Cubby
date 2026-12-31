<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { session } from '../../api'
import {
  ReturnInputReasonEnum, ReturnsGetReasonEnum, ReturnsGetStatusEnum,
  type InboundCarrier, type ReturnLedger, type ReturnRow,
} from '../../generated'
import {
  api, carriers, contractTime, downloadCsv, duration, localTime, ratio, reasonLabel, returns,
  shanghaiNow, sourceLabel, statusLabel,
} from './service'
import './returns.css'

const ledger = ref<ReturnLedger>()
const page = ref(1)
const busy = ref(false)
const hint = ref('')
const problem = ref(false)
const tab = ref<ReturnsGetStatusEnum>(ReturnsGetStatusEnum.Pending)
const query = reactive({ carrier: '' as InboundCarrier | '', waybill: '', reason: '' as '' | 0 | 1, date: '' })
const results = ref<string[]>([])
const sheet = ref<{ kind: ReturnsGetStatusEnum, groups: { carrier: string, rows: ReturnRow[] }[] }>()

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

function filterParams() {
  return {
    status: tab.value,
    carrierName: query.carrier || undefined,
    waybillNo: query.waybill.trim() || undefined,
    reason: query.reason === '' ? undefined
      : query.reason === 0 ? ReturnsGetReasonEnum.NUMBER_0 : ReturnsGetReasonEnum.NUMBER_1,
    returnDate: tab.value === ReturnsGetStatusEnum.Returned && query.date ? query.date : undefined,
  }
}

async function load(number = page.value): Promise<void> {
  const result = await returns(() => api.returnsGet({ ...filterParams(), page: number, pageSize: 10 }))
  if (!result.items.length && number > 1) return load(1)
  ledger.value = result
  page.value = number
}

const groups = computed<{ carrier: string, rows: ReturnRow[] }[]>(() => {
  const map = new Map<string, ReturnRow[]>()
  for (const row of ledger.value?.items ?? []) {
    const list = map.get(row.carrierName) ?? []
    list.push(row)
    map.set(row.carrierName, list)
  }
  return [...map.entries()].map(([carrier, rows]) => ({ carrier, rows }))
})

function switchTab(next: ReturnsGetStatusEnum) {
  if (tab.value === next) return
  tab.value = next
  sheet.value = undefined
  results.value = []
  void run(() => load(1))
}

const lookup = reactive({ parcelId: '' })
const current = ref<ReturnRow>()
const callback = ref('')
const confirmed = ref(false)

async function lookupParcel() {
  const parcelId = lookup.parcelId.trim()
  if (!parcelId) return notify('请先输入包裹编号！', true)
  await run(async () => {
    current.value = await returns(() => api.parcelsParcelIdReturnGet({ parcelId }))
    callback.value = ''
    confirmed.value = false
    notify('已定位包裹，请核对运单和收件人后办理')
  })
}

async function applyRefusal() {
  const row = current.value
  if (!row) return
  if (!confirmed.value) return notify('请先核实收件人身份和本次办理意愿！', true)
  await run(async () => {
    const raw = await returns(() => api.parcelsParcelIdRefusalPostRaw({
      parcelId: row.parcelId,
      refusalInput: { confirmed: true, callbackMobile: callback.value.trim() || undefined },
    }))
    await raw.value()
    notify(raw.raw.status === 201 ? '拒收申请已提交，工作人员将尽快处理' : '已受理拒收申请，请查看原申请！')
    current.value = await returns(() => api.parcelsParcelIdReturnGet({ parcelId: row.parcelId }))
    confirmed.value = false
    try { await load(1) } catch { /* 清单刷新失败不影响已受理结果 */ }
  })
}

async function withdrawRequest() {
  const row = current.value
  const requestId = row?.requestId
  if (!row || requestId == null) return
  if (!confirmed.value) return notify('请先核实收件人身份和本次办理意愿！', true)
  await run(async () => {
    const receipt = await returns(() => api.parcelsParcelIdRefusalWithdrawalPost({
      parcelId: row.parcelId,
      withdrawalInput: { confirmed: true, requestId, callbackMobile: callback.value.trim() || undefined },
    }))
    notify('拒收申请已撤回，请查看包裹详情。当前状态：' + statusLabel(receipt.status)
      + '，当前位置：' + receipt.location + (receipt.pickupCode ? '，取件码：' + receipt.pickupCode : ''))
    current.value = await returns(() => api.parcelsParcelIdReturnGet({ parcelId: row.parcelId }))
    confirmed.value = false
    try { await load(1) } catch { /* 清单刷新失败不影响撤回结果 */ }
  })
}

const confirmRow = ref<ReturnRow>()
const confirmForm = reactive({ time: '', carrier: '' as InboundCarrier | '', reason: 0 as 0 | 1, handedOver: true })
const confirmDialog = ref<HTMLDialogElement>()
const dialogError = ref('')
const batchTimes = reactive<Record<string, string>>({})

function openConfirm(row: ReturnRow) {
  confirmRow.value = row
  dialogError.value = ''
  confirmForm.time = batchTimes[row.carrierName] || shanghaiNow()
  confirmForm.carrier = row.carrierName
  confirmForm.reason = row.reason === 0 ? 0 : 1
  confirmForm.handedOver = true
  confirmDialog.value?.showModal()
}

async function submitReturn() {
  const row = confirmRow.value
  if (!row) return
  if (!confirmForm.handedOver) {
    dialogError.value = '尚未完成实物交接，请保留待办！'
    return
  }
  dialogError.value = ''
  await run(async () => {
    try {
      const receipt = await returns(() => api.parcelsParcelIdReturnPost({
        parcelId: row.parcelId,
        returnInput: {
          carrierName: confirmForm.carrier as InboundCarrier,
          reason: confirmForm.reason === 0 ? ReturnInputReasonEnum.NUMBER_0 : ReturnInputReasonEnum.NUMBER_1,
          handedOver: true,
          returnTime: contractTime(confirmForm.time),
        },
      }))
      notify(receipt.reused ? '该包裹已退回，请查看原交接回执！' : '退件已登记，包裹状态已更新为已退回')
      confirmDialog.value?.close()
      confirmRow.value = undefined
      await load()
    } catch (error) {
      dialogError.value = error instanceof Error ? error.message : '提交失败，请重试！'
    }
  })
}

async function returnGroup(carrier: string) {
  const rows = groups.value.find((group) => group.carrier === carrier)?.rows ?? []
  if (!rows.length) return
  const time = contractTime(batchTimes[carrier] || '')
  if (!time) return notify('请核对签收单上的实际交接时间！', true)
  const collected: string[] = []
  await run(async () => {
    for (const row of rows) {
      try {
        const receipt = await returns(() => api.parcelsParcelIdReturnPost({
          parcelId: row.parcelId,
          returnInput: {
            carrierName: row.carrierName,
            reason: row.reason === 0 ? ReturnInputReasonEnum.NUMBER_0 : ReturnInputReasonEnum.NUMBER_1,
            handedOver: true,
            returnTime: time,
          },
        }))
        collected.push(`${row.parcelId}：` + (receipt.reused ? '返回原交接回执' : '退件已登记'))
      } catch (error) {
        collected.push(`${row.parcelId}：` + (error instanceof Error ? error.message : '提交失败，请重试！'))
      }
    }
    results.value = collected
    notify('整批确认完成，请逐件核对结果')
    await load()
  })
}

function previewSheet() {
  if (!ledger.value || !ledger.value.items.length) return notify('当前清单没有可打印的包裹', true)
  sheet.value = { kind: tab.value, groups: groups.value }
}

function printSheet() {
  window.print()
}

async function exportList() {
  await run(async () => {
    const blob = await downloadCsv(filterParams())
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = '退件台账.csv'
    link.click()
    URL.revokeObjectURL(url)
    notify('已导出全部匹配记录')
  })
}

function timeBasis(row: ReturnRow) {
  if (row.status === 'RETURNED') return localTime(row.returnTime)
  return row.reason === 1 ? localTime(row.requestedTime) : localTime(row.expireTime)
}

function basisLabel(row: ReturnRow) {
  if (row.status === 'RETURNED') return '交接时间'
  return row.reason === 1 ? '申请时间' : '截止时间'
}

onMounted(() => run(() => load()))
</script>

<template>
  <div class="returns">
    <header class="overview">
      <div>
        <h1>拒收退件管理</h1>
        <small>经办人 · {{ session()?.operator.operName }}</small>
      </div>
      <div><span>待交接数量</span><b>{{ ledger?.pendingCount ?? '—' }}<small> 件</small></b></div>
      <div><span>退件数量</span><b>{{ ledger?.returnedCount ?? '—' }}<small> 件</small></b></div>
      <div><span>超期比例</span><b>{{ ratio(ledger?.overdueRatio) }}</b></div>
      <div><span>拒收比例</span><b>{{ ratio(ledger?.refusalRatio) }}</b></div>
    </header>
    <p role="status" :class="{ problem }">
      {{ hint || '按快递公司查看待交接清单，确认实物交接后登记退回；拒收件需先核实收件人意愿。' }}
    </p>
    <div class="work">
      <section>
        <h2>代办拒收与撤回</h2>
        <form class="actions" @submit.prevent="lookupParcel">
          <input v-model="lookup.parcelId" aria-label="包裹编号" placeholder="包裹编号" maxlength="32">
          <button class="primary" :disabled="busy">查询包裹</button>
        </form>
        <template v-if="current">
          <p class="chosen">{{ current.pickupCode }} · {{ current.carrierName }} · {{ current.waybillNo }}</p>
          <p>状态：{{ statusLabel(current.status) }} · 待办依据：{{ reasonLabel(current.reason) }}
            · 当前位置：{{ current.location ?? '—' }} · 手机号尾号：{{ current.recipientTail ?? '—' }}</p>
          <p>原货架层：{{ current.shelfNo }} / {{ current.layerNo }} · 占用：{{ current.occupied ? '是' : '否' }}
            · 保管截止：{{ localTime(current.expireTime) }}</p>
          <p v-if="current.requestId != null">受理申请：#{{ current.requestId }}
            · {{ sourceLabel(current.source) }} · 申请时间：{{ localTime(current.requestedTime) }}</p>
          <p v-if="current.status === 'RETURNED'">已退回：{{ reasonLabel(current.reason) }}
            · 交接时间：{{ localTime(current.returnTime) }}</p>
          <template v-if="current.status !== 'RETURNED' && current.requestId == null">
            <label>回拨号码（工作人员代办必填）<input v-model="callback" maxlength="20" placeholder="收件人当前已验证号码或面单号码"></label>
            <label class="inline"><input v-model="confirmed" type="checkbox"> 已与收件人确认拒收意愿</label>
            <div class="actions">
              <button class="primary" :disabled="busy || !confirmed" @click="applyRefusal">列入待退</button>
            </div>
          </template>
          <template v-if="current.status === 'PENDING' && current.requestId != null">
            <label>回拨号码（工作人员代办必填）<input v-model="callback" maxlength="20" placeholder="收件人当前已验证号码或面单号码"></label>
            <label class="inline"><input v-model="confirmed" type="checkbox"> 已与收件人确认撤回意愿</label>
            <div class="actions">
              <button :disabled="busy || !confirmed" @click="withdrawRequest">代办撤回</button>
            </div>
          </template>
        </template>
        <p v-else class="note">输入收件人名下或尚未关联账户的在库包裹编号，先列入待退，交接前可撤回。</p>
      </section>
      <section>
        <h2>交接单与导出</h2>
        <p>待交接清单按快递公司分组，交接单含运单、位置、时间依据和双方签收栏；打印不改变包裹占用。</p>
        <div class="actions">
          <button class="primary" :disabled="busy || !ledger" @click="previewSheet">预览退件交接单</button>
          <button :disabled="busy" @click="exportList">导出完整清单</button>
        </div>
        <div v-if="results.length" class="results">
          <p v-for="line in results" :key="line">{{ line }}</p>
        </div>
        <p class="note">整批确认只为实际交接的包裹逐件登记，未交接的留在待办。</p>
      </section>
    </div>
    <section class="records">
      <h2>退件台账</h2>
      <div class="tabs">
        <button :aria-pressed="tab === ReturnsGetStatusEnum.Pending" :disabled="busy" @click="switchTab(ReturnsGetStatusEnum.Pending)">待交接</button>
        <button :aria-pressed="tab === ReturnsGetStatusEnum.Returned" :disabled="busy" @click="switchTab(ReturnsGetStatusEnum.Returned)">已退回</button>
      </div>
      <form class="actions filters" @submit.prevent="run(() => load(1))">
        <select aria-label="筛选公司" v-model="query.carrier">
          <option value="">全部公司</option>
          <option v-for="c in carriers" :key="c">{{ c }}</option>
        </select>
        <select aria-label="筛选原因" v-model="query.reason">
          <option value="">全部原因</option>
          <option :value="0">超期</option>
          <option :value="1">拒收</option>
        </select>
        <input v-model="query.waybill" aria-label="完整单号" maxlength="80" placeholder="完整运单号">
        <input v-if="tab === ReturnsGetStatusEnum.Returned" v-model="query.date" aria-label="退回日期" type="date">
        <button class="primary" :disabled="busy">查询</button>
      </form>
      <div v-if="ledger" class="stats">
        <span>匹配 <b>{{ ledger.total }}</b> 条</span>
        <span>待交接 <b>{{ ledger.pendingCount }}</b> 件 · 退件 <b>{{ ledger.returnedCount }}</b> 件</span>
        <span>超期 <b>{{ ratio(ledger.overdueRatio) }}</b> · 拒收 <b>{{ ratio(ledger.refusalRatio) }}</b></span>
        <span>平均处理时长 <b>{{ duration(ledger.meanSeconds) }}</b></span>
      </div>
      <div v-for="group in groups" :key="group.carrier" class="group">
        <div class="group-head">
          <b>{{ group.carrier }}</b>
          <span>{{ group.rows.length }} 件</span>
          <template v-if="tab === ReturnsGetStatusEnum.Pending">
            <span class="actions">
              <input v-model="batchTimes[group.carrier]" type="datetime-local" step="1" :aria-label="group.carrier + ' 实际交接时间'">
              <button :disabled="busy" @click="returnGroup(group.carrier)">整批确认退回</button>
            </span>
          </template>
        </div>
        <div class="scroll">
          <table>
            <thead>
              <tr>
                <th>包裹编号</th><th>取件码</th><th>快递公司 / 单号</th><th>原货架层</th><th>当前位置</th>
                <th>退件原因</th><th>状态</th><th>申请时间 / 截止时间</th><th>交接时间</th><th>占用</th>
                <th>手机尾号</th><th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in group.rows" :key="row.parcelId">
                <td>{{ row.parcelId }}</td>
                <td><b>{{ row.pickupCode }}</b></td>
                <td>{{ row.carrierName }}<br>{{ row.waybillNo }}</td>
                <td>{{ row.shelfNo }} / {{ row.layerNo }}</td>
                <td>{{ row.location ?? '—' }}</td>
                <td>{{ reasonLabel(row.reason) }}</td>
                <td><span class="badge" :class="row.status.toLowerCase()">{{ statusLabel(row.status) }}</span></td>
                <td>{{ basisLabel(row) }}：{{ timeBasis(row) }}</td>
                <td>{{ row.returnTime ? localTime(row.returnTime) : '—' }}</td>
                <td>{{ row.occupied ? '是' : '否' }}</td>
                <td>{{ row.recipientTail ?? '—' }}</td>
                <td>
                  <button :disabled="busy" @click="lookup.parcelId = row.parcelId; lookupParcel()">查看</button>
                  <button v-if="row.status === 'PENDING' && tab === ReturnsGetStatusEnum.Pending"
                    :disabled="busy" @click="openConfirm(row)">确认退回</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
      <p v-if="ledger && !ledger.items.length">暂无匹配记录</p>
      <div class="actions pager">
        <button :disabled="page <= 1 || busy" @click="run(() => load(page - 1))">上一页</button>
        第 {{ page }} 页
        <button :disabled="!ledger || page * 10 >= ledger.total || busy" @click="run(() => load(page + 1))">下一页</button>
      </div>
    </section>
    <div v-if="sheet" class="handover-sheet">
      <h2>{{ sheet.kind === ReturnsGetStatusEnum.Pending ? '待交接退件交接单' : '已退回交接单' }}</h2>
      <p>经办人：{{ session()?.operator.operName }} · 共 {{ ledger?.total ?? 0 }} 件</p>
      <div v-for="group in sheet.groups" :key="group.carrier">
        <h3>{{ group.carrier }}（{{ group.rows.length }} 件）</h3>
        <table>
          <thead>
            <tr>
              <th>包裹编号</th><th>快递公司</th><th>单号</th><th>取件码</th><th>原货架层</th>
              <th>当前位置</th><th>退件原因</th><th>申请时间或截止时间</th><th>实际交接时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in group.rows" :key="row.parcelId">
              <td>{{ row.parcelId }}</td>
              <td>{{ row.carrierName }}</td>
              <td>{{ row.waybillNo }}</td>
              <td>{{ row.pickupCode }}</td>
              <td>{{ row.shelfNo }} / {{ row.layerNo }}</td>
              <td>{{ row.location ?? '—' }}</td>
              <td>{{ reasonLabel(row.reason) }}</td>
              <td>{{ timeBasis(row) }}</td>
              <td>{{ row.returnTime ? localTime(row.returnTime) : '　' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="sign">
        <span>交接时间：</span><span>交件人签收：</span><span>快递员（承运商）签收：</span>
      </div>
      <div class="actions" style="margin-top: 18px">
        <button class="primary" @click="printSheet">打印交接单</button>
        <button @click="sheet = undefined">关闭预览</button>
      </div>
    </div>
    <dialog ref="confirmDialog" @close="confirmRow = undefined">
      <template v-if="confirmRow">
        <h2>确认退回 · {{ confirmRow.parcelId }}</h2>
        <p>{{ confirmRow.carrierName }} · {{ confirmRow.waybillNo }} · {{ confirmRow.pickupCode }}</p>
        <p>退件原因：{{ reasonLabel(confirmForm.reason) }} · 当前位置：{{ confirmRow.location ?? '—' }}</p>
        <form @submit.prevent="submitReturn">
          <label>实际交接时间（签收单）<input type="datetime-local" step="1" v-model="confirmForm.time" aria-label="实际交接时间"></label>
          <label>承运商（须与面单一致）
            <select v-model="confirmForm.carrier" aria-label="承运商">
              <option v-for="c in carriers" :key="c">{{ c }}</option>
            </select>
          </label>
          <label>退件原因
            <select v-model="confirmForm.reason" aria-label="退件原因">
              <option :value="0">超期</option>
              <option :value="1">拒收</option>
            </select>
          </label>
          <label class="inline"><input v-model="confirmForm.handedOver" type="checkbox"> 实物已交接给承运商</label>
          <p v-if="dialogError" class="problem">{{ dialogError }}</p>
          <div class="actions">
            <button class="primary" :disabled="busy">确认退回</button>
            <button type="button" :disabled="busy" @click="confirmDialog?.close()">取消</button>
          </div>
        </form>
      </template>
    </dialog>
  </div>
</template>
