<template>
  <div class="evidence-replay">
    <header class="replay-header">
      <RouterLink class="replay-brand" :to="{ name: 'Login' }">AD-CausalRisk</RouterLink>
      <nav aria-label="展示页导航">
        <RouterLink :to="{ name: 'EvidenceReplay', query: route.query, hash: '#case' }">个案回放</RouterLink>
        <RouterLink :to="{ name: 'EvidenceReplay', query: route.query, hash: '#handoff' }">角色协作</RouterLink>
      </nav>
      <RouterLink class="replay-login" :to="{ name: 'Login' }">进入工作台 <ArrowRight /></RouterLink>
    </header>

    <main>
      <section id="examples" class="replay-hero" :class="{ 'is-held': !computedCase }" aria-labelledby="replay-title">
        <div class="hero-copy">
          <span class="replay-kicker">个案证据回放　/　人工样例</span>
          <h1 id="replay-title">做过 MRI，<br>就能用来预测吗？</h1>
          <p>检查在 {{ imaging.measuredDate }} 完成。回到预测当天，试着切换影像报告的首次可用记录。</p>
          <div class="hero-toggle" role="group" aria-label="影像首次可用记录">
            <button v-for="(option,i) in choices" :key="option.key" type="button"
              :aria-pressed="activeCase === option.key" @click="switchEvidence(option.key)">
              <small>{{ i === 0 ? 'A' : 'B' }}</small>{{ i === 0 ? '提前一天可用' : '可用时间未知' }}
            </button>
          </div>
        </div>
        <div class="hero-brain">
          <img src="../assets/replay-original-brain.webp" width="800" height="645" alt="三维脑模型示意，不代表个案影像">
          <BrainCanvas v-if="showBrain" :is-active="true" :paused="brainPaused" preview />
          <svg class="evidence-dial" viewBox="0 0 320 320" aria-hidden="true">
            <circle cx="160" cy="160" r="150" stroke-dasharray="1 5.283" />
            <circle cx="160" cy="160" r="132" stroke-opacity=".3" />
            <circle v-for="(n,i) in nodes" :key="n.feature" cx="160" cy="160" r="142" pathLength="100"
              stroke-dasharray="8.8 91.2" :transform="'rotate(' + (i*36-90) + ' 160 160)'"
              :class="n.status === 'AVAILABLE_BEFORE_INDEX' ? 'dial-ok' : 'dial-missing'" />
          </svg>
          <div class="brain-actions">
            <span class="brain-caption">示意模型</span>
            <button v-if="showBrain" class="brain-pause" type="button" @click="brainPaused = !brainPaused">{{ brainPaused ? '继续旋转' : '暂停旋转' }}</button>
            <RouterLink v-if="!user.isLoggedIn" :to="{ name: 'Login', query: { scene: '1' } }">探索 3D <ArrowRight /></RouterLink>
          </div>
        </div>
        <div class="hero-verdict" aria-live="polite">
          <span>截至 {{ receipt.indexDate }}</span>
          <strong>{{ availableCount }}<small> / {{ nodes.length }} 项资料可用</small></strong>
          <div class="verdict-rule"></div>
          <b>{{ computedCase ? '已生成预测' : '已阻断预测' }}</b>
          <p>{{ computedCase ? '两侧海马体积均有可用记录。' : '双侧海马资料缺少首次可用时间，不能确认当时已知。' }}</p>
          <RouterLink :to="{ name: 'EvidenceReplay', query: route.query, hash: '#case' }">
            {{ computedCase ? '试试移除一条连接' : '查看阻断依据' }} <ArrowRight />
          </RouterLink>
        </div>
        <ol class="hero-track">
          <li><span>01　影像采集</span><b>{{ imaging.measuredDate }}</b></li>
          <li><span>02　首次可用</span><b>{{ imaging.availableDate || '时间未知' }}</b></li>
          <li><span>03　预测日</span><b>{{ receipt.indexDate }}</b></li>
          <li><span>04　参与计算的连接</span><b>{{ usedCount }} / {{ receipt.edges.length }} 条</b></li>
        </ol>
      </section>
      <div class="receipt-check" v-if="canCheck">
        <button type="button" :disabled="checking" @click="checkReceipts">{{ checking ? '正在核对…' : '与研究服务核对两份样例' }}</button>
        <span role="status">{{ checkText }}</span>
      </div>

      <section id="case" class="replay-section" aria-labelledby="case-title">
        <div class="section-head">
          <h2 id="case-title">预测日 <time :datetime="receipt.indexDate">{{ receipt.indexDate }}</time></h2>
          <a href="#examples" @click.prevent="returnToExamples">切换样例 ↑</a>
        </div>
        <div class="case-grid">
          <article class="replay-card case-graph">
            <div class="card-heading"><h3>{{ cut ? '移除连接后的对照图' : '预设预测关系' }}</h3><span>点选节点查看资料</span></div>
            <EvidenceRouteMap :nodes="nodes" :edges="displayEdges" :selected="selectedFeature" :focused-route="focusedRoute" @select="selectFeature" />
            <div class="replay-legend"><span><i></i>参与计算</span><span><i class="is-dashed"></i>未执行的连接</span><span><i class="is-unknown"></i>首次可用时间未知</span></div>
            <div v-if="diagnosticRoute && !cut" class="diagnostic-toolbar">
              <span>{{ featureLabel(diagnosticRoute.source) }} <ArrowRight aria-hidden="true" /> {{ featureLabel(diagnosticRoute.target) }}</span>
              <button type="button" :aria-pressed="focusDiagnostic" @click="toggleDiagnostic">
                {{ focusDiagnostic ? '显示全部路由' : '突出显示这条连接' }}
              </button>
            </div>
            <p v-if="cut" role="status">对照图已移除左海马体积 → MMSE。下列路由清单和原始回执保持不变。</p>
            <details class="route-details">
              <summary>查看所选资料关联的 {{ relatedRoutes.length }} 条路由</summary>
              <ul v-if="relatedRoutes.length">
                <li v-for="edge in relatedRoutes" :key="`${edge.source}/${edge.target}`">
                  {{ featureLabel(edge.source) }} → {{ featureLabel(edge.target) }} · {{ label(edge.status) }}
                </li>
              </ul>
              <p v-else>本样例没有与该资料相连的预设路由。</p>
            </details>
          </article>

          <article class="replay-card case-evidence">
            <div class="card-heading"><h3>资料轨迹</h3></div>
            <div class="evidence-selection" :class="{ 'is-unknown': !selectedNode.availableDate }">
              <strong>{{ selectedNode.label }}</strong>
              <span>{{ label(selectedNode.status) }}</span>
            </div>
            <ol :key="selectedNode.feature + activeCase" class="replay-timeline" aria-label="所选资料的时间线">
              <li><span>资料采集</span><strong>{{ selectedNode.measuredDate || '未登记' }}</strong></li>
              <li class="availability-step" :class="{ unknown: !selectedNode.availableDate }">
                <span>首次可用</span><strong data-testid="availability-date">{{ selectedNode.availableDate || '时间未知' }}</strong>
              </li>
              <li><span>预测索引日</span><strong>{{ receipt.indexDate }}</strong></li>
            </ol>
            <label for="replay-feature">追踪资料</label>
            <select id="replay-feature" :value="selectedFeature" @change="selectFeature($event.target.value)">
              <option v-for="node in nodes" :key="node.feature" :value="node.feature">{{ node.label }}</option>
            </select>
            <dl class="evidence-detail">
              <div><dt>质控 / 完成</dt><dd>{{ label(selectedNode.qc) }} / {{ label(selectedNode.completion) }}</dd></div>
              <div><dt>记录来源</dt><dd>{{ selectedNode.sourceRef || '无来源记录' }}</dd></div>
            </dl>
            <details>
              <summary>查看证据标识</summary>
              <p>{{ selectedNode.evidenceRef || '无证据标识' }}</p>
            </details>
          </article>
        </div>
        <div v-if="diagnosticRoute" class="route-lab">
          <div>
            <h3>如果移除「{{ featureLabel(diagnosticRoute.source) }} → {{ featureLabel(diagnosticRoute.target) }}」呢？</h3>
            <p>同一人工样例，按已保存的删边差值还原。只改变模型连接，不代表对人的干预。</p>
          </div>
          <button type="button" :aria-pressed="cut" @click="toggleCut">{{ cut ? '恢复连接' : '移除这条连接' }}</button>
          <div class="lab-reading" aria-live="polite">
            <span>24 个月 AD 估计 · {{ cut ? '删边后' : '完整模型' }}</span>
            <strong>{{ probability(receipt.cif[0] - (cut ? edgeDelta : 0)) }}</strong>
            <span>移除后比完整模型{{ edgeDelta > 0 ? '低' : '高' }} {{ (Math.abs(edgeDelta) * 100).toFixed(3) }} 个百分点</span>
          </div>
        </div>
        <article class="replay-card case-result" :class="{ 'is-blocked': !computedCase }" aria-live="polite">
          <div class="card-heading"><h3>{{ cut ? '原始评估回执' : '评估回执' }}</h3><span class="result-state">{{ computedCase ? '已完成' : '已阻断' }}</span></div>
          <template v-if="computedCase">
            <div class="result-measure">
              <span class="result-caption">人工样例预测 · 24 个月 AD 累计发生概率</span>
              <strong class="result-number" data-testid="sample-cif">{{ probability(receipt.cif[0]) }}</strong>
              <span class="result-caption">其他痴呆 {{ probability(receipt.cif[1]) }}</span>
            </div>
            <div class="route-diagnostic" v-if="routeDiagnostic.length">
              <span>删边诊断 · {{ featureLabel(diagnosticRoute.source) }} → {{ featureLabel(diagnosticRoute.target) }}</span>
              <div class="delta-row" v-for="item in routeDiagnostic" :key="item.label">
                <span>{{ item.label }}</span>
                <strong :data-testid="item.label === 'AD' ? 'sample-route-delta' : undefined">{{ item.text }}</strong>
                <div class="delta-track" aria-hidden="true">
                  <i :class="{ 'is-negative': item.negative }" :style="{ width: `${item.width}%` }"></i>
                </div>
              </div>
              <small>单位为百分点。差值取完整模型减去删边模型，两条使用同一尺度。</small>
            </div>
            <p v-else class="result-note">可在路由图下突出显示这条连接，查看该边对本次计算的影响。</p>
          </template>
          <template v-else>
            <div class="result-measure"><strong class="result-unavailable">未生成预测</strong></div>
            <div class="result-blockers">
              <p class="result-note">{{ receipt.blockers.map(label).join('、') }}</p>
              <ul class="result-issues">
                <li v-for="issue in receipt.issues" :key="`${issue.feature}/${issue.code}`">
                  <button type="button" @click="selectFeature(issue.feature)">{{ featureLabel(issue.feature) }}</button>
                  <span>{{ label(issue.code) }}</span>
                </li>
              </ul>
            </div>
          </template>
          <details class="result-audit">
            <summary>查看计算与快照标识</summary>
            <p>快照 SHA-256 <code>{{ receipt.snapshotSha256 }}</code></p>
            <p>图协议 SHA-256 <code>{{ receipt.graphProtocolSha256 }}</code></p>
            <p v-if="receipt.explanation">计算 SHA-256 <code>{{ receipt.explanation.calculationSha256 }}</code></p>
          </details>
        </article>
        <p class="replay-boundary">样例为现有人工回执的离线回放。箭头表示预设的预测关系，删边差值仅解释本次计算。</p>
      </section>

      <section id="handoff" class="replay-section handoff" aria-labelledby="handoff-title">
        <div class="section-head"><div><h2 id="handoff-title">角色协作</h2></div></div>
        <div class="handoff-grid">
          <article><UserFilled /><h3>医生</h3><p>查看同次输入和结果，记录复核意见，发布患者说明或安排复诊。</p></article>
          <article><Lock /><h3>管理员</h3><p>核对身份并绑定患者账号，办理科研授权。</p></article>
          <article><DataAnalysis /><h3>研究员</h3><p>用获授权的冻结资料查看证据、验证并回读报告。</p></article>
          <article><Calendar /><h3>患者</h3><p>查看本人收到的说明，确认复诊、提出改期或管理授权。</p></article>
        </div>
        <RouterLink v-if="!user.isLoggedIn || user.hasRole(['RESEARCHER', 'ADMIN'])" class="history-link"
          :to="{ name: 'ResearchEvidence', query: { tab: 'catalog' } }">查看研究证据与模型版本 <ArrowRight /></RouterLink>
      </section>
    </main>
    <footer class="replay-footer">
      AD-CausalRisk
      <a href="https://github.com/itayinbarr/brainproject" target="_blank" rel="noopener noreferrer">原 3D 模型 · Z-Anatomy / BodyParts3D · CC BY-SA 4.0</a>
    </footer>
  </div>
