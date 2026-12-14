<template>
  <div class="research-page">
    <PageHeader
      back
      title="模型验证与更新"
      :subtitle="activeTab === 'validation' ? '查看获授权病例的预测、随访结局与模型版本。' : ''"
      :terms="['controlled', 'frozen', 'admission', 'source']"
    >
      <template #extra>
        <el-button v-if="canRegister && activeTab === 'table' && selectedTestSubject" :icon="Plus"
          @click="openRegister">手动登记测试快照</el-button>
        <el-button v-if="activeTab === 'catalog' || (activeTab === 'table' && validSubjectId)" :icon="Refresh"
          :loading="loading || refreshingBatch" @click="refreshAll">刷新</el-button>
      </template>
    </PageHeader>

    <el-tabs v-model="activeTab" class="tabs">
      <el-tab-pane label="获授权病例" name="validation" lazy>
        <div class="stack">
          <ValidationCohort :print-active="activeTab === 'validation'" />
          <details class="evidence-details">
            <summary>正式外部验证与版本复评条件</summary>
            <ol class="validation-list">
              <li><strong>独立队列与权限</strong><p>固定目标人群、测量和结局定义，核对队列独立性与使用权限。</p></li>
              <li><strong>验证方案</strong><p>事先确定随访窗口、删失处理与评价指标，在同一批对象上对比版本。</p></li>
              <li><strong>策略与版本复评</strong><p>取得实际邀约和结局证据后再评价随访策略。候选模型复评通过后，由发布流程处理。</p></li>
            </ol>
          </details>
        </div>
      </el-tab-pane>
      <el-tab-pane label="研究工具" name="tools" lazy>
        <DataCard title="从资料导入到报告" subtitle="这里处理另行登记的受控研究资料和测试样例。">
          <ol class="tool-links">
            <li>
              <RouterLink :to="{ name: 'EvidenceReplay' }">核对影像可用时间</RouterLink>
              <span>比较两份人工样例、查看删边差值，按需与研究服务核对。</span>
            </li>
            <li>
              <RouterLink :to="{ name: 'ImportCenter' }">导入测试资料</RouterLink>
              <span>上传测试 CSV，查看预检和导入错误。</span>
            </li>
            <li>
              <RouterLink :to="{ name: 'PatientList' }">研究档案</RouterLink>
              <span>查找研究受试者，核对访视、来源及历史评估。</span>
            </li>
            <li>
              <RouterLink :to="{ name: 'QcList' }">数据质控</RouterLink>
              <span>核对可用资料及需要补证的项目。</span>
            </li>
            <li>
              <RouterLink :to="{ name: 'ResearchEvidence', query: { tab: 'table' } }">冻结快照与评估</RouterLink>
              <span>选择已登记的快照，核对时点图谱或提交表格评估。</span>
            </li>
            <li>
              <RouterLink :to="{ name: 'TaskList' }">评估任务</RouterLink>
              <span>查看执行状态和阻断原因。</span>
            </li>
            <li>
              <RouterLink :to="{ name: 'ReportList' }">评估报告</RouterLink>
              <span>打开对应报告查看结果及贡献图。</span>
            </li>
          </ol>
        </DataCard>
      </el-tab-pane>
      <el-tab-pane label="证据与模型版本" name="catalog" lazy>
        <EmptyState
          v-if="error"
          :icon="WarningFilled"
          title="研究证据加载失败"
          :description="error"
          action-text="重试"
          @action="load"
        />

        <el-skeleton v-else-if="loading && !catalog" :rows="5" animated />

        <template v-else-if="catalog">
          <DataCard title="研究证据与使用状态" padding="md">
            <div class="evidence-grid">
              <div class="evidence-item">
                <div class="evidence-heading">
                  <h3>时点图谱</h3>
                  <span class="evidence-status evidence-status--available">可核验</span>
                </div>
                <p>按冻结快照查看节点来源、可用时间、质控和候选边。计算成功和阻断均有人工样例。</p>
                <RouterLink class="evidence-action" :to="{ name: 'ResearchEvidence', query: { tab: 'table' } }">
                  查看冻结快照
                </RouterLink>
              </div>
              <div class="evidence-item">
                <div class="evidence-heading">
                  <h3>真实记录预测</h3>
                  <span class="evidence-status" :class="{ 'evidence-status--waiting': predictionNeedsEvidence }">
                    {{ predictionNeedsEvidence ? '待补证' : '查看准入说明' }}
                  </span>
                </div>
                <p v-if="predictionNeedsEvidence">当前个体证据不足。需要核实量表完成、独立质控及首次可用时间。</p>
                <p v-else>适用范围和模型输入要求见准入报告。</p>
                <button v-if="evidenceReports.has('admission')" type="button" class="evidence-action"
                  @click="openReport(evidenceReports.get('admission'))">查看预测准入</button>
              </div>
              <div class="evidence-item">
                <div class="evidence-heading">
                  <h3>批次监测</h3>
                  <span class="evidence-status" :class="{ 'evidence-status--waiting': monitoringNeedsBatches }">
                    {{ monitoringNeedsBatches ? '待双批数据' : '查看监测说明' }}
                  </span>
                </div>
                <p v-if="monitoringNeedsBatches">漂移与校准计算已实现。需先确认合格的参考批次和待评批次。</p>
                <p v-else>批次要求和指标适用范围见监测报告。</p>
                <RouterLink v-if="canMonitor" class="evidence-action" :to="{ name: 'ResearchEvidence', query: { tab: 'monitoring' } }">
                  打开人工监测
                </RouterLink>
                <button v-if="evidenceReports.has('lifecycle-monitor')" type="button" class="evidence-action"
                  @click="openReport(evidenceReports.get('lifecycle-monitor'))">查看监测要求</button>
              </div>
            </div>

            <div class="evidence-boundary">
              <p>已有固定比较尚未确立先验图的预测增益。当前首发 MCI 模型仍缺独立外部验证。</p>
              <button v-if="evidenceReports.has('nacc-current-model-admission')" type="button" class="evidence-action"
                @click="openReport(evidenceReports.get('nacc-current-model-admission'))">查看 NACC 验证缺项</button>
            </div>
            <details class="evidence-details">
              <summary>查看证据版本与研究限制</summary>
              <dl>
                <div><dt>证据版本</dt><dd>{{ catalog.evidenceVersion || '未报告' }}</dd></div>
              </dl>
              <ul v-if="(catalog.limitations || []).length" class="note__list">
                <li v-for="item in catalog.limitations" :key="item">{{ item }}</li>
              </ul>
            </details>
          </DataCard>

          <ExperimentConfigDownloads :packages="catalog.experimentConfigs" />

          <DataCard title="封存报告" padding="none">
            <el-empty v-if="!(catalog.reports || []).length" description="没有登记的研究报告" />
            <el-table v-else :data="catalog.reports" class="table" row-key="key" @row-click="openReport">
              <el-table-column prop="title" label="标题" min-width="260" show-overflow-tooltip />
              <el-table-column prop="source" label="来源" min-width="240" show-overflow-tooltip />
              <el-table-column prop="sha256" label="SHA-256" min-width="180" show-overflow-tooltip />
              <el-table-column label="操作" width="110" fixed="right">
                <template #default="{ row }">
                  <el-button text type="primary" @click.stop="openReport(row)">查看</el-button>
                </template>
              </el-table-column>
            </el-table>
          </DataCard>

        </template>
      </el-tab-pane>

      <el-tab-pane v-if="canMonitor" label="批次监测" name="monitoring" lazy>
        <ResearchMonitoringPanel v-if="activeTab === 'monitoring'" />
      </el-tab-pane>

      <el-tab-pane label="冻结快照与评估" name="table" lazy>
        <div v-if="activeTab === 'table'" class="stack">
          <DataCard
            title="选择受试者"
            subtitle="快照按受试者授权查询；先选受试者，再选该受试者下已登记的冻结快照。"
          >
            <template #header-extra>
              <ResearchScopeSelect :model-value="subjectScope" @update:model-value="changeSubjectScope" />
            </template>
            <el-form label-width="110px" @submit.prevent>
              <el-form-item label="受试者" required>
                <el-select
                  v-model="tableSubjectId"
                  class="field subject-select"
                  filterable
                  remote
                  clearable
                  reserve-keyword
                  :remote-method="searchSubjects"
                  :loading="subjectLoading"
                  placeholder="输入档案编号或别名搜索"
                  :no-data-text="subjectSearchError ? '搜索失败，请重试' : '当前范围没有匹配的受试者'"
                >
                  <el-option
                    v-for="subject in subjectOptions"
                    :key="subject.id"
                    :label="subject.subjectCode"
                    :value="subject.id"
                  >
                    <span class="subject-option__code">{{ subject.subjectCode }}</span>
                    <span class="subject-option__alias">{{ subject.alias || '未命名' }}</span>
                  </el-option>
                </el-select>
              </el-form-item>
            </el-form>
            <div v-if="subjectSearchError" class="table-hint" role="alert">
              {{ subjectSearchError }}
              <el-button link type="primary" @click="searchSubjects(previousSubjectQuery)">重试搜索</el-button>
            </div>
            <p class="table-hint">
              {{ subjectScope === CONSTRUCTED_VALIDATION ? '测试档案可手动登记快照，也可从数据质控生成。'
                : '受控资料使用已授权的冻结快照。要练习登记和评估，请切换到测试样例。' }}
            </p>
          </DataCard>

          <ResearchBatchAssessment v-if="validSubjectId" ref="batchRef" :subject-id="tableSubjectId"
            @open-graph="snapshotId => graphSource = { subjectId: tableSubjectId, snapshotId }" />
          <EmptyState
            v-else
            title="先选择受试者"
            description="可按档案编号或别名搜索；选中后会加载该受试者下当前账号获准评估的冻结快照，可多选后批量评估。"
          />
          <DataCard title="时点图谱测试样例">
            <el-button @click="graphSource = { example: 'before-index' }">索引前可用</el-button>
            <el-button @click="graphSource = { example: 'unknown-availability' }">可用时间未知</el-button>
            <el-button type="primary" plain @click="router.push({ name: 'EvidenceReplay' })">个案证据回放</el-button>
          </DataCard>
        </div>
      </el-tab-pane>
    </el-tabs>
    <ResearchTimepointGraph :source="graphSource" @close="graphSource = null" />

    <el-drawer
      v-model="drawerOpen"
      :title="activeReport?.title || '研究说明'"
      direction="rtl"
      size="760px"
      destroy-on-close
      :close-on-press-escape="true"
    >
      <el-skeleton v-if="reportLoading" :rows="8" animated />
      <template v-else-if="activeReport">
        <p class="meta">
          来源 {{ activeReport.source || '—' }} · SHA-256 {{ activeReport.sha256 || '—' }}
        </p>
        <div class="markdown-body" v-html="renderedMarkdown"></div>
      </template>
    </el-drawer>

    <el-dialog
      v-model="registerOpen"
      title="手动登记测试快照"
      width="min(100%, 760px)"
      destroy-on-close
      :close-on-click-modal="false"
    >
      <el-form label-width="110px" @submit.prevent>
        <el-form-item label="受试者">
          <strong>{{ registerSubjectCode }}</strong>
        </el-form-item>
        <el-form-item label="索引日期" required>
          <el-date-picker
            v-model="registerIndexDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="YYYY-MM-DD"
            class="field"
          />
        </el-form-item>
        <el-form-item label="七变量数据（可留空）">
          <div class="feature-grid">
            <div v-for="field in featureFields" :key="field.key" class="feature-field">
              <span class="feature-field__label">{{ field.label }}</span>
              <el-input-number
                v-model="registerFeatures[field.key]"
                class="feature-field__input"
                :min="field.min"
                :max="field.max"
                :step="field.step"
                :precision="field.precision"
                :controls="false"
              />
              <span class="feature-field__unit">{{ field.unit }}</span>
            </div>
          </div>
          <p class="register-hint">
            未采集的字段可留空。缺少模型所需资料时，评估会返回阻断原因。
          </p>
        </el-form-item>
        <el-alert type="info" :closable="false" show-icon class="register-note">
          登记后系统会自动将快照同步至 Python 研究宿主。若同步失败，请在列表中点击重试。
        </el-alert>
        <p v-if="registerError" class="register-error" role="alert">{{ registerError }}</p>
      </el-form>
      <template #footer>
        <el-button @click="registerOpen = false">取消</el-button>
        <el-button type="primary" :loading="registering" @click="submitRegister">登记</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import ValidationCohort from '@/components/assessment/ValidationCohort.vue'
