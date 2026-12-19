<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  RetentionParcelsGetCategoryEnum,
  type RetentionLedger,
  type RetentionParcelsGetRequest,
  type RetentionRow,
} from '../../generated'
import {
  api,
  canMove,
  canRemind,
  canReview,
  categories,
  downloadLedger,
  fetchAllLedger,
  localTime,
  reminderLabel,
  retentionRequest,
  stage,
} from './service'
import SupplementPanel from './SupplementPanel.vue'

const category = ref<RetentionParcelsGetCategoryEnum>(RetentionParcelsGetCategoryEnum.AllInStock)
const shelfNo = ref('')
const inboundDate = ref('')
const pageSize = ref(20)
const page = ref(1)
const ledger = ref<RetentionLedger | null>(null)
const detail = ref<RetentionRow | null>(null)
const reviewParcel = ref<RetentionRow | null>(null)
const busy = ref(false)
const error = ref('')
const info = ref('')
const batchResults = ref<string[]>([])

const currentRetention = computed(() =>
  (ledger.value?.pendingCount ?? 0) + (ledger.value?.remindedCount ?? 0))
const currentOverdue = computed(() =>
  (ledger.value?.overdueOnShelf ?? 0) + (ledger.value?.overdueMoved ?? 0) + (ledger.value?.overdueUnshelved ?? 0))

function filter(): RetentionParcelsGetRequest {
  const result: RetentionParcelsGetRequest = { category: category.value }
  const shelf = shelfNo.value.trim()
  if (shelf) result.shelfNo = shelf
  if (inboundDate.value) result.inboundDate = inboundDate.value
  return result
}

async function run(task: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = info.value = ''
  try { await task() }
  catch (e) { error.value = (e as Error).message }
  finally { busy.value = false }
}

async function load(target = page.value) {
  const data = await retentionRequest(() => api.retentionParcelsGet({
    ...filter(), page: target, pageSize: pageSize.value,
  }))
  ledger.value = data
  page.value = data.page
  if (detail.value) {
    detail.value = data.items.find(row => row.parcelId === detail.value?.parcelId) ?? detail.value
  }
}

function search() {
  return run(() => load(1))
}

function selectCategory(value: RetentionParcelsGetCategoryEnum) {
  category.value = value
  return run(() => load(1))
}

function changePageSize() {
  return run(() => load(1))
}

function resetFilters() {
  shelfNo.value = ''
  inboundDate.value = ''
  return run(() => load(1))
}

function prevPage() {
  if (!ledger.value || ledger.value.page <= 1) return
  return run(() => load(ledger.value!.page - 1))
}

function nextPage() {
  if (!ledger.value || ledger.value.page * ledger.value.pageSize >= ledger.value.total) return
  return run(() => load(ledger.value!.page + 1))
}

function showDetail(row: RetentionRow) {
  detail.value = row
}

function exportCsv() {
  return run(async () => {
    await downloadLedger(filter())
    info.value = '清单已导出'
  })
}

function remind(row: RetentionRow) {
  return run(async () => {
    const result = await retentionRequest(() => api.parcelsParcelIdRetentionReminderPost({
      parcelId: row.parcelId,
    }))
    info.value = result.reused ? '已发送提醒，无需重复发送！' : '滞留提醒短信已发送'
    await load()
  })
}

function moveOverdue(row: RetentionRow) {
  return run(async () => {
    const result = await retentionRequest(() => api.parcelsParcelIdOverdueMovePost({
      parcelId: row.parcelId, outboundConfirm: { confirmed: true },
    }))
    info.value = result.reused ? '包裹已在超期区，无需重复移架！' : '已移入超期区，原层件数已更新'
    await load()
  })
}

function batchRemind() {
  return run(async () => {
    const rows = (await fetchAllLedger({
      ...filter(), category: RetentionParcelsGetCategoryEnum.AllInStock,
    })).filter(row => canRemind(row))
    if (!rows.length) {
      batchResults.value = []
      info.value = '当前没有可发送提醒的包裹'
      return
    }
    const done: string[] = []
    const skipped: string[] = []
    for (const row of rows) {
      try {
        const result = await retentionRequest(() => api.parcelsParcelIdRetentionReminderPost({
          parcelId: row.parcelId,
        }))
        done.push(`${row.parcelId}（${result.reused ? '已提醒' : '已发送'}）`)
      } catch (e) {
        skipped.push(`${row.parcelId}：${(e as Error).message}`)
      }
    }
    batchResults.value = [
      `批量催领：成功 ${done.length} 件，未处理 ${skipped.length} 件`,
      ...done.map(item => `成功 ${item}`),
      ...skipped.map(item => `未处理 ${item}`),
    ]
    info.value = `批量催领完成：成功 ${done.length} 件，未处理 ${skipped.length} 件`
    await load()
  })
}

