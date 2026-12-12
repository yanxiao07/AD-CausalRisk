<template>
  <div class="followup-page">
    <PageHeader back title="随访计划" subtitle="按受试者查看随访，或汇总所有待办复诊。" :terms="['followup', 'reschedule']">
      <template #extra>
        <el-radio-group v-model="view" size="small" @change="onViewChange">
          <el-radio-button value="BY_SUBJECT">按受试者</el-radio-button>
          <el-radio-button value="ALL">全部待办</el-radio-button>
        </el-radio-group>
        <el-button :icon="Refresh" :loading="loading || allLoading" @click="reload">刷新</el-button>
        <el-button :icon="Download" :disabled="!canExport" @click="exportCsv">导出 CSV</el-button>
        <el-button
          type="primary"
          :disabled="view !== 'BY_SUBJECT' || !subjectId"
          @click="openBooking()"
        >
          新建随访
        </el-button>
      </template>
    </PageHeader>

    <!-- 视图一：全部待办（服务端分页：GET /api/follow-ups?status=PLANNED&due=...） -->
    <DataCard v-if="view === 'ALL'" padding="none">
      <div class="filter">
        <el-select v-model="due" class="filter__select" size="small" @change="loadAll(1)">
          <el-option label="全部待办" value="" />
          <el-option label="已逾期" value="overdue" />
          <el-option label="今天" value="today" />
          <el-option label="未来 7 天" value="next7" />
        </el-select>
        <span class="filter__count">共 {{ allTotal }} 条待办</span>
        <el-button
          type="primary"
          size="small"
          :disabled="!pendingBatch && selectedTodo.length === 0"
          :loading="batchSubmitting"
          @click="openBatch"
        >
          {{ pendingBatch ? '继续未确认批次' : `批量改期（${selectedTodo.length}）` }}
        </el-button>
      </div>

      <el-skeleton v-if="allLoading && allItems.length === 0" :rows="4" animated />

      <EmptyState
        v-else-if="allError"
        :icon="WarningFilled"
        title="待办加载失败"
        :description="allError"
        action-text="重试"
        @action="loadAll(todoPage)"
      />

      <EmptyState
        v-else-if="allItems.length === 0"
        :icon="Timer"
        title="没有待处理的随访"
        description="当前时间窗口内没有计划中的随访；可以换一个时间范围，或切回「按受试者」单独查看。"
      />

      <el-table v-else :data="allItems" class="table" row-key="id" @selection-change="onSelectionChange">
        <el-table-column type="selection" width="48" :selectable="isOverdue" />
        <el-table-column label="计划时间" width="200">
          <template #default="{ row }">
            <span :class="{ 'is-overdue': isOverdue(row) }">{{ formatTime(row.scheduledAt) }}</span>
            <el-tag v-if="isOverdue(row)" type="danger" size="small" class="overdue-tag">已逾期</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="受试者" min-width="160">
          <template #default="{ row }">
            {{ row.subjectAlias || '—' }}（{{ row.subjectCode || `#${row.subjectId}` }}）
          </template>
        </el-table-column>
        <el-table-column prop="purpose" label="目的" min-width="200" show-overflow-tooltip />
        <el-table-column label="患者回执" min-width="160">
          <template #default="{ row }">
            {{ responseLabel(row.responseStatus) }}
            <p v-if="row.responseStatus === 'RESCHEDULE_REQUESTED' && row.responseNote">{{ row.responseNote }}</p>
          </template>
        </el-table-column>
        <el-table-column label="操作" min-width="245" fixed="right">
          <template #default="{ row }">
            <el-button text type="primary" @click="openBooking(row)">修改安排</el-button>
            <el-button v-if="row.responseStatus === 'RESCHEDULE_REQUESTED'" text @click="keepBooking(row)">
              保留原安排
            </el-button>
            <el-button
              text
              type="primary"
              :loading="updating === row.id"
              @click="changeStatus(row, 'COMPLETED')"
            >
              标记完成
            </el-button>
            <el-button
              text
              type="danger"
              :loading="updating === row.id"
              @click="changeStatus(row, 'CANCELLED')"
            >
              取消
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="allTotal > todoPageSize" class="pager">
        <el-pagination
          v-model:current-page="todoPage"
          :page-size="todoPageSize"
          :total="allTotal"
          layout="total, prev, pager, next"
          background
          @current-change="loadAll"
        />
      </div>
    </DataCard>

    <!-- 视图二：按受试者（契约的原始查询方式） -->
    <template v-else>
      <DataCard>
        <div class="picker">
          <span class="picker__label">受试者</span>
          <el-select
            v-model="subjectId"
            filterable
            remote
            clearable
            :remote-method="loadSubjects"
            :no-data-text="subjectsError ? '搜索失败，请重试' : '没有匹配的受试者'"
            placeholder="按编号或别名搜索"
            class="picker__select"
            :loading="subjectsLoading"
            @change="loadFollowUps"
          >
            <el-option
              v-for="item in subjects"
              :key="item.id"
              :label="`${item.alias}（${item.subjectCode}）`"
              :value="item.id"
            />
          </el-select>
          <span class="picker__hint">
            {{
              subjectsError ||
              '契约里随访按受试者查询，所以先选人再看计划；跨受试者的待办看「全部待办」。'
            }}
          </span>
        </div>
      </DataCard>

      <DataCard title="随访安排" :subtitle="subjectId ? '按计划时间升序' : '请先选择受试者'">
        <el-skeleton v-if="loading" :rows="3" animated />

        <EmptyState
          v-else-if="error"
          :icon="WarningFilled"
          title="随访加载失败"
          :description="error"
          action-text="重试"
          @action="loadFollowUps"
        />

        <EmptyState
          v-else-if="!subjectId"
          :icon="User"
          title="还没有选择受试者"
          description="从上方选择一个受试者，即可查看/安排他的随访计划。"
        />

        <EmptyState
          v-else-if="items.length === 0"
          :icon="Timer"
          title="这位受试者还没有随访计划"
          description="点击右上角「新建随访」安排第一次复诊。"
        />

        <el-table v-else :data="items" class="table" row-key="id">
          <el-table-column label="计划时间" width="200">
            <template #default="{ row }">
              <span :class="{ 'is-overdue': isOverdue(row) }">{{ formatTime(row.scheduledAt) }}</span>
              <el-tag v-if="isOverdue(row)" type="danger" size="small" class="overdue-tag">已逾期</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="purpose" label="目的" min-width="220" show-overflow-tooltip />
          <el-table-column label="患者回执" min-width="160">
            <template #default="{ row }">
              {{ responseLabel(row.responseStatus) }}
              <p v-if="row.responseStatus === 'RESCHEDULE_REQUESTED' && row.responseNote">{{ row.responseNote }}</p>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="120">
            <template #default="{ row }">
              <StatusTag :type="row.status" />
            </template>
          </el-table-column>
          <el-table-column label="操作" min-width="245" fixed="right">
            <template #default="{ row }">
              <el-button v-if="row.status === 'PLANNED'" text type="primary" @click="openBooking(row)">修改安排</el-button>
              <el-button v-if="row.status === 'PLANNED' && row.responseStatus === 'RESCHEDULE_REQUESTED'" text
                @click="keepBooking(row)">保留原安排</el-button>
              <el-button
                text
                type="primary"
                :disabled="row.status !== 'PLANNED'"
                :loading="updating === row.id"
                @click="changeStatus(row, 'COMPLETED')"
              >
                标记完成
              </el-button>
              <el-button
                text
                type="danger"
                :disabled="row.status === 'CANCELLED'"
                :loading="updating === row.id"
                @click="changeStatus(row, 'CANCELLED')"
              >
                取消
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </DataCard>
    </template>

    <el-dialog v-model="batchDialogOpen" title="批量改期随访" width="min(560px, 94vw)"
      :close-on-click-modal="!batchSubmitting" :close-on-press-escape="!batchSubmitting">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        :title="pendingBatch ? '将使用原批次内容读取结果或继续未完成的安排。' : '仅可改期已逾期的待执行随访。原预约编号保留，单次最多 50 条。'"
        class="batch-alert"
      />
      <p class="batch-count">本批 {{ pendingBatch?.items.length ?? batchSelection.length }} 条随访</p>
      <el-form v-if="!pendingBatch" label-width="96px" class="batch-form">
        <el-form-item label="计划时间" required>
          <el-date-picker
            v-model="batchForm.scheduledAt"
            type="datetime"
            placeholder="选择新的随访时间"
            value-format="YYYY-MM-DDTHH:mm:ss"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="随访目的" required>
          <el-input v-model="batchForm.purpose" maxlength="120" placeholder="例如：认知量表复查" />
        </el-form-item>
        <el-form-item label="地点">
          <el-input v-model="batchForm.visitLocation" maxlength="120" placeholder="例如：C404 记忆门诊" />
        </el-form-item>
        <el-form-item label="准备事项">
          <el-input v-model="batchForm.preparation" type="textarea" :rows="2" maxlength="200" placeholder="例如：携带既往报告" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="batchSubmitting" @click="batchDialogOpen = false">关闭</el-button>
        <el-button type="primary" :loading="batchSubmitting" @click="submitBatch">
          {{ pendingBatch ? '回读或继续原批次' : '确认批量改期' }}
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchResultOpen" title="批量改期结果" width="min(640px, 94vw)">
      <p class="batch-count">
        成功 {{ batchResult.success }} 条，失败 {{ batchResult.failed }} 条
        <el-tag v-if="batchResult.replayed" size="small" type="info">幂等重放</el-tag>
      </p>
      <el-table v-if="batchResult.failures.length" :data="batchResult.failures" size="small">
        <el-table-column prop="followUpId" label="原预约编号" width="116" />
        <el-table-column prop="error" label="失败原因" />
      </el-table>
      <template #footer>
        <el-button type="primary" @click="batchResultOpen = false; loadAll(todoPage)">关闭并刷新</el-button>
      </template>
    </el-dialog>

    <FollowUpDialog
      v-if="subjectId || editingPlan"
      v-model="dialogOpen"
      :subject-id="editingPlan?.subjectId || subjectId"
      :initial-plan="editingPlan"
      @created="refreshBookings"
    />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { formatDateTime as formatTime } from '@/utils/datetime.js'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Download, Refresh, Timer, User, WarningFilled } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import DataCard from '@/components/common/DataCard.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import FollowUpDialog from '@/components/followup/FollowUpDialog.vue'
