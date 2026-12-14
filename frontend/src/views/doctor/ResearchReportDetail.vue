<template>
  <div class="research-report">
    <PageHeader
      back
      :title="isDoctor ? '结果与依据' : '评估报告'"
      :subtitle="task ? `报告 #${task.taskId} · ${formatDateTime(task.createdAt)}` : ''"
      :terms="['source', 'dataVersion', 'review', 'cif']"
    >
      <template #extra>
        <el-button type="primary" :icon="Printer" :disabled="!task || loading" @click="printReport">
          打印 / 另存为 PDF
        </el-button>
        <el-dropdown :disabled="!task || exporting" trigger="click" @command="exportReport">
          <el-button :icon="Download" :disabled="!task">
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
        <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <PrintSheet :title="isDoctor ? '认知风险评估与复核报告' : '个体预测与模型验证报告'"
      :kind="isDoctor ? '医生复核 · 研究参考' : '研究核查 · 个体记录'"
      :identity="task ? '任务 #' + task.taskId + ' · ' + (task.subjectCode || '档案编号未提供') : ''"
      notice="仅供研究复核。未校准的累计发生概率不能作为临床风险或诊断依据。模型贡献不代表个体病因或干预效果。">
      <p v-if="!task || loading">报告尚不可用，请返回页面核对。</p>
      <template v-else>
        <h2>{{ isDoctor ? '评估依据' : '数据范围与快照' }}</h2>
        <p>{{ scopeLabel }} · 索引访视 {{ result.indexDate || '未提供' }} · 任务创建 {{ formatDateTime(task.createdAt) }}</p>
        <p>资料版本 {{ result.dataVersion || '未提供' }} · {{ inputSummary }}</p>
        <p v-if="!isDoctor">快照 {{ task.snapshotId ?? '—' }} · {{ result.sourceAuthenticityCertified === true ? '来源已核证' : '未提供来源核证' }}</p>
        <h2>评估结果 · {{ windowMonths }} 个月</h2>
        <template v-if="task.status === 'COMPLETED'">
          <p class="print-lead">阿尔茨海默病 {{ cif(prediction.adCif24m) }}　其他痴呆 {{ cif(prediction.otherDementiaCif24m) }}</p>
          <p>以上为模型估计的累计发生概率，未校准。缺失值以“—”表示。</p>
        </template>
        <p v-else><b>{{ statusTitle }}</b> · {{ task.status }}　{{ statusDescription }}</p>
        <p v-for="(item, i) in admissionIssues" :key="i">{{ featureLabel(item.feature) }} · {{ issueLabel(item.code) }}（{{ item.severity === 'BLOCK' ? '阻断' : '提示' }}）</p>
        <template v-if="task.status === 'COMPLETED'">
          <h2>复核记录</h2>
          <p>{{ reviewLabel }}　{{ task.reviewComment || '暂无复核意见' }}</p>
          <p v-if="task.reviewedAt">复核时间 {{ formatDateTime(task.reviewedAt) }}</p>
          <p v-if="isDoctor">{{ doctorNextStep }}</p>
          <h2>同次预测的解释</h2>
          <p v-if="!contributions.length">未提供可核对的分组贡献。</p>
          <template v-else>
            <p v-if="reference">参照为{{ reference.label }}，阿尔茨海默病 {{ cif(reference.ad) }}，其他痴呆 {{ cif(reference.other) }}。</p>
            <p v-else>缺少可核对的解释参照，无法确认比较基准。</p>
            <p>表 1　各分组对概率的贡献（概率单位，正值提高估计，负值降低估计）</p>
            <table>
              <thead><tr><th>分组</th><th>阿尔茨海默病</th><th>其他痴呆</th></tr></thead>
              <tbody><tr v-for="row in contributions" :key="row.id">
                <td>{{ featureLabel(row.group) }}</td><td>{{ signed(row.ad) }}</td><td>{{ signed(row.other) }}</td>
              </tr></tbody>
            </table>
            <p v-if="!isDoctor">方法 {{ explanation.method || '—' }} · 重构误差 {{ explanation.reconstructionMaxError ?? '—' }}</p>
            <p v-if="!isDoctor && reference">参照 SHA-256　{{ reference.sha256 }}</p>
          </template>
        </template>
        <h2>{{ isDoctor ? '模型信息' : '模型与运行追溯' }}</h2>
        <p>{{ model.family || '未提供模型' }} · {{ model.specification || '—' }} · {{ model.predictionPolicy || '—' }}</p>
        <template v-if="!isDoctor">
          <p>模型 SHA-256　{{ model.artifactSha256 || '—' }}</p>
          <p>运行标识 {{ task.runId || '—' }} · {{ indexMessage }}</p>
          <p>本页为单次任务记录，无法据此判断队列验证表现或图结构增益。</p>
        </template>
      </template>
    </PrintSheet>

    <el-skeleton v-if="loading" :rows="8" animated />

    <DataCard v-else-if="error" padding="lg">
      <EmptyState
        :icon="WarningFilled"
        title="报告加载失败"
        :description="error"
        action-text="重试"
        @action="load"
      />
    </DataCard>

    <template v-else-if="task">
      <DataCard padding="none" class="report-sheet" :class="{ 'report-sheet--doctor': isDoctor }">
        <div class="report-head">
          <div>
            <h2 class="report-title">{{ subjectText }}</h2>
            <p v-if="!isDoctor && task.status === 'COMPLETED'" class="report-review">
              复核状态：{{ reviewLabel }}
              <template v-if="task.reviewComment"> · {{ task.reviewComment }}</template>
            </p>
          </div>
          <StatusTag :type="task.status" />
          <el-button v-if="!isDoctor" type="primary" plain @click="goSubject">打开档案</el-button>
        </div>

        <div class="report-content">
          <div class="report-body" :class="{ 'report-body--doctor': isDoctor }">
            <section v-if="task.status === 'COMPLETED'" class="report-overview" aria-labelledby="report-result-title">
              <h3 id="report-result-title">评估结果</h3>
              <p v-if="isDoctor" class="report-window">{{ windowMonths }} 个月预测窗口</p>
              <div class="report-metrics">
                <div class="report-stat report-stat--lead">
                  <span>阿尔茨海默病累计发生概率</span>
                  <strong>{{ cif(prediction.adCif24m) }}</strong>
                </div>
                <div class="report-stat">
                  <span>其他痴呆累计发生概率</span>
                  <strong>{{ cif(prediction.otherDementiaCif24m) }}</strong>
                </div>
                <div v-if="!isDoctor" class="report-stat">
                  <span>预测窗口 · 数据范围</span>
                  <strong>{{ windowMonths }} 个月</strong>
                  <span>{{ scopeLabel }}</span>
                </div>
              </div>
              <p v-if="indexMessage" class="section-note" aria-live="polite">{{ indexMessage }}</p>
            </section>

            <section v-if="isDoctor" class="report-basis" aria-labelledby="report-basis-title">
              <h3 id="report-basis-title">评估依据</h3>
              <dl class="basis-list">
                <div><dt>索引访视</dt><dd>{{ result.indexDate || '未提供访视日期' }}</dd></div>
                <div><dt>资料范围</dt><dd>{{ scopeLabel }}</dd></div>
                <div><dt>资料完整性</dt><dd>{{ inputSummary }}</dd></div>
              </dl>
              <details class="report-evidence">
                <summary>查看来源与版本</summary>
                <dl class="basis-list">
                  <div><dt>资料版本</dt><dd>{{ result.dataVersion || '未返回' }}</dd></div>
                  <div><dt>来源核证</dt><dd>{{ result.sourceAuthenticityCertified === true ? '已核证' : '本次结果未提供来源核证' }}</dd></div>
                </dl>
              </details>
            </section>
          </div>

          <el-alert
            v-if="clinicalOnly && task.status === 'COMPLETED'"
            class="report-alert"
            type="warning"
            :closable="false"
            show-icon
            title="评估结果仅供研究参考"
            description="请结合已有访视资料进行研究复核。模型估计仅对应报告所列的资料和时间窗。"
          />

          <el-alert
            v-if="task.status !== 'COMPLETED'"
            class="report-alert"
            :type="task.status === 'BLOCKED' ? 'warning' : 'error'"
            :closable="false"
            show-icon
            :title="statusTitle"
            :description="isDoctor ? statusDescription : task.errorCode || statusDescription"
          />
          <p v-if="!isDoctor && task.status !== 'COMPLETED'" class="section-note">资料类型 · {{ scopeLabel }}</p>
          <el-table v-if="admissionIssues.length" :data="admissionIssues" size="small">
            <el-table-column label="资料">
              <template #default="{ row }">{{ featureLabel(row.feature) }}</template>
            </el-table-column>
            <el-table-column label="资料问题">
              <template #default="{ row }">{{ issueLabel(row.code) }}</template>
            </el-table-column>
            <el-table-column label="级别">
              <template #default="{ row }">{{ row.severity === 'BLOCK' ? '阻断' : '提示' }}</template>
            </el-table-column>
          </el-table>
          <ResearchAdmissionGuidance v-if="task.status === 'BLOCKED' && task.dataScope === CONTROLLED_RESEARCH"
            :issues="admissionIssues" />
        </div>

        <section v-if="isDoctor" class="report-review-footer" aria-labelledby="report-review-title">
          <div>
            <div class="report-review-heading">
              <h3 id="report-review-title">复核与处理</h3>
              <StatusTag v-if="task.status === 'COMPLETED' && task.reviewStatus"
                :type="task.reviewStatus" :label="reviewLabel" :tone="reviewTone" />
            </div>
            <p>{{ doctorNextStep }}</p>
            <p v-if="task.reviewComment" class="report-review-comment">复核意见：{{ task.reviewComment }}</p>
          </div>
          <div class="report-actions">
            <el-button plain @click="goSubject">打开档案</el-button>
            <el-button v-if="canArrangeFollowUp" @click="followUpOpen = true">安排复诊</el-button>
            <el-button v-if="task.status === 'COMPLETED' && task.reviewStatus === 'PENDING'"
              type="primary" @click="router.push({ path: '/reviews', query: { taskId: task.taskId, dataScope: task.dataScope || result.dataScope } })">
              去复核
            </el-button>
          </div>
        </section>
      </DataCard>

      <DoctorSupplementPanel
        v-if="isDoctor && (task.status === 'BLOCKED' || task.reviewStatus === 'NEEDS_DATA')"
        :task="task"
      />

      <PatientPublication v-if="canArrangeFollowUp && task.reviewStatus === 'CONFIRMED'" :task-id="task.taskId" :key="task.taskId" />

      <DataCard v-if="task.status === 'COMPLETED' && contributions.length" padding="lg">
        <details :open="resultExpanded" class="report-evidence" @toggle="resultExpanded = $event.currentTarget.open">
          <summary>结果解读<span v-if="isDoctor"> · 研究模型详情</span></summary>
          <template v-if="resultExpanded">
              <h3 class="section-title">本次预测的<TermHelp name="attribution" label="分组贡献" /></h3>
              <div class="report-reference">
                <template v-if="reference">
                  <p><strong>解释参照</strong> · {{ reference.label }}</p>
                  <p>{{ reference.months }} 个月参照累计发生概率：阿尔茨海默病 {{ cif(reference.ad) }}，其他痴呆 {{ cif(reference.other) }}。</p>
                  <p>各组贡献表示本次预测相对该参照的变化。</p>
                  <details>
                    <summary>查看参照标识</summary>
                    <code class="mono">{{ reference.sha256 }}</code>
                  </details>
                </template>
                <p v-else>本报告缺少可核对的解释参照。</p>
              </div>
              <ContributionBalance :key="task.taskId" :rows="contributions" :reference="reference" :prediction="prediction" />
              <details class="report-evidence">
                <summary>查看关系图和两种结局的原始贡献值</summary>
                <ResearchAttributionGraph :contributions="contributions" />
                <el-table :data="contributions" size="small">
                  <el-table-column label="因素" min-width="180">
                    <template #default="{ row }">{{ featureLabel(row.group) }}</template>
                  </el-table-column>
                  <el-table-column label="对阿尔茨海默病估计的影响" min-width="150">
                    <template #default="{ row }">{{ signed(row.ad) }}</template>
                  </el-table-column>
                  <el-table-column label="对其他痴呆估计的影响" min-width="150">
                    <template #default="{ row }">{{ signed(row.other) }}</template>
                  </el-table-column>
                </el-table>
              </details>
          </template>
        </details>
      </DataCard>

      <FollowUpDialog
        v-if="canArrangeFollowUp"
        v-model="followUpOpen"
        :subject-id="task.subjectId"
      />

      <DataCard padding="lg">
        <el-collapse v-model="technicalSections">
          <el-collapse-item title="模型与技术详情" name="technical">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="模型">
            {{ model.family || '—' }} / {{ model.specification || '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="预测策略">
            {{ model.predictionPolicy || '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="runId" :span="2">
            <span class="mono">{{ task.runId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="artifact SHA-256" :span="2">
            <span class="mono">{{ shortHash(model.artifactSha256) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ formatDateTime(task.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="更新时间">
            {{ formatDateTime(task.updatedAt) }}
          </el-descriptions-item>
          </el-descriptions>
          <p v-if="contributions.length" class="section-note">
          方法：{{ explanation.method || '—' }}；重构误差 {{ explanation.reconstructionMaxError ?? '—' }}。
          缺失值影响已解释：{{ explanation.missingnessEffectsExplained === true ? '是' : '否' }}。
          </p>
          </el-collapse-item>
          <el-collapse-item title="查看完整结构化结果" name="json">
            <pre class="json">{{ pretty }}</pre>
          </el-collapse-item>
        </el-collapse>
      </DataCard>
    </template>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowDown, Download, Printer, Refresh, WarningFilled } from '@element-plus/icons-vue'
import PrintSheet from '@/components/common/PrintSheet.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import TermHelp from '@/components/common/TermHelp.vue'
import DataCard from '@/components/common/DataCard.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { downloadResearchReport, getResearchReportTask, getValidationIndexStatus } from '@/api/research.js'
import { saveBlob } from '@/utils/attachments.js'
import { getSubjectCapabilities } from '@/api/subjects.js'
import ContributionBalance from '@/components/assessment/ContributionBalance.vue'
import ResearchAttributionGraph from '@/components/assessment/ResearchAttributionGraph.vue'
import ResearchAdmissionGuidance from '@/components/assessment/ResearchAdmissionGuidance.vue'
import FollowUpDialog from '@/components/followup/FollowUpDialog.vue'
import DoctorSupplementPanel from '@/components/assessment/DoctorSupplementPanel.vue'
import PatientPublication from '@/components/assessment/PatientPublication.vue'
import {
  CONTROLLED_RESEARCH, modelContributions, modelExplanationReference,
  researchFeatureLabel as featureLabel, researchIssueLabel as issueLabel,
  researchScopeLabel, signedContribution as signed
} from '@/utils/researchResults.js'
import { formatDateTime } from '@/utils/datetime.js'
import { useUserStore } from '@/stores/user.js'

const route = useRoute()
const router = useRouter()
const isDoctor = useUserStore().primaryRole === 'DOCTOR'
const technicalSections = ref([])
const resultExpanded = ref(!isDoctor)
const followUpOpen = ref(false)
const canArrangeFollowUp = ref(false)
const task = ref(null)
const indexStatus = ref(null)
const indexMessages = {
  INDEXED: '预测已建立验证索引。病例进入队列仍需满足纳入和授权条件。',
  PENDING: '验证索引待补齐，系统会用已保存的结果重试。',
  REVIEW_REQUIRED: '验证索引需要核对保存的结果、快照或索引记录。',
  UNAVAILABLE: '暂时无法核对验证索引。'
}
const indexMessage = computed(() => indexMessages[indexStatus.value])
const loading = ref(true)
const error = ref('')
const exporting = ref(false)
let requestId = 0

const result = computed(() => task.value?.result || {})
const admissionIssues = computed(() => task.value?.status === 'BLOCKED' ? result.value.admission?.issues || [] : [])
const missingInputs = computed(() => Object.entries(result.value.admission?.missingFeatureCounts || {})
  .filter(([, count]) => count > 0).map(([key]) => featureLabel(key)))
const inputSummary = computed(() => {
  if (task.value?.status === 'BLOCKED') return '资料核验未通过'
  if (missingInputs.value.length) return `需核对 ${missingInputs.value.join('、')}`
  return result.value.admission ? '本次快照未报告缺项' : '暂无核验回执'
})
const model = computed(() => result.value.model || {})
const prediction = computed(() => result.value.prediction || {})
const clinicalOnly = computed(
  () => result.value.clinicalUse === false || result.value.admission?.clinicalUse === false
)
const explanation = computed(() => result.value.explanation || {})
const windowMonths = computed(() => result.value.predictionWindowMonths ?? 24)
const scopeLabel = computed(() => researchScopeLabel(task.value?.dataScope || result.value.dataScope))
const subjectText = computed(() => {
  return [task.value?.subjectAlias, task.value?.subjectCode].filter(Boolean).join(' · ') || '评估结果'
})
const reviewLabel = computed(
  () =>
    ({
      PENDING: '待复核',
      CONFIRMED: '已确认',
      NEEDS_DATA: '需补充数据',
      REJECTED: '已驳回'
    })[task.value?.reviewStatus] || '—'
)

const reviewTone = computed(
  () => ({ PENDING: 'info', CONFIRMED: 'success', NEEDS_DATA: 'warning', REJECTED: 'danger' })[task.value?.reviewStatus] || 'neutral'
)

const doctorNextStep = computed(() => {
  if (task.value?.status === 'BLOCKED') {
    return '请研究员核对本次资料问题与原始来源。'
  }
  if (task.value?.status !== 'COMPLETED') {
    return '请研究员核对评估任务状态。'
  }
  return ({
    PENDING: '核对患者档案和本次评估依据，随后记录复核意见。',
    NEEDS_DATA: '按已记录的复核意见，与研究员确认需要补充的资料。',
    CONFIRMED: canArrangeFollowUp.value ? '复核已记录。可发布患者说明或安排复诊。' : '复核已记录。',
    REJECTED: '请查看已记录的复核意见。'
  })[task.value.reviewStatus] || '请查看患者档案。'
})

function printReport() {
  if (task.value && !loading.value) window.print()
}

async function exportReport(format) {
  if (!task.value || exporting.value) return
  exporting.value = true
  try {
    const { blob, filename } = await downloadResearchReport(task.value.taskId, format)
    saveBlob(blob, filename)
    ElMessage.success('报告已导出')
  } catch (problem) {
    ElMessage.error(problem?.message || '报告导出失败，请稍后重试')
  } finally {
    exporting.value = false
  }
}

const statusTitle = computed(() => {
  return {
    BLOCKED: '资料核验未通过，本次未运行模型预测',
    FAILED: '研究宿主返回失败',
    OUTCOME_UNKNOWN: '研究宿主结果未知'
  }[task.value?.status] || '结果不可用'
})
const statusDescription = computed(() => {
  return {
    BLOCKED: '下表列出本次核验发现的问题。',
    FAILED: isDoctor ? '请研究员核对失败原因。' : '请查看任务错误码，修正后重试。',
    OUTCOME_UNKNOWN: isDoctor ? '请研究员查看原任务是否已经返回结果。' : '宿主超时或连接中断，请先查询原任务，再按原快照重试。'
  }[task.value?.status] || ''
})

const contributions = computed(() => modelContributions(task.value))
const reference = computed(() => modelExplanationReference(result.value))

const pretty = computed(() => JSON.stringify(result.value, null, 2))

function cif(value) {
  return typeof value === 'number' && Number.isFinite(value)
    ? `${(value * 100).toFixed(2)}%`
    : '—'
}

function shortHash(value) {
  return typeof value === 'string' && value.length > 16
    ? `${value.slice(0, 12)}…${value.slice(-8)}`
    : value || '—'
}

function goSubject() {
  const subjectId = task.value?.subjectId
  if (subjectId) {
    router.push({ path: '/subjects', query: {
      subjectId: String(subjectId),
      section: isDoctor ? 'research' : undefined,
      dataScope: isDoctor ? undefined : task.value.dataScope || result.value.dataScope
    } })
  }
}

async function load() {
  const sequence = ++requestId
  const taskId = Number(route.params.taskId)
  followUpOpen.value = false
  canArrangeFollowUp.value = false
  resultExpanded.value = !isDoctor
  task.value = null
  indexStatus.value = null
  if (!Number.isInteger(taskId) || taskId <= 0) {
    error.value = '研究任务 ID 无效'
    loading.value = false
    return
  }
  loading.value = true
  error.value = ''
  try {
    const response = await getResearchReportTask(taskId)
    if (sequence !== requestId) return
    task.value = response
    if (response?.status === 'COMPLETED') {
      getValidationIndexStatus(taskId)
        .then(receipt => {
          if (sequence === requestId) indexStatus.value = receipt?.status
        })
        .catch(() => {
          if (sequence === requestId) indexStatus.value = 'UNAVAILABLE'
        })
    }
    if (isDoctor && response?.subjectId) {
      const capabilities = await getSubjectCapabilities(response.subjectId).catch(() => null)
      if (sequence === requestId) canArrangeFollowUp.value = capabilities?.writeClinical === true
    }
  } catch (problem) {
    if (sequence === requestId) error.value = problem?.message || '该研究结果不存在或当前账号无权查看'
  } finally {
    if (sequence === requestId) loading.value = false
  }
}

watch(() => route.params.taskId, load, { immediate: true })
</script>

<style scoped>
.research-report {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.report-sheet {
  --report-inset: clamp(16px, 3vw, 30px);
  box-shadow: var(--shadow-card);
}

.report-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 16px;
  padding: 17px var(--report-inset);
  border-bottom: 1px solid var(--line);
}

.report-head > div {
  flex: 1 1 180px;
  min-width: 0;
}

.report-title {
  margin: 0;
  font-size: clamp(1.15rem, 2vw, 1.4rem);
  line-height: 1.35;
  overflow-wrap: anywhere;
}

.report-review {
  margin: 4px 0 0;
  color: var(--ink-700);
  font-size: .85rem;
  overflow-wrap: anywhere;
}

.report-content { padding: 0 var(--report-inset) 18px; }
.report-body { display: grid; min-width: 0; }
.report-body--doctor { grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr); }

.report-overview,
.report-basis { min-width: 0; padding-block: 17px 6px; }

.report-overview h3,
.report-basis h3,
.report-review-heading h3 { margin: 0; font-size: 1.03rem; }

.report-window {
  margin: 4px 0 0;
  color: var(--ink-700);
  font-size: .85rem;
}

.report-metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 150px), 1fr));
  gap: 10px 18px;
  margin-top: 13px;
}

.report-sheet--doctor .report-metrics { grid-template-columns: minmax(0, 1fr); }

.report-stat {
  min-width: 0;
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px 12px;
  padding: 10px 0;
  border-top: 1px solid var(--line);
}

.report-stat span { color: var(--ink-700); font-size: .85rem; }
.report-stat strong {
  font-family: var(--font-display);
  font-size: 1.28rem;
  font-variant-numeric: tabular-nums;
  line-height: 1.16;
  overflow-wrap: anywhere;
}

.report-sheet--doctor .report-stat--lead {
  display: grid;
  align-content: center;
  gap: 6px;
  min-height: 112px;
  padding: 13px 16px;
  border: 0;
  border-left: 3px solid var(--brand-600);
  border-radius: 0 6px 6px 0;
  background: var(--brand-50);
}

.report-sheet--doctor .report-stat--lead strong {
  color: var(--brand-700);
  font-size: clamp(2.2rem, 4vw, 3.3rem);
  letter-spacing: -.035em;
}

.report-sheet--doctor .report-basis:not(:first-child) {
  margin-left: clamp(15px, 3vw, 28px);
  padding-left: clamp(15px, 3vw, 28px);
  border-left: 1px solid var(--line);
}

.basis-list {
  display: grid;
  gap: 0;
  margin: 7px 0;
}

.basis-list div {
  display: grid;
  grid-template-columns: minmax(75px, .62fr) minmax(0, 1fr);
  gap: 6px 12px;
  padding: 9px 0;
  border-bottom: 1px solid var(--line);
}

.basis-list dt { color: var(--ink-700); font-size: .84rem; }
.basis-list dd {
  margin: 0;
  color: var(--ink);
  font-size: .87rem;
  overflow-wrap: anywhere;
  font-variant-numeric: tabular-nums;
}

.report-evidence summary {
  width: fit-content;
  padding: 7px 0;
  color: var(--brand-700);
  font-weight: 650;
  cursor: pointer;
}

.report-evidence summary:focus-visible {
  outline: 2px solid var(--brand-700);
  outline-offset: 3px;
}

.report-review-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 20px;
  padding: 14px var(--report-inset);
  border-top: 1px solid var(--line);
  background: var(--bg-soft);
}

.report-review-footer > div:first-child { flex: 1 1 280px; min-width: 0; }
.report-review-heading { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; }
.report-review-footer p { margin: 6px 0 0; color: var(--ink-700); font-size: .84rem; }
.report-review-comment { overflow-wrap: anywhere; }
.report-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.report-actions .el-button { margin: 0; }

.report-alert {
  margin-top: 16px;
}

.section-title {
  margin: 0 0 14px;
  font-size: 16px;
}

.section-note {
  margin: 12px 0 0;
  color: var(--ad-muted);
  font-size: 12px;
  line-height: 1.7;
}

.mono {
  font-family: var(--ad-font-mono, ui-monospace, SFMono-Regular, Menlo, monospace);
  font-size: 12px;
  word-break: break-all;
}

.report-reference {
  margin-bottom: 16px;
  padding: 12px;
  border-radius: 10px;
  background: var(--bg-soft);
}

.report-reference p { margin: 0 0 6px; }
.report-reference p:last-child { margin-bottom: 0; }

.json {
  max-height: 420px;
  margin: 0;
  overflow: auto;
  padding: 12px;
  border-radius: 10px;
  background: var(--ad-surface-muted);
  font-size: 12px;
  line-height: 1.6;
}

@media (max-width: 740px) {
  .report-body--doctor { grid-template-columns: minmax(0, 1fr); }
  .report-sheet--doctor .report-basis:not(:first-child) {
    margin-left: 0;
    padding-left: 0;
    border-left: 0;
    border-top: 1px solid var(--line);
  }
}
</style>
