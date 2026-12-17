<script setup lang="ts">
import { ElMenu, ElMenuItem } from 'element-plus'
import { pages, templates } from './routes'
</script>

<template>
  <aside>
    <header><strong>Cubby</strong> 驿站工作台</header>
    <ElMenu router :default-active="$route.path">
      <ElMenuItem v-for="page in pages" :key="page.path" :index="page.path">
        {{ page.title }}
      </ElMenuItem>
      <div class="group">打印模板</div>
      <ElMenuItem v-for="item in templates" :key="item.path" :index="item.path">
        {{ item.title }}
      </ElMenuItem>
    </ElMenu>
  </aside>
  <main><RouterView /></main>
</template>

<style>
body { margin: 0; color: #172f32; font-family: system-ui, sans-serif; }
#app { display: grid; grid-template-columns: 236px 1fr; min-height: 100dvh; }
aside { padding: 20px 14px; border-right: 1px solid #dfe9e6; }
header { padding: 0 14px 24px; font-size: 14px; }
strong { color: #155e52; font-size: 24px; margin-right: 6px; }
.group { color: #576f6a; font-size: 13px; margin: 24px 20px 8px; }
aside .el-menu { border: 0; --el-menu-item-height: 46px; --el-menu-hover-bg-color: #f4f8f7; }
.el-menu-item { border-radius: 8px; }
aside .el-menu-item.is-active { color: #155e52; background: #e1f3ed; font-weight: 600; }
main { padding: 40px; background: #f6f9f8; }
h1 { font-size: 26px; margin: 0; }
@media print {
  aside { display: none; }
  #app { display: block; }
  main { padding: 0; background: white; }
}
</style>
