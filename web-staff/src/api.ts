import type { Router } from 'vue-router'
import { Configuration, JApi, ResponseError, type OperatorSessionsPost200Response } from './generated'

const key = 'cubby.operator'
export function session(): OperatorSessionsPost200Response | null {
  const saved = sessionStorage.getItem(key)
  if (saved) {
    try {
      const current = JSON.parse(saved) as OperatorSessionsPost200Response
      if (current.accessToken && current.expiresAt && Date.parse(current.expiresAt) > Date.now()) return current
    } catch { /* 旧版本缓存损坏时重新登录 */ }
    sessionStorage.removeItem(key)
  }
  return null
}

export const config = new Configuration({ accessToken: () => session()?.accessToken ?? '' })
const accounts = new JApi(config)
const messages: Record<string, string> = {
  OPERATOR_AUTH_FAILED: '人员认证失败，请重新认证！',
  INVALID_INPUT: '请核对操作和输入条件！',
  UNAUTHORIZED: '请重新登录！',
  FORBIDDEN: '无操作权限',
  SAVE_FAILED: '提交失败，请重试！',
}

export class ApiError extends Error {
  constructor(public code: string, message: string, public data: Record<string, unknown>) {
    super(message)
  }
}

export async function request<T>(call: () => Promise<T>, hints: Record<string, string> = {}): Promise<T> {
  const current = sessionStorage.getItem(key)
  try {
    return await call()
  } catch (error) {
    if (!(error instanceof ResponseError)) throw new ApiError('NETWORK', '无法连接驿站，请检查网络！', {})
    const body = await error.response.json().catch(() => ({}))
    const code = body.code ?? (error.response.status === 401 ? 'UNAUTHORIZED' : 'UNKNOWN')
    if (code === 'UNAUTHORIZED' && sessionStorage.getItem(key) === current) {
      sessionStorage.removeItem(key)
      window.dispatchEvent(new Event('cubby:expired'))
    }
    throw new ApiError(code, hints[code] ?? messages[code] ?? body.message ?? '请求失败，请重试！', body)
  }
}

export async function login(operId: string, credential: string) {
  let workstationId = localStorage.getItem('cubby.workstation')
  if (!workstationId) {
    workstationId = crypto.randomUUID()
    localStorage.setItem('cubby.workstation', workstationId)
  }
  const result = await request(() => accounts.operatorSessionsPost({
    operatorSessionsPostRequest: { operId: operId.trim(), credential, workstationId },
  }))
  sessionStorage.setItem(key, JSON.stringify(result))
}

export function guard(router: Router) {
  router.beforeEach(to => {
    if (to.path !== '/login' && !session()) return { path: '/login', query: { next: to.fullPath } }
  })
  window.addEventListener('cubby:expired', () => {
    void router.replace({ path: '/login', query: { next: router.currentRoute.value.fullPath } })
  })
}