</template>

<script setup>
import { computed, defineAsyncComponent, onUnmounted, ref, watch } from 'vue'
import { ArrowRight, Calendar, DataAnalysis, Lock, UserFilled } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import EvidenceRouteMap from '@/components/assessment/EvidenceRouteMap.vue'
import cases from '@/data/constructedTimepointReplay.json'
import { researchFeatureLabel } from '@/utils/researchResults.js'
import '@/styles/evidence-replay.css'
import { getTimepointGraphExample } from '@/api/research.js'
import { useUserStore } from '@/stores/user.js'

const BrainCanvas = defineAsyncComponent(() => import('@/components/BrainCanvas.vue'))

const choices = [
  { key: 'before-index', label: '索引前可用' },
  { key: 'unknown-availability', label: '可用时间未知' }
]
const user = useUserStore()
const route = useRoute()
const router = useRouter()
const brainPaused = ref(false)
const staticPreview = window.matchMedia('(prefers-reduced-motion: reduce), (max-width: 700px)')
const showBrain = ref(!staticPreview.matches)
function updatePreview() { showBrain.value = !staticPreview.matches }
staticPreview.addEventListener('change', updatePreview)
onUnmounted(() => staticPreview.removeEventListener('change', updatePreview))
const cut = ref(false)
const checking = ref(false)
const checkText = ref('页面展示离线回执，可按需检查当前服务返回的内容。')
const canCheck = computed(() => user.isLoggedIn && !user.hasRole('PATIENT') && user.hasRole(['ADMIN', 'RESEARCHER']))
// JSON objects have no key order. Keep array order, primitive types and nulls significant.
function sameReceipt(a, b) {
  if (a === b) return true
  if (!a || !b || typeof a !== 'object' || typeof b !== 'object' || Array.isArray(a) !== Array.isArray(b)) return false
  const keys = Object.keys(a)
  return keys.length === Object.keys(b).length && keys.every(key => Object.hasOwn(b, key) && sameReceipt(a[key], b[key]))
}
async function checkReceipts() {
  if (!canCheck.value || checking.value) return
  checking.value = true
  checkText.value = '核对中，图中仍显示离线样例。'
  try {
    const matches = await Promise.all(choices.map(async ({ key }) =>
      sameReceipt(cases[key], await getTimepointGraphExample(key))
    ))
    checkText.value = matches.every(Boolean) ? '两份样例均与本次服务回执逐字段一致。'
      : '回执有差异，请检查版本。页面仍使用离线样例。'
  } catch {
    checkText.value = '服务不可用或无权读取，未核实。当前仍为离线样例。'
  } finally {
    checking.value = false
  }
}

