<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { login } from '../api'

const router = useRouter()
const route = useRoute()
const operId = ref('')
const credential = ref('')
const pending = ref(false)
const error = ref('')

async function submit() {
  if (pending.value) return
  pending.value = true
  error.value = ''
  try {
    await login(operId.value, credential.value)
    const next = route.query.next
    await router.replace(typeof next === 'string' && next.startsWith('/') && !next.startsWith('//') &&
      router.resolve(next).matched.length && router.resolve(next).path !== '/login' ? next : '/inbound')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '人员认证失败，请重新认证！'
  } finally {
    credential.value = ''
    pending.value = false
  }
}
</script>

<template>
  <form @submit.prevent="submit">
    <h1>登录</h1>
    <p>请使用工作人员账户上岗</p>
    <label>经办人编号<input v-model="operId" required maxlength="32" autocomplete="username"></label>
    <label>口令<input v-model="credential" required type="password" autocomplete="current-password"></label>
    <div v-if="error" role="alert">{{ error }}</div>
    <button :disabled="pending">{{ pending ? '正在验证…' : '登录上岗' }}</button>
  </form>
</template>

<style scoped>
form { margin: 10vh auto; max-width: 360px; padding: 36px; border: 1px solid #dfe9e6; border-radius: 16px; background: white; }
p { color: #576f6a; margin: 8px 0 28px; }
label { display: block; font-size: 14px; margin-bottom: 18px; }
input, button { box-sizing: border-box; width: 100%; margin-top: 8px; padding: 12px; border-radius: 8px; border: 1px solid #b2c9c4; font: inherit; }
button { background: #155e52; color: white; cursor: pointer; }
button:disabled { opacity: .65; }
[role=alert] { color: #aa3826; font-size: 14px; }
</style>
