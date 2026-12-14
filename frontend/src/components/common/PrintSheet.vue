<template>
  <!-- A single document outside the scrolling app and all overlay containers. -->
  <Teleport to="body">
    <article class="print-sheet" :class="{ 'print-sheet--patient': patient }">
      <header>
        <div class="print-line"><b>AD-CausalRisk</b><span>{{ kind }}</span></div>
        <h1>{{ title }}</h1>
        <div class="print-line"><span>{{ identity }}</span><span>打印于 {{ timestamp }}</span></div>
      </header>
      <slot />
      <footer>{{ notice }}</footer>
    </article>
  </Teleport>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { formatDateTime } from '@/utils/datetime.js'

defineProps({ title: String, kind: String, identity: String, notice: String, patient: Boolean })
const timestamp = ref('')
function stamp() { timestamp.value = formatDateTime(new Date().toISOString()) }
stamp()
onMounted(() => window.addEventListener('beforeprint', stamp))
onUnmounted(() => window.removeEventListener('beforeprint', stamp))
</script>

<style>
.print-sheet { display: none; }
@media print {
  @page roleReport {
    size: A4 portrait;
    margin: 16mm 17mm 19mm;
    @bottom-left { content: "AD-CausalRisk"; font: 9pt sans-serif; color: #40505b; }
    @bottom-right { content: counter(page) " / " counter(pages); font: 9pt sans-serif; }
  }
  html:has(body > .print-sheet), body:has(> .print-sheet) {
    height: auto !important;
    overflow: visible !important;
    background: white !important;
    margin: 0 !important;
    padding: 0 !important;
    width: auto !important;
  }
  body:has(> .print-sheet) > :not(.print-sheet) { display: none !important; }
  .print-sheet {
    display: block;
    page: roleReport;
    font: 11pt/1.6 "Microsoft YaHei", sans-serif;
    color: #172934;
    overflow-wrap: anywhere;
    orphans: 2;
    widows: 2;
    counter-reset: section;
  }
  .print-sheet--patient { font-size: 14pt; }
  .print-sheet header { border-bottom: 2pt solid #185b61; padding-bottom: 3mm; break-inside: avoid; }
  .print-sheet .print-line { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 1mm 4mm; font-size: .87em; }
  .print-sheet h1 { font-size: 21pt; margin: 3mm 0; }
  .print-sheet h2 {
    font-size: 1.12em; color: #14545a; margin: 5mm 0 2mm;
    border-bottom: 1px solid #94a6ac; padding-bottom: 1mm; break-after: avoid;
  }
  .print-sheet h2::before { counter-increment: section; content: counter(section, decimal-leading-zero) "  "; margin-right: 2mm; }
  .print-sheet p { white-space: pre-wrap; margin: 1.5mm 0; }
  .print-sheet .print-lead { font-size: 1.28em; font-weight: 700; }
  .print-sheet table { width: 100%; border-collapse: collapse; table-layout: fixed; font-size: inherit; }
  .print-sheet thead { display: table-header-group; }
  .print-sheet tr { break-inside: avoid; }
  .print-sheet :is(th, td) { text-align: left; vertical-align: top; padding: 1.4mm 2mm; border-bottom: .6pt solid #bdc9cf; white-space: pre-wrap; }
  .print-sheet th[scope=row] { width: 24%; }
  .print-sheet footer { margin-top: 6mm; padding-top: 3mm; border-top: 1pt solid #185b61; font-size: .9em; break-inside: avoid; }
}
</style>
