<template>
  <div class="report-page">
    <PageHeader back title="历史规则报告" :subtitle="subtitle" :terms="['window', 'review']">
      <template #extra>
        <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        <el-button type="primary" :icon="Printer" :disabled="!report || loading" @click="print">
          打印 / 另存为 PDF
        </el-button>
        <el-dropdown :disabled="!report || loading" trigger="click" @command="exportReport">
          <el-button :icon="Download" :disabled="!report || loading" :loading="downloading">
            下载报告
            <el-icon class="el-icon--right"><ArrowDown /></el-icon>
          </el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="pdf">PDF</el-dropdown-item>
              <el-dropdown-item command="html">HTML</el-dropdown-item>
              <el-dropdown-item command="json">JSON</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </template>
    </PageHeader>

    <EmptyState
      v-if="loadError"
      :icon="WarningFilled"
      title="报告载入失败"
      :description="loadError"
      action-text="重试"
      @action="load"
    />

    <el-skeleton v-else-if="loading" :rows="10" animated />

    <article v-else-if="report" id="report-sheet" class="sheet">
      <header class="sheet__head">
        <div>
          <p class="sheet__brand">AD-CausalRisk</p>
          <h1 class="sheet__title">个体化风险评估报告 · 历史演示</h1>
          <p class="sheet__sub">
            评估编号 #{{ report.assessmentId }} · 任务 #{{ report.taskId }} ·
            生成于 {{ formatTime(report.createdAt) }}
          </p>
        </div>
        <div class="sheet__stamp">
          <StatusTag :type="report.agentResult?.riskLevel || 'UNAVAILABLE'" />
          <StatusTag :type="report.reviewStatus" :label="reviewLabel" />
        </div>
      </header>

      <section class="sheet__block">
        <h2 class="sheet__h2">受试者信息</h2>
        <dl class="kv">
          <div class="kv__item">
            <dt>档案编号</dt>
            <dd>{{ subject?.subjectCode || `#${report.subjectId}` }}</dd>
          </div>
          <div class="kv__item">
            <dt>别名</dt>
            <dd>{{ subject?.alias || '—' }}</dd>
          </div>
          <div class="kv__item">
            <dt>数据版本</dt>
            <dd>{{ report.agentResult?.dataVersion || subject?.dataVersion || '—' }}</dd>
          </div>
          <div class="kv__item">
            <dt>预测窗口</dt>
            <dd>{{ predictionWindow ?? '—' }} 个月</dd>
          </div>
        </dl>
      </section>

      <section class="sheet__block">
        <h2 class="sheet__h2">风险结论</h2>
        <div class="verdict">
          <div>
            <p class="verdict__label">演示排序分数（非发病概率）</p>
            <p class="verdict__value" :class="{ 'is-empty': riskScore === null }">
              {{ riskScore === null ? '不可用（数据不足）' : `${(riskScore * 100).toFixed(1)}%` }}
            </p>
            <p class="verdict__meta">
              模型 {{ report.agentResult?.modelVersion || '—' }} ·
              质控 {{ report.agentResult?.qualityStatus || '—' }}
            </p>
          </div>
          <div class="verdict__side">
            <StatusTag :type="report.agentResult?.riskLevel || 'UNAVAILABLE'" />
            <span class="verdict__hint">SYNTHETIC_DEMO · 不用于诊疗决策</span>
          </div>
        </div>
      </section>

      <section v-if="explanations.length" class="sheet__block">
        <h2 class="sheet__h2">关键解释</h2>
        <ul class="bullets">
          <li v-for="(item, index) in explanations" :key="index">
            <strong>{{ item.label || item.feature }}</strong>
            <span>{{ item.interpretation || item.message }}</span>
          </li>
        </ul>
      </section>

      <section v-if="report.agentResult?.graph" class="sheet__block sheet__block--graph">
        <h2 class="sheet__h2">条件关联图</h2>
        <CausalGraph :graph="report.agentResult.graph" :height="320" />
      </section>

      <section v-if="warnings.length || limitations.length" class="sheet__block">
        <h2 class="sheet__h2">提示与局限</h2>
        <ul class="bullets bullets--muted">
          <li v-for="(item, index) in warnings" :key="`w${index}`">{{ item }}</li>
          <li v-for="(item, index) in limitations" :key="`l${index}`">{{ item }}</li>
        </ul>
      </section>

      <footer class="sheet__foot">
        <p>
          本报告为历史规则演示，<strong>仅供软件演示，不构成诊断</strong>；
          连线表示条件性关联，不是病因证明。最终解释以医生复核意见为准。
        </p>
        <p class="sheet__foot-meta">
          复核状态：{{ reviewLabel }} ·
          runId {{ report.agentResult?.runId || '—' }} ·
          契约 {{ report.agentResult?.contractVersion || '—' }} /
          {{ report.agentResult?.workflowVersion || '—' }}
        </p>
      </footer>
    </article>

    <p class="hint">打印预览按当前角色排版，可另存为 PDF。下载报告可选择 PDF、HTML 或 JSON。</p>
    <PrintSheet :title="isDoctor ? '历史评估复核单' : '历史规则核查报告'"
      kind="SYNTHETIC_DEMO · 软件演示" :identity="subtitle"
      notice="合成数据演示。排序分数不代表发病概率，连线不证明病因，不可用于诊断或治疗决策。">
      <p v-if="!report || loading">报告尚不可用，请返回页面核对。</p>
      <template v-else>
        <h2>档案与评估</h2>
        <p>档案 {{ subject?.subjectCode || report.subjectId || '未提供' }} · 预测窗口 {{ predictionWindow == null ? '未提供' : predictionWindow + ' 个月' }}</p>
        <p class="print-lead">演示排序分数 {{ riskScore ?? '不可用' }} · {{ agent.riskLevel || 'UNAVAILABLE' }}</p>
        <p>评估生成于 {{ formatTime(report.createdAt) }} · 复核状态 {{ reviewLabel }} · 质控 {{ agent.qualityStatus || '未提供' }}</p>
        <h2>关键解释与限制</h2>
        <p v-for="(item, i) in explanations" :key="i"><b>{{ item.label || item.feature }}</b>　{{ item.interpretation || item.message }}</p>
        <p v-if="agent.missingModalities?.length">缺失模态 {{ agent.missingModalities.join('、') }}</p>
        <p v-for="(note, i) in [...warnings, ...limitations]" :key="'note' + i">{{ note }}</p>
        <p v-if="!explanations.length">暂无可用解释。</p>
        <template v-if="!isDoctor && agent.graph?.edges?.length">
          <h2>条件关联 · 历史图谱</h2>
          <table>
            <thead><tr><th>起点</th><th>终点</th><th>说明</th></tr></thead>
            <tbody><tr v-for="(edge, i) in agent.graph.edges" :key="i">
              <td>{{ edge.from }}</td><td>{{ edge.to }}</td><td>{{ edge.note || '—' }}</td>
            </tr></tbody>
          </table>
        </template>
        <h2>版本记录</h2>
        <p>数据 {{ agent.dataVersion || '—' }} · 模型 {{ agent.modelVersion || '—' }}</p>
        <p v-if="!isDoctor">运行 {{ agent.runId || '—' }} · 契约 {{ agent.contractVersion || '—' }} · 工作流 {{ agent.workflowVersion || '—' }}</p>
      </template>
    </PrintSheet>
  </div>