import ExperimentConfigDownloads from '@/components/assessment/ExperimentConfigDownloads.vue'
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Plus, Refresh, WarningFilled } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import DataCard from '@/components/common/DataCard.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import ResearchBatchAssessment from '@/components/assessment/ResearchBatchAssessment.vue'
import ResearchTimepointGraph from '@/components/assessment/ResearchTimepointGraph.vue'
import ResearchScopeSelect from '@/components/assessment/ResearchScopeSelect.vue'
import ResearchMonitoringPanel from '@/components/assessment/ResearchMonitoringPanel.vue'
import {
  getResearchEvidence,
  getResearchReport,
  registerResearchSnapshot
} from '@/api/research.js'
import { getSubjectDetail, listSubjects } from '@/api/subjects.js'
import { useUserStore } from '@/stores/user.js'
import { renderMarkdown } from '@/utils/markdown.js'
import { CONTROLLED_RESEARCH, CONSTRUCTED_VALIDATION, subjectResearchScope } from '@/utils/researchResults.js'
import { useEscapeToClose } from '@/composables/useEscapeToClose.js'

const catalog = ref(null)
const loading = ref(false)
const error = ref('')

const drawerOpen = ref(false)
const reportLoading = ref(false)
const activeReport = ref(null)

// ---- 研究表格评估 ----
const userStore = useUserStore()
const canMonitor = computed(() => userStore.hasRole('RESEARCHER') && !userStore.hasRole('PATIENT'))
const route = useRoute()
const router = useRouter()
const routedSubjectId = computed(() => {
  const id = Number(route.query.subjectId)
  return Number.isSafeInteger(id) && id > 0 ? id : null
})
const graphSource = ref(null)
const activeTab = computed({
  get: () => {
    if (routedSubjectId.value) return 'table'
    if (route.query.tab === 'monitoring' && canMonitor.value) return 'monitoring'
    return ['tools', 'catalog', 'table'].includes(route.query.tab) ? route.query.tab : 'validation'
  },
  set: tab => router.push({ name: 'ResearchEvidence', query: tab === 'validation' ? {} : { tab } })
})
const tableSubjectId = ref(null)
watch([tableSubjectId, activeTab], () => { graphSource.value = null })
const subjectOptions = ref([])
const subjectLoading = ref(false)
const subjectScope = ref(CONTROLLED_RESEARCH)
const subjectSearchError = ref('')
const previousSubjectQuery = ref('')
const refreshingBatch = ref(false)
const batchRef = ref(null)
let subjectSearchTimer = null