import { listSubjects } from '@/api/subjects.js'
import { createFollowUpBatch, declineReschedule, listFollowUps, listFollowUpsPaged, updateFollowUp } from '@/api/followups.js'
import { downloadCsv } from '@/utils/csv.js'
import { useUserStore } from '@/stores/user.js'

const route = useRoute()
const user = useUserStore()
const view = ref('BY_SUBJECT')

const subjects = ref([])
const subjectsLoading = ref(false)
const subjectsError = ref('')
let subjectSearchSequence = 0
let subjectKeyword = ''
const subjectId = ref(null)

const items = ref([])
/** items 实际属于哪个受试者：导出与展示都以它为准，避免"切换中导出"串人 */
const loadedSubjectId = ref(null)
const loading = ref(false)
const error = ref('')
const updating = ref(null)
const dialogOpen = ref(false)
const editingPlan = ref(null)

function responseLabel(status) {
  return { CONFIRMED: '患者已确认', RESCHEDULE_REQUESTED: '待处理改期',
    RESCHEDULE_DECLINED: '已回执保留原安排', CANCELLED: '患者已取消' }[status] || '等患者确认'
}

function openBooking(plan = null) {
  editingPlan.value = plan
  dialogOpen.value = true
}

function refreshBookings() {
  if (view.value === 'ALL') return loadAll(todoPage.value)
  return loadFollowUps()
}