</template>

<script setup>
import { computed, watch, ref } from 'vue'
import { formatDateTime as formatTime } from '@/utils/datetime.js'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowDown, Download, Printer, Refresh, WarningFilled } from '@element-plus/icons-vue'
import PrintSheet from '@/components/common/PrintSheet.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import CausalGraph from '@/components/charts/CausalGraph.vue'
import { downloadReport, getReport } from '@/api/reports.js'
import { getAssessmentTaskInput } from '@/api/assessments.js'
import { getSubjectDetail } from '@/api/subjects.js'
import { useUserStore } from '@/stores/user.js'

const route = useRoute()
const userStore = useUserStore()

const report = ref(null)
const isDoctor = computed(() => userStore.primaryRole === 'DOCTOR')
const agent = computed(() => report.value?.agentResult || {})
const subject = ref(null)
/** 预测窗口来自任务输入快照（agentResult 本身不含该字段） */
const predictionWindow = ref(null)
const loading = ref(false)
const loadError = ref('')
const downloading = ref(false)

const subtitle = computed(() =>
  report.value
    ? `评估编号 #${report.value.assessmentId} · 任务 #${report.value.taskId}`
    : '按评估编号加载报告'
)

const riskScore = computed(() => {
  const value = report.value?.agentResult?.riskScore
  return Number.isFinite(value) && agent.value.status !== 'BLOCKED' && agent.value.riskLevel !== 'UNAVAILABLE' && agent.value.qualityStatus !== 'BLOCKED' ? value : null
})

const explanations = computed(() =>
  (report.value?.agentResult?.explanations || []).filter(
    (item) => item.interpretation || item.message
  )
)
const warnings = computed(() => report.value?.agentResult?.warnings || [])
const limitations = computed(() => report.value?.agentResult?.limitations || [])

const reviewLabel = computed(
  () =>
    ({
      PENDING: '待复核',
      ACKNOWLEDGED: '已确认',
      NEEDS_DATA: '要求补充数据',
      REJECTED: '已驳回'
    })[report.value?.reviewStatus] || '—'
)