const activeCase = computed(() => choices.find(option => option.key === route.query.case)?.key ?? choices[0].key)
const selectedFeature = ref('mri_left_hippocampus_volume')
const focusDiagnostic = ref(false)
const receipt = computed(() => cases[activeCase.value])
const nodes = computed(() => receipt.value.nodes.map(node => ({ ...node, label: featureLabel(node.feature) })))
const imaging = computed(() => nodes.value.find(n => n.feature === 'mri_left_hippocampus_volume'))
const availableCount = computed(() => nodes.value.filter(n => n.status === 'AVAILABLE_BEFORE_INDEX').length)
const usedCount = computed(() => receipt.value.edges.filter(e => e.status === 'USED').length)
const edgeDelta = computed(() => receipt.value.explanation?.adAndOtherCifDeltaWithoutRoute?.[0])
function returnToExamples() {
  document.querySelector('.hero-toggle [aria-pressed=true]')?.focus({ preventScroll: true })
  document.getElementById('examples')?.scrollIntoView()
}

function switchEvidence(key) {
  selectFeature(imaging.value.feature)
  changeCase(key)
}
function toggleCut() {
  cut.value = !cut.value
  focusDiagnostic.value = !cut.value
  selectedFeature.value = diagnosticRoute.value.source
}
const selectedNode = computed(() => nodes.value.find(node => node.feature === selectedFeature.value) || nodes.value[0])
const relatedRoutes = computed(() => receipt.value.edges.filter(
  edge => edge.source === selectedNode.value.feature || edge.target === selectedNode.value.feature
))
const computedCase = computed(() => receipt.value.status === 'COMPUTED_CONSTRUCTED')
const diagnosticRoute = computed(() => {
  const explanation = receipt.value.explanation
  const values = explanation?.adAndOtherCifDeltaWithoutRoute
  if (!computedCase.value || values?.length !== 2 || !values.every(Number.isFinite)) return null
  const { source, target } = explanation
  return receipt.value.edges.find(edge =>
    edge.status === 'USED' && edge.source === source && edge.target === target
  ) || null
})
const displayEdges = computed(() => cut.value && diagnosticRoute.value
  ? receipt.value.edges.filter(edge => edge !== diagnosticRoute.value)
  : receipt.value.edges)
