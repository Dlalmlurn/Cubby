import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createRouter, createWebHistory } from 'vue-router'
import 'element-plus/theme-chalk/base.css'
import 'element-plus/theme-chalk/el-menu.css'
import 'element-plus/theme-chalk/el-menu-item.css'
import App from './App.vue'
import { routes } from './routes'

const router = createRouter({ history: createWebHistory(), routes })
createApp(App).use(createPinia()).use(router).mount('#app')
