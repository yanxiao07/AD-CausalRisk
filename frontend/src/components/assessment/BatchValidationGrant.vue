<template>
  <el-button type="primary" plain @click="openDialog">批量登记授权</el-button>

  <el-dialog
    v-model="open"
    title="批量登记验证授权"
    width="min(960px, 96vw)"
    append-to-body
    :close-on-click-modal="!submitting"
    :close-on-press-escape="!submitting"
    :show-close="!submitting"
    @closed="reset"
  >
    <el-steps :active="step" finish-status="success" align-center class="batch-steps">
      <el-step title="选项目与病例" description="只纳入合规 care 档案" />
      <el-step title="选研究员与依据" description="生成批次预览" />
      <el-step title="确认登记" description="整批事务，可安全重试" />
    </el-steps>

    <div v-if="step === 0" class="batch-step">
      <p class="batch-help">
        只显示 ACTIVE 且批件有效的项目。预览病例必须同时满足：care 档案、最新科研同意为允许、
        已有医生 handoff 快照。
      </p>
      <el-form label-position="top" :disabled="loading">
        <el-form-item label="研究项目" required>
          <el-select
            v-model="projectCode"
            filterable
            clearable
            placeholder="选择研究项目"
            style="width: 100%"
            :loading="loadingProjects"
            @change="loadProjectPreview"
          >
            <el-option
              v-for="project in projects"
              :key="project.projectCode"
              :value="project.projectCode"
              :label="`${project.projectCode} · ${project.name}`"
            />
          </el-select>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="!loadingProjects && !projects.length"
        type="info"
        :closable="false"
        show-icon
        title="还没有 ACTIVE 且批件有效的研究项目，请先在右上角维护研究项目。"
      />

      <div v-if="preview" v-loading="loadingPreview" class="batch-preview">
        <div class="batch-counts">
          <div class="batch-count">
            <span>合规档案</span>
            <strong>{{ preview.caseCount }}</strong>
          </div>
          <div class="batch-count">
            <span>去重人数</span>
            <strong>{{ preview.patientCount }}</strong>
          </div>
          <div class="batch-count">
            <span>未确认身份组</span>
            <strong>{{ preview.unconfirmedIdentityGroups.length }}</strong>
          </div>
        </div>

        <el-table :data="preview.cases" size="small" max-height="260" row-key="subjectId">
          <el-table-column prop="subjectCode" label="档案编号" min-width="150" />
          <el-table-column prop="alias" label="别名" min-width="130" />
          <el-table-column label="身份" width="110">
            <template #default="{ row }">
              <el-tag :type="row.identityConfirmed ? 'success' : 'warning'" size="small">
                {{ row.identityConfirmed ? '已关联账号' : '待确认' }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>

        <div v-if="preview.unconfirmedIdentityGroups.length" class="batch-groups">
          <p>未确认身份组（按别名暂列，不自动合并人数）：</p>
          <el-tag
            v-for="group in preview.unconfirmedIdentityGroups"
            :key="group.alias"
            type="warning"
            class="batch-group"
          >
            {{ group.alias }} · {{ group.subjectCodes.length }} 份档案
          </el-tag>
        </div>

        <el-alert
          v-if="!preview.caseCount"
          type="warning"
          :closable="false"
          show-icon
          title="当前项目没有同时满足 care 档案、科研同意和 handoff 快照的病例。"
        />
      </div>

      <div class="batch-actions">
        <el-button @click="closeDialog">取消</el-button>
        <el-button type="primary" :disabled="!canMoveToResearchers" @click="step = 1">
          下一步：选择研究员
        </el-button>
      </div>
    </div>

    <div v-else-if="step === 1" class="batch-step">
      <p class="batch-help">
        从项目成员中选择研究员。提交时服务端会重新校验项目、同意和快照；预览后同意被撤回会返回
        PREVIEW_STALE，需要重新预览。
      </p>
      <el-form label-position="top" :disabled="loading">
        <el-form-item label="研究员" required>
          <el-select
            v-model="researcherUsernames"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            placeholder="选择本项目的研究员"
            style="width: 100%"
            :loading="loadingPreview"
          >
            <el-option
              v-for="researcher in preview?.researchers || []"
              :key="researcher.username"
              :value="researcher.username"
              :label="`${researcher.displayName || researcher.username} (${researcher.username})`"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="授权依据" required>
          <el-input
            v-model.trim="authorizationRef"
            maxlength="150"
            show-word-limit
            placeholder="如伦理批件号、项目授权编号或院内审批单号"
          />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="finalPreview && finalPreview.skippedCount"
        type="warning"
        :closable="false"
        show-icon
        title="预览里有不可授权项，请调整研究员或档案后再继续。"
      />

      <div v-if="finalPreview" class="batch-preview">
        <div class="batch-counts">
          <div class="batch-count">
            <span>本次档案</span>
            <strong>{{ finalPreview.caseCount }}</strong>
          </div>
          <div class="batch-count">
            <span>研究员</span>
            <strong>{{ finalPreview.researcherCount }}</strong>
          </div>
          <div class="batch-count">
            <span>新建</span>
            <strong>{{ finalPreview.newCount }}</strong>
          </div>
          <div class="batch-count">
            <span>已存在</span>
            <strong>{{ finalPreview.existingCount }}</strong>
          </div>
          <div class="batch-count">
            <span>跳过</span>
            <strong>{{ finalPreview.skippedCount }}</strong>
          </div>
        </div>

        <el-table v-if="finalPreview.issues.length" :data="finalPreview.issues" size="small">
          <el-table-column prop="subjectCode" label="档案" min-width="130" />
          <el-table-column prop="username" label="研究员" min-width="110" />
          <el-table-column prop="message" label="说明" min-width="220" />
        </el-table>

        <p class="batch-hash">
          previewHash：<code>{{ finalPreview.previewHash.slice(0, 16) }}…</code>
        </p>
      </div>

      <div class="batch-actions">
        <el-button :disabled="loading" @click="step = 0">上一步</el-button>
        <el-button
          :disabled="!canPreviewFinal"
          :loading="loadingPreview"
          @click="loadFinalPreview"
        >
          校验并生成预览
        </el-button>
        <el-button
          type="primary"
          :disabled="!canMoveToConfirm"
          @click="step = 2"
        >
          下一步：确认登记
        </el-button>
      </div>
    </div>

    <div v-else class="batch-step">
      <template v-if="result">
        <el-result
          icon="success"
          :title="result.replayed ? '批次已存在，已返回原结果' : '验证授权已登记'"
          :sub-title="`批次 ${result.batchId}`"
        />
        <div class="batch-counts">
          <div class="batch-count"><span>档案</span><strong>{{ result.caseCount }}</strong></div>
          <div class="batch-count"><span>人数</span><strong>{{ result.patientCount }}</strong></div>
          <div class="batch-count"><span>研究员</span><strong>{{ result.researcherCount }}</strong></div>
          <div class="batch-count"><span>新建</span><strong>{{ result.createdCount }}</strong></div>
          <div class="batch-count"><span>已存在</span><strong>{{ result.existingCount }}</strong></div>
        </div>
        <el-table :data="result.rows" size="small" max-height="260">
          <el-table-column prop="subjectCode" label="档案" min-width="130" />
          <el-table-column prop="researcher" label="研究员" min-width="110" />
          <el-table-column prop="state" label="状态" width="100" />
          <el-table-column prop="message" label="说明" min-width="180" />
        </el-table>
        <div class="batch-actions">
          <el-button type="primary" @click="closeDialog">关闭</el-button>
        </div>
      </template>

      <template v-else>
        <p class="batch-help">
          确认后将在同一事务内写入本批授权。相同 Idempotency-Key 与 previewHash 会返回原批次；
          预览后患者撤回同意会返回 PREVIEW_STALE。
        </p>
        <div v-if="finalPreview" class="batch-confirm">
          <p><strong>项目：</strong>{{ finalPreview.projectCode }}</p>
          <p><strong>授权依据：</strong>{{ finalPreview.authorizationRef }}</p>
          <p><strong>研究员：</strong>{{ selectedResearcherLabels }}</p>
          <p><strong>档案数：</strong>{{ finalPreview.caseCount }} 份，预计新建 {{ finalPreview.newCount }} 条授权</p>
        </div>
        <el-alert
          v-if="submitError"
          type="error"
          :closable="false"
          show-icon
          :title="submitError"
        />
        <div class="batch-actions">
          <el-button :disabled="submitting" @click="step = 1">上一步</el-button>
          <el-button type="primary" :loading="submitting" :disabled="!finalPreview" @click="submitBatch">
            确认登记 {{ finalPreview?.caseCount || 0 }} 份档案
          </el-button>
        </div>
      </template>
    </div>
  </el-dialog>
</template>

<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { listResearchProjects } from '@/api/researchProjects.js'
import {
  createValidationGrantBatch,
  previewValidationGrantBatch
} from '@/api/validationCohort.js'

const emit = defineEmits(['saved'])

const open = ref(false)
const step = ref(0)
const projects = ref([])
const projectCode = ref('')
const preview = ref(null)
const researcherUsernames = ref([])
const authorizationRef = ref('')
const finalPreview = ref(null)
const result = ref(null)
const submitError = ref('')
const loadingProjects = ref(false)
const loadingPreview = ref(false)
const submitting = ref(false)
let mounted = true

onBeforeUnmount(() => {
  mounted = false
})

const selectedProject = computed(() =>
  projects.value.find(project => project.projectCode === projectCode.value) || null
)

const canMoveToResearchers = computed(() =>
  Boolean(selectedProject.value && preview.value && preview.value.caseCount > 0)
)

const canPreviewFinal = computed(() =>
  Boolean(projectCode.value && researcherUsernames.value.length && authorizationRef.value)
)

const canMoveToConfirm = computed(() =>
  Boolean(finalPreview.value && finalPreview.value.skippedCount === 0)
)

const selectedResearcherLabels = computed(() => {
  if (!finalPreview.value) return ''
  return finalPreview.value.selectedResearchers
    .map(researcher => researcher.username)
    .join('、')
})

function openDialog() {
  reset()
  open.value = true
  loadProjects()
}

function closeDialog() {
  if (submitting.value) return
  open.value = false
}

function reset() {
  step.value = 0
  projectCode.value = ''
  preview.value = null
  researcherUsernames.value = []
  authorizationRef.value = ''
  finalPreview.value = null
  result.value = null
  submitError.value = ''
  projects.value = []
}

async function loadProjects() {
  loadingProjects.value = true
  try {
    const list = await listResearchProjects()
    if (!mounted) return
    projects.value = (Array.isArray(list) ? list : []).filter(
      project => project.status === 'ACTIVE' && project.approvalValid
    )
  } catch (problem) {
    if (mounted) ElMessage.error(problem?.message || '研究项目加载失败')
  } finally {
    loadingProjects.value = false
  }
}

async function loadProjectPreview() {
  preview.value = null
  finalPreview.value = null
  result.value = null
  researcherUsernames.value = []
  if (!projectCode.value) return
  loadingPreview.value = true
  try {
    const data = await previewValidationGrantBatch({
      projectCode: projectCode.value,
      subjectCodes: [],
      researcherUsernames: [],
      authorizationRef: ''
    })
    if (!mounted) return
    preview.value = data
  } catch (problem) {
    if (mounted) ElMessage.error(problem?.message || '病例预览失败')
  } finally {
    loadingPreview.value = false
  }
}

async function loadFinalPreview() {
  if (!canPreviewFinal.value) return
  submitError.value = ''
  loadingPreview.value = true
  try {
    const data = await previewValidationGrantBatch({
      projectCode: projectCode.value,
      subjectCodes: preview.value?.cases?.map(item => item.subjectCode) || [],
      researcherUsernames: researcherUsernames.value,
      authorizationRef: authorizationRef.value
    })
    if (!mounted) return
    finalPreview.value = data
    if (data.skippedCount) {
      ElMessage.warning('预览中有不可授权项，请查看说明后调整')
    }
  } catch (problem) {
    if (mounted) ElMessage.error(problem?.message || '授权预览失败')
  } finally {
    loadingPreview.value = false
  }
}

function newIdempotencyKey() {
  if (globalThis.crypto?.randomUUID) return `grant-batch-${globalThis.crypto.randomUUID()}`
  return `grant-batch-${Date.now()}-${Math.random().toString(16).slice(2)}`
}

async function submitBatch() {
  if (!finalPreview.value || submitting.value) return
  submitting.value = true
  submitError.value = ''
  try {
    const data = await createValidationGrantBatch(
      {
        projectCode: projectCode.value,
        subjectCodes: finalPreview.value.cases.map(item => item.subjectCode),
        researcherUsernames: researcherUsernames.value,
        authorizationRef: authorizationRef.value,
        previewHash: finalPreview.value.previewHash
      },
      newIdempotencyKey()
    )
    if (!mounted) return
    result.value = data
    emit('saved', data)
    ElMessage.success(data.replayed ? '批次已存在，已返回原结果' : '验证授权已登记')
  } catch (problem) {
    if (!mounted) return
    if (problem?.errorCode === 'PREVIEW_STALE') {
      finalPreview.value = null
      step.value = 1
      submitError.value = problem.message || '预览已失效，请重新生成预览后再提交。'
      ElMessage.error(submitError.value)
    } else {
      submitError.value = problem?.message || '批量登记失败，请稍后重试'
      ElMessage.error(submitError.value)
    }
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.batch-steps { margin-bottom: 20px; }
.batch-step { min-height: 260px; }
.batch-help { margin: 0 0 14px; color: var(--el-text-color-secondary); line-height: 1.6; }
.batch-preview { margin-top: 16px; }
.batch-counts {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.batch-count {
  min-width: 112px;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.batch-count span { color: var(--el-text-color-secondary); font-size: 12px; }
.batch-count strong { font-size: 20px; color: var(--el-text-color-primary); }
.batch-groups { margin-top: 12px; font-size: 13px; color: var(--el-text-color-secondary); }
.batch-group { margin: 4px 6px 0 0; }
.batch-hash { margin: 10px 0 0; font-size: 12px; color: var(--el-text-color-secondary); }
.batch-hash code { color: var(--el-text-color-primary); }
.batch-confirm {
  padding: 12px 14px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  line-height: 1.8;
}
.batch-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 18px;
}
@media (max-width: 640px) {
  .batch-steps :deep(.el-step__description) { display: none; }
  .batch-count { flex: 1 1 calc(50% - 10px); }
}
</style>
