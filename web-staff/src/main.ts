import { guard } from './api'
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createRouter, createWebHistory } from 'vue-router'
import 'element-plus/theme-chalk/base.css'
import 'element-plus/theme-chalk/el-menu.css'
import 'element-plus/theme-chalk/el-menu-item.css'
import './theme.css'
import App from './App.vue'
import { routes } from './routes'

const router = createRouter({ history: createWebHistory(), routes })
guard(router)
createApp(App).use(createPinia()).use(router).mount('#app')