async function keepBooking(plan) {
  try {
    await ElMessageBox.confirm('保留原复诊时间，患者会看到改期未获安排的回执。', '处理改期申请', {
      confirmButtonText: '保留原安排', cancelButtonText: '返回'
    })
    await declineReschedule(plan.id, plan.appointmentRevision)
    await refreshBookings()
  } catch { /* request.js displays API errors */ }
}

// ---- 全部待办（服务端分页）----
const allItems = ref([])
const allTotal = ref(0)
const allLoading = ref(false)
const allError = ref('')
const due = ref('')
const todoPage = ref(1)
const todoPageSize = ref(20)

const selectedTodo = ref([])
const batchDialogOpen = ref(false)
const batchSubmitting = ref(false)
const batchResultOpen = ref(false)
const batchSelection = ref([])
const pendingKey = `adcr-follow-up-batch:${user.id}`
const pendingBatch = ref(null)
try {
  const saved = JSON.parse(sessionStorage.getItem(pendingKey))
  if (typeof saved?.key === 'string' && Array.isArray(saved.items) && saved.items.length) {
    pendingBatch.value = saved
  }
} catch {
  // A disabled or unreadable browser store does not affect the single follow-up flow.
}
const batchForm = reactive({
  scheduledAt: '',
  purpose: '认知量表复查',
  visitLocation: '',
  preparation: ''
})
const batchResult = reactive({ success: 0, failed: 0, replayed: false, failures: [] })

