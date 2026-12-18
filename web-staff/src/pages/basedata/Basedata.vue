<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { api, call, carriers, itemTypes, ruleText, scopeText } from './service'
import type {
  ShelfLocation, ShelfLocationsGet200Response, ShelfLocationsImportsPost200Response,
  TariffsGet200Response, TariffInputBillingRule, TariffVersion,
} from '../../generated'

const busy = ref(false)
const error = ref('')
const notice = ref('')

async function run(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try { await work() }
  catch (e) { error.value = (e as Error).message }
  finally { busy.value = false }
}

const optional = (value: string) => value.trim() ? value.trim() : undefined
const numeric = (value: string) => value.trim() ? Number(value.trim()) : undefined
const keyOf = (row: ShelfLocation) => ({ shelfNo: row.shelfNo ?? '', layerNo: row.layerNo ?? 0 })
function parseCount(text: string): number | null {
  const trimmed = text.trim()
  if (!/^\d+$/.test(trimmed)) return null
  const value = Number(trimmed)
  return Number.isSafeInteger(value) ? value : null
}
function fail(message: string) {
  error.value = message
  notice.value = ''
}
function rowStatus(status?: string) {
  if (status === 'ADDED') return '新增'
  if (status === 'SKIPPED') return '跳过'
  if (status === 'FAILED') return '失败'
  return status ?? '—'
}

// ---------- 货架库位 ----------
const shelfQuery = reactive({ shelfNo: '', layerNo: '', fromShelf: '', toShelf: '' })
const shelves = ref<ShelfLocationsGet200Response>()
const shelfForm = reactive({ shelfNo: '', layerNo: '' })
const importFile = ref<File | null>(null)
const importResult = ref<ShelfLocationsImportsPost200Response>()

async function listShelves() {
  shelves.value = await call(() => api.shelfLocationsGet({
    shelfNo: optional(shelfQuery.shelfNo),
    layerNo: numeric(shelfQuery.layerNo),
    fromShelf: optional(shelfQuery.fromShelf),
    toShelf: optional(shelfQuery.toShelf),
  }))
}
function searchShelves() { return run(listShelves) }

function addShelf() {
  return run(async () => {
    const created = await call(() => api.shelfLocationsPost({
      shelfKey: { shelfNo: shelfForm.shelfNo, layerNo: Number(shelfForm.layerNo) },
    }))
    notice.value = `库位 ${created.shelfNo} 第 ${created.layerNo} 层已保存`
    shelfForm.shelfNo = shelfForm.layerNo = ''
    await listShelves()
  })
}

function inventory(row: ShelfLocation) {
  const text = prompt(`核对 ${row.shelfNo} 号架第 ${row.layerNo} 层实盘件数`, String(row.storedCount ?? 0))
  if (text === null) return
  const actual = parseCount(text)
  if (actual === null) {
    fail('实盘件数须为非负整数。')
    return
  }
  return run(async () => {
    const result = await call(() => api.shelfLocationsInventoryPost({
      shelfLocationsInventoryPostRequest: { ...keyOf(row), actualCount: actual },
    }))
    notice.value = result.matched
      ? `账实相符：登记 ${result.storedCount} 件，占用 ${result.occupyingCount} 件，实盘 ${result.actualCount} 件`
      : `件数不符：登记 ${result.storedCount} 件，占用 ${result.occupyingCount} 件，实盘 ${result.actualCount} 件，请核对后重算存量`
  })
}

function recount(row: ShelfLocation) {
  if (!confirm(`按占用记录重算 ${row.shelfNo} 号架第 ${row.layerNo} 层存量？`)) return
  return run(async () => {
    const result = await call(() => api.shelfLocationsRecountPost({ shelfRecountInput: keyOf(row) }))
    notice.value = `已按占用记录重算：原 ${result.previousCount} 件，现 ${result.storedCount} 件（经办人 ${result.operId}）`
    await listShelves()
  })
}

