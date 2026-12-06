<template>
  <el-dialog
    :model-value="modelValue"
    :title="`验证流转 · ${workflow?.subjectCode || ''}`"
    width="min(720px, 94vw)"
    @update:model-value="emit('update:modelValue', $event)"
    @open="load"
  >
    <div v-loading="loading">
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
      <template v-else-if="workflow">
        <div class="workflow-head">
          <div>
            <span class="workflow-head__label">当前状态</span>
            <el-tag :type="statusType(workflow.status)" effect="light">{{ statusLabel(workflow.status) }}</el-tag>
          </div>
          <div class="workflow-head__meta">
            <span>{{ workflow.project }}</span>
            <span>{{ workflow.enrollmentId.slice(0, 12) }}</span>
          </div>
        </div>

        <div v-if="workflow.reviewReport" class="workflow-report">
          <strong>当前冻结队列的验证报告</strong>
          <div>报告 {{ workflow.reviewReport.id }} · {{ formatTime(workflow.reviewReport.createdAt) }}</div>
          <div>冻结队列 {{ workflow.reviewReport.cohortVersionId }}</div>
          <div>
            {{ workflow.reviewReport.includedCases }} 例 · 平均预测 {{ formatMetric(workflow.reviewReport.meanPrediction) }}
            · Brier 界限 {{ formatMetric(workflow.reviewReport.brierLower) }}–{{ formatMetric(workflow.reviewReport.brierUpper) }}
          </div>
        </div>
        <el-alert v-else-if="isDoctor && ['REPORTED', 'DOCTOR_REVIEW'].includes(workflow.status)"
          type="info" title="当前冻结队列暂无可复核报告。" :closable="false" show-icon />
        <div class="workflow-actions">
          <el-form label-position="top" class="workflow-form">
            <el-form-item label="流转备注（可选）">
              <el-input
                v-model="comment"
                type="textarea"
                :rows="2"
                maxlength="500"
                show-word-limit
                placeholder="例如：资料已核对、需补充影像等"
              />
            </el-form-item>
          </el-form>
          <div class="workflow-buttons">
            <el-button
              v-for="action in actions"
              :key="action.key"
              :type="action.primary ? 'primary' : 'default'"
              :loading="submitting"
              @click="submit(action)"
            >{{ action.label }}</el-button>
            <span v-if="actions.length === 0" class="workflow-empty">当前状态没有可执行操作。</span>
          </div>
        </div>

        <el-timeline v-if="workflow.history.length" class="workflow-history">
          <el-timeline-item
            v-for="event in workflow.history"
            :key="event.id"
            :timestamp="formatTime(event.createdAt)"
            :type="statusType(event.toStatus)"
          >
            <strong>{{ statusLabel(event.fromStatus) }} → {{ statusLabel(event.toStatus) }}</strong>
            <span class="workflow-history__action">{{ actionLabel(event.action) }}</span>
            <div class="workflow-history__meta">{{ event.actorName || '系统' }}<span v-if="event.comment"> · {{ event.comment }}</span></div>
            <div v-if="event.nextRole" class="workflow-history__meta">下一处理角色：{{ roleLabel(event.nextRole) }}</div>
          </el-timeline-item>
        </el-timeline>
        <el-empty v-else description="还没有流转记录" :image-size="80" />
      </template>
    </div>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getValidationWorkflow, transitionValidationWorkflow } from '@/api/workflow.js'
import { useUserStore } from '@/stores/user.js'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  enrollmentId: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue', 'changed'])
const user = useUserStore()
const workflow = ref(null)
const loading = ref(false)
const submitting = ref(false)
const error = ref('')
const comment = ref('')

const isAdmin = computed(() => user.hasRole('ADMIN'))
const isDoctor = computed(() => user.hasRole('DOCTOR'))
const isResearcher = computed(() => user.hasRole('RESEARCHER'))

