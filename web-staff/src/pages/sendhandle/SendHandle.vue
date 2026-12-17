<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { session } from '../../api'
import type { InboundCarrier, SendDaily, SendLabel, SendOrder, SendPage, TariffInputBillingRule } from '../../generated'
import { api, call, cancellations, carriers, progress, quote, rate, station, statuses, tariffs, time } from './service'
import Waybill from './Waybill.vue'
import './send.css'

const stationName = ref('')
const date = ref(new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date()))
const daily = ref<SendDaily>()
const filter = reactive({ status: '' as number | '', carrier: '' as InboundCarrier | '', keyword: '', day: '' })
const ledger = ref<SendPage>()
const busy = ref(false)
const message = ref('')
const failed = ref(false)
const code = ref('')
const current = ref<SendOrder>()
const detail = ref<SendOrder>()
const dialog = ref<HTMLDialogElement>()
const rule = ref<TariffInputBillingRule>()
const ruleError = ref('')
const identity = ref<number>()
const inspection = ref<number>()
const weight = ref('')
const fee = ref('')
const estimate = computed(() => quote(rule.value, weight.value))
const passed = computed(() => identity.value === 1 && inspection.value === 1)
const label = ref<SendLabel>()
const ticket = ref<InstanceType<typeof Waybill>>()
const carrier = ref('')
const bill = ref('')
const received = ref(false)
const rows = computed(() => {
  const items = ledger.value?.items ?? []
  return filter.status === 1 ? [...items].sort((a, b) => a.carrierName.localeCompare(b.carrierName, 'zh')) : items
})

async function run(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  failed.value = false
  message.value = ''
  try { await work() }
  catch (error) {
    failed.value = true
    message.value = error instanceof Error ? error.message : '提交失败，请重试！'
  } finally { busy.value = false }
}

async function load(page = 1): Promise<void> {
  const result = await call(() => api.sendOrdersLedgerGet({
    page, status: filter.status === '' ? undefined : filter.status,
    carrierName: filter.carrier || undefined, collectDate: filter.day || undefined, keyword: filter.keyword || undefined,
  }))
  if (!result.items.length && page > 1) return load()
  ledger.value = result
}

async function report() {
  daily.value = undefined
  daily.value = await call(() => api.sendOrdersDailyGet({ date: date.value }))
}

async function updated() {
  try { await Promise.all([load(ledger.value?.page), report()]) }
  catch { message.value += ' 台账或日报刷新失败，请重新查询。' }
}

async function select(order?: SendOrder) {
  current.value = order
  label.value = rule.value = undefined
  identity.value = inspection.value = undefined
  weight.value = fee.value = ruleError.value = bill.value = carrier.value = ''
  received.value = false
  if (order?.tariffId && order.orderStatus === 0 && order.arrivalTime && !order.actualFee) {
    const tariffId = order.tariffId
    try { rule.value = (await call(() => tariffs.tariffsTariffIdGet({ tariffId }))).billingRule }
    catch { ruleError.value = '未能读取原版资费，请核对计费资料！' }
  }
}

function arrive() {
  return run(async () => {
    await select()
    const order = await call(() => api.sendOrdersArrivalsPost({ sendArrival: { sendCode: code.value.trim() } }))
    code.value = ''
    await select(order)
    message.value = '已定位寄件订单：' + order.orderId
    await updated()
  })
}

function inspect(orderId: string) {
  return run(async () => {
    const result = await call(() => api.sendOrdersOrderIdInspectionPost({ orderId, sendInspection: {
      identityResult: identity.value, inspectionResult: identity.value === 1 ? inspection.value : undefined,
      actualWeight: passed.value ? weight.value : undefined, actualFee: passed.value ? fee.value : undefined,
    } }))
    await select(result)
    message.value = result.identityResult === 0 ? '实名核验未通过，停止本次寄件办理'
      : result.inspectionResult === 0 ? '物品验视未通过，已拒收，订单置为已拒收'
      : '运费已确认：' + result.actualFee + '元，已通知寄件人线上支付'
    await updated()
  })
}

function cancel(order: SendOrder) {
  if (!window.confirm('寄件人已当面确认放弃办理，是否取消订单 ' + order.sendCode + '？')) return
  return run(async () => {
    const result = await call(() => cancellations.sendOrdersOrderIdCancellationPost({ orderId: order.orderId }))
    await select({ ...order, orderStatus: 3, cancelReason: result.cancelReason === 1 ? 1 : 0 })
    message.value = '订单已取消'
    await updated()
  })
}

function refresh(order: SendOrder) {
  return run(async () => {
    const result = await call(() => api.sendOrdersLedgerGet({ keyword: order.sendCode }))
    const match = result.items.find(item => item.orderId === order.orderId)
    if (!match) throw new Error('无法访问该订单！')
    await select(match)
    message.value = progress(match)
    await updated()
  })
}