const canRegister = computed(() => userStore.hasRole(['ADMIN', 'RESEARCHER']))

const registerOpen = ref(false)
const registerSubjectId = ref(null)
const registerSubjectCode = ref('')
const registerIndexDate = ref('')
const registerError = ref('')
const registering = ref(false)

const featureFields = [
  { key: 'age_years', label: '年龄', unit: '岁', min: 18, max: 120, step: 1, precision: 0 },
  { key: 'education_years', label: '受教育年限', unit: '年', min: 0, max: 40, step: 1, precision: 0 },
  { key: 'mmse', label: 'MMSE', unit: '分', min: 0, max: 30, step: 1, precision: 0 },
  { key: 'cdr_sb', label: 'CDR-SB', unit: '分', min: 0, max: 18, step: 0.5, precision: 1 },
  { key: 'cdr_global', label: 'CDR 全局', unit: '分', min: 0, max: 3, step: 0.5, precision: 1 },
  { key: 'adas__total13', label: 'ADAS-Cog13', unit: '分', min: 0, max: 85, step: 1, precision: 0 },
  { key: 'faq__faqtotal', label: 'FAQ 总分', unit: '分', min: 0, max: 30, step: 1, precision: 0 }
]

const registerFeatures = reactive(Object.fromEntries(featureFields.map((field) => [field.key, null])))

