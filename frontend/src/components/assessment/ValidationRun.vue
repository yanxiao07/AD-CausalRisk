<template>
  <PrintSheet v-if="printActive" title="24 个月队列验证摘要" kind="研究员留存 · 聚合报告"
    :identity="printable ? report.project + ' · 报告 ' + report.id : ''"
    notice="仅供研究核查。演练结果不能替代独立验证或临床验证。可达范围反映未知结局的不同取值，不属于置信区间。">
    <p v-if="!printable">当前没有可核对的队列报告，请返回页面确认项目和模型版本。</p>
    <template v-else>
      <h2>验证范围</h2>
      <p>{{ labels[report.status] }} · 冻结 {{ report.includedCases }} 条预测 · {{ formatDateTime(report.createdAt) }}</p>
      <p>方法 {{ report.method || '未提供' }}</p>
      <p v-if="report.reason">{{ reasons[report.reason] || '请核对验证条件。' }}</p>
      <template v-if="metrics">
        <h2>结局与预测表现</h2>
        <table><tbody>
          <tr><th scope="row">已知 / 未知结局</th><td>{{ metrics.knownCases }} / {{ metrics.unknownCases }}</td></tr>
          <tr><th scope="row">已知结局 AUC</th><td>{{ number(metrics.knownSubsetAuc) }}</td></tr>
          <tr><th scope="row">已知结局 Brier</th><td>{{ number(metrics.knownSubsetBrier) }}</td></tr>
          <tr><th scope="row">平均预测概率</th><td>{{ percent(metrics.meanPrediction) }}</td></tr>
          <tr><th scope="row">实际 AD 率</th><td>{{ range(metrics.observedRateBounds, percent) }}</td></tr>
          <tr><th scope="row">全组 Brier</th><td>{{ range(metrics.brierBounds, number) }}</td></tr>
        </tbody></table>
        <template v-if="extensions?.calibrationBins?.length">
          <h2>校准分箱</h2>
          <table>
            <thead><tr><th>预测区间</th><th>例数</th><th>平均预测</th><th>实际 AD 率范围</th></tr></thead>
            <tbody><tr v-for="bin in extensions.calibrationBins" :key="bin.lower">
              <td>{{ percent(bin.lower) }}–{{ percent(bin.upper) }}</td>
              <td v-if="bin.suppressed !== false || !Number.isInteger(bin.subjects) || bin.subjects < 5" colspan="3">样本量不足，未展示</td>
              <template v-else>
                <td>{{ bin.subjects }}</td><td>{{ percent(bin.meanPrediction) }}</td>
                <td>{{ range(bin.observedADRateBounds, percent) }}</td>
              </template>
            </tr></tbody>
          </table>
        </template>
      </template>
      <p v-else>本报告不展示验证指标。</p>
      <h2>版本与追溯</h2>
      <p>模型 SHA-256　{{ report.artifactSha256 }}</p>
      <p>快照 SHA-256　{{ report.snapshotSha256 }}</p>
    </template>
  </PrintSheet>
  <DataCard title="队列验证报告" subtitle="按项目和模型版本汇总已保存预测及随访结局，当前支持演练。">
    <p v-if="scopesLoading" role="status">正在读取可验证的项目和模型版本…</p>
    <el-alert v-else-if="scopeError" :title="scopeError" type="error" :closable="false" />
    <el-empty v-else-if="!options.length" description="授权队列暂无已生成概率的病例。完成预测后可选择对应版本。" />
    <template v-else>
      <el-form label-position="top" @submit.prevent="run">
        <el-form-item label="研究项目和模型版本">
          <el-select v-model="chosen" class="scope-select" :disabled="running">
            <el-option v-for="item in options" :key="item.key" :value="item.key" :label="item.label" />
          </el-select>
        </el-form-item>
        <el-button type="primary" native-type="submit" :loading="running" :disabled="!selected">生成 24 个月演练报告</el-button>
      </el-form>
      <p v-if="loading" role="status">正在读取已保存报告…</p>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
      <div v-if="report" class="report" aria-live="polite">
        <h3>验证报告</h3>
        <el-button v-if="printActive" :disabled="!printable" @click="printReport">打印队列摘要 / 保存 PDF</el-button>
        <p>{{ labels[report.status] }} · 冻结 {{ report.includedCases }} 条预测 · {{ formatDateTime(report.createdAt) }}</p>
        <p v-if="report.reason">{{ reasons[report.reason] }}</p>
        <dl class="result-grid">
          <div><dt>模型产物摘要</dt><dd>{{ report.artifactSha256 }}</dd></div>
          <div><dt>验证快照摘要</dt><dd>{{ report.snapshotSha256 }}</dd></div>
          <template v-if="metrics">
            <div><dt>已知 / 未知结局</dt><dd>{{ report.metrics.knownCases }} / {{ report.metrics.unknownCases }}</dd></div>
            <div><dt>已知结局 AUC</dt><dd>{{ number(report.metrics.knownSubsetAuc) }}</dd></div>
            <div><dt>已知结局 Brier</dt><dd>{{ number(report.metrics.knownSubsetBrier) }}</dd></div>
            <div><dt>平均预测概率</dt><dd>{{ percent(report.metrics.meanPrediction) }}</dd></div>
            <div><dt>实际 AD 率可达范围</dt><dd>{{ range(report.metrics.observedRateBounds, percent) }}</dd></div>
            <div><dt>全组 Brier 可达范围</dt><dd>{{ range(report.metrics.brierBounds, number) }}</dd></div>
          </template>
        </dl>
        <p v-if="metrics">AUC 只使用结局已知的病例。可达范围反映未知结局的不同取值，供演练核查。</p>
        <template v-if="extensions">
          <el-alert class="research-notice" title="研究验证用途，非临床诊断。" type="warning" :closable="false" />
          <div class="extension-grid">
            <div class="extension-card">
              <h4>Bootstrap 置信区间</h4>
              <p class="quiet">固定 B=1000、种子 {{ extensions.bootstrap.seed }}；百分位法。</p>
              <p>Brier：{{ range(extensions.bootstrap.brier, number) }}</p>
              <p>AUC：{{ extensions.bootstrap.auc ? range(extensions.bootstrap.auc, number) : '未估计' }}</p>
            </div>
            <div class="extension-card">
              <h4>结局缺失敏感性</h4>
              <p class="quiet">未知结局按不同假设重算，不宣称缺失随机。</p>
              <p v-for="(scenario, key) in extensions.missingOutcomeSensitivity.scenarios" :key="key">
                {{ missingLabels[key] }}：<span v-if="scenario.status === 'SUPPRESSED'">样本量不足</span><span v-else>Brier {{ number(scenario.metrics.brier) }} / AUC {{ number(scenario.metrics.auc) }}</span>
              </p>
            </div>
          </div>

          <section class="chart-section">
            <h4>校准曲线</h4>
            <p class="quiet">分箱内实际 AD 比例与平均预测概率；任一分箱少于 5 例时隐藏该点及数值。</p>
            <svg v-if="calibrationPoints.length" class="chart" viewBox="0 0 320 190" role="img" aria-label="校准曲线">
              <line x1="20" y1="170" x2="300" y2="170" class="axis" />
              <line x1="20" y1="20" x2="20" y2="170" class="axis" />
              <line x1="20" y1="170" x2="300" y2="20" class="reference" />
              <polyline :points="calibrationLine" class="series" />
              <circle v-for="point in calibrationPoints" :key="point.key" :cx="point.x" :cy="point.y" r="3.5" class="dot" />
              <text x="4" y="175" class="axis-label">0</text>
              <text x="286" y="185" class="axis-label">1</text>
              <text x="4" y="24" class="axis-label">1</text>
              <text x="276" y="16" class="axis-label">预测</text>
              <text x="4" y="12" class="axis-label">实际</text>
            </svg>
            <p v-else class="quiet">没有可分箱展示的校准点。</p>
            <table class="metric-table">
              <thead><tr><th>预测区间</th><th>例数</th><th>平均预测</th><th>实际 AD 率</th><th>偏差</th></tr></thead>
              <tbody>
                <tr v-for="bin in extensions.calibrationBins" :key="`${bin.lower}-${bin.upper}`">
                  <td>{{ percent(bin.lower) }}–{{ percent(bin.upper) }}</td>
                  <td v-if="bin.suppressed" colspan="4">样本量不足</td>
                  <template v-else>
                    <td>{{ bin.subjects }}</td>
                    <td>{{ percent(bin.meanPrediction) }}</td>
                    <td>{{ range(bin.observedADRateBounds, percent) }}</td>
                    <td>{{ range(bin.signedGapBounds, number) }}</td>
                  </template>
                </tr>
              </tbody>
            </table>
          </section>

          <section class="chart-section">
            <h4>决策曲线分析（DCA）</h4>
            <p class="quiet">探索性净获益，不推荐临床阈值；任一阈值分箱少于 5 例时整条曲线隐藏。</p>
            <svg v-if="dcaPoints.length" class="chart" viewBox="0 0 320 190" role="img" aria-label="决策曲线">
              <line x1="20" y1="170" x2="300" y2="170" class="axis" />
              <line x1="20" y1="20" x2="20" y2="170" class="axis" />
              <polyline :points="dcaLine" class="series" />
              <circle v-for="point in dcaPoints" :key="point.key" :cx="point.x" :cy="point.y" r="3" class="dot" />
              <text x="4" y="175" class="axis-label">0</text>
              <text x="286" y="185" class="axis-label">0.5</text>
              <text x="4" y="24" class="axis-label">高</text>
              <text x="4" y="12" class="axis-label">净获益</text>
              <text x="276" y="16" class="axis-label">阈值</text>
            </svg>
            <p v-else class="quiet">没有可展示的 DCA 点。</p>
          </section>

          <section class="chart-section">
            <h4>亚组分析</h4>
            <p class="quiet">任一并列单元少于 5 例时整行隐藏数字。</p>
            <div v-for="group in subgroupGroups" :key="group.key" class="subgroup-block">
              <h5>{{ group.label }}</h5>
              <table class="metric-table">
                <thead><tr><th>分组</th><th>例数</th><th>Brier</th><th>AUC</th></tr></thead>
                <tbody>
                  <tr v-for="[label, value] in group.entries" :key="label">
                    <td>{{ label }}</td>
                    <td v-if="value.suppressed" colspan="3">样本量不足</td>
                    <template v-else>
                      <td>{{ value.n }}</td><td>{{ number(value.brier) }}</td><td>{{ number(value.auc) }}</td>
                    </template>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>
        </template>
        <h3>版本复评</h3>
        <p>等待独立验证队列，以及现用版本和候选版本在同批病例上的预测。</p>
        <RouterLink :to="{ name: 'ResearchEvidence', query: { tab: 'catalog' } }">查看模型版本与证据</RouterLink>
      </div>

      <section v-if="options.length > 1" class="compare-section">
        <h3>双模型并排比较</h3>
        <p class="quiet">只比较已生成的验证报告；两个版本的病例集必须完全一致。</p>
        <div class="compare-form">
          <el-select v-model="compareLeft" placeholder="左侧模型" class="scope-select">
            <el-option v-for="item in options" :key="`left-${item.key}`" :value="item.key" :label="item.label" />
          </el-select>
          <span class="compare-vs">对比</span>
          <el-select v-model="compareRight" placeholder="右侧模型" class="scope-select">
            <el-option v-for="item in options" :key="`right-${item.key}`" :value="item.key" :label="item.label" />
          </el-select>
          <el-button :loading="comparing" :disabled="!canCompare" @click="compare">并排比较</el-button>
        </div>
        <el-alert v-if="compareError" :title="compareError" type="error" :closable="false" />
        <div v-if="comparison" class="compare-result">
          <p>{{ comparison.notice }} · 同一批 {{ comparison.includedCases }} 例</p>
          <table class="metric-table">
            <thead><tr><th>指标</th><th>左侧</th><th>右侧</th></tr></thead>
            <tbody>
              <tr><td>已知结局 AUC</td><td>{{ number(comparison.left.metrics?.knownSubsetAuc) }}</td><td>{{ number(comparison.right.metrics?.knownSubsetAuc) }}</td></tr>
              <tr><td>已知结局 Brier</td><td>{{ number(comparison.left.metrics?.knownSubsetBrier) }}</td><td>{{ number(comparison.right.metrics?.knownSubsetBrier) }}</td></tr>
              <tr><td>平均预测</td><td>{{ percent(comparison.left.metrics?.meanPrediction) }}</td><td>{{ percent(comparison.right.metrics?.meanPrediction) }}</td></tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>
  </DataCard>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import PrintSheet from '@/components/common/PrintSheet.vue'