function issue(order: SendOrder) {
  return run(async () => {
    label.value = await call(() => api.sendOrdersOrderIdLabelPost({ orderId: order.orderId }))
    current.value = { ...order, waybillNo: label.value.waybillNo }
    message.value = '已获取快递单号：' + label.value.waybillNo
    await updated()
  })
}

function print() {
  return run(async () => {
    await nextTick()
    let printed = false
    if (ticket.value?.valid) {
      try {
        window.print()
        printed = window.confirm('请核对打印机反馈，快递面单是否已打印？')
      } catch { printed = false }
    }
    failed.value = !printed
    message.value = printed ? '快递面单已打印' : '打印失败，请用原单号补打！'
  })
}

function collect(order: SendOrder) {
  return run(async () => {
    const result = await call(() => api.sendOrdersOrderIdCollectionPost({ orderId: order.orderId, sendCollect: {
      carrierName: carrier.value, waybillNo: bill.value.trim(), received: received.value,
    } }))
    current.value = { ...order, orderStatus: 2, collectTime: result.collectTime }
    message.value = result.repeated ? '该订单已于' + time(result.collectTime) + '揽收。'
      : result.sms === 'SENT' ? '揽收登记成功，订单已置为已揽收，已发送揽收短信' : '揽收登记成功，已发送 App 消息。'
    await updated()
  })
}

onMounted(() => {
  void call(() => station.stationGet()).then(result => { stationName.value = result.name }).catch(() => {})
  void run(async () => { await Promise.all([load(), report()]) })
})
</script>