function resetRegisterFeatures() {
  for (const field of featureFields) {
    registerFeatures[field.key] = null
  }
}

watch(registerSubjectId, (next, previous) => {
  if (previous !== null && next !== previous) {
    resetRegisterFeatures()
    registerError.value = ''
  }
})

const validSubjectId = computed(() => {
  const value = Number(tableSubjectId.value)
  return Number.isInteger(value) && value > 0
})
const selectedTestSubject = computed(() => {
  if (subjectScope.value !== CONSTRUCTED_VALIDATION) return null
  return subjectOptions.value.find(item => Number(item.id) === Number(tableSubjectId.value)
    && item.subjectCode?.startsWith('DEMO-')) ?? null
})

let subjectSearchSeq = 0

function addSubjectOption(subject) {
  if (!subject?.id) return
  if (subjectOptions.value.some((item) => item.id === subject.id)) return
  subjectOptions.value = [subject, ...subjectOptions.value].slice(0, 30)
}

async function runSubjectSearch(query) {
  const seq = ++subjectSearchSeq
  subjectSearchError.value = ''
  subjectLoading.value = true
  try {
    const page = await listSubjects({ page: 1, pageSize: 20, keyword: query, dataScope: subjectScope.value })
    if (seq !== subjectSearchSeq) return
    const selectedSubject = subjectOptions.value.find(item => Number(item.id) === Number(tableSubjectId.value))
    subjectOptions.value = Array.isArray(page?.items) ? page.items : []
    addSubjectOption(selectedSubject)
  } catch (problem) {
    if (seq === subjectSearchSeq) subjectSearchError.value = problem?.message || '无法读取授权档案。'
  } finally {
    if (seq === subjectSearchSeq) subjectLoading.value = false
  }
}

