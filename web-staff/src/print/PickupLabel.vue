<script setup lang="ts">
import JsBarcode from 'jsbarcode'
import { computed, ref, watchEffect } from 'vue'
import type { PickupLabel } from '../generated'

const sample: PickupLabel = {
  shelfNo: '01',
  layerNo: 2,
  pickupCode: '01-2-0008',
}

const props = defineProps<{ label?: PickupLabel }>()
const display = computed(() => props.label ?? sample)
const barcode = ref<SVGSVGElement>()
const valid = ref(false)
watchEffect(() => {
  if (barcode.value) {
    barcode.value.replaceChildren()
    JsBarcode(barcode.value, display.value.pickupCode, {
      format: 'CODE128', displayValue: false, height: 56, width: 2, margin: 12,
      valid: value => { valid.value = value },
    })
  }
})

function printSample() {
  window.print()
}
</script>

<template>
  <article v-if="label" class="ticket">
    <span>{{ label.shelfNo }} 号货架 · 第 {{ label.layerNo }} 层</span>
    <b>{{ label.pickupCode }}</b>
    <svg ref="barcode" role="img" :aria-label="label.pickupCode" />
    <small v-if="!valid">此货架号无法编码为 CODE128 条形码</small>
  </article>
  <section v-else class="preview-page">
    <header class="overview" style="--metrics: 2">
      <div>
        <h1>取件标签</h1>
        <small>热敏贴纸打印模板 · 样例预览</small>
      </div>
      <div>
        <span>纸张宽度</span>
        <b>72<small>mm</small></b>
      </div>
      <div>
        <span>条码制式</span>
        <b>CODE128</b>
      </div>
    </header>
    <div class="preview-card">
      <p class="preview-note">
        以下为样例数据，用于查看条形码与贴纸版式效果。真实包裹请在<RouterLink to="/inbound">到件台账</RouterLink>中选择在库记录，按原编号补打。
      </p>
      <div class="preview-stage">
        <article class="ticket">
          <span>{{ display.shelfNo }} 号货架 · 第 {{ display.layerNo }} 层</span>
          <b>{{ display.pickupCode }}</b>
          <svg ref="barcode" role="img" :aria-label="display.pickupCode" />
          <small v-if="!valid">此货架号无法编码为 CODE128 条形码</small>
        </article>
      </div>
      <div class="preview-actions">
        <button type="button" class="plain" @click="printSample">打印样例预览</button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.ticket { padding: 14px 16px; border: 1px dashed var(--border-input, #cfc3b3); border-radius: 8px; background: white; text-align: center; color: black; }
.ticket span { display: block; font-size: 14px; color: #333; }
.ticket b { display: block; font: bold 26px monospace; margin-top: 6px; overflow-wrap: anywhere; }
.ticket svg { display: block; margin: auto; max-width: 100%; height: auto; }
.preview-page { max-width: 1080px; margin: auto; }
.preview-card {
  margin-top: 18px;
  padding: 24px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background: var(--bg-card);
}
.preview-note { margin: 0 0 20px; color: var(--ink-secondary); }
.preview-stage {
  display: flex;
  justify-content: center;
  padding: 32px 20px;
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
  background: var(--bg-subtle);
}
.preview-stage .ticket { width: 320px; max-width: 100%; box-shadow: 0 2px 10px rgb(35 30 26 / 6%); }
.preview-actions { margin-top: 18px; display: flex; justify-content: flex-end; }
@media print {
  .overview, .preview-note, .preview-actions { display: none; }
  .preview-card, .preview-stage { margin: 0; padding: 0; border: none; background: white; }
  .ticket { position: absolute; inset: 0 auto auto 0; border: none; width: 72mm; box-shadow: none; }
}
</style>