let requestId = 0
async function load() {
  const sequence = ++requestId
  report.value = null
  subject.value = null
  loading.value = false
  const id = Number(route.params.assessmentId)
  if (!Number.isInteger(id) || id <= 0) {
    loadError.value = '评估编号无效，请从报告列表重新进入。'
    return
  }
  loading.value = true
  loadError.value = ''
  predictionWindow.value = null
  try {
    const data = await getReport(id)
    if (sequence !== requestId) return
    report.value = data
    if (data?.taskId) {
      try {
        const input = await getAssessmentTaskInput(data.taskId)
        if (sequence !== requestId) return
        predictionWindow.value = input?.request?.predictionWindowMonths ?? null
      } catch {
        if (sequence !== requestId) return
        predictionWindow.value = null
      }
    }
    if (data?.subjectId) {
      try {
        const detail = await getSubjectDetail(data.subjectId)
        if (sequence !== requestId) return
        subject.value = detail?.subject ?? null
      } catch {
        if (sequence !== requestId) return
        subject.value = null
      }
    }
  } catch (problem) {
    if (sequence !== requestId) return
    report.value = null
    subject.value = null
    predictionWindow.value = null
    loadError.value =
      problem?.errorCode === 'NETWORK_ERROR'
        ? '无法连接服务器，请确认后端已启动。'
        : problem?.code === 403
          ? '当前账号无权读取该评估的报告。'
          : problem?.message || `评估 #${id} 的报告载入失败，请稍后重试。`
  } finally {
    if (sequence === requestId) loading.value = false
  }
}


function print() {
  window.print()
}

async function exportReport(format) {
  if (!report.value || downloading.value) return
  const audience = userStore.primaryRole === 'DOCTOR' ? 'doctor' : 'research'
  downloading.value = true
  try {
    const filename = await downloadReport(report.value.assessmentId, { format, audience })
    ElMessage.success(`已开始下载 ${filename}`)
  } catch (problem) {
    ElMessage.error(problem?.message || '报告导出失败，请稍后重试')
  } finally {
    downloading.value = false
  }
}

watch(() => route.params.assessmentId, load, { immediate: true })
</script>

<style scoped>
.report-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.sheet {
  max-width: 900px;
  margin: 0 auto;
  padding: 36px 40px 28px;
  background: #fff;
  border: 1px solid var(--line);
  border-radius: var(--r-xl);
  box-shadow: var(--shadow-card);
}

.sheet__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 18px;
  border-bottom: 2px solid var(--brand-600);
}

.sheet__brand {
  margin: 0 0 4px;
  font-family: var(--font-display);
  font-size: 12px;
  letter-spacing: 2px;
  text-transform: uppercase;
  color: var(--brand-600);
}

.sheet__title {
  margin: 0;
  font-size: 26px;
  font-weight: 700;
  color: var(--ink);
}

.sheet__sub {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--muted);
}

.sheet__stamp {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 8px;
}

.sheet__block {
  margin-top: 22px;
}

.sheet__h2 {
  margin: 0 0 10px;
  font-size: 15px;
  font-weight: 700;
  color: var(--ink-700);
  padding-left: 10px;
  border-left: 3px solid var(--brand-600);
}

.kv {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 24px;
  margin: 0;
}

.kv__item {
  display: flex;
  gap: 10px;
  padding: 8px 12px;
  background: var(--bg-soft);
  border-radius: var(--r-sm);
}

.kv dt {
  font-size: 13px;
  color: var(--muted);
  min-width: 72px;
}

.kv dd {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink);
}

.verdict {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding: 18px 20px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: linear-gradient(120deg, #f2fbff 0%, #ffffff 100%);
}

.verdict__label {
  margin: 0;
  font-size: 12px;
  color: var(--muted);
}

.verdict__value {
  margin: 6px 0 4px;
  font-family: var(--font-display);
  font-size: 46px;
  line-height: 1.05;
  font-weight: 700;
  color: var(--brand-700);
  font-variant-numeric: tabular-nums;
}

.verdict__value.is-empty {
  font-size: 24px;
  color: var(--muted);
}

.verdict__meta {
  margin: 0;
  font-size: 12px;
  color: var(--soft);
}

.verdict__side {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 8px;
  text-align: right;
}

.verdict__hint {
  font-size: 12px;
  color: var(--muted);
}

.bullets {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.bullets li {
  font-size: 13px;
  line-height: 1.7;
  color: var(--ink-700);
}

.bullets strong {
  margin-right: 6px;
  color: var(--ink);
}

.bullets--muted li {
  color: var(--muted);
}

.sheet__foot {
  margin-top: 26px;
  padding-top: 14px;
  border-top: 1px dashed var(--line-strong);
}

.sheet__foot p {
  margin: 0 0 6px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--muted);
}

.sheet__foot-meta {
  color: var(--soft);
  font-family: var(--font-display);
}

.hint {
  max-width: 900px;
  margin: 0 auto;
  font-size: 12px;
  line-height: 1.7;
  color: var(--soft);
}

.sheet { width: 100%; min-width: 0; box-sizing: border-box; overflow-wrap: anywhere; }
@media (max-width: 680px) {
  .sheet { padding: 18px; }
  .sheet__head, .verdict { flex-direction: column; align-items: stretch; }
  .kv { grid-template-columns: minmax(0, 1fr); }
  .verdict__side { align-items: flex-start; }
}
</style>
