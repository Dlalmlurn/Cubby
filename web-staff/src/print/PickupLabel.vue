<script setup lang="ts">
import JsBarcode from 'jsbarcode'
import { ref, watchEffect } from 'vue'
import type { PickupLabel } from '../generated'

const props = defineProps<{ label?: PickupLabel }>()
const barcode = ref<SVGSVGElement>()
const valid = ref(false)
watchEffect(() => {
  if (barcode.value && props.label) {
    JsBarcode(barcode.value, props.label.pickupCode, {
      format: 'CODE128', displayValue: false, height: 56, width: 2, margin: 12,
      valid: value => { valid.value = value },
    })
  }
})
</script>

<template>
  <article v-if="label" class="ticket">
    <span>{{ label.shelfNo }} 号货架 · 第 {{ label.layerNo }} 层</span>
    <b>{{ label.pickupCode }}</b>
    <svg ref="barcode" role="img" :aria-label="label.pickupCode" />
    <small v-if="!valid">此货架号无法编码为 CODE128 条形码</small>
  </article>
  <article v-else>
    <h1>取件标签</h1>
    <p>请在<RouterLink to="/inbound">到件台账</RouterLink>中选择在库包裹，按原编号补打。</p>
  </article>
</template>

<style scoped>
.ticket { padding: 12px; border: 1px dashed #a2b5b1; border-radius: 8px; background: white; text-align: center; color: black; }
.ticket b { display: block; font: bold 26px monospace; margin-top: 6px; overflow-wrap: anywhere; }
.ticket svg { display: block; margin: auto; max-width: 100%; height: auto; }
@media print {
  .ticket { position: absolute; inset: 0 auto auto 0; border: none; width: 72mm; }
}
</style>