function searchSubjects(query) {
  clearTimeout(subjectSearchTimer)
  subjectSearchSeq++
  previousSubjectQuery.value = String(query || '').trim()
  subjectSearchTimer = setTimeout(() => runSubjectSearch(previousSubjectQuery.value), 250)
}

function changeSubjectScope(scope) {
  if (scope === subjectScope.value) return
  subjectScope.value = scope
  tableSubjectId.value = null
  subjectOptions.value = []
  if (routedSubjectId.value) router.replace({ name: 'ResearchEvidence', query: { tab: 'table' } })
  searchSubjects('')
}

async function loadSubjectOption(subjectId) {
  try {
    const detail = await getSubjectDetail(subjectId)
    if (Number(tableSubjectId.value) !== Number(subjectId)) return
    const subject = detail?.subject ?? detail
    if (Number(subject?.id) !== Number(subjectId)) return
    const scope = subjectResearchScope(subject)
    if (scope !== subjectScope.value) {
      subjectScope.value = scope
      subjectOptions.value = []
      searchSubjects('')
    }
    addSubjectOption(subject)
  } catch {
    // Keep the raw id; the batch panel will report authorization problems.
  }
}

async function refreshAll() {
  if (activeTab.value === 'catalog') return load()
  refreshingBatch.value = true
  try {
    await batchRef.value?.reload()
  } finally {
    refreshingBatch.value = false
  }
}

function openRegister() {
  const subject = selectedTestSubject.value
  if (!subject) return
  registerError.value = ''
  resetRegisterFeatures()
  registerSubjectId.value = Number(subject.id)
  registerSubjectCode.value = subject.subjectCode
  registerOpen.value = true
  registerIndexDate.value = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
}

async function submitRegister() {
  registerError.value = ''
  if (!registerSubjectId.value) {
    registerError.value = '请先在页面选择测试受试者'
    return
  }
  if (!registerIndexDate.value) {
    registerError.value = '请选择索引日期'
    return
  }
  const missing = featureFields.filter((field) => registerFeatures[field.key] === null
    || registerFeatures[field.key] === undefined || Number.isNaN(registerFeatures[field.key]))
  if (missing.length === featureFields.length) {
    registerError.value = '请至少填写一项测试数据'
    return
  }
  registering.value = true
  try {
    const result = await registerResearchSnapshot({
      subjectId: registerSubjectId.value,
      indexDate: registerIndexDate.value,
      features: Object.fromEntries(featureFields.map((field) => [field.key, registerFeatures[field.key]]))
    })
    const message = `已登记测试快照 #${result.snapshotId}`
    if (result.hostSyncStatus === 'SYNCED') ElMessage.success(message)
    else ElMessage.warning(`${message}，待同步后可评估`)
    registerOpen.value = false
    if (Number(tableSubjectId.value) === Number(registerSubjectId.value)) {
      batchRef.value?.reload()
    } else {
      tableSubjectId.value = Number(registerSubjectId.value)
    }
  } catch (error) {
    registerError.value =
      error?.httpStatus === 503
        ? '当前未配置研究宿主，请联系管理员配置研究宿主。'
        : error?.message || '登记失败'
  } finally {
    registering.value = false
  }
}