function renumber(row: ShelfLocation) {
  const shelfInput = prompt('新货架号', row.shelfNo ?? '')
  if (shelfInput === null) return
  if (!shelfInput.trim()) {
    fail('请填写新货架号。')
    return
  }
  const layer = prompt('新层号', String(row.layerNo ?? ''))
  if (layer === null) return
  const nextLayer = parseCount(layer)
  if (nextLayer === null || nextLayer < 1 || nextLayer > 32767) {
    fail('层号须为 1 至 32767 的整数。')
    return
  }
  return run(async () => {
    const moved = await call(() => api.shelfLocationsRenumberPost({
      shelfLocationsRenumberPostRequest: { original: keyOf(row), target: { shelfNo: shelfInput, layerNo: nextLayer } },
    }))
    notice.value = `库位已改号为 ${moved.shelfNo} 第 ${moved.layerNo} 层`
    await listShelves()
  })
}

function removeShelf(row: ShelfLocation) {
  if (!confirm(`删除库位 ${row.shelfNo} 第 ${row.layerNo} 层？`)) return
  return run(async () => {
    await call(() => api.shelfLocationsRemovePost({ shelfKey: keyOf(row) }))
    notice.value = `库位 ${row.shelfNo} 第 ${row.layerNo} 层已删除`
    await listShelves()
  })
}

function onFile(event: Event) {
  importFile.value = (event.target as HTMLInputElement).files?.[0] ?? null
  importResult.value = undefined
}

function importShelves() {
  importResult.value = undefined
  if (!importFile.value) { fail('请选择要导入的 CSV 文件'); return }
  return run(async () => {
    try {
      importResult.value = await call(() => api.shelfLocationsImportsPost({ file: importFile.value! }))
    } catch (failure) {
      importResult.value = undefined
      throw failure
    }
    notice.value = `导入完成：新增 ${importResult.value!.added} 行，跳过 ${importResult.value!.skipped} 行，失败 ${importResult.value!.failed} 行`
    await listShelves()
  })
}

// ---------- 资费标准 ----------
const tariffQuery = reactive({ carrierName: '', enabled: '' })
const tariffs = ref<TariffsGet200Response>()
const regions = ref<string[]>([])
const editingId = ref<number | null>(null)
const tariffForm = reactive({
  carrierName: carriers[0] ?? '', region: '全部', itemType: '全部', mode: 'FIXED',
  price: '', firstKg: '', firstPrice: '', stepKg: '', stepPrice: '',
})

async function listTariffs() {
  tariffs.value = await call(() => api.tariffsGet({
    carrierName: optional(tariffQuery.carrierName),
    enabled: tariffQuery.enabled === '' ? undefined : tariffQuery.enabled === 'true',
  }))
}
function searchTariffs() { return run(listTariffs) }
async function loadRegions() {
  regions.value = ['全部', ...(await call(() => api.tariffRegionsGet())).map(String)]
}

function ruleInput(): TariffInputBillingRule {
  return tariffForm.mode === 'FIXED'
    ? { mode: 'FIXED', price: tariffForm.price.trim() }
    : {
        mode: 'STEP', firstKg: tariffForm.firstKg.trim(), firstPrice: tariffForm.firstPrice.trim(),
        stepKg: tariffForm.stepKg.trim(), stepPrice: tariffForm.stepPrice.trim(),
      }
}

function saveTariff() {
  return run(async () => {
    const input = {
      carrierName: tariffForm.carrierName, region: tariffForm.region,
      itemType: tariffForm.itemType, billingRule: ruleInput(),
    }
    const editing = editingId.value
    const saved = editing == null
      ? await call(() => api.tariffsPost({ tariffInput: input }))
      : await call(() => api.tariffsTariffIdPost({ tariffId: editing, tariffInput: input }))
    notice.value = editing == null ? `资费 ${saved.tariffId} 已保存` : `已升版为资费 ${saved.tariffId}，原版本已停用`
    editingId.value = null
    tariffForm.price = tariffForm.firstKg = tariffForm.firstPrice = tariffForm.stepKg = tariffForm.stepPrice = ''
    await listTariffs()
  })
}

