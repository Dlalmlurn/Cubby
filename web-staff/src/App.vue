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
#app { display: grid; grid-template-columns: 236px minmax(0, 1fr); min-height: 100dvh; }
aside { padding: 20px 14px; background: var(--bg-card); border-right: 1px solid var(--border-subtle); }
aside header { padding: 0 14px 24px; font-size: 15px; }
aside strong { color: var(--accent); font-size: 24px; margin-right: 6px; }
aside .group { color: var(--ink-muted); font-size: var(--font-small); margin: 24px 20px 8px; }
aside .el-menu {
  border: 0;
  --el-menu-item-height: 46px;
  --el-menu-item-font-size: 1rem;
  --el-menu-text-color: var(--ink-primary);
  --el-menu-active-color: var(--accent-ink);
  --el-menu-hover-text-color: var(--accent-ink);
  --el-menu-hover-bg-color: var(--bg-subtle);
}
aside .el-menu-item { border-radius: 8px; }
aside .el-menu-item.is-active { color: var(--accent-ink); background: var(--accent-tint); font-weight: 600; }
main { padding: clamp(16px, 2vw, 36px); background: var(--bg-canvas); }
@media print {
  aside { display: none; }
  #app { display: block; }
  main { padding: 0; background: white; }
}
</style>
