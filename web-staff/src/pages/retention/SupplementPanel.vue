<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  PickupReviewRelationEnum,
  PickupReviewResultEnum,
  RetentionParcelsGetCategoryEnum,
  ReviewResultResultEnum,
  type PickupReceipt,
  type PickupReview,
  type RetentionRow,
  type ReviewResult,
} from '../../generated'
import {
  api,
  canReview,
  localTime,
  methodLabel,
  receiptAppLabel,
  receiptSmsLabel,
  relationLabel,
  retentionRequest,
} from './service'

const props = defineProps<{ parcel?: RetentionRow | null }>()
const emit = defineEmits<{ (event: 'done', result: ReviewResult): void }>()

// 出库页直接输入编号，滞留页传入选中的行（未选择时为 null）。
const manual = computed(() => props.parcel === undefined)
const parcelIdInput = ref('')
const choices = ref<RetentionRow[]>([])
const current = ref<RetentionRow | null>(null)
const mobile = ref('')
const relation = ref<PickupReviewRelationEnum | ''>('')
const description = ref('')
const receipt = ref<PickupReceipt | null>(null)
const resultLocation = ref('')
const busy = ref(false)
const error = ref('')
const info = ref('')
const loadError = ref('')

const choiceList = computed(() => {
  const list = choices.value
  if (current.value && !list.some(row => row.parcelId === current.value!.parcelId)) {
    return [current.value, ...list]
  }
  return list
})

function resetForm() {
  mobile.value = ''
  relation.value = ''
  description.value = ''
  receipt.value = null
  resultLocation.value = ''
  error.value = ''
  info.value = ''
}

watch(() => props.parcel, value => {
  if (value) {
    current.value = value
    resetForm()
  }
}, { immediate: true })

async function loadChoices() {
  if (manual.value) return
  try {
    const data = await retentionRequest(() => api.retentionParcelsGet({
      category: RetentionParcelsGetCategoryEnum.AllInStock, page: 1, pageSize: 100,
    }))
    choices.value = data.items.filter(canReview)
    loadError.value = ''
  } catch (e) {
    loadError.value = (e as Error).message
  }
}

function pick(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  current.value = choiceList.value.find(row => row.parcelId === id) ?? null
  resetForm()
}

async function run(task: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = info.value = ''
  try { await task() }
  catch (e) { error.value = (e as Error).message }
  finally { busy.value = false }
}

function submit(result: PickupReviewResultEnum) {
  return run(async () => {
    const parcel = current.value
    const parcelId = manual.value ? parcelIdInput.value.trim() : parcel?.parcelId
    if (!parcelId) {
      error.value = manual.value ? '请输入包裹编号！' : '请选择待核实包裹！'
      return
    }
    const review: PickupReview = { result }
    if (result === PickupReviewResultEnum.Taken) {
      const value = mobile.value.trim()
      if (value) review.pickerMobile = value
      if (relation.value !== '') review.relation = relation.value
    }
    if (result === PickupReviewResultEnum.Unlocated) review.description = description.value
    const response = await retentionRequest(() => api.parcelsParcelIdSupplementalPickupPost({
      parcelId, pickupReview: review,
    }))
    receipt.value = response.pickup ?? null
    resultLocation.value = response.location ?? ''
    switch (response.result) {
      case ReviewResultResultEnum.Supplemented:
        info.value = !parcel ? '已补登出库' : parcel.occupied ? '已补登出库，库位已释放' : '已补登出库，原层件数不变'
        break
      case ReviewResultResultEnum.Existing:
        info.value = '该包裹已登记出库，请核对原记录！'
        break
      case ReviewResultResultEnum.OnShelf:
        info.value = '已核实包裹仍在库，存放位置不变'
        break
      case ReviewResultResultEnum.Referred:
        info.value = '去向无法确认，已转入异常件处理'
        break
    }
    emit('done', response)
    await loadChoices()
  })
}

onMounted(loadChoices)
</script>

