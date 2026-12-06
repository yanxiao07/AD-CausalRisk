<template>
  <div class="cohort-page">
    <PageHeader
      back
      title="项目队列与结局完整性"
      subtitle="按研究项目维护可复核的纳排版本；冻结后集合不再变化，完整性只显示去标识化计数。"
      :terms="['controlled', 'frozen', 'admission']"
    >
      <template #extra>
        <el-button :icon="Refresh" :loading="loading" @click="refreshAll">刷新</el-button>
      </template>
    </PageHeader>

    <el-alert v-if="error" :title="error" type="warning" show-icon :closable="false" class="load-alert" />

    <DataCard title="研究项目" subtitle="只显示当前账号作为有效成员参与的项目。">
      <el-select
        v-model="projectCode"
        class="project-select"
        filterable
        placeholder="选择研究项目"
        :loading="projectsLoading"
        @change="onProjectChange"
      >
        <el-option
          v-for="project in projects"
          :key="project.projectCode"
          :label="`${project.name}（${project.projectCode}）`"
          :value="project.projectCode"
        >
          <span class="project-option__name">{{ project.name }}</span>
          <span class="project-option__meta">
            {{ project.status }} · 批件 {{ project.approvalExpiresAt || '未登记' }} ·
            已授权 {{ project.approvedEnrollments }} 例
          </span>
        </el-option>
      </el-select>
      <p v-if="!projectsLoading && projects.length === 0" class="empty-hint">
        暂无可访问的研究项目。请联系管理员将你加入项目成员。
      </p>
    </DataCard>

    <el-tabs v-model="activeTab" class="tabs">
      <el-tab-pane label="项目队列" name="cohorts" lazy>
        <div v-if="!projectCode" class="empty-panel">
          <EmptyState title="先选择一个研究项目" description="队列版本和完整性统计都归属于研究项目。" :icon="Files" />
        </div>

        <div v-else class="cohort-grid">
          <DataCard title="队列构建器" subtitle="预览命中数后保存草稿；冻结前可继续调整。">
            <el-form label-position="top" @submit.prevent>
              <el-form-item label="版本名称" required>
                <el-input v-model="form.name" maxlength="80" show-word-limit placeholder="例如：2026 年 MCI 随访队列" />
              </el-form-item>

              <div class="criteria-grid">
                <el-form-item label="AD 24 个月风险下限（%）">
                  <el-input-number v-model="form.minRiskPercent" :min="0" :max="100" :step="1" controls-position="right" />
                </el-form-item>
                <el-form-item label="AD 24 个月风险上限（%）">
                  <el-input-number v-model="form.maxRiskPercent" :min="0" :max="100" :step="1" controls-position="right" />
                </el-form-item>
                <el-form-item label="纳入预测状态">
                  <el-select v-model="form.includeStatuses" multiple collapse-tags placeholder="不限">
                    <el-option v-for="s in statusOptions" :key="s" :label="s" :value="s" />
                  </el-select>
                </el-form-item>
                <el-form-item label="排除预测状态">
                  <el-select v-model="form.excludeStatuses" multiple collapse-tags placeholder="不限">
                    <el-option v-for="s in statusOptions" :key="s" :label="s" :value="s" />
                  </el-select>
                </el-form-item>
                <el-form-item label="纳入结局">
                  <el-select v-model="form.includeOutcomes" multiple collapse-tags placeholder="不限">
                    <el-option v-for="s in outcomeOptions" :key="s" :label="outcomeLabel(s)" :value="s" />
                  </el-select>
                </el-form-item>
                <el-form-item label="排除结局">
                  <el-select v-model="form.excludeOutcomes" multiple collapse-tags placeholder="不限">
                    <el-option v-for="s in outcomeOptions" :key="s" :label="outcomeLabel(s)" :value="s" />
                  </el-select>
                </el-form-item>
              </div>

              <el-checkbox v-model="form.followUpDueOnly">只纳入随访已到期且结局未知的病例</el-checkbox>

              <div class="form-actions">
                <el-button :loading="previewing" @click="runPreview">预览命中数</el-button>
                <el-button type="primary" :loading="saving" :disabled="!preview" @click="saveDraft">
                  {{ editingId ? '更新草稿' : '保存为草稿' }}
                </el-button>
                <el-button v-if="editingId" text @click="resetForm">取消编辑</el-button>
              </div>
            </el-form>

            <div v-if="preview" class="preview-box">
              <div class="preview-stat">
                <span>命中档案</span>
                <strong>{{ preview.caseCount }}</strong>
              </div>
              <div class="preview-stat">
                <span>已知结局</span>
                <strong>{{ preview.knownOutcomeCount }}</strong>
              </div>
              <div class="preview-stat">
                <span>结局未知</span>
                <strong>{{ preview.unknownCount }}</strong>
              </div>
              <div class="preview-stat">
                <span>随访到期</span>
                <strong>{{ preview.followUpDueCount }}</strong>
              </div>
              <p class="preview-note">预览只显示去标识化 caseCode、预测状态与结局，不显示患者身份或原始量表。</p>
            </div>
          </DataCard>

          <DataCard title="版本记录" subtitle="冻结版本不可修改；重新筛选需保存新版本。" padding="none">
            <template #header-extra>
              <el-button text type="primary" @click="loadVersions">刷新版本</el-button>
            </template>
            <el-skeleton v-if="versionsLoading" :rows="4" animated />
            <el-empty v-else-if="versions.length === 0" description="还没有队列版本" />
            <el-table v-else :data="versions" row-key="id" class="version-table">
              <el-table-column label="版本" width="78">
                <template #default="{ row }">v{{ row.versionNo }}</template>
              </el-table-column>
              <el-table-column prop="name" label="名称" min-width="150" show-overflow-tooltip />
              <el-table-column label="状态" width="108">
                <template #default="{ row }">
                  <el-tag :type="row.status === 'FROZEN' ? 'success' : row.status === 'ARCHIVED' ? 'info' : 'warning'">
                    {{ row.status === 'FROZEN' ? '已冻结' : row.status === 'ARCHIVED' ? '已归档' : '草稿' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="病例数" width="88">
                <template #default="{ row }">{{ row.frozenCaseCount ?? row.previewCaseCount }}</template>
              </el-table-column>
              <el-table-column label="操作" width="160" fixed="right">
                <template #default="{ row }">
                  <el-button v-if="row.status === 'DRAFT'" text type="primary" @click="editDraft(row)">编辑</el-button>
                  <el-button v-if="row.status === 'DRAFT'" text type="primary" @click="freezeDraft(row)">冻结</el-button>
                  <el-button v-if="row.status === 'FROZEN'" text type="primary" @click="openCompleteness(row)">
                    完整性
                  </el-button>
                </template>
              </el-table-column>
            </el-table>
          </DataCard>
        </div>
      </el-tab-pane>

      <el-tab-pane label="结局完整性" name="completeness" lazy>
        <div v-if="!projectCode" class="empty-panel">
          <EmptyState title="先选择一个研究项目" description="完整性统计基于项目下已冻结的队列版本。" :icon="DataAnalysis" />
        </div>
        <template v-else>
          <DataCard title="完整性概览" subtitle="统计基于冻结病例与当前授权病例的交集；仅展示计数和 caseCode。">
            <div class="completeness-toolbar">
              <el-select v-model="selectedCohortId" placeholder="选择冻结版本" :loading="versionsLoading" @change="loadCompleteness">
                <el-option
                  v-for="v in frozenVersions"
                  :key="v.id"
                  :label="`v${v.versionNo} · ${v.name}`"
                  :value="v.id"
                />
              </el-select>
              <span v-if="completeness" class="cohort-meta">
                队列 v{{ completeness.cohortVersion }} · 冻结病例 {{ completeness.eligible }}
              </span>
            </div>

            <el-skeleton v-if="completenessLoading" :rows="4" animated />
            <template v-else-if="completeness">
              <div class="progress-grid">
                <div v-for="item in completenessBars" :key="item.key" class="progress-item">
                  <div class="progress-label">
                    <span>{{ item.label }}</span>
                    <strong>{{ item.value }}</strong>
                  </div>
                  <el-progress :percentage="item.percent" :show-text="false" :color="item.color" />
                </div>
              </div>

              <div v-if="lostReasons.length" class="lost-reasons">
                <span class="lost-reasons__title">失访原因</span>
                <el-tag v-for="item in lostReasons" :key="item.reason" type="info" class="lost-reason">
                  {{ reasonLabel(item.reason) }} · {{ item.count }}
                </el-tag>
              </div>

              <el-table :data="completeness.cases" row-key="caseCode" class="completeness-table">
                <el-table-column prop="caseCode" label="去标识化 caseCode" min-width="220" show-overflow-tooltip />
                <el-table-column label="结局状态" width="120">
                  <template #default="{ row }">
                    <el-tag :type="row.state === 'KNOWN' ? 'success' : row.state === 'LOST' ? 'info' : 'warning'">
                      {{ stateLabel(row.state) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="失访原因" width="150">
                  <template #default="{ row }">{{ row.lossReason ? reasonLabel(row.lossReason) : '—' }}</template>
                </el-table-column>
                <el-table-column label="随访到期" width="110">
                  <template #default="{ row }">{{ row.followUpDue ? '是' : '否' }}</template>
                </el-table-column>
              </el-table>
            </template>
            <el-empty v-else description="还没有冻结的队列版本" />
          </DataCard>
        </template>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { DataAnalysis, Files, Refresh } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import DataCard from '@/components/common/DataCard.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import {
  createCohortDraft,
  freezeCohort,
  getCohortCompleteness,
  listCohortVersions,
  listResearchProjects,
  previewCohort,
  updateCohortDraft
} from '@/api/researchCohorts.js'

const loading = ref(true)
const error = ref('')
const activeTab = ref('cohorts')

const projects = ref([])
const projectsLoading = ref(false)
const projectCode = ref('')
const versions = ref([])
const versionsLoading = ref(false)

const previewing = ref(false)
const saving = ref(false)
const preview = ref(null)
const editingId = ref('')
const form = ref(emptyForm())

const selectedCohortId = ref('')
const completeness = ref(null)
const completenessLoading = ref(false)

const statusOptions = ['RUNNING', 'COMPLETED', 'BLOCKED', 'FAILED', 'OUTCOME_UNKNOWN', 'PENDING']
const outcomeOptions = ['AD', 'OTHER_DEMENTIA', 'NO_EVENT', 'UNKNOWN']

const frozenVersions = computed(() => versions.value.filter(v => v.status === 'FROZEN'))
const lostReasons = computed(() =>
  Object.entries(completeness.value?.lostByReason || {})
    .map(([reason, count]) => ({ reason, count }))
    .sort((a, b) => b.count - a.count)
)

const completenessBars = computed(() => {
  const c = completeness.value
  if (!c || !c.eligible) return []
  const bar = (key, label, value, color) => ({
    key, label, value, color, percent: Math.round((value / c.eligible) * 100)
  })
  return [
    bar('known', '已知结局', c.knownOutcome, '#2f9e75'),
    bar('unknown', '未知结局', c.unknown, '#e6a23c'),
    bar('due', '随访到期', c.followUpDue, '#409eff')
  ]
})

function emptyForm() {
  return {
    name: '',
    minRiskPercent: null,
    maxRiskPercent: null,
    includeStatuses: [],
    excludeStatuses: [],
    includeOutcomes: [],
    excludeOutcomes: [],
    followUpDueOnly: false
  }
}

function criteriaPayload() {
  if (form.value.minRiskPercent != null && form.value.maxRiskPercent != null
    && form.value.minRiskPercent > form.value.maxRiskPercent) {
    throw new Error('风险下限不能大于上限')
  }
  return {
    name: form.value.name.trim(),
    criteria: {
      minAdRisk: form.value.minRiskPercent == null ? null : form.value.minRiskPercent / 100,
      maxAdRisk: form.value.maxRiskPercent == null ? null : form.value.maxRiskPercent / 100,
      includeStatuses: form.value.includeStatuses,
      excludeStatuses: form.value.excludeStatuses,
      includeOutcomes: form.value.includeOutcomes,
      excludeOutcomes: form.value.excludeOutcomes,
      followUpDueOnly: form.value.followUpDueOnly
    }
  }
}

async function loadProjects() {
  projectsLoading.value = true
  error.value = ''
  try {
    const response = await listResearchProjects()
    projects.value = response || []
    if (!projectCode.value && projects.value.length) {
      projectCode.value = projects.value[0].projectCode
      await loadVersions()
    }
  } catch (e) {
    error.value = e?.message || '研究项目加载失败'
  } finally {
    projectsLoading.value = false
  }
}

async function loadVersions() {
  if (!projectCode.value) return
  versionsLoading.value = true
  try {
    const response = await listCohortVersions(projectCode.value)
    versions.value = response || []
    const frozen = frozenVersions.value
    if (frozen.length && !frozen.some(v => v.id === selectedCohortId.value)) {
      selectedCohortId.value = frozen[0].id
      await loadCompleteness()
    }
  } catch (e) {
    ElMessage.error(e?.message || '队列版本加载失败')
  } finally {
    versionsLoading.value = false
  }
}

async function onProjectChange() {
  preview.value = null
  editingId.value = ''
  selectedCohortId.value = ''
  completeness.value = null
  resetForm()
  await loadVersions()
  if (activeTab.value === 'completeness') await loadCompleteness()
}

function resetForm() {
  form.value = emptyForm()
  editingId.value = ''
  preview.value = null
}

async function runPreview() {
  if (!projectCode.value) return
  if (!form.value.name.trim()) {
    ElMessage.warning('请先填写版本名称')
    return
  }
  try {
    const payload = criteriaPayload()
    previewing.value = true
    const response = await previewCohort(projectCode.value, payload)
    preview.value = response
  } catch (e) {
    ElMessage.error(e?.message || '预览失败')
  } finally {
    previewing.value = false
  }
}

async function saveDraft() {
  if (!projectCode.value || !preview.value) return
  try {
    const payload = criteriaPayload()
    saving.value = true
    if (editingId.value) {
      await updateCohortDraft(projectCode.value, editingId.value, payload)
      ElMessage.success('草稿已更新')
    } else {
      await createCohortDraft(projectCode.value, payload)
      ElMessage.success('队列草稿已保存')
    }
    resetForm()
    await loadVersions()
  } catch (e) {
    ElMessage.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

function editDraft(row) {
  editingId.value = row.id
  form.value = {
    name: row.name || '',
    minRiskPercent: row.criteria?.minAdRisk == null ? null : Math.round(Number(row.criteria.minAdRisk) * 100),
    maxRiskPercent: row.criteria?.maxAdRisk == null ? null : Math.round(Number(row.criteria.maxAdRisk) * 100),
    includeStatuses: [...(row.criteria?.includeStatuses || [])],
    excludeStatuses: [...(row.criteria?.excludeStatuses || [])],
    includeOutcomes: [...(row.criteria?.includeOutcomes || [])],
    excludeOutcomes: [...(row.criteria?.excludeOutcomes || [])],
    followUpDueOnly: Boolean(row.criteria?.followUpDueOnly)
  }
  preview.value = null
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

async function freezeDraft(row) {
  try {
    await ElMessageBox.confirm(
      `冻结 v${row.versionNo} 后集合不可再修改，重新筛选需创建新版本。`,
      '冻结队列版本',
      { confirmButtonText: '冻结', cancelButtonText: '取消', type: 'warning' }
    )
    await freezeCohort(projectCode.value, row.id)
    ElMessage.success('队列版本已冻结')
    await loadVersions()
    selectedCohortId.value = row.id
    await loadCompleteness()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(e?.message || '冻结失败')
  }
}

async function openCompleteness(row) {
  selectedCohortId.value = row.id
  activeTab.value = 'completeness'
  await loadCompleteness()
}

async function loadCompleteness() {
  if (!projectCode.value) return
  const cohortId = selectedCohortId.value || frozenVersions.value[0]?.id
  if (!cohortId) {
    completeness.value = null
    return
  }
  completenessLoading.value = true
  try {
    const response = await getCohortCompleteness(projectCode.value, cohortId)
    completeness.value = response
  } catch (e) {
    ElMessage.error(e?.message || '完整性加载失败')
  } finally {
    completenessLoading.value = false
  }
}

async function refreshAll() {
  loading.value = true
  try {
    await loadProjects()
    if (projectCode.value) {
      await loadVersions()
      if (activeTab.value === 'completeness') await loadCompleteness()
    }
  } finally {
    loading.value = false
  }
}

function outcomeLabel(value) {
  return ({ AD: 'AD', OTHER_DEMENTIA: '其他痴呆', NO_EVENT: '无事件', UNKNOWN: '未知' })[value] || value
}

function stateLabel(value) {
  return ({ KNOWN: '已知', UNKNOWN: '未知', LOST: '失访' })[value] || value
}

function reasonLabel(value) {
  return ({
    LOST_TO_FOLLOW_UP: '失访',
    WITHDREW: '退出',
    REFUSED: '拒绝',
    TRANSFERRED: '转院',
    DECEASED: '死亡',
    OTHER: '其他'
  })[value] || value
}

watch(activeTab, tab => {
  if (tab === 'completeness' && !completeness.value) loadCompleteness()
})

onMounted(refreshAll)
</script>

<style scoped>
.cohort-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.load-alert {
  margin-bottom: 4px;
}

.project-select {
  width: min(640px, 100%);
}

.project-option__name {
  display: block;
  line-height: 1.5;
}

.project-option__meta {
  display: block;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.4;
}

.empty-hint {
  margin: 10px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.empty-panel {
  padding: 40px 0;
}

.cohort-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.05fr) minmax(0, 1.35fr);
  gap: 16px;
  align-items: start;
}

.criteria-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}

.criteria-grid :deep(.el-select),
.criteria-grid :deep(.el-input-number) {
  width: 100%;
}

.form-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}

.preview-box {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-top: 16px;
  padding: 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  background: var(--el-fill-color-lighter);
}

.preview-stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.preview-stat strong {
  color: var(--el-text-color-primary);
  font-size: 22px;
}

.preview-note {
  grid-column: 1 / -1;
  margin: 4px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.version-table {
  width: 100%;
}

.completeness-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 18px;
}

.completeness-toolbar :deep(.el-select) {
  width: min(380px, 100%);
}

.cohort-meta {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.progress-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 18px;
  margin-bottom: 18px;
}

.progress-label {
  display: flex;
  justify-content: space-between;
  margin-bottom: 6px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.progress-label strong {
  color: var(--el-text-color-primary);
}

.lost-reasons {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.lost-reasons__title {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.completeness-table {
  width: 100%;
}

@media (max-width: 1100px) {
  .cohort-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 720px) {
  .criteria-grid,
  .preview-box,
  .progress-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .preview-box {
    gap: 14px;
  }
}
</style>