function resetTariffForm() {
  tariffForm.carrierName = carriers[0] ?? ''
  tariffForm.region = '全部'
  tariffForm.itemType = '全部'
  tariffForm.mode = 'FIXED'
  tariffForm.price = tariffForm.firstKg = tariffForm.firstPrice = tariffForm.stepKg = tariffForm.stepPrice = ''
}
function cancelEdit() {
  editingId.value = null
  resetTariffForm()
}
function editTariff(row: TariffVersion) {
  editingId.value = row.tariffId ?? null
  tariffForm.carrierName = row.carrierName ? String(row.carrierName) : ''
  tariffForm.region = row.region ? String(row.region) : '全部'
  tariffForm.itemType = row.itemType ?? '全部'
  const rule = row.billingRule
  tariffForm.mode = rule?.mode ?? 'FIXED'
  tariffForm.price = rule?.price ?? ''
  tariffForm.firstKg = rule?.firstKg ?? ''
  tariffForm.firstPrice = rule?.firstPrice ?? ''
  tariffForm.stepKg = rule?.stepKg ?? ''
  tariffForm.stepPrice = rule?.stepPrice ?? ''
}

function toggleTariff(row: TariffVersion) {
  const next = !row.enabled
  return run(async () => {
    const updated = await call(() => api.tariffsTariffIdPatch({
      tariffId: row.tariffId!, tariffsTariffIdPatchRequest: { enabled: next },
    }))
    notice.value = `资费 ${updated.tariffId} 已${updated.enabled ? '启用' : '停用'}`
    await listTariffs()
  })
}

function removeTariff(row: TariffVersion) {
  if (!confirm(`删除资费 ${row.tariffId}？被订单引用时不能删除，可先停用。`)) return
  return run(async () => {
    await call(() => api.tariffsTariffIdDelete({ tariffId: row.tariffId! }))
    notice.value = `资费 ${row.tariffId} 已删除`
    await listTariffs()
  })
}

onMounted(() => run(async () => {
  await Promise.all([listShelves(), listTariffs(), loadRegions()])
}))
</script>