/** Markdown → 安全 HTML（工具已做转义，链接仅 http(s)） */
const renderedMarkdown = computed(() =>
  renderMarkdown(activeReport.value?.markdown || '（没有可显示的正文）')
)

const evidenceReports = computed(() => new Map((catalog.value?.reports || []).map(report => [report.key, report])))
const predictionNeedsEvidence = computed(() =>
  catalog.value?.predictionAdmission === 'NO_GO_INDEPENDENT_EVIDENCE_INCOMPLETE')
const monitoringNeedsBatches = computed(() =>
  catalog.value?.monitoringAdmission === 'QUALIFIED_REFERENCE_AND_CURRENT_SNAPSHOTS_REQUIRED')

async function load() {
  loading.value = true
  error.value = ''
  try {
    catalog.value = await getResearchEvidence()
  } catch (problem) {
    catalog.value = null
    error.value =
      problem?.code === 403 ? '当前账号无权查看研究证据' : problem?.message || '请稍后重试'
  } finally {
    loading.value = false
  }
}

async function openReport(row) {
  drawerOpen.value = true
  reportLoading.value = true
  activeReport.value = null
  try {
    activeReport.value = await getResearchReport(row.key)
  } catch (problem) {
    ElMessage.error(problem?.message || '研究说明读取失败')
    drawerOpen.value = false
  } finally {
    reportLoading.value = false
  }
}

useEscapeToClose(drawerOpen, () => {
  drawerOpen.value = false
})

watch([activeTab, routedSubjectId], ([tab, subjectId]) => {
  if (tab === 'catalog' && !catalog.value && !loading.value) load()
  if (tab !== 'table') return
  if (!subjectOptions.value.length) searchSubjects('')
  if (subjectId) {
    tableSubjectId.value = subjectId
    loadSubjectOption(subjectId)
  }
}, { immediate: true })

onBeforeUnmount(() => clearTimeout(subjectSearchTimer))
</script>

<style scoped>
.research-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.tabs :deep(.el-tabs__header) {
  margin-bottom: 16px;
}

.validation-list { display: grid; gap: 12px; padding-left: 1.5em; }
.validation-list p { margin: 4px 0 0; line-height: 1.6; }
.tool-links { display: grid; gap: 12px; padding-inline-start: 1.5em; }
.tool-links span { display: block; margin-top: 4px; }

.stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.field {
  max-width: 520px;
}

.subject-select {
  width: 100%;
}

.subject-option__code {
  font-family: var(--font-display);
  font-weight: 600;
  margin-right: 8px;
}

.subject-option__alias {
  color: var(--muted);
}

.table-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--muted);
}

.evidence-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr));
  gap: 14px;
}

.evidence-item {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  padding: 16px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--bg-soft);
}

.evidence-heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.evidence-heading h3 {
  margin: 0;
  font-size: 15px;
  color: var(--ink);
}

.evidence-status {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--surface);
  color: var(--ink-700);
  font-size: 12px;
  font-weight: 600;
  line-height: 1.45;
}

.evidence-status--available {
  background: var(--el-color-success-light-9);
  color: var(--ink);
}

.evidence-status--waiting {
  background: var(--el-color-warning-light-9);
  color: var(--ink);
}

.evidence-item p, .evidence-boundary p {
  margin: 0;
  color: var(--ink-700);
  font-size: 14px;
  line-height: 1.6;
}

.evidence-action {
  align-self: flex-start;
  display: inline-flex;
  align-items: center;
  min-height: 44px;
  margin-top: auto;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--el-color-primary);
  font: inherit;
  font-size: 14px;
  font-weight: 600;
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}

.evidence-boundary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0 12px;
  margin-top: 16px;
}

