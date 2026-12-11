<template>
  <div class="monitoring">
    <DataCard title="人工批次监测" subtitle="使用预设人工批次检查特征漂移、缺失和结局概率。">
      <p v-if="loading" role="status">正在读取可选批次…</p>
      <p v-else-if="catalog && !catalog.enabled">当前环境未启用人工批次监测。</p>
      <form v-else-if="catalog" class="batch-picker" @submit.prevent="submit">
        <label>参考批
          <select v-model="reference" :disabled="running" data-testid="monitor-reference">
            <option value="" disabled>选择参考批</option>
            <option v-for="batch in catalog.references" :key="batch.id" :value="batch.id">{{ batch.label }}</option>
          </select>
        </label>
        <label>待评批
          <select v-model="current" :disabled="running" data-testid="monitor-current">
            <option value="" disabled>选择待评批</option>
            <option v-for="batch in catalog.currentBatches" :key="batch.id" :value="batch.id">{{ batch.label }}</option>
          </select>
        </label>
        <el-button native-type="submit" type="primary" :disabled="!reference || !current || reading"
          :loading="running" data-testid="monitor-submit">运行监测</el-button>
      </form>
      <p v-if="error" role="alert" class="monitoring-error">{{ error }}</p>
    </DataCard>

    <DataCard v-if="catalog?.runs?.length" title="我的监测记录">
      <ul class="run-list">
        <li v-for="run in catalog.runs" :key="run.id">
          <span>{{ batchLabel(run.currentBatchId) }} · {{ statusLabels[run.status] }}</span>
          <el-button link type="primary" :disabled="running" @click="openRun(run.id)">查看记录</el-button>
        </li>
      </ul>
    </DataCard>

    <DataCard v-if="report" title="监测结果" data-testid="monitor-result">
      <div class="report-meta">
        <el-tag :type="report.status === 'COMPLETE' ? 'success' : 'warning'" role="status">
          {{ statusLabels[report.status] }}
        </el-tag>
        <span>{{ batchLabel(report.referenceBatchId) }} → {{ batchLabel(report.currentBatchId) }}</span>
      </div>
      <p v-if="report.reasonCode" role="status">{{ reasonLabels[report.reasonCode] }}</p>
      <p v-else-if="report.status === 'COMPLETE_WITH_LIMITATIONS'">部分指标缺少支持，按原结果保留为空。</p>

      <template v-if="report.result?.featureReport && report.result?.performanceReport">
        <h3>特征漂移与缺失</h3>
        <el-table :data="report.result.featureReport.featureResults" size="small" data-testid="monitor-feature-results">
          <el-table-column prop="feature" label="特征" min-width="150" />
          <el-table-column label="参考缺失率" min-width="105">
            <template #default="{ row }">{{ percent(row.referenceMissingRate) }}</template>
          </el-table-column>
          <el-table-column label="待评缺失率" min-width="105">
            <template #default="{ row }">{{ percent(row.currentMissingRate) }}</template>
          </el-table-column>
          <el-table-column label="PSI" min-width="85">
            <template #default="{ row }">{{ number(row.psi) }}</template>
          </el-table-column>
        </el-table>
        <h3>批次与亚组表现</h3>
        <p>以下范围为未知结局的可达补全界限。</p>
        <el-table :data="performanceRows" size="small" data-testid="monitor-performance-results">
          <el-table-column prop="batch" label="批次" min-width="130" />
          <el-table-column prop="group" label="分组" min-width="100" />
          <el-table-column prop="model" label="人工模型" min-width="145" />
          <el-table-column prop="unknown" label="未知结局数" min-width="100" />
          <el-table-column label="Brier 界限" min-width="115">
            <template #default="{ row }">{{ bounds(row.brierBounds) }}</template>
          </el-table-column>
          <el-table-column label="ECE 界限" min-width="115">
            <template #default="{ row }">{{ bounds(row.eceBounds) }}</template>
          </el-table-column>
        </el-table>
      </template>
      <details class="report-details">
        <summary>查看记录标识</summary>
        <p>记录编号 <code>{{ report.id }}</code></p>
        <p v-if="report.result?.protocolSha256">协议 SHA-256 <code>{{ report.result.protocolSha256 }}</code></p>
      </details>
    </DataCard>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import DataCard from '@/components/common/DataCard.vue'
