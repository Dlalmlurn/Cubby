<script setup lang="ts">
import JsBarcode from 'jsbarcode'
import { computed, ref, watchEffect } from 'vue'
import { InboundCarrier, type SendLabel } from '../../generated'

const sample: SendLabel = {
  carrierName: InboundCarrier.中通快递,
  waybillNo: 'ZT202612310008',
  senderName: '林晓',
  senderMobile: '138****1001',
  receiverName: '周明',
  receiverMobile: '139****2048',
  receiverAddress: '浙江省杭州市钱塘区白杨街道2号大街1158号',
}

const props = defineProps<{ label?: SendLabel }>()
const display = computed(() => props.label ?? sample)
const barcode = ref<SVGSVGElement>()
const valid = ref(false)
watchEffect(() => {
  if (barcode.value) {
    barcode.value.replaceChildren()
    JsBarcode(barcode.value, display.value.waybillNo, {
      format: 'CODE128', displayValue: false, height: 90, width: 2, margin: 12,
      valid: ok => { valid.value = ok },
    })
  }
})
defineExpose({ valid })

function printSample() {
  window.print()
}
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
  <section v-else class="preview-page">
    <header class="overview" style="--metrics: 2">
      <div>
        <h1>快递面单</h1>
        <small>寄件面单打印模板 · 样例预览</small>
      </div>
      <div>
        <span>纸张宽度</span>
        <b>96<small>mm</small></b>
      </div>
      <div>
        <span>条码制式</span>
        <b>CODE128</b>
      </div>
    </header>
    <div class="preview-card">
      <p class="preview-note">
        以下为样例数据，用于查看条形码与面单版式效果。真实订单请在<RouterLink to="/send-handle">寄件台账</RouterLink>中选定已支付或已揽收的订单，按原单号打印。
      </p>
      <div class="preview-stage">
        <article class="waybill">
          <b>{{ display.carrierName }}</b>
          <svg ref="barcode" role="img" :aria-label="display.waybillNo" />
          <small v-if="!valid">单号无法编码为 CODE128 条形码</small>
          <div>{{ display.waybillNo }}</div>
          <p><b>收</b> {{ display.receiverName }}　{{ display.receiverMobile }}<br>{{ display.receiverAddress }}</p>
          <p><b>寄</b> {{ display.senderName }}　{{ display.senderMobile }}</p>
        </article>
      </div>
      <div class="preview-actions">
        <button type="button" class="plain" @click="printSample">打印样例预览</button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.waybill { color: black; background: white; border: 1px solid; padding-top: 12px; text-align: center; overflow-wrap: anywhere; }
.waybill svg { display: block; max-width: 100%; height: auto; margin: auto; }
.waybill p { border-top: 1px solid; padding: 12px; text-align: left; margin: 8px 0 0; }
.waybill div { font: 600 16px monospace; }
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
.preview-stage .waybill { width: 400px; max-width: 100%; box-shadow: 0 2px 10px rgb(35 30 26 / 6%); }
.preview-actions { margin-top: 18px; display: flex; justify-content: flex-end; }
@media print {
  .overview, .preview-note, .preview-actions { display: none; }
  .preview-card, .preview-stage { margin: 0; padding: 0; border: none; background: white; }
  .waybill { width: 96mm; box-sizing: border-box; box-shadow: none; }
}
</style>