import DataCard from '@/components/common/DataCard.vue'
import {
  compareValidationReports,
  getValidationReport,
  listValidationScopes,
  runValidationReport
} from '@/api/validationCohort.js'
import { formatDateTime } from '@/utils/datetime.js'

const props = defineProps({
  printActive: Boolean,
  refreshing: Boolean,
  revision: { type: Number, required: true },
  pageCases: { type: Array, required: true }
})
const scopes = ref([])
const usePageScopes = ref(false)
const scopeError = ref('')
const scopesLoading = ref(true)
const options = computed(() => {
  const source = usePageScopes.value ? props.pageCases.filter(row => row.artifactSha256 && row.adRisk != null) : scopes.value
  return [...new Map(source.map(row => {
    const key = row.project + '/' + row.artifactSha256
    return [key, {
      key,
      label: `${row.project} · ${row.model} · ${row.artifactSha256.slice(0, 12)}`,
      scope: { project: row.project, artifactSha256: row.artifactSha256 }
    }]
  })).values()]
})
const chosen = ref('')
const selected = computed(() => options.value.find(item => item.key === chosen.value))
const loading = ref(false)
const running = ref(false)
const report = ref(null)
const error = ref('')
let sequence = 0
const labels = { COMPLETED: '演练计算完成', SUPPRESSED: '样本或分组不足', BLOCKED: '待补独立验证资料' }
const metrics = computed(() => report.value?.status === 'COMPLETED' ? report.value.metrics : null)
const extensions = computed(() => metrics.value?.extensions || null)
const printable = computed(() => {
  const current = report.value
  const scope = selected.value?.scope
  return !!(current?.id && scope && current.project === scope.project &&
    current.artifactSha256 === scope.artifactSha256 && current.snapshotSha256 &&
    Object.hasOwn(labels, current.status) && !props.refreshing && !loading.value &&
    !running.value && !error.value && !scopeError.value && !scopesLoading.value)
})
function printReport() {
  if (printable.value) window.print()
}
const compareLeft = ref('')
const compareRight = ref('')
const comparison = ref(null)
const comparing = ref(false)
const compareError = ref('')
const canCompare = computed(() => compareLeft.value && compareRight.value && compareLeft.value !== compareRight.value)

