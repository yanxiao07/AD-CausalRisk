<template>
  <section class="balance" aria-label="模型贡献对照">
    <div class="balance-head">
      <h3>哪些因素改变了模型估计？</h3>
      <div role="group" aria-label="选择结局">
        <button v-for="item in outcomes" :key="item.key" type="button"
          :aria-pressed="outcome === item.key" @click="outcome = item.key">{{ item.label }}</button>
      </div>
    </div>
    <div v-if="canReconcile" class="equation" aria-live="polite">
      <div><small>参照概率</small><b>{{ percent(reference[outcome]) }}</b></div>
      <span>＋</span>
      <div><small>各组贡献之和</small><b>{{ signed(total) }} 个百分点</b></div>
      <span>→</span>
      <div><small>相加结果</small><b>{{ percent(reference[outcome] + total) }}</b></div>
      <div><small>报告原值</small><b>{{ percent(predicted) }}</b></div>
    </div>
    <p v-if="canReconcile">相加结果减去报告原值为 {{ residual }} 个百分点。按接口返回的数值计算，差值最多显示八位小数。</p>
    <p v-else>缺少可核对的参照或预测，无法复算。下图只列报告返回的贡献。</p>
    <div class="balance-axis"><span>分组</span><span>降低估计　←　0　→　提高估计</span><span>百分点</span></div>
    <div v-for="row in sorted" :key="row.id" class="balance-row">
      <span>{{ researchFeatureLabel(row.group) }}</span>
      <div class="balance-track" aria-hidden="true">
        <i :class="{ negative: row[outcome] < 0 }" :style="{ width: scale ? Math.abs(row[outcome]) / scale * 50 + '%' : '0%' }"></i>
      </div>
      <b>{{ signed(row[outcome]) }}</b>
    </div>
    <p>按贡献绝对值排序，两种结局使用同一尺度。正负号表示模型估计的变化方向，不能推断个人病因。</p>
  </section>
</template>

<script setup>
import { computed, ref } from 'vue'
import { researchFeatureLabel } from '@/utils/researchResults.js'

const props = defineProps({
  rows: { type: Array, required: true },
  reference: { type: Object, default: null },
  prediction: { type: Object, required: true }
})
const outcomes = [{ key: 'ad', label: '阿尔茨海默病' }, { key: 'other', label: '其他痴呆' }]
const outcome = ref('ad')
const predicted = computed(() => outcome.value === 'ad' ? props.prediction.adCif24m : props.prediction.otherDementiaCif24m)
const total = computed(() => props.rows.reduce((sum, row) => sum + row[outcome.value], 0))
const canReconcile = computed(() => props.reference?.months === 24 && Number.isFinite(predicted.value) && Number.isFinite(total.value))
const residual = computed(() => Number(((props.reference[outcome.value] + total.value - predicted.value) * 100).toFixed(8)))
const sorted = computed(() => [...props.rows].sort((a, b) => Math.abs(b[outcome.value]) - Math.abs(a[outcome.value])))
const scale = computed(() => Math.max(...props.rows.flatMap(row => [Math.abs(row.ad), Math.abs(row.other)])))
const percent = value => (value * 100).toFixed(2) + '%'
function signed(value) {
  if (value === 0) return '0.000'
  const amount = Math.abs(value) * 100
  return (value < 0 ? '−' : '+') + (amount < 0.001 ? amount.toExponential(1) : amount.toFixed(3))
}
</script>

<style scoped>
.balance { margin: 16px 0 24px; padding: clamp(12px, 2vw, 24px); border: 1px solid var(--line); border-radius: var(--r-lg); background: #f6fbfe; }
.balance-head, .equation { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; justify-content: space-between; }
h3 { margin: 0; font-size: 1.08rem; }
button { min-height: 44px; border: 1px solid #c7dce4; background: white; padding-inline: 12px; color: #25465b; cursor: pointer; }
button:first-child { border-radius: 10px 0 0 10px; }
button:last-child { border-radius: 0 10px 10px 0; }
button[aria-pressed=true] { color: white; background: #115a78; border-color: #115a78; }
button:focus-visible { outline: 3px solid #d5912f; outline-offset: 2px; }
.equation { margin-top: 16px; background: #0c354b; padding: 16px 22px; border-radius: 14px; color: white; }
.equation small { display: block; color: #c4dce8; }
.equation b { font-size: 1.15rem; font-variant-numeric: tabular-nums; }
.equation div:last-child b { color: #77edd5; }
.balance p { font-size: .85rem; color: var(--muted); line-height: 1.7; margin: 12px 0 0; }
.balance-row,.balance-axis { display: grid; gap: 12px; align-items: center; grid-template-columns: minmax(110px, 20%) 1fr 7em; font-size: .9rem; min-height: 36px; }
.balance-axis { margin-top: 16px; font-size: .8rem; color: #446272; }
.balance-axis span:nth-child(2) { text-align: center; }
.balance-axis span:last-child,.balance-row b { text-align: right; font-variant-numeric: tabular-nums; }
.balance-track { position: relative; height: 32px; background: linear-gradient(to right, transparent calc(50% - 1px),#8ca8b6 50%,transparent calc(50% + 1px)); }
.balance-track i { position: absolute; left: 50%; top: 9px; height: 14px; border-radius: 0 4px 4px 0; background: #176fa1; }
.balance-track .negative { right: 50%; left: auto; border-radius: 4px 0 0 4px; background: #148374; }
@media (max-width: 680px) {
  .equation { display: grid; grid-template-columns: repeat(2, minmax(0,1fr)); padding: 12px; }
  .equation span { display: none; }
  .balance-axis,.balance-row { grid-template-columns: 1fr auto; gap: 0 8px; }
  .balance-track { grid-column: 1/-1; grid-row: 2; }
  .balance-axis span:nth-child(2) { display: none; }
}
@media (prefers-reduced-motion: no-preference) {
  .balance-track i { transition: width .28s ease-out; }
}
</style>