const focusedRoute = computed(() => focusDiagnostic.value && !cut.value ? diagnosticRoute.value : null)
const routeDiagnostic = computed(() => {
  const route = diagnosticRoute.value
  if (!route || ![route.source, route.target].includes(selectedNode.value.feature)) return []
  const values = receipt.value.explanation.adAndOtherCifDeltaWithoutRoute
  const max = Math.max(...values.map(Math.abs))
  return values.map((value, index) => ({
    label: index === 0 ? 'AD' : '其他痴呆',
    text: `${value > 0 ? '+' : ''}${(value * 100).toFixed(3)}`,
    negative: value < 0,
    width: max ? Math.abs(value) / max * 48 : 0
  }))
})
const probability = value => `${(value * 100).toFixed(2)}%`
const labels = {
  AVAILABLE_BEFORE_INDEX: '索引日前可用', AVAILABILITY_UNKNOWN: '首次可用时间未知',
  PASS: '通过', COMPLETE: '已完成', NOT_APPLICABLE: '不适用',
  USED: '参与计算', CANDIDATE_ONLY: '候选路由', INACTIVE: '未参与计算', EVIDENCE_UNAVAILABLE: '端点证据不足',
  MISSING_MRI_PATTERN_NOT_PERMITTED: '影像资料的可用性未达到本样例的计算要求。'
}

function featureLabel(key) {
  return ({
    mri_left_hippocampus_volume: '左海马体积',
    mri_right_hippocampus_volume: '右海马体积'
  })[key] || researchFeatureLabel(key)
}

function label(key) {
  return labels[key] || key || '未登记'
}

function selectFeature(feature) {
  cut.value = false
  focusDiagnostic.value = false
  selectedFeature.value = feature
}

function toggleDiagnostic() {
  if (!diagnosticRoute.value) return
  cut.value = false
  focusDiagnostic.value = !focusDiagnostic.value
  if (focusDiagnostic.value) selectedFeature.value = diagnosticRoute.value.source
}

function changeCase(key) {
  if (activeCase.value === key) return
  return router.push({ name: 'EvidenceReplay', query: { ...route.query, case: key }, hash: route.hash })
}

watch(activeCase, key => {
  cut.value = false
  focusDiagnostic.value = false
  if (key === 'unknown-availability' && !receipt.value.issues.some(issue => issue.feature === selectedFeature.value)) {
    selectedFeature.value = receipt.value.issues[0].feature
  }
}, { immediate: true })
</script>
