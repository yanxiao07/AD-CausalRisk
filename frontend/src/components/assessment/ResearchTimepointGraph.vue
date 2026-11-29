<template>
  <el-drawer :model-value="Boolean(source)" title="时点图谱" size="min(100%, 820px)"
    destroy-on-close @update:model-value="value => { if (!value) $emit('close') }">
    <p v-if="loading" role="status">正在读取图谱…</p>
    <div v-else-if="error" role="alert">{{ error }}</div>
    <div v-else-if="result" class="timepoint">
      <p v-if="source.example">人工测试样例，与当前受试者资料独立。</p>
      <p v-else>冻结快照 #{{ source.snapshotId }} · {{ scopeLabel }}</p>
      <p>索引日 {{ result.indexDate }} · 时点核验按首次可用日严格早于索引日判定。</p>
      <p v-if="result.snapshotAvailabilityPolicy === 'RETROSPECTIVE_SNAPSHOT'">
        原快照为回顾性资料，图中另按历史时点核验。
      </p>
      <p v-if="result.status === 'EVIDENCE_ONLY'">资料核验完成。当前快照的图模型执行尚未开放。</p>
      <p v-else-if="result.status === 'BLOCKED'" role="status">
        预测已阻断。{{ result.blockers.map(label).join('、') }}。
      </p>
      <p v-else>人工计算完成。24 月 AD 概率 {{ percent(result.cif[0]) }}，其他痴呆概率 {{ percent(result.cif[1]) }}。</p>
      <p>连线表示预设预测路由。实际参与计算的边仅在计算完成后标出。</p>
      <CausalGraph :graph="graph" :height="360" timepoint />

      <h3>节点来源与时点</h3>
      <dl class="nodes">
        <div v-for="node in result.nodes" :key="node.feature">
          <dt>{{ feature(node.feature) }} · {{ label(node.status) }}</dt>
          <dd>采集 {{ node.measuredDate || '—' }} · 可用 {{ node.availableDate || '—' }}</dd>
          <dd>质控 {{ label(node.qc) }} · 完成 {{ label(node.completion) }} · {{ label(node.dateBasis) }}</dd>
          <dd v-if="node.sourceRef">来源 {{ node.sourceRef }}</dd>
          <dd v-if="node.evidenceRef">证据 {{ node.evidenceRef }}</dd>
        </div>
      </dl>
      <details>
        <summary>路由状态与核验依据</summary>
        <ul>
          <li v-for="edge in result.edges" :key="`${edge.source}/${edge.target}`">
            {{ feature(edge.source) }} → {{ feature(edge.target) }} · {{ label(edge.status) }}
          </li>
        </ul>
        <ul v-if="result.issues.length">
          <li v-for="issue in result.issues" :key="`${issue.feature}/${issue.code}`">
            {{ feature(issue.feature) }} · {{ label(issue.code) }}
          </li>
        </ul>
        <p v-if="result.explanation?.adAndOtherCifDeltaWithoutRoute">
          左海马 → MMSE 的删边诊断，AD 概率差 {{ (100 * result.explanation.adAndOtherCifDeltaWithoutRoute[0]).toFixed(3) }} 个百分点。
        </p>
        <p class="digest">图协议 SHA-256 {{ result.graphProtocolSha256 }}</p>
        <p v-if="result.explanation" class="digest">计算 SHA-256 {{ result.explanation.calculationSha256 }}</p>
      </details>
    </div>
  </el-drawer>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { getTimepointGraph, getTimepointGraphExample } from '@/api/research.js'
import CausalGraph from '@/components/charts/CausalGraph.vue'
import { researchFeatureLabel } from '@/utils/researchResults.js'

const props = defineProps({ source: { type: Object, default: null } })
defineEmits(['close'])
const result = ref(null)
const loading = ref(false)
const error = ref('')
const labels = {
  AVAILABLE_BEFORE_INDEX: '索引日前可用', NOT_IN_SNAPSHOT: '快照未登记',
  SAME_DAY_ORDER_UNKNOWN: '同日顺序未核实', POST_INDEX_AVAILABILITY: '索引后可用',
  AVAILABILITY_UNKNOWN: '首次可用时间未知', MISSING_MRI_PATTERN_NOT_PERMITTED: '该缺失模式未获准',
  UNKNOWN: '未知', NOT_COLLECTED: '未采集', UNAVAILABLE: '不可用', QC_FAILED: '质控未通过',
  QC_UNKNOWN: '质控未核实', COMPLETION_UNKNOWN: '完成记录未核实',
  MEASUREMENT_DATE: '测量日期', REGISTRY_PROXY: '访视登记日期', DERIVED_AT_INDEX: '索引时派生',
  PASS: '通过', FAIL: '未通过', NOT_APPLICABLE: '不适用', COMPLETE: '已完成', INCOMPLETE: '未完成',
  CANDIDATE_ONLY: '候选边', EVIDENCE_UNAVAILABLE: '端点证据不足', USED: '参与计算', INACTIVE: '未参与计算',
  SOURCE_METADATA_UNKNOWN: '来源版本、语言或处理信息缺失',
  RECORD_EVIDENCE_MISMATCH: '记录与独立证据不一致', RECORD_EVIDENCE_UNKNOWN: '记录依据缺失',
  SOURCE_MAPPING_MISMATCH: '来源映射不一致', SNAPSHOT_EVIDENCE_BLOCKED: '快照证据未通过'
}
const label = value => labels[value] || value || '—'
const feature = name => ({ mri_left_hippocampus_volume: '左海马体积',
  mri_right_hippocampus_volume: '右海马体积' })[name] || researchFeatureLabel(name)
const percent = probability => `${(probability * 100).toFixed(2)}%`
const scopeLabel = computed(() => result.value?.dataScope === 'CONTROLLED_RESEARCH' ? '受控研究资料' : '人工测试快照')
const graph = computed(() => ({
  nodes: result.value.nodes.map(node => ({ id: node.feature, label: feature(node.feature),
    evidenceLevel: 'PRIOR', status: node.status === 'AVAILABLE_BEFORE_INDEX' ? 'ACTIVE' : 'MISSING' })),
  edges: result.value.edges.map(edge => ({ from: edge.source, to: edge.target, evidenceLevel: 'PRIOR',
    direction: 'DIRECTED', note: label(edge.status),
    status: ['USED', 'CANDIDATE_ONLY'].includes(edge.status) ? 'ACTIVE' : 'MISSING' }))
}))

watch(() => props.source, async (source, _, onCleanup) => {
  let current = true
  onCleanup(() => { current = false })
  result.value = null
  error.value = ''
  loading.value = Boolean(source)
  if (!source) return
  try {
    const data = source.example ? await getTimepointGraphExample(source.example)
      : await getTimepointGraph(source.subjectId, source.snapshotId)
    if (current) result.value = data
  } catch (problem) {
    if (current) error.value = problem?.code === 403 ? '当前账号无权读取此快照。'
      : '时点图谱暂不可读，请检查快照是否已同步及研究宿主是否已升级。'
  } finally {
    if (current) loading.value = false
  }
}, { immediate: true })
</script>

<style scoped>
.timepoint { display: grid; gap: 10px; }
.timepoint p, .timepoint h3, .nodes, .nodes dd { margin: 0; }
.nodes { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 250px), 1fr)); gap: 12px; }
.nodes > div { padding: 10px; border: 1px solid var(--el-border-color); border-radius: 6px; }
.nodes dt { font-weight: 600; }
.nodes dd, .digest { overflow-wrap: anywhere; }
summary { cursor: pointer; }
</style>