function batchMove() {
  return run(async () => {
    const rows = (await fetchAllLedger({
      ...filter(), category: RetentionParcelsGetCategoryEnum.AllInStock,
    })).filter(row => canMove(row))
    if (!rows.length) {
      batchResults.value = []
      info.value = '当前没有可移架的超期包裹'
      return
    }
    const done: string[] = []
    const skipped: string[] = []
    for (const row of rows) {
      try {
        const result = await retentionRequest(() => api.parcelsParcelIdOverdueMovePost({
          parcelId: row.parcelId, outboundConfirm: { confirmed: true },
        }))
        done.push(`${row.parcelId}（${result.location}，原层剩余 ${result.storedCount} 件）`)
      } catch (e) {
        skipped.push(`${row.parcelId}：${(e as Error).message}`)
      }
    }
    batchResults.value = [
      `批量移架：成功 ${done.length} 件，未处理 ${skipped.length} 件`,
      ...done.map(item => `成功 ${item}`),
      ...skipped.map(item => `未处理 ${item}`),
    ]
    info.value = `批量移架完成：成功 ${done.length} 件，未处理 ${skipped.length} 件`
    await load()
  })
}

function openSupplement(row: RetentionRow) {
  reviewParcel.value = row
  document.getElementById('supplement-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

function afterSupplement() {
  return run(() => load())
}

onMounted(() => run(() => load()))
</script>

<template>
  <h1>滞留提醒与超期</h1>
  <p v-if="error" role="alert">{{ error }}</p>
  <p v-if="info" role="status">{{ info }}</p>
  <fieldset :disabled="busy">
    <section class="stats" v-if="ledger">
      <article><span>当前滞留件数</span><strong>{{ currentRetention }}</strong>
        <small>待发提醒 {{ ledger.pendingCount }} · 已提醒 {{ ledger.remindedCount }}</small></article>
      <article><span>当前超期件数</span><strong>{{ currentOverdue }}</strong>
        <small>超期未移架 {{ ledger.overdueOnShelf }} · 超期堆在库 {{ ledger.overdueMoved }} · 待上架 {{ ledger.overdueUnshelved }}</small></article>
      <article><span>当日补登完成量</span><strong>{{ ledger.todaySupplemented }}</strong>
        <small>上海当日方式 3 实际交付，排除确认丢失</small></article>
      <article><span>当前筛选匹配</span><strong>{{ ledger.total }}</strong>
        <small>第 {{ ledger.page }} 页 · 每页 {{ ledger.pageSize }} 件</small></article>
    </section>

    <section>
      <h2>滞留与超期调度</h2>
      <p class="hint">批量催领只处理在提醒时段内、已上架且未成功催领的合格包裹；批量移架只处理已超期且仍占用原层的包裹。</p>
      <div class="actions">
        <button type="button" @click="batchRemind">发送滞留提醒短信（{{ ledger?.pendingCount ?? 0 }} 件待发）</button>
        <button type="button" @click="batchMove">批量移超期（{{ ledger?.overdueOnShelf ?? 0 }} 件待移）</button>
        <button type="button" class="light" @click="exportCsv">导出当前清单</button>
      </div>
      <ul v-if="batchResults.length" class="batch">
        <li v-for="line in batchResults" :key="line">{{ line }}</li>
      </ul>
    </section>

    <section>
      <form class="filters" @submit.prevent="search">
        <label>原货架号
          <input v-model.trim="shelfNo" aria-label="原货架号" placeholder="如 01" maxlength="20" />
        </label>
        <label>入库日期
          <input type="date" v-model="inboundDate" aria-label="入库日期" />
        </label>
        <label>每页
          <select v-model.number="pageSize" aria-label="每页条数" @change="changePageSize">
            <option :value="10">10</option><option :value="20">20</option>
            <option :value="50">50</option><option :value="100">100</option>
          </select>
        </label>
        <button type="submit">查询</button>
        <button type="button" class="light" @click="resetFilters">重置条件</button>
      </form>
      <nav class="pills" aria-label="清单类别">
        <button v-for="item in categories" :key="item.value" type="button"
          :class="{ active: category === item.value }" @click="selectCategory(item.value)">{{ item.label }}</button>
      </nav>

      <template v-if="ledger">
        <table>
          <thead><tr>
            <th>取件码</th><th>快递单号 / 快递公司</th><th>收件人手机号</th><th>存放位置</th>
            <th>提醒时点 / 短信状态</th><th>超期截止时间</th><th>当前阶段</th><th>操作</th>
          </tr></thead>
          <tbody>
            <tr v-for="row in ledger.items" :key="row.parcelId">
              <td>{{ row.pickupCode }}</td>
              <td>{{ row.waybillNo }}<br />{{ row.carrierName }}</td>
              <td>尾号 {{ row.recipientTail }}</td>
              <td>{{ row.location }}</td>
              <td>{{ localTime(row.remindTime) }}<br />{{ reminderLabel(row.reminder) }}
                <span v-if="row.sentTime"><br />{{ localTime(row.sentTime) }}</span></td>
              <td>{{ localTime(row.expireTime) }}</td>
              <td>{{ stage(row) }}</td>
              <td class="ops">
                <button v-if="canRemind(row)" type="button" @click="remind(row)">发短信</button>
                <button v-if="canMove(row)" type="button" @click="moveOverdue(row)">移超期</button>
                <button v-if="canReview(row)" type="button" class="light" @click="openSupplement(row)">补登</button>
                <button type="button" class="light" @click="showDetail(row)">详情</button>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-if="ledger.total === 0">没有匹配记录</p>
        <nav class="pager">
          <button type="button" :disabled="ledger.page <= 1" @click="prevPage">上一页</button>
          <span>第 {{ ledger.page }} 页，共 {{ ledger.total }} 件</span>
          <button type="button" :disabled="ledger.page * ledger.pageSize >= ledger.total"
            @click="nextPage">下一页</button>
        </nav>
      </template>
    </section>

    <section v-if="detail" class="detail">
      <h2>包裹详情 · {{ detail.parcelId }}</h2>
      <p>取件码 {{ detail.pickupCode }}　快递公司 {{ detail.carrierName }}　运单号 {{ detail.waybillNo }}</p>
      <p>收件人手机号尾号 {{ detail.recipientTail }}　当前位置 {{ detail.location }}
        　{{ detail.occupied ? '仍占用原层' : '未占用原层' }}</p>
      <p>提醒时点 {{ localTime(detail.remindTime) }}　催领情况 {{ reminderLabel(detail.reminder) }}
        　成功时间 {{ localTime(detail.sentTime) }}</p>
      <p>超期截止时间 {{ localTime(detail.expireTime) }}　当前阶段 {{ stage(detail) }}</p>
      <button type="button" class="light" @click="detail = null">关闭详情</button>
    </section>

    <div id="supplement-panel">
      <SupplementPanel :parcel="reviewParcel" @done="afterSupplement" />
    </div>
  </fieldset>
</template>

<style scoped>
fieldset { border:0; padding:0; min-width:0 }
section { background:white; border:1px solid #dfe9e6; border-radius:12px; padding:20px; margin:18px 0; overflow:auto }
h2 { font-size:18px; margin:0 0 10px }
.stats { display:grid; grid-template-columns:repeat(auto-fit,minmax(190px,1fr)); gap:14px; background:transparent; border:0; padding:0 }
.stats article { background:white; border:1px solid #dfe9e6; border-radius:12px; padding:16px; display:flex; flex-direction:column; gap:4px }
.stats span { color:#576f6a; font-size:13px }
.stats strong { font-size:28px; color:#155e52 }
.stats small { color:#576f6a }
.hint { color:#576f6a; font-size:14px }
.actions, form, .pills, .pager, .ops { display:flex; align-items:center; flex-wrap:wrap; gap:10px; margin:12px 0 }
label { display:flex; flex-direction:column; gap:6px; font-size:14px; color:#35524d }
input,select,button { font:inherit; border:1px solid #cddcd9; padding:9px; border-radius:6px }
button { background:#155e52; color:white; border:0; cursor:pointer }
button:disabled { opacity:.45; cursor:default }
.light { background:#eaf6f2; color:#155e52 }
.pills button { background:#f1f6f5; color:#35524d }
.pills button.active { background:#155e52; color:white }
table { width:100%; text-align:left; font-size:14px; border-collapse:collapse }
td,th { padding:12px; border-bottom:1px solid #e6eeeb; vertical-align:top }
.ops { margin:0; gap:6px }
.ops button { padding:6px 10px }
.batch { background:#f6faf9; border-radius:8px; padding:12px 28px; font-size:14px }
.batch li { margin:4px 0 }
.detail p { margin:6px 0 }
[role=alert] { color:#ac3929; position:sticky; top:8px; background:#fff2ea; padding:14px }
</style>