<template>
  <section class="send">
    <div class="send-line">
      <div><h1>寄件办理与揽收</h1><small>{{ stationName }}　经办人 · {{ session()?.operator.operName }}</small></div>
      <label>日报日期 <input v-model="date" type="date" :disabled="busy" @change="run(report)"></label>
    </div>
    <section class="send-stats">
      <div>日寄件受理量<b>{{ daily?.arrived ?? '—' }} 单</b></div>
      <div>运费收入<b>¥ {{ daily?.income ?? '—' }}</b></div>
      <div>拒收率<b>{{ rate(daily?.rejectRate) }}</b></div>
      <div>揽收及时率<b>{{ rate(daily?.timelyRate) }}</b></div>
    </section>
    <p role="status" :class="{ failed }">{{ message || '请扫描寄件码，或从台账选择已到站订单。' }}</p>
    <fieldset :disabled="busy">
      <section class="send-panel work">
        <h2>现场办理</h2>
        <form @submit.prevent="arrive">
          <input v-model="code" aria-label="寄件码" placeholder="扫描或输入寄件码" required @input="select()">
          <button>登记到站</button>
        </form>
        <template v-if="current">
          <div class="send-line"><b>{{ current.sendCode }}</b><mark>{{ progress(current) }}</mark></div>
          <p>{{ current.senderName }} · {{ current.senderMobile }}<br>→ {{ current.receiverName }} · {{ current.receiverMobile }}<br>{{ current.receiverAddress }}</p>
          <p>{{ current.carrierName }} · {{ current.itemType }} · {{ current.tariffId ? '资费 #' + current.tariffId : '现场核价' }}</p>
          <small>订单 {{ current.orderId }}</small>
          <template v-if="current.orderStatus === 0 && current.arrivalTime">
            <form v-if="!current.actualFee" class="checks" @submit.prevent="inspect(current.orderId)">
              <label>实名核验<select v-model="identity" @change="inspection = undefined">
                <option :value="undefined">请核对本人、身份证与姓名</option><option :value="1">通过</option><option :value="0">未通过</option>
              </select></label>
              <label v-if="identity === 1">物品验视<select v-model="inspection">
                <option :value="undefined">请开箱验视</option><option :value="1">通过</option><option :value="0">未通过</option>
              </select></label>
              <template v-if="passed">
                <label>实重（千克）<input v-model="weight" inputmode="decimal" placeholder="0.000" @input="fee = ''"></label>
                <div v-if="current.tariffId">
                  <button v-if="estimate" type="button" class="plain" @click="fee = estimate">采用原版核价 {{ estimate }} 元</button>
                  <small v-else>{{ ruleError || '请核对实重与原版资费' }}</small>
                </div>
                <label>实际运费（元）<input v-model="fee" inputmode="decimal" placeholder="0.00"></label>
              </template>
              <button>{{ passed ? '保存核验并推送线上支付' : '保存核验结果' }}</button>
            </form>
            <template v-else>
              <p>{{ current.actualWeight }} 千克 · 应付 {{ current.actualFee }} 元</p>
              <button @click="refresh(current)">刷新支付结果</button>
            </template>
            <button class="plain" @click="cancel(current)">取消订单</button>
          </template>
          <p v-if="current.orderStatus === 3 || current.orderStatus === 4">请当场退还物品。</p>
          <template v-if="current.orderStatus === 1 || current.orderStatus === 2">
            <button v-if="!label" @click="issue(current)">{{ current.waybillNo ? '补打原面单' : '获取快递单号' }}</button>
            <template v-else>
              <Waybill ref="ticket" :label="label" />
              <button @click="print">打印面单</button>
            </template>
            <form v-if="current.waybillNo && current.orderStatus === 1" class="checks" @submit.prevent="collect(current)">
              <h2>揽收交接</h2>
              <label>交接公司<select v-model="carrier" required @change="received = false">
                <option value="">核对快递公司</option><option v-for="c in carriers" :key="c">{{ c }}</option>
              </select></label>
              <label>面单运单号<input v-model="bill" placeholder="扫描面单条形码" required @input="received = false" @keydown.enter.prevent></label>
              <label><input v-model="received" type="checkbox">快递员已确认接收实物</label>
              <button :disabled="!received || !carrier || !bill.trim()">揽收登记</button>
            </form>
            <p v-if="current.collectTime">{{ current.waybillNo }} · 揽收于 {{ time(current.collectTime) }}</p>
          </template>
        </template>
        <div v-else class="send-empty">到站后核验证件与实物<br>称重核价后由寄件人在 App 支付</div>
      </section>
      <section class="send-panel orders">
        <div class="send-line"><h2>寄件台账</h2>
          <button class="plain" @click="filter.status = 1; filter.day = filter.keyword = ''; run(() => load())">待揽收区</button>
        </div>
        <form @submit.prevent="run(() => load())">
          <input v-model="filter.keyword" aria-label="关键词" placeholder="寄件码 / 运单号 / 寄件人">
          <select v-model="filter.status" aria-label="订单状态">
            <option value="">全部状态</option><option v-for="(s,i) in statuses" :key="s" :value="i">{{ s }}</option>
          </select>
          <select v-model="filter.carrier" aria-label="快递公司">
            <option value="">全部公司</option><option v-for="c in carriers" :key="c">{{ c }}</option>
          </select>
          <label>交接日期 <input v-model="filter.day" type="date"></label>
          <button>查询</button>
        </form>
        <div class="send-table">
          <table>
            <thead><tr><th>公司 / 运单</th><th>寄件人 / 寄件码</th><th>进度</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="order in rows" :key="order.orderId" :class="{ chosen: current?.orderId === order.orderId }">
                <td>{{ order.carrierName }}<br><small>{{ order.waybillNo || '尚未取号' }}</small></td>
                <td>{{ order.senderName }}<br><small>{{ order.sendCode }}</small></td>
                <td>{{ progress(order) }}<br><small>{{ time(order.collectTime || order.orderTime) }}</small></td>
                <td>
                  <button class="link" @click="detail = order; dialog?.showModal()">详情</button>
                  <button v-if="order.arrivalTime && order.orderStatus <= 2" class="link" @click="run(() => select(order))">办理</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-if="!rows.length" class="send-empty">暂无订单</p>
        <div v-if="ledger" class="send-line">
          <small>共 {{ ledger.total }} 单 · 第 {{ ledger.page }} 页</small>
          <button class="plain" :disabled="ledger.page <= 1" @click="run(() => load(ledger!.page - 1))">上一页</button>
          <button class="plain" :disabled="ledger.page * ledger.pageSize >= ledger.total" @click="run(() => load(ledger!.page + 1))">下一页</button>
        </div>
      </section>
    </fieldset>
    <dialog ref="dialog">
      <template v-if="detail">
        <h2>{{ detail.sendCode }} · {{ progress(detail) }}</h2>
        <p>订单 {{ detail.orderId }}</p>
        <p>{{ detail.carrierName }}　{{ detail.waybillNo || '尚未取号' }}　{{ detail.itemType }}</p>
        <p>寄　{{ detail.senderName }}　{{ detail.senderMobile }}</p>
        <p>收　{{ detail.receiverName }}　{{ detail.receiverMobile }}<br>{{ detail.receiverAddress }}</p>
        <p>实名 {{ ['未通过','通过'][detail.identityResult ?? -1] ?? '未核验' }} · 验视 {{ ['未通过','通过'][detail.inspectionResult ?? -1] ?? '未验视' }}</p>
        <p>实重 {{ detail.actualWeight ?? '—' }} 千克 · 运费 {{ detail.actualFee ?? '—' }} 元</p>
        <p>下单 {{ time(detail.orderTime) }}<br>到站 {{ time(detail.arrivalTime) }}<br>支付 {{ time(detail.payTime) }}<br>揽收 {{ time(detail.collectTime) }}</p>
      </template>
      <button @click="dialog?.close()">关闭</button>
    </dialog>
  </section>
</template>
