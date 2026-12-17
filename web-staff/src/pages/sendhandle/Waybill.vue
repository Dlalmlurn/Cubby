<script setup lang="ts">
import JsBarcode from 'jsbarcode'
import { ref, watchEffect } from 'vue'
import type { SendLabel } from '../../generated'

const props = defineProps<{ label?: SendLabel }>()
const barcode = ref<SVGSVGElement>()
const valid = ref(false)
watchEffect(() => {
  if (barcode.value && props.label) {
    barcode.value.replaceChildren()
    JsBarcode(barcode.value, props.label.waybillNo, {
      format: 'CODE128', displayValue: false, height: 90, width: 2, margin: 12,
      valid: ok => { valid.value = ok },
    })
  }
})
defineExpose({ valid })
</script>

<template>
  <article v-if="label" class="waybill">
    <b>{{ label.carrierName }}</b>
    <svg ref="barcode" role="img" :aria-label="label.waybillNo" />
    <small v-if="!valid">单号无法编码为 CODE128 条形码</small>
    <div>{{ label.waybillNo }}</div>
    <p><b>收</b> {{ label.receiverName }}　{{ label.receiverMobile }}<br>{{ label.receiverAddress }}</p>
    <p><b>寄</b> {{ label.senderName }}　{{ label.senderMobile }}</p>
  </article>
  <article v-else>
    <h1>快递面单</h1>
    <p>请在<RouterLink to="/send-handle">寄件台账</RouterLink>中选定已支付或已揽收的订单，按原单号打印。</p>
  </article>
</template>

<style scoped>
.waybill { color: black; background: white; border: 1px solid; padding-top: 12px; text-align: center; overflow-wrap: anywhere; }
.waybill svg { display: block; max-width: 100%; height: auto; margin: auto; }
.waybill p { border-top: 1px solid; padding: 12px; text-align: left; margin: 8px 0 0; }
.waybill div { font: 600 16px monospace; }
@media print { .waybill { width: 96mm; box-sizing: border-box; } }
</style>