import { getMonitoringCatalog, getMonitoringRun, runMonitoring } from '@/api/research.js'

const route = useRoute()
const router = useRouter()
const catalog = ref(null)
const report = ref(null)
const reference = ref('')
const current = ref('')
const loading = ref(true)
const running = ref(false)
const reading = ref(false)
const error = ref('')
const statusLabels = { COMPLETE: '已完成', COMPLETE_WITH_LIMITATIONS: '完成，有指标限制',
  SUPPRESSED: '已抑制', BLOCKED: '已阻断' }
const reasonLabels = { JOINT_SMALL_CELL: '联合组未达到最小人数，整份监测结果已抑制。',
  BATCH_BINDING_MISMATCH: '待评批的特征与结局概率绑定不一致，监测已阻断。' }
let readSequence = 0

const performanceRows = computed(() => (report.value?.result?.performanceReport?.batchResults || [])
  .flatMap(batch => batch.panels.flatMap(panel => Object.entries(panel.models)
    .map(([model, metrics]) => ({ ...metrics, model, batch: batchLabel(batch.dataVersion),
      group: panel.group === 'overall' ? '整体' : panel.group })))))

function batchLabel(id) {
  return catalog.value?.references.find(batch => batch.id === id)?.label
    || catalog.value?.currentBatches.find(batch => batch.id === id)?.label || id
}

const number = value => Number.isFinite(value) ? value.toFixed(4) : '—'
const percent = value => Number.isFinite(value) ? `${(100 * value).toFixed(1)}%` : '—'
const bounds = value => value && Number.isFinite(value.lower) && Number.isFinite(value.upper)
  ? `${number(value.lower)} – ${number(value.upper)}` : '—'

function openRun(id) {
  return router.replace({ name: 'ResearchEvidence', query: { tab: 'monitoring', monitorRun: id } })
}

watch(() => route.query.monitorRun, async id => {
  const sequence = ++readSequence
  reading.value = typeof id === 'string' && Boolean(id)
  report.value = null
  if (!reading.value) return
  error.value = ''
  try {
    const receipt = await getMonitoringRun(id)
    if (sequence === readSequence) report.value = receipt
  } catch (problem) {
    if (sequence === readSequence) error.value = problem?.message || '监测记录读取失败'
  } finally {
    if (sequence === readSequence) reading.value = false
  }
}, { immediate: true })

async function load() {
  try {
    catalog.value = await getMonitoringCatalog()
  } catch (problem) {
    error.value = problem?.message || '监测批次读取失败'
  } finally {
    loading.value = false
  }
}
async function submit() {
  running.value = true
  error.value = ''
  try {
    const receipt = await runMonitoring(reference.value, current.value)
    catalog.value = await getMonitoringCatalog()
    if (route.query.monitorRun === receipt.id) report.value = receipt
    else await openRun(receipt.id)
  } catch (problem) {
    error.value = problem?.message || '监测运行失败'
  } finally {
    running.value = false
  }
}
load()
</script>

<style scoped>
.monitoring { display: grid; gap: 16px; min-width: 0; }
.batch-picker, .report-meta { display: flex; flex-wrap: wrap; align-items: end; gap: 12px; }
.batch-picker label { display: grid; gap: 6px; }
.batch-picker select {
  min-height: 36px;
  padding: 0 10px;
  border: 1px solid var(--el-border-color);
  border-radius: var(--el-border-radius-base);
  background: var(--el-fill-color-blank);
  color: var(--el-text-color-primary);
  font: inherit;
}
.run-list { list-style: none; padding: 0; margin: 0; }
.run-list li { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.monitoring-error { color: var(--el-color-danger); }
.report-details { margin-top: 16px; }
.report-details code { overflow-wrap: anywhere; }
</style>
