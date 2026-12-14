<template>
  <section class="archive-queues" aria-labelledby="aq-title">
    <header>
      <h2 id="aq-title">同一档案的待办</h2>
      <p>每类待办只显示前 {{ workbench.limit || 5 }} 条，同一记录可能出现在多类待办中。</p>
    </header>
    <div v-if="groups.length" class="archive-split">
      <nav aria-label="待办档案">
        <button v-for="group in groups" :key="group.id" type="button"
          :aria-pressed="current.id === group.id" @click="selected = group.id">
          <b>{{ group.code }}</b>
          <span>{{ group.lanes.length }} 类待办</span>
          <small>{{ group.alias }}</small>
        </button>
      </nav>
      <div class="archive-body">
        <h3>{{ current.code }}　{{ current.alias }}</h3>
        <section v-for="lane in current.lanes" :key="lane.key" class="lane">
          <strong>{{ lane.label }}</strong>
          <button v-for="(item,i) in lane.items" :key="i" :disabled="!item.target && lane.key !== 'quality'"
            @click="$emit('open', lane.key, item)">
            <span>{{ item.title || lane.label }}</span>
            <time v-if="item.occurredAt">{{ formatDateTime(item.occurredAt) }}</time>
            <span aria-hidden="true">→</span>
          </button>
        </section>
      </div>
    </div>
    <p v-else>当前队列没有可按档案关联的记录。</p>

  </section>
</template>

<script setup>
import { computed, ref } from 'vue'
import { formatDateTime } from '@/utils/datetime.js'

const props = defineProps({ workbench: { type: Object, required: true }, cards: { type: Array, required: true } })
defineEmits(['open'])
const selected = ref(null)
const groups = computed(() => {
  const result = new Map()
  const queues = [
    { key: 'highRiskResearch', label: '高危未复核 · 研究', queue: props.workbench.highRiskResearch },
    { key: 'highRiskLegacy', label: '高危未复核 · 旧规则', queue: props.workbench.highRiskLegacy },
    ...props.cards
  ]
  for (const { key, label, queue } of queues) {
    for (const item of queue?.items || []) {
      const id = item.subjectId
      if (!Number.isSafeInteger(id) || id < 1) continue
      if (!result.has(id)) result.set(id, { id, code: item.subjectCode || '#' + id, alias: item.alias, lanes: [] })
      const group = result.get(id)
      let lane = group.lanes.find(row => row.key === key)
      if (!lane) {
        lane = { key, label, items: [] }
        group.lanes.push(lane)
      }
      lane.items.push(item)
    }
  }
  return [...result.values()]
})
const current = computed(() => groups.value.find(g => g.id === selected.value) || groups.value[0])
</script>

<style scoped>
.archive-queues { border: 1px solid var(--line); background: white; border-radius: var(--r-lg); overflow: hidden; }
header { padding: 24px; color: white; background: linear-gradient(115deg,#092b47,#09596a); }
h2,h3,p { margin: 0; }
h2 { font-size: 1.3rem; color: white; }
header p { margin-top: 6px; color: #d2ecf1; line-height: 1.7; }
.archive-split { display: grid; grid-template-columns: minmax(210px,28%) minmax(0,1fr); }
nav { max-height: 62vh; overflow-y: auto; background: var(--bg-soft); padding: 12px; }
button { border: 0; cursor: pointer; font: inherit; color: var(--ink); background: transparent; text-align: left; min-height: 44px; }
button:hover { background: #ebf6fa; }
button:focus-visible { outline: 2px solid var(--brand-700); outline-offset: -2px; }
nav button { display: grid; gap: 6px; grid-template-columns: 1fr auto; width: 100%; padding: 14px; border-radius: 10px; }
nav button span, time, small { font-size: .85rem; color: var(--muted); }
nav [aria-pressed=true] { background: #d9eff5; box-shadow: inset 3px 0 #06778c; }
.archive-body,.archive-queues > p { padding: 22px; }
.archive-body, nav button { overflow-wrap: anywhere; }
.lane { padding: 0 0 12px 20px; border-left: 2px solid #b1d9e2; position: relative; }
.lane::before { content: ''; position: absolute; left: -6px; top: 6px; width: 10px; height: 10px; border-radius: 50%; background: #087996; }
.lane:first-of-type { margin-top: 24px; }
.lane:last-child { border-color: transparent; }
.lane button { width: 100%; display: flex; flex-wrap: wrap; align-items: center; gap: 8px; border-bottom: 1px solid var(--line); }
.lane button span:first-child { flex: 1 1 140px; }
@media(max-width: 740px) {
  .archive-split { display: block; }
  nav { max-height: 172px; }
  header,.archive-body { padding: 16px; }
}
</style>