const reasons = {
  SMALL_OUTCOME_RISK_CELL: '当前病例不足以发布指标。任一非空的结局与风险分组少于 5 例时，指标保持空白。',
  INDEPENDENT_PROTOCOL_REQUIRED: '真实验证需要已核准的目标队列、独立性和结局方案。'
}
const missingLabels = {
  knownOnly: '仅已知结局',
  unknownAsEvent: '未知按事件',
  unknownAsNonEvent: '未知按非事件'
}
const number = value => value == null ? '未估计' : Number(value).toFixed(3)
const percent = value => value == null ? '未估计' : (Number(value) * 100).toFixed(2) + '%'
const range = (value, format) => value ? `${format(value.lower)} ～ ${format(value.upper)}` : '未估计'

const calibrationPoints = computed(() => (extensions.value?.calibrationBins || [])
  .filter(bin => !bin.suppressed)
  .map(bin => {
    const observed = (bin.observedADRateBounds.lower + bin.observedADRateBounds.upper) / 2
    return {
      key: `${bin.lower}-${bin.upper}`,
      x: 20 + ((bin.lower + bin.upper) / 2) * 280,
      y: 170 - observed * 150
    }
  }))
const calibrationLine = computed(() => calibrationPoints.value.map(point => `${point.x},${point.y}`).join(' '))
const dcaPoints = computed(() => (extensions.value?.decisionCurve?.model || [])
  .filter(point => !point.suppressed && point.netBenefit)
  .map(point => {
    const value = (point.netBenefit.lower + point.netBenefit.upper) / 2
    return { key: point.threshold, x: 20 + (point.threshold / 0.5) * 280, y: 150 - value * 180 }
  }))
