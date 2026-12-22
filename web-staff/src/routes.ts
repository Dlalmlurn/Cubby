import type { RouteRecordRaw } from 'vue-router'
import PageShell from './pages/PageShell.vue'

export const pages = [
  { path: '/login', title: '登录' },
  { path: '/inbound', title: '到件入库' },
  { path: '/pickup', title: '取件与出库登记', component: () => import('./pages/pickup/Pickup.vue') },
  { path: '/retention', title: '滞留提醒与超期', component: () => import('./pages/retention/Retention.vue') },
  { path: '/send-handle', title: '寄件办理与揽收' },
  { path: '/exceptions', title: '异常件调查处理', component: () => import('./pages/exception/Investigation.vue') },
  { path: '/returns', title: '拒收退件管理', component: () => import('./pages/returns/Returns.vue') },
  { path: '/base-data', title: '货架库位与资费', component: () => import('./pages/basedata/Basedata.vue') },
  { path: '/accounts', title: '账户与人员权限', component: () => import('./pages/account/Accounts.vue') },
]

export const templates = [
  { path: '/print/pickup', title: '取件标签', component: () => import('./print/PickupLabel.vue') },
  { path: '/print/waybill', title: '快递面单', component: () => import('./pages/sendhandle/Waybill.vue') },
]

export const routes: RouteRecordRaw[] = [
  { path: '/', redirect: '/login' },
  { path: '/login', component: () => import('./pages/Login.vue') },
  { path: '/inbound', component: () => import('./pages/inbound/Inbound.vue') },
  { path: '/send-handle', component: () => import('./pages/sendhandle/SendHandle.vue') },
  ...pages.slice(2).filter(page => page.path !== '/send-handle').map(({ path, title, component }) =>
    component ? { path, component } : { path, component: PageShell, props: { title } }),
  ...templates.map(({ path, component }) => ({ path, component })),
]