.evidence-details {
  margin-top: 12px;
  padding-top: 8px;
  border-top: 1px solid var(--line);
  color: var(--ink-700);
  font-size: 14px;
}

.evidence-details summary {
  min-height: 44px;
  padding-block: 12px;
  cursor: pointer;
}

.evidence-details dl {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 24px;
  margin: 4px 0 12px;
}

.evidence-details dd {
  margin: 4px 0 0;
  overflow-wrap: anywhere;
}

.note__list {
  margin: 6px 0 0;
  padding-left: 18px;
  line-height: 1.7;
}

.table {
  width: 100%;
}

.meta {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--soft);
  word-break: break-all;
}

.markdown-body {
  padding: 18px 20px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--bg-soft);
  font-size: 13px;
  line-height: 1.75;
  color: var(--ink-700);
  word-break: break-word;
}

.markdown-body :deep(h1),
.markdown-body :deep(h2),
.markdown-body :deep(h3),
.markdown-body :deep(h4) {
  margin: 18px 0 8px;
  color: var(--ink);
  line-height: 1.4;
}

.markdown-body :deep(h1) {
  font-size: 20px;
}

.markdown-body :deep(h2) {
  font-size: 17px;
}

.markdown-body :deep(h3) {
  font-size: 15px;
}

.markdown-body :deep(h4) {
  font-size: 14px;
}

.markdown-body :deep(p) {
  margin: 8px 0;
}

.markdown-body :deep(ul),
.markdown-body :deep(ol) {
  margin: 8px 0;
  padding-left: 20px;
}

.markdown-body :deep(li) {
  margin: 4px 0;
}

.markdown-body :deep(strong) {
  color: var(--ink);
}

.markdown-body :deep(code) {
  padding: 1px 5px;
  border-radius: 4px;
  background: rgba(10, 115, 173, 0.08);
  font-family: var(--font-display);
  font-size: 12px;
}

.markdown-body :deep(pre) {
  margin: 10px 0;
  padding: 12px 14px;
  overflow-x: auto;
  border-radius: var(--r-sm);
  background: #0f2533;
  color: #e6f4fb;
}

.markdown-body :deep(pre code) {
  padding: 0;
  background: transparent;
  color: inherit;
}

.markdown-body :deep(blockquote) {
  margin: 10px 0;
  padding: 6px 14px;
  border-left: 3px solid var(--brand-600);
  color: var(--muted);
  background: rgba(10, 115, 173, 0.04);
}

.markdown-body :deep(hr) {
  margin: 16px 0;
  border: 0;
  border-top: 1px dashed var(--line-strong);
}

.markdown-body :deep(table) {
  width: 100%;
  margin: 10px 0;
  border-collapse: collapse;
  font-size: 12px;
}

.markdown-body :deep(th),
.markdown-body :deep(td) {
  padding: 6px 10px;
  border: 1px solid var(--line);
  text-align: left;
  vertical-align: top;
}

.markdown-body :deep(th) {
  background: var(--brand-50);
  color: var(--ink);
  font-weight: 600;
}

.markdown-body :deep(a) {
  color: var(--brand-600);
  text-decoration: underline;
}

.mono :deep(textarea) {
  font-family: var(--font-mono, 'Cascadia Code', Consolas, monospace);
  font-size: 12px;
  line-height: 1.55;
}

.register-note {
  margin-top: 4px;
}

.register-hint {
  margin: 8px 0 0;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.6;
}

.register-hint code {
  padding: 1px 4px;
  border-radius: 4px;
  background: var(--surface-muted, #f2f5f8);
  font-family: var(--font-mono, 'Cascadia Code', Consolas, monospace);
}

.feature-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(220px, 1fr));
  gap: 10px 18px;
  width: 100%;
}

.feature-field {
  display: flex;
  align-items: center;
  gap: 8px;
}

.feature-field__label {
  width: 86px;
  flex: 0 0 auto;
  color: var(--ink);
  font-size: 13px;
}

.feature-field__input {
  flex: 1 1 auto;
}

.feature-field__unit {
  color: var(--muted);
  font-size: 12px;
}

.register-error {
  margin: 10px 0 0 110px;
  color: var(--danger, #c0392b);
  font-size: 12px;
}
</style>