const dcaLine = computed(() => dcaPoints.value.map(point => `${point.x},${point.y}`).join(' '))
const subgroupGroups = computed(() => {
  const groups = extensions.value?.subgroups || {}
  return [
    { key: 'age', label: '年龄', entries: Object.entries(groups.age || {}) },
    { key: 'sex', label: '性别', entries: Object.entries(groups.sex || {}) },
    { key: 'mmse', label: 'MMSE', entries: Object.entries(groups.mmse || {}) }
  ].filter(group => group.entries.length)
})

watch(() => props.revision, async (_, previous, onCleanup) => {
  if (usePageScopes.value) return
  let current = true
  onCleanup(() => { current = false })
  scopeError.value = ''
  try {
    const values = await listValidationScopes()
    if (!Array.isArray(values) || values.some(row => typeof row?.artifactSha256 !== 'string')) {
      throw new Error('可验证项目列表不完整，请刷新重试。')
    }
    if (current) scopes.value = values
  } catch (problem) {
    if (!current) return
    scopes.value = []
    if (problem.httpStatus === 404) usePageScopes.value = true
    else scopeError.value = problem.message || '读取可验证项目失败，可刷新队列重试。'
  } finally {
    if (current) scopesLoading.value = false
  }
}, { immediate: true })

watch(options, items => {
  if (!items.some(item => item.key === chosen.value)) chosen.value = items[0]?.key || ''
  if (!items.some(item => item.key === compareLeft.value)) compareLeft.value = items[0]?.key || ''
  if (!items.some(item => item.key === compareRight.value)) compareRight.value = items[1]?.key || ''
}, { immediate: true })