<template>
  <section class="supplement">
    <h2>漏扫核实与补登出库</h2>
    <p v-if="loadError" role="alert">{{ loadError }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="info" role="status">{{ info }}</p>
    <fieldset :disabled="busy">
      <label v-if="manual" class="picker">包裹编号
        <input v-model="parcelIdInput" maxlength="32" placeholder="输入待核实的包裹编号" @input="resetForm" />
      </label>
      <label v-else class="picker">选择待核实包裹（在库已上架）
        <select :value="current?.parcelId ?? ''" aria-label="选择待核实包裹" @change="pick">
          <option value="">请选择包裹</option>
          <option v-for="row in choiceList" :key="row.parcelId" :value="row.parcelId">
            {{ row.pickupCode }} · {{ row.carrierName }} · 尾号 {{ row.recipientTail }}
            {{ row.location === '超期区' ? ' [超期堆]' : '' }}
          </option>
        </select>
      </label>
      <div v-if="current" class="parcel">
        <p><strong>{{ current.pickupCode }}</strong>　{{ current.location === '待上架' ? '待上架' : '在架待取' }}</p>
        <p>快递单号 {{ current.waybillNo }}　快递公司 {{ current.carrierName }}</p>
        <p>收件人手机号 尾号 {{ current.recipientTail }}　当前物理位置 {{ current.location }}</p>
        <p v-if="current.occupied">补登成功后将写入出库记录、释放取件码，并将原货架层存放数量减 1。</p>
        <p v-else>该包裹已移入超期区，补登成功后将写入出库记录并释放取件码，原层件数不变。</p>
      </div>
      <form @submit.prevent="submit(PickupReviewResultEnum.Taken)">
        <label>实际取件人手机号（选填）
          <input v-model.trim="mobile" aria-label="实际取件人手机号" inputmode="tel" placeholder="未知时留空" />
        </label>
        <label>取件人关系
          <select v-model="relation" aria-label="取件人关系">
            <option value="">未知</option>
            <option :value="PickupReviewRelationEnum.NUMBER_0">本人</option>
            <option :value="PickupReviewRelationEnum.NUMBER_1">非本人</option>
          </select>
        </label>
        <button type="submit">确认包裹已取走 · 补登出库</button>
        <button type="button" class="light" @click="submit(PickupReviewResultEnum.OnShelf)">仍在架 · 继续待取</button>
      </form>
      <form @submit.prevent="submit(PickupReviewResultEnum.Unlocated)">
        <label>核查经过
          <textarea v-model="description" aria-label="核查经过" maxlength="200" placeholder="去向无法确认时填写现场核查经过（最多 200 字），如原层和超期区均无实物、未查到交付记录" />
        </label>
        <button type="submit" class="light">去向不明 · 转异常</button>
      </form>
      <p v-if="resultLocation">当前位置：{{ resultLocation }}</p>
      <article v-if="receipt" class="receipt">
        <h3>出库回执</h3>
        <p>包裹 {{ receipt.parcelId }}　方式 {{ methodLabel(receipt.method) }}　登记时间 {{ localTime(receipt.registerTime) }}</p>
        <p>取件关系 {{ relationLabel(receipt.relation) }}　短信 {{ receiptSmsLabel(receipt.smsResult) }}
          　App 消息 {{ receiptAppLabel(receipt.appResult) }}</p>
        <p v-if="receipt.confirmedLost">确认丢失</p>
      </article>
    </fieldset>
  </section>
</template>

<style scoped>
fieldset { border:0; padding:0; min-width:0 }
form { display:flex; align-items:center; flex-wrap:wrap; gap:10px; margin:12px 0 }
input,select,textarea,button { font:inherit; border:1px solid #cddcd9; padding:9px; border-radius:6px }
textarea { width:100%; min-height:68px }
button { background:#155e52; color:white; border:0; cursor:pointer }
button:disabled { opacity:.45; cursor:default }
.light { background:#eaf6f2; color:#155e52 }
.picker { display:flex; flex-direction:column; gap:8px; margin:12px 0 }
.parcel { background:#f6faf9; border:1px solid #dfe9e6; border-radius:8px; padding:12px 16px; margin:12px 0 }
.parcel p { margin:6px 0 }
.receipt { background:#eaf6f2; border-radius:8px; padding:12px 16px; margin:12px 0 }
.receipt h3 { font-size:16px; margin:0 0 8px }
.receipt p { margin:6px 0 }
[role=alert] { color:#ac3929; background:#fff2ea; padding:12px }
</style>