<template>
  <h1>货架库位与资费</h1>
  <p role="alert" v-if="error">{{ error }}</p>
  <p role="status" v-if="notice">{{ notice }}</p>
  <fieldset :disabled="busy">
    <section>
      <h2>货架库位 · {{ shelves?.shelfCount ?? 0 }} 架 {{ shelves?.layerCount ?? 0 }} 层 · 存量合计 {{ shelves?.storedTotal ?? 0 }} 件</h2>
      <form @submit.prevent="searchShelves">
        <input placeholder="货架号" aria-label="货架号" v-model="shelfQuery.shelfNo" />
        <input placeholder="层号" aria-label="层号" v-model="shelfQuery.layerNo" />
        <input placeholder="范围起（如 S01）" aria-label="范围起" v-model="shelfQuery.fromShelf" />
        <input placeholder="范围止（如 S04）" aria-label="范围止" v-model="shelfQuery.toShelf" />
        <button>查询库位</button>
      </form>
      <table>
        <thead><tr><th>货架号</th><th>层号</th><th>登记存量</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="row in shelves?.items" :key="`${row.shelfNo}-${row.layerNo}`">
            <td>{{ row.shelfNo }}</td><td>{{ row.layerNo }}</td><td>{{ row.storedCount }}</td>
            <td>
              <button class="light" @click="inventory(row)">盘点</button>
              <button class="light" @click="recount(row)">按占用重算</button>
              <button class="light" @click="renumber(row)">改号</button>
              <button class="danger" @click="removeShelf(row)">删除</button>
            </td>
          </tr>
        </tbody>
      </table>
      <form @submit.prevent="addShelf">
        <input placeholder="新货架号" aria-label="新货架号" v-model="shelfForm.shelfNo" required />
        <input placeholder="层号" aria-label="新层号" v-model="shelfForm.layerNo" required />
        <button>新增库位</button>
      </form>
      <form @submit.prevent="importShelves">
        <input type="file" accept=".csv,text/csv" aria-label="导入文件" @change="onFile" />
        <button>批量导入</button>
        <span>表头：货架号,层号（UTF-8 CSV）</span>
      </form>
      <template v-if="importResult?.rows?.length">
        <p>新增 {{ importResult.added }} 行，跳过 {{ importResult.skipped }} 行，失败 {{ importResult.failed }} 行</p>
        <ul>
          <li v-for="row in importResult.rows" :key="row.line">
            第 {{ row.line }} 行 · {{ rowStatus(row.status) }}<template v-if="row.reason">（{{ row.reason }}）</template>
          </li>
        </ul>
      </template>
    </section>

    <section>
      <h2>资费标准 · {{ tariffs?.total ?? 0 }} 版，启用 {{ tariffs?.enabledCount ?? 0 }} 条</h2>
      <form @submit.prevent="searchTariffs">
        <select aria-label="快递公司筛选" v-model="tariffQuery.carrierName">
          <option value="">全部公司</option>
          <option v-for="carrier in carriers" :key="carrier" :value="carrier">{{ carrier }}</option>
        </select>
        <select aria-label="启用状态筛选" v-model="tariffQuery.enabled">
          <option value="">全部状态</option><option value="true">已启用</option><option value="false">已停用</option>
        </select>
        <button>查询资费</button>
      </form>
      <table>
        <thead><tr><th>编号</th><th>公司</th><th>适用范围</th><th>计费规则</th><th>状态</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="row in tariffs?.items" :key="row.tariffId">
            <td>{{ row.tariffId }}</td><td>{{ row.carrierName }}</td>
            <td>{{ scopeText(row) }}</td><td>{{ ruleText(row.billingRule) }}</td>
            <td>{{ row.enabled ? '已启用' : '已停用' }}</td>
            <td>
              <button class="light" @click="editTariff(row)">调价升版</button>
              <button class="light" @click="toggleTariff(row)">{{ row.enabled ? '停用' : '启用' }}</button>
              <button class="danger" @click="removeTariff(row)">删除</button>
            </td>
          </tr>
        </tbody>
      </table>
      <form @submit.prevent="saveTariff">
        <strong v-if="editingId != null">修改资费 {{ editingId }}（保存后生成新版本并停用原版）</strong>
        <select aria-label="快递公司" v-model="tariffForm.carrierName" required>
          <option v-for="carrier in carriers" :key="carrier" :value="carrier">{{ carrier }}</option>
        </select>
        <select aria-label="目的地区" v-model="tariffForm.region" required>
          <option v-for="region in regions" :key="region" :value="region">{{ region }}</option>
        </select>
        <select aria-label="物品类型" v-model="tariffForm.itemType" required>
          <option v-for="item in itemTypes" :key="item" :value="item">{{ item }}</option>
        </select>
        <select aria-label="计费方式" v-model="tariffForm.mode">
          <option value="FIXED">固定价</option><option value="STEP">首续重</option>
        </select>
        <template v-if="tariffForm.mode === 'FIXED'">
          <input placeholder="固定价（元）" aria-label="固定价" v-model="tariffForm.price" required />
        </template>
        <template v-else>
          <input placeholder="首重（千克）" aria-label="首重" v-model="tariffForm.firstKg" required />
          <input placeholder="首重价（元）" aria-label="首重价" v-model="tariffForm.firstPrice" required />
          <input placeholder="续重单位（千克）" aria-label="续重单位" v-model="tariffForm.stepKg" required />
          <input placeholder="每档续重价（元）" aria-label="续重价" v-model="tariffForm.stepPrice" required />
        </template>
        <button>{{ editingId == null ? '新增资费' : '保存新版本' }}</button>
        <button v-if="editingId != null" type="button" class="light" @click="cancelEdit">取消修改</button>
      </form>
    </section>
  </fieldset>
</template>

<style scoped>
fieldset { border: 0; padding: 0; min-width: 0 }
section { background: white; padding: 24px; border: 1px solid #dfe9e6; border-radius: 12px; margin: 20px 0; overflow: auto }
h2 { font-size: 18px; margin: 0 0 14px }
form { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; margin: 14px 0 0 }
input, select, button { padding: 9px 14px; border-radius: 6px; border: 1px solid #cddcd9; font: inherit }
button { background: #155e52; color: white; cursor: pointer; border: 0 }
button:disabled { opacity: .45; cursor: default }
.light { background: #edf6f3; color: #155e52 }
.danger { background: #a63524 }
[role=alert] { color: #a63524 }
table { width: 100%; text-align: left; margin-top: 16px; border-collapse: collapse; font-size: 14px }
td, th { padding: 12px; border-bottom: 1px solid #e6eeeb }
th { background: #f6f9f8 }
td button { margin-right: 6px }
</style>
