<script setup lang="ts">
import { onMounted, ref, reactive } from 'vue'
import { config, request, session } from '../../api'
import { JApi, type AccountsGet200Response, type OperatorsGet200Response, type CreatedOperator } from '../../generated'

const api = new JApi(config)
const accounts = ref<AccountsGet200Response>()
const operators = ref<OperatorsGet200Response>()
const current = ref(session()?.operator)
const query = reactive({ userId: '', mobile: '', userName: '' })
const filter = ref({})
const busy = ref(false)
const error = ref('')
const created = ref<CreatedOperator>()
const operName = ref('')
const operId = ref('')
const credential = ref('')
const deviceId = ref('')
const result = ref('')

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = result.value = ''
  try { await action() }
  catch (e) { error.value = (e as Error).message }
  finally { busy.value = false }
}
async function users(page = 1) {
  accounts.value = await request(() => api.accountsGet({ ...filter.value, page }))
}
function search() {
  return run(async () => {
    const next = Object.fromEntries(Object.entries(query).map(([k,v]) => [k,v.trim()]).filter(([,v]) => v))
    accounts.value = await request(() => api.accountsGet(next))
    filter.value = next
  })
}
async function staff(page = 1) {
  operators.value = await request(() => api.operatorsGet({ page }))
}
function add() {
  return run(async () => {
    created.value = await request(() => api.operatorsPost({ operatorsPostRequest: { operName: operName.value } }))
    operName.value = ''
    await staff()
  })
}
function change() {
  return run(async () => {
    try {
      const duty = await request(() => api.operatorSessionsSwitchPost({
        operatorSessionsSwitchPostRequest: { operId: operId.value.trim(), credential: credential.value }
      }))
      sessionStorage.setItem('cubby.operator', JSON.stringify(duty))
      current.value = duty.operator
      operId.value = ''
      result.value = '已切换上岗人员'
    } finally { credential.value = '' }
  })
}
function disable() {
  const id = deviceId.value.trim()
  if (!id || !confirm('停用设备 ' + id + ' 并注销该设备全部会话？')) return
  return run(async () => {
    await request(() => api.devicesDeviceIdDisablePost({ deviceId: id }))
    result.value = id + ' 已停用'
    deviceId.value = ''
  })
}
function download() {
  return run(async () => {
    const url = URL.createObjectURL(await request(() => api.accountsExportGet(filter.value)))
    const a = document.createElement('a')
    a.href = url
    a.download = '账户清单.csv'
    a.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  })
}
onMounted(() => run(async () => { await Promise.all([staff(), users()]) }))
</script>

<template>
  <h1>账户与人员权限</h1>
  <p>当前上岗 · {{ current?.operName }}　{{ current?.operId }}</p>
  <p role="alert" v-if="error">{{ error }}</p><p role="status" v-if="result">{{ result }}</p>
  <fieldset :disabled="busy">
    <section>
      <h2>工作人员 · {{ operators?.total ?? '—' }} 人</h2>
      <form @submit.prevent="add">
        <input placeholder="新人员姓名" aria-label="新人员姓名" v-model="operName" required />
        <button :disabled="!!created">新增人员</button>
      </form>
      <div v-if="created" class="secret">
        请当面交付，关闭后无法再次查看。<p>编号　{{ created.operId }}</p>
        <p>初始口令　{{ created.initialCredential }}</p><button @click="created = undefined">已交付并隐藏</button>
      </div>
      <table><thead><tr><th>姓名</th><th>经办人编号</th><th>上岗</th></tr></thead>
        <tbody><tr v-for="op in operators?.items" :key="op.operId">
          <td>{{ op.operName }}</td><td>{{ op.operId }}</td>
          <td><b v-if="op.operId === current?.operId">当前执勤</b>
            <button v-else class="light" @click="operId = op.operId">选为接班人</button></td>
        </tr></tbody>
      </table>
      <nav v-if="operators && operators.total > operators.pageSize">
        <button :disabled="operators.page === 1" @click="run(() => staff(operators!.page-1))">上一页</button>
        {{ operators.page }}
        <button :disabled="operators.page * operators.pageSize >= operators.total" @click="run(() => staff(operators!.page+1))">下一页</button>
      </nav>
      <form @submit.prevent="change">
        <input placeholder="接班人编号" aria-label="接班人编号" v-model="operId" required />
        <input type="password" placeholder="接班人口令" aria-label="接班人口令" autocomplete="off" v-model="credential" required />
        <button :disabled="!!created">切换上岗</button>
      </form>
    </section>
    <section>
      <h2>用户账户 · {{ accounts?.accountCount ?? '—' }} 人</h2>
      <form @submit.prevent="search">
        <input placeholder="完整编号" aria-label="账户编号" v-model="query.userId" />
        <input placeholder="姓名关键词" aria-label="姓名关键词" v-model="query.userName" />
        <input placeholder="完整手机号" aria-label="完整手机号" v-model="query.mobile" />
        <button>查询</button><button type="button" class="light" @click="download">导出查询结果</button>
      </form>
      <table><thead><tr><th>账户编号</th><th>姓名</th><th>主手机号</th><th>在库件</th><th>寄件订单</th></tr></thead>
        <tbody><tr v-for="u in accounts?.items" :key="u.userId">
          <td>{{ u.userId }}</td><td>{{ u.userName || '—' }}</td><td>{{ u.maskedMobile }}</td><td>{{ u.inStock }}</td><td>{{ u.orders }}</td>
        </tr></tbody>
      </table>
      <nav v-if="accounts">共 {{ accounts.total }} 条
        <button :disabled="accounts.page === 1" @click="run(() => users(accounts!.page-1))">上一页</button>
        {{ accounts.page }}
        <button :disabled="accounts.page * accounts.pageSize >= accounts.total" @click="run(() => users(accounts!.page+1))">下一页</button>
      </nav>
    </section>
    <section>
      <h2>自助出库机</h2>
      <form @submit.prevent="disable"><input placeholder="设备编号" aria-label="设备编号" v-model="deviceId" required />
        <button class="danger">停用设备</button></form>
    </section>
  </fieldset>
</template>

<style scoped>
fieldset { border:0; padding:0; min-width:0 }
section { background:white; padding:24px; border:1px solid #dfe9e6; border-radius:12px; margin:20px 0; overflow:auto }
h2 { font-size:18px; margin:0 0 14px }
form, nav { display:flex; gap:10px; align-items:center; flex-wrap:wrap; margin:14px 0 0 }
input,button { padding:9px 14px; border-radius:6px; border:1px solid #cddcd9; font:inherit }
button { background:#155e52; color:white; cursor:pointer; border:0 }
button:disabled { opacity:.45; cursor:default }
.light { background:#edf6f3; color:#155e52 }
.danger { background:#a63524 }
[role=alert] { color:#a63524 }
table { width:100%; text-align:left; margin-top:16px; border-collapse:collapse; font-size:14px }
td,th { padding:12px; border-bottom:1px solid #e6eeeb }
th { background:#f6f9f8 }
.secret { background:#fff6df; padding:16px; margin:14px 0 }
</style>