function onSelectionChange(rows) {
  selectedTodo.value = rows
}

function openBatch() {
  batchSelection.value = selectedTodo.value.map(row => ({
    subjectId: row.subjectId,
    followUpId: row.id,
    appointmentRevision: row.appointmentRevision
  }))
  batchResultOpen.value = false
  batchDialogOpen.value = true
}

async function submitBatch() {
  if (batchSubmitting.value) return
  if (!pendingBatch.value) {
    const date = new Date(batchForm.scheduledAt || NaN)
    if (!Number.isFinite(date.getTime()) || date.getTime() <= Date.now() || !batchForm.purpose.trim()) {
      ElMessage.warning('请填写晚于当前时间的安排和随访目的')
      return
    }
    if (batchSelection.value.length < 1 || batchSelection.value.length > 50) {
      ElMessage.warning('请选择 1–50 条逾期随访')
      return
    }
    const operation = {
      key: `fh-batch-${globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(36).slice(2)}`}`,
      items: batchSelection.value.map(row => ({
        ...row,
        scheduledAt: date.toISOString(),
        purpose: batchForm.purpose.trim(),
        visitLocation: batchForm.visitLocation.trim() || null,
        preparation: batchForm.preparation.trim() || null
      }))
    }
    try {
      sessionStorage.setItem(pendingKey, JSON.stringify(operation))
      pendingBatch.value = operation
    } catch {
      ElMessage.error('无法在当前标签页保存批次，请重新打开页面后再试')
      return
    }
  }

  batchSubmitting.value = true
  try {
    const { key, items } = pendingBatch.value
    const data = await createFollowUpBatch(items, key)
    if (!Array.isArray(data?.results) || data.results.length !== items.length) {
      ElMessage.error('批次回执不完整，请回读原批次')
      return
    }
    const results = data.results
    const failures = results
      .filter((item) => !item.success)
      .map((item) => ({
        followUpId: item.followUpId ?? items[item.index]?.followUpId,
        error: item.error || '安排失败'
      }))
    try {
      sessionStorage.removeItem(pendingKey)
    } catch {
      // If storage becomes unavailable, another read of the same key remains idempotent.
    }
    pendingBatch.value = null
    batchResult.success = results.filter((item) => item.success).length
    batchResult.failed = failures.length
    batchResult.replayed = Boolean(data?.replayed)
    batchResult.failures = failures
    batchDialogOpen.value = false
    batchResultOpen.value = true
    await loadAll(todoPage.value)
  } catch {
    // Keep the original request for an explicit retry after an uncertain response.
  } finally {
    batchSubmitting.value = false
  }
}

/** 请求序号守卫：切换受试者/视图时只认最后一次查询 */
let requestSeq = 0
let allSeq = 0

const businessDateFormatter = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit'
})

function isOverdue(row) {
  if (row?.status !== 'PLANNED' || !row?.scheduledAt) return false
  const date = new Date(row.scheduledAt)
  if (Number.isNaN(date.getTime())) return false
  return route.query.managedOnly === 'true'
    ? businessDateFormatter.format(date) < businessDateFormatter.format(new Date())
    : date.getTime() < Date.now()
}

/** 已加载数据所属的档案（不是下拉框当前选择），导出文案用它。 */
const loadedSubject = computed(
  () => subjects.value.find((item) => item.id === loadedSubjectId.value) || null
)

/**
 * 导出可用条件：
 *  - 全部待办：不在加载中、且确实有数据；
 *  - 按受试者：不在加载中，且已加载数据就是当前选中档案（切换期间禁用，避免串人）。
 */
const canExport = computed(() => {
  if (view.value === 'ALL') return !allLoading.value && allItems.value.length > 0
  return (
    !loading.value &&
    loadedSubjectId.value !== null &&
    loadedSubjectId.value === subjectId.value &&
    items.value.length > 0
  )
})

function exportCsv() {
  if (!canExport.value) return
  const rows =
    view.value === 'ALL'
      ? allItems.value.map((item) => [
          item.subjectAlias || '',
          item.subjectCode || '',
          formatTime(item.scheduledAt),
          item.purpose || '',
          item.status
        ])
      : items.value.map((item) => [
          loadedSubject.value?.alias || '',
          loadedSubject.value?.subjectCode || '',
          formatTime(item.scheduledAt),
          item.purpose || '',
          item.status
        ])
  downloadCsv(
    `随访计划-${new Date().toISOString().slice(0, 10)}.csv`,
    ['受试者', '档案编号', '计划时间', '目的', '状态'],
    rows
  )
}

async function loadSubjects(keyword = subjectKeyword) {
  const sequence = ++subjectSearchSequence
  subjectKeyword = keyword.trim()
  subjectsLoading.value = true
  subjectsError.value = ''
  try {
    const data = await listSubjects({ page: 1, pageSize: 20, keyword: subjectKeyword })
    if (sequence !== subjectSearchSequence) return
    const selected = subjects.value.find(item => item.id === subjectId.value)
    const matches = Array.isArray(data?.items) ? data.items : []
    subjects.value = selected && !matches.some(item => item.id === selected.id) ? [selected, ...matches] : matches
  } catch (problem) {
    if (sequence !== subjectSearchSequence) return
    subjects.value = subjects.value.filter(item => item.id === subjectId.value)
    subjectsError.value = problem?.message || '档案列表加载失败'
  } finally {
    if (sequence === subjectSearchSequence) subjectsLoading.value = false
  }
}

async function loadFollowUps() {
  // 清空选择也会使之前的请求失效。
  const seq = ++requestSeq
  const targetSubjectId = subjectId.value
  error.value = ''
  if (!targetSubjectId) {
    items.value = []
    loadedSubjectId.value = null
    loading.value = false
    return
  }
  // 加载期间先摘掉数据身份，导出按钮随之禁用，避免"B 的编号 + A 的随访"
  loadedSubjectId.value = null
  loading.value = true
  try {
    const data = await listFollowUps(targetSubjectId, { silent: true })
    if (seq !== requestSeq) return
    items.value = (Array.isArray(data) ? data : [])
      .slice()
      .sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))
    loadedSubjectId.value = targetSubjectId
  } catch (problem) {
    if (seq !== requestSeq) return
    items.value = []
    loadedSubjectId.value = null
    error.value = problem?.message || '请稍后重试'
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

async function loadAll(target = 1) {
  const seq = ++allSeq
  allLoading.value = true
  allError.value = ''
  try {
    const data = await listFollowUpsPaged({
      managedOnly: route.query.managedOnly === 'true',
      page: target,
      pageSize: todoPageSize.value,
      status: 'PLANNED',
      due: due.value,
    })
    if (seq !== allSeq) return
    allItems.value = Array.isArray(data?.items) ? data.items : []
    allTotal.value = Number(data?.total ?? allItems.value.length)
    todoPage.value = Number(data?.page ?? target)
    if (allItems.value.length === 0 && allTotal.value > 0 && todoPage.value > 1) {
      todoPage.value -= 1
      await loadAll(todoPage.value)
    }
  } catch (problem) {
    if (seq !== allSeq) return
    allItems.value = []
    allTotal.value = 0
    allError.value =
      problem?.code === 403 ? '当前账号无权查看跨受试者待办' : problem?.message || '请稍后重试'
  } finally {
    if (seq === allSeq) allLoading.value = false
  }
}

async function changeStatus(row, status) {
  if (updating.value !== null) return
  const { id, appointmentRevision, scheduledAt } = row
  if (!Number.isSafeInteger(appointmentRevision) || appointmentRevision < 0) {
    await refreshBookings()
    ElMessage.warning('已重新读取随访安排，请核对最新记录后操作。')
    return
  }
  updating.value = id
  const label = status === 'COMPLETED' ? '标记为已完成' : '取消这条随访'
  try {
    await ElMessageBox.confirm(`${formatTime(scheduledAt)} 的安排，确定要${label}吗？`, '随访状态', {
      confirmButtonText: '确定',
      cancelButtonText: '返回',
      type: status === 'COMPLETED' ? 'success' : 'warning'
    })
  } catch {
    updating.value = null
    return
  }

  try {
    const updated = await updateFollowUp(id, { status, appointmentRevision }, { silent: true })
    const merge = (list) => {
      const index = list.findIndex((item) => item.id === id)
      if (index >= 0) list[index] = { ...list[index], ...updated }
    }
    merge(items.value)
    merge(allItems.value)
    ElMessage.success(status === 'COMPLETED' ? '已标记完成' : '已取消')
    // 全部待办按 PLANNED 过滤，标记完成/取消后应从当前页移除并保持分页正确
    if (view.value === 'ALL') await loadAll(todoPage.value)
  } catch (problem) {
    if (problem?.httpStatus === 409) {
      await refreshBookings()
      ElMessage.warning('随访安排已变化，请核对最新记录后重新确认。')
    } else {
      ElMessage.error(problem?.message || '更新随访状态失败，请稍后重试。')
    }
  } finally {
    updating.value = null
  }
}

function onViewChange(next) {
  if (next === 'ALL' && allItems.value.length === 0 && !allLoading.value) loadAll(1)
}

function reload() {
  if (view.value === 'ALL') loadAll(todoPage.value)
  else if (subjectId.value) loadFollowUps()
  else loadSubjects()
}

onMounted(async () => {
  await loadSubjects()
  if (String(route.query.view || '').toUpperCase() === 'ALL') {
    view.value = 'ALL'
    due.value = String(route.query.due || '')
    await loadAll(1)
  }
})
</script>

<style scoped>
.followup-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.picker {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.picker__label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-700);
}

.picker__select {
  width: 320px;
}

.picker__hint {
  font-size: 12px;
  color: var(--soft);
}

.filter {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 14px 18px;
  border-bottom: 1px solid var(--line);
}

.filter__select {
  width: 160px;
}

.filter__count {
  font-size: 12px;
  color: var(--muted);
}

.table {
  width: 100%;
}

.pager {
  display: flex;
  justify-content: flex-end;
  padding: 14px 18px;
  border-top: 1px solid var(--line);
}

.is-overdue {
  color: var(--danger);
  font-weight: 600;
}

.overdue-tag {
  margin-left: 8px;
}

.batch-alert {
  margin-bottom: 12px;
}

.batch-count {
  margin: 4px 0 14px;
  font-size: 13px;
  color: var(--ink-700);
  font-weight: 600;
}

.batch-form {
  margin-top: 4px;
}
</style>