const actions = computed(() => {
  if (!workflow.value) return []
  const status = workflow.value.status
  const list = []
  if (status === 'DRAFT' || status === 'RETURNED') {
    if (isAdmin.value) list.push({ key: 'ACCEPT', label: '受理并进入审批', primary: true })
    if (isResearcher.value) list.push({ key: 'SUBMIT', label: '提交管理员审批', primary: true })
  } else if (status === 'PENDING_ADMIN') {
    if (isAdmin.value) list.push({ key: 'AUTHORIZE', label: '批准授权', primary: true })
  } else if (status === 'AUTHORIZED') {
    if (isResearcher.value) list.push({ key: 'START', label: '开始验证分析', primary: true })
  } else if (status === 'IN_ANALYSIS') {
    if (isResearcher.value) list.push({ key: 'REPORT', label: '提交验证报告', primary: true })
  } else if (['REPORTED', 'DOCTOR_REVIEW'].includes(status) && isDoctor.value && workflow.value.reviewReport) {
    if (status === 'DOCTOR_REVIEW' && workflow.value.reviewReport.started) {
      list.push({ key: 'CLOSE', label: '确认该报告并结案', primary: true })
    } else {
      list.push({ key: 'START_REVIEW', label: '复核当前报告', primary: true })
    }
  }
  if (isAdmin.value && !['CLOSED', 'REVOKED'].includes(status)) {
    list.push({ key: 'RETURN', label: '退回研究员' })
    list.push({ key: 'REVOKE', label: '撤销授权' })
  }
  return list
})

async function load() {
  if (!props.enrollmentId) return
  loading.value = true
  error.value = ''
  try {
    workflow.value = await getValidationWorkflow(props.enrollmentId)
  } catch (problem) {
    error.value = problem.message || '验证流转读取失败，请重试。'
  } finally {
    loading.value = false
  }
}

async function submit(action) {
  if (submitting.value) return
  if (action.key === 'REVOKE') {
    try {
      await ElMessageBox.confirm('撤销后该病例将退出验证流程，研究员不能再读取。', '撤销验证授权', {
        confirmButtonText: '确认撤销',
        cancelButtonText: '取消'
      })
    } catch {
      return
    }
  }
  submitting.value = true
  try {
    workflow.value = await transitionValidationWorkflow(props.enrollmentId, {
      action: action.key,
      comment: comment.value,
      reportId: ['START_REVIEW', 'CLOSE'].includes(action.key) ? workflow.value.reviewReport?.id : undefined
    })
    comment.value = ''
    ElMessage.success('验证状态已更新')
    emit('changed', workflow.value)
  } catch (problem) {
    ElMessage.error(problem.message || '状态流转失败，请重试。')
    if (['START_REVIEW', 'CLOSE'].includes(action.key)) await load()
  } finally {
    submitting.value = false
  }
}

const labels = {
  DRAFT: '草稿', PENDING_ADMIN: '待管理员审批', AUTHORIZED: '已授权', IN_ANALYSIS: '验证分析中',
  REPORTED: '报告已提交', DOCTOR_REVIEW: '医生复核中', CLOSED: '已关闭', RETURNED: '已退回', REVOKED: '已撤销'
}
const actionLabels = {
  CREATE: '医生标记', ACCEPT: '受理进入审批', SUBMIT: '提交审批', AUTHORIZE: '批准授权',
  START: '开始分析', REPORT: '提交报告', START_REVIEW: '进入复核', CLOSE: '关闭',
  RETURN: '退回', REVOKE: '撤销'
}
const statusLabel = status => labels[status] || status
const actionLabel = action => actionLabels[action] || action
const roleLabel = role => ({ ADMIN: '管理员', RESEARCHER: '研究员', DOCTOR: '医生' }[role] || role)
const statusType = status => ({
  CLOSED: 'success', REVOKED: 'danger', RETURNED: 'warning', DOCTOR_REVIEW: 'warning',
  REPORTED: 'success', IN_ANALYSIS: 'primary'
}[status] || 'info')
const formatMetric = value => value.toFixed(4)
const formatTime = value => value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
</script>

<style scoped>
.workflow-head { display: flex; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 16px; }
.workflow-head__label { margin-right: 8px; color: var(--text-secondary); }
.workflow-head__meta { display: flex; gap: 12px; color: var(--text-secondary); font-size: 12px; }
.workflow-report { margin-bottom: 12px; overflow-wrap: anywhere; }
.workflow-actions { padding: 12px 16px; border: 1px solid var(--border-color); border-radius: 10px; background: var(--surface-subtle); }
.workflow-form :deep(.el-form-item) { margin-bottom: 8px; }
.workflow-buttons { display: flex; gap: 8px; flex-wrap: wrap; }
.workflow-empty { color: var(--text-secondary); font-size: 13px; }
.workflow-history { margin-top: 20px; }
.workflow-history__action { margin-left: 8px; color: var(--text-secondary); font-size: 12px; }
.workflow-history__meta { margin-top: 2px; color: var(--text-secondary); font-size: 12px; }
</style>
