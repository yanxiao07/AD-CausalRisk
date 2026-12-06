<template>
  <section class="care-gap" aria-labelledby="care-gap-title">
    <header class="care-gap__head">
      <div>
        <h3 id="care-gap-title">病历完整性</h3>
        <p>按当前档案汇总缺失资料、随访和高危复核事项。</p>
      </div>
      <el-button size="small" text :loading="loading" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="error" :title="error" type="warning" show-icon :closable="false" />

    <div v-else-if="loading" class="care-gap__loading">
      <el-skeleton :rows="2" animated />
    </div>

    <div v-else-if="!gaps.length" class="care-gap__empty">
      <el-icon><CircleCheck /></el-icon>
      <div>
        <strong>当前没有待补事项</strong>
        <p>现有资料、随访和复核状态完整。</p>
      </div>
    </div>

    <ul v-else class="care-gap__list">
      <li v-for="gap in gaps" :key="gap.code" class="care-gap__item" :class="`is-${(gap.severity || 'INFO').toLowerCase()}`">
        <span class="care-gap__marker" aria-hidden="true" />
        <div class="care-gap__body">
          <div class="care-gap__title-row">
            <strong>{{ gap.label }}</strong>
            <el-tag :type="severityType(gap.severity)" size="small">{{ severityLabel(gap.severity) }}</el-tag>
          </div>
          <p v-if="gap.detail">{{ gap.detail }}</p>
        </div>
        <el-button
          v-if="gap.nextAction?.type"
          size="small"
          :type="gap.severity === 'CRITICAL' ? 'primary' : 'default'"
          @click="$emit('action', gap.nextAction)"
        >
          {{ gap.nextAction.label }}
        </el-button>
      </li>
    </ul>
  </section>
</template>

<script setup>
import { onMounted, ref, watch } from 'vue'
import { CircleCheck } from '@element-plus/icons-vue'
import { getSubjectCareGaps } from '@/api/subjects.js'

const props = defineProps({
  subjectId: { type: Number, required: true }
})
defineEmits(['action'])

const loading = ref(false)
const error = ref('')
const gaps = ref([])
let requestSeq = 0

function severityType(severity) {
  return { CRITICAL: 'danger', WARN: 'warning', INFO: 'info' }[severity] || 'info'
}

function severityLabel(severity) {
  return { CRITICAL: '需优先处理', WARN: '建议补充', INFO: '提示' }[severity] || '提示'
}

async function load() {
  if (!props.subjectId) return
  const seq = ++requestSeq
  loading.value = true
  error.value = ''
  try {
    const data = await getSubjectCareGaps(props.subjectId)
    if (seq !== requestSeq) return
    gaps.value = Array.isArray(data?.gaps) ? data.gaps : []
  } catch (problem) {
    if (seq !== requestSeq) return
    gaps.value = []
    error.value = problem?.message || '病历完整性读取失败，请稍后刷新。'
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

watch(() => props.subjectId, load)
onMounted(load)
</script>

<style scoped>
.care-gap {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  background: #f8fbfc;
  border: 1px solid var(--line);
  border-radius: var(--r-lg);
}

.care-gap__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.care-gap__head h3 {
  margin: 0;
  font-family: var(--font-display);
  font-size: 18px;
  color: var(--ink);
}

.care-gap__head p {
  margin: 4px 0 0;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.5;
}

.care-gap__loading,
.care-gap__empty {
  padding: 8px 2px;
}

.care-gap__empty {
  display: flex;
  align-items: center;
  gap: 10px;
  color: var(--muted);
  font-size: 12px;
}

.care-gap__empty .el-icon {
  color: #2e7d5b;
  font-size: 22px;
}

.care-gap__empty strong {
  display: block;
  color: var(--ink);
  font-size: 13px;
}

.care-gap__empty p {
  margin: 2px 0 0;
}

.care-gap__list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.care-gap__item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  background: #fff;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
}

.care-gap__marker {
  width: 3px;
  height: 30px;
  flex: 0 0 auto;
  border-radius: 2px;
  background: #b8c4cc;
}

.care-gap__item.is-critical .care-gap__marker {
  background: #b42318;
}

.care-gap__item.is-warn .care-gap__marker {
  background: #b26a00;
}

.care-gap__body {
  min-width: 0;
  flex: 1;
}

.care-gap__title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.care-gap__title-row strong {
  color: var(--ink);
  font-size: 13px;
}

.care-gap__body p {
  margin: 3px 0 0;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.45;
}

@media (max-width: 767px) {
  .care-gap__item {
    align-items: flex-start;
    flex-wrap: wrap;
  }

  .care-gap__item .el-button {
    margin-left: 13px;
  }
}
</style>