watch([chosen, () => props.revision], async () => {
  const request = ++sequence
  report.value = null
  error.value = ''
  loading.value = Boolean(selected.value)
  if (!selected.value) return
  try {
    const value = await getValidationReport(selected.value.scope)
    if (request === sequence) report.value = value
  } catch (problem) {
    if (request === sequence) error.value = problem.httpStatus === 404
      ? '当前后端版本尚未提供批次验证，请打开使用新版后端的实例。'
      : (problem.message || '读取验证报告失败。')
  } finally {
    if (request === sequence) loading.value = false
  }
}, { immediate: true })

async function run() {
  if (running.value || !selected.value) return
  const request = ++sequence
  running.value = true
  loading.value = false
  error.value = ''
  try {
    const value = await runValidationReport(selected.value.scope)
    if (request === sequence) report.value = value
  } catch (problem) {
    if (request === sequence) error.value = problem.message || '运行验证失败。'
  } finally {
    running.value = false
  }
}

async function compare() {
  const left = options.value.find(item => item.key === compareLeft.value)
  const right = options.value.find(item => item.key === compareRight.value)
  if (!left || !right || left.key === right.key) return
  comparing.value = true
  compareError.value = ''
  comparison.value = null
  try {
    comparison.value = await compareValidationReports({
      project: left.scope.project,
      leftArtifactSha256: left.scope.artifactSha256,
      rightArtifactSha256: right.scope.artifactSha256
    })
  } catch (problem) {
    compareError.value = problem.message || '读取对比报告失败。'
  } finally {
    comparing.value = false
  }
}
</script>

<style scoped>
.scope-select { width: min(100%, 420px); }
.report { margin-top: 20px; }
.result-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 200px), 1fr)); gap: 12px; }
.result-grid dt { font-weight: 600; }
.result-grid dd { margin: 0; overflow-wrap: anywhere; }
.research-notice { margin: 16px 0; }
.extension-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 260px), 1fr)); gap: 12px; margin-top: 12px; }
.extension-card, .chart-section { border: 1px solid var(--el-border-color-lighter); border-radius: 10px; padding: 14px; margin-top: 12px; }
.extension-card h4, .chart-section h4 { margin: 0 0 8px; }
.quiet { color: var(--el-text-color-secondary); font-size: 13px; }
.chart { width: 100%; max-width: 520px; height: auto; display: block; }
.axis { stroke: var(--el-border-color); stroke-width: 1; }
.reference { stroke: var(--el-text-color-placeholder); stroke-dasharray: 4 4; stroke-width: 1; }
.series { fill: none; stroke: var(--el-color-primary); stroke-width: 2; }
.dot { fill: var(--el-color-primary); }
.axis-label { fill: var(--el-text-color-secondary); font-size: 10px; }
.metric-table { width: 100%; border-collapse: collapse; margin-top: 10px; font-size: 13px; }
.metric-table th, .metric-table td { border-bottom: 1px solid var(--el-border-color-lighter); padding: 7px 8px; text-align: left; }
.metric-table th { background: var(--el-fill-color-light); }
.subgroup-block { margin-top: 14px; }
.subgroup-block h5 { margin: 0; }
.compare-section { margin-top: 24px; border-top: 1px solid var(--el-border-color-lighter); padding-top: 16px; }
.compare-form { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.compare-vs { color: var(--el-text-color-secondary); }
.compare-result { margin-top: 14px; }
</style>
