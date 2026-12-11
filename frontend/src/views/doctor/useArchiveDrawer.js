import { computed, onScopeDispose, ref, watch } from 'vue'
import { formatDateTime as formatTime, formatDate } from '@/utils/datetime.js'
import { ChatDotRound, DataAnalysis, DocumentAdd, FirstAidKit, Timer } from '@element-plus/icons-vue'
import { listAssessments, listAssessmentTasks } from '@/api/assessments.js'
import { listFollowUps } from '@/api/followups.js'
import { listResearchReports } from '@/api/research.js'
import { getSubjectCapabilities, getSubjectDetail } from '@/api/subjects.js'
import { createArchiveHistory } from './archiveHistory.js'

const TASK_STATUS = {
  PENDING: '排队中',
  RUNNING: '计算中',
  COMPLETED: '已完成',
  FAILED: '失败',
  CANCELLED: '已取消',
  BLOCKED: '被阻断'
}
const REVIEW_STATUS = {
  PENDING: '待复核',
  ACKNOWLEDGED: '已确认',
  NEEDS_DATA: '要求补充数据',
  REJECTED: '已驳回'
}
const RISK_LEVEL = { HIGH: '高风险', MEDIUM: '中风险', LOW: '低风险', UNAVAILABLE: '不可用' }
const FOLLOWUP_STATUS = { PLANNED: '已计划', COMPLETED: '已完成', CANCELLED: '已取消' }

function taskStatusLabel(status) {
  return TASK_STATUS[status] || status || '—'
}
export function reviewStatusLabel(status) {
  return REVIEW_STATUS[status] || status || '—'
}
function riskLabel(level) {
  return RISK_LEVEL[level] || level || '不可用'
}
function followUpStatusLabel(status) {
  return FOLLOWUP_STATUS[status] || status || '—'
}

export function formatScore(item) {
  const value =
    typeof item?.riskScore === 'number'
      ? item.riskScore
      : typeof item?.agentResult?.riskScore === 'number'
        ? item.agentResult.riskScore
        : null
  return value === null ? '不可用' : `${(value * 100).toFixed(1)}%`
}

export function useArchiveDrawer({ selected, drawerOpen, showLegacy, doctorView, reportScope }) {
  const drawerTab = ref('overview')
  const visits = ref([])
  const archiveFeatures = ref(null)
  const followUps = ref([])
  const followUpLoading = ref(false)
  const subjectCapabilities = ref(null)
  const baseEvents = ref([])
  const reviewEvents = ref([])
  const reviewHistoryLoading = ref(false)
  const reviewHistoryFailedCount = ref(0)
  const timeline = computed(() => [...baseEvents.value, ...reviewEvents.value].sort((a, b) => {
    const timeA = Date.parse(a.at)
    const timeB = Date.parse(b.at)
    return (Number.isNaN(timeB) ? -Infinity : timeB) - (Number.isNaN(timeA) ? -Infinity : timeA)
  }))
  const timelineLoading = ref(false)
  const activeEvent = ref(null)
  const assessmentDetail = ref(null)
  const assessmentDetailLoading = ref(false)
  const researchArchive = ref([])
  const researchLoading = ref(false)
  const researchError = ref('')
  const reportLibrary = ref([])
  const reportWindows = ref({})
  const previewOpen = ref(false)
  const previewItem = ref(null)
  const previewDetail = ref(null)
  const previewLoading = ref(false)
  const previewWindow = ref(null)
  let archive = null

  function isOpen(current) {
    return current !== null && current === archive && drawerOpen.value && selected.value?.id === current.subject.id
  }

  function clearBase() {
    visits.value = []
    archiveFeatures.value = null
    followUps.value = []
    baseEvents.value = []
    reportLibrary.value = []
  }

  function clearHistory() {
    reviewEvents.value = []
    reportWindows.value = {}
    reviewHistoryLoading.value = false
    reviewHistoryFailedCount.value = 0
    activeEvent.value = null
    assessmentDetail.value = null
    assessmentDetailLoading.value = false
    previewOpen.value = false
    previewItem.value = null
    previewDetail.value = null
    previewLoading.value = false
    previewWindow.value = null
  }

  function clearArchive() {
    archive = null
    clearBase()
    clearHistory()
    subjectCapabilities.value = null
    timelineLoading.value = false
    followUpLoading.value = false
    researchArchive.value = []
    researchLoading.value = false
    researchError.value = ''
  }

  function openArchive() {
    clearArchive()
    const current = { subject: selected.value, history: null }
    archive = current
    loadTimeline()
    loadCapabilities(current)
  }

  async function loadCapabilities(current) {
    try {
      const capabilities = await getSubjectCapabilities(current.subject.id)
      if (isOpen(current)) subjectCapabilities.value = capabilities
    } catch {
      // Hide protected edit actions if the permission check fails.
    }
  }

  async function loadResearchArchive(current) {
    const request = Symbol()
    current.researchRequest = request
    const isCurrent = () => isOpen(current) && current.researchRequest === request
    researchArchive.value = []
    researchLoading.value = true
    researchError.value = ''
    try {
      const page = await listResearchReports({
        subjectId: current.subject.id, dataScope: doctorView.value ? undefined : reportScope.value, pageSize: 50
      })
      if (isCurrent()) researchArchive.value = page?.items || []
    } catch (problem) {
      if (isCurrent()) researchError.value = problem?.message || '评估报告加载失败，请稍后重试'
    } finally {
      if (isCurrent()) researchLoading.value = false
    }
  }

  // Fetch reference windows and reviews only when their tabs need them.
  async function loadTimeline() {
    const current = archive
    if (!current || !isOpen(current)) return
    const subjectId = current.subject.id
    const request = Symbol()
    current.timelineRequest = request
    current.history = null
    const isCurrent = () => isOpen(current) && current.timelineRequest === request
    clearHistory()
    timelineLoading.value = true
    followUpLoading.value = true
    try {
      const [detailRes, assessRes, taskRes, followRes] = await Promise.allSettled([
        getSubjectDetail(subjectId),
        showLegacy.value ? listAssessments({ subjectId, pageSize: 100 }) : null,
        showLegacy.value ? listAssessmentTasks({ subjectId, pageSize: 100 }) : null,
        listFollowUps(subjectId)
      ])
      if (!isCurrent()) return

      const detail = detailRes.status === 'fulfilled' ? detailRes.value : null
      visits.value = Array.isArray(detail?.visits) ? detail.visits : []
      archiveFeatures.value = Array.isArray(detail?.features) ? detail.features : null
      const followList =
        followRes.status === 'fulfilled' && Array.isArray(followRes.value) ? followRes.value : []
      followUps.value = followList.slice().sort((a, b) => new Date(a.scheduledAt) - new Date(b.scheduledAt))
      const assessments =
        assessRes.status === 'fulfilled' && Array.isArray(assessRes.value?.items) ? assessRes.value.items : []
      reportLibrary.value = assessments
      const tasks = taskRes.status === 'fulfilled' && Array.isArray(taskRes.value?.items) ? taskRes.value.items : []
      const taskById = new Map(tasks.map((task) => [task.taskId, task]))

      const events = []
      const subject = detail?.subject || current.subject

      if (subject?.createdAt) {
        events.push({
          key: 'SUBJECT-' + subject.id,
          type: 'SUBJECT',
          at: subject.createdAt,
          timeLabel: formatTime(subject.createdAt),
          color: '#909399',
          icon: DocumentAdd,
          typeLabel: '建档',
          summary: `建档 ${subject.subjectCode || ''}`.trim(),
          detail: `别名 ${subject.alias || '—'} · 数据版本 ${subject.dataVersion || '—'}`
        })
      }

      for (const visit of visits.value) {
        events.push({
          key: 'VISIT-' + visit.id,
          type: 'VISIT',
          at: visit.visitDate,
          timeLabel: formatDate(visit.visitDate),
          color: '#13c2c2',
          icon: FirstAidKit,
          typeLabel: '就诊',
          summary: `就诊 ${visit.visitCode || ''}`.trim(),
          detail: [
            visit.mmse !== null && visit.mmse !== undefined ? `MMSE ${visit.mmse}` : '',
            visit.moca !== null && visit.moca !== undefined ? `MoCA ${visit.moca}` : '',
            visit.cdrSb !== null && visit.cdrSb !== undefined ? `CDR-SB ${visit.cdrSb}` : ''
          ]
            .filter(Boolean)
            .join(' · '),
          visit
        })
      }

      for (const assessment of assessments) {
        const task = taskById.get(assessment.taskId)
        const level = assessment.riskLevel || 'UNAVAILABLE'
        events.push({
          key: 'ASSESSMENT-' + assessment.assessmentId,
          type: 'ASSESSMENT',
          at: assessment.createdAt,
          timeLabel: formatTime(assessment.createdAt),
          color: level === 'HIGH' ? '#f56c6c' : '#409eff',
          icon: DataAnalysis,
          typeLabel: '评估',
          summary: `评估 #${assessment.assessmentId} · ${formatScore(assessment)} · ${riskLabel(level)}`,
          detail: `任务 #${assessment.taskId}${
            task?.status ? ` · 任务状态 ${taskStatusLabel(task.status)}` : ''
          } · 复核 ${reviewStatusLabel(assessment.reviewStatus)}`,
          statusType: level,
          assessmentId: assessment.assessmentId,
          raw: assessment
        })
      }

      for (const followUp of followList) {
        const overdue =
          followUp.status === 'PLANNED' &&
          followUp.scheduledAt &&
          new Date(followUp.scheduledAt).getTime() < Date.now()
        events.push({
          key: 'FOLLOWUP-' + followUp.id,
          type: 'FOLLOWUP',
          at: followUp.scheduledAt,
          timeLabel: formatTime(followUp.scheduledAt),
          color: followUp.status === 'CANCELLED' ? '#909399' : overdue ? '#f56c6c' : '#67c23a',
          icon: Timer,
          typeLabel: '随访',
          summary: `随访：${followUp.purpose || '未填写目的'}`,
          detail: overdue ? '已逾期' : '',
          statusType: followUp.status,
          statusLabel: followUpStatusLabel(followUp.status),
          followUp
        })
      }

      baseEvents.value = events
      current.history = createArchiveHistory(assessments)
      loadArchiveTab(drawerTab.value)
    } catch {
      if (isCurrent()) clearBase()
    } finally {
      if (isCurrent()) {
        timelineLoading.value = false
        followUpLoading.value = false
      }
    }
  }

  async function loadArchiveTab(tab) {
    const current = archive
    const history = current?.history
    if (!history || !isOpen(current)) return
    const isCurrent = () => isOpen(current) && current.history === history
    if (tab === 'reports') {
      const windows = await history.windows()
      if (isCurrent()) reportWindows.value = { ...reportWindows.value, ...windows }
    } else if (tab === 'lifecycle' && !reviewHistoryLoading.value) {
      reviewHistoryLoading.value = true
      try {
        const { items, failedCount } = await history.reviews()
        if (!isCurrent()) return
        reviewHistoryFailedCount.value = failedCount
        reviewEvents.value = items.map(review => {
          const label = reviewStatusLabel(review.decision)
          return {
            key: 'REVIEW-' + review.id,
            type: 'REVIEW',
            at: review.reviewedAt,
            timeLabel: formatTime(review.reviewedAt),
            color: '#b37feb',
            icon: ChatDotRound,
            typeLabel: '复核',
            summary: `复核 #${review.assessmentId}：${label}`,
            detail: review.comment ? String(review.comment).slice(0, 80) : '',
            comment: review.comment,
            statusLabel: label,
            statusType: review.decision,
            reviewerName: review.reviewerName,
            assessmentId: review.assessmentId
          }
        })
      } finally {
        if (isCurrent()) reviewHistoryLoading.value = false
      }
    }
  }

  async function selectEvent(event) {
    activeEvent.value = event
    const current = archive
    const history = current?.history
    if (!history || event.type !== 'ASSESSMENT' || !event.assessmentId) return

    const isCurrent = () => isOpen(current) && current.history === history && activeEvent.value?.key === event.key
    assessmentDetailLoading.value = true
    assessmentDetail.value = null
    try {
      const detail = await history.detail(event.assessmentId)
      if (isCurrent()) assessmentDetail.value = detail
    } catch {
      if (isCurrent()) assessmentDetail.value = null
    } finally {
      if (isCurrent()) assessmentDetailLoading.value = false
    }
  }

  async function openPreview(item) {
    const current = archive
    const history = current?.history
    if (!history || !item?.assessmentId) return
    const isCurrent = () => isOpen(current) && current.history === history && previewOpen.value
      && previewItem.value?.assessmentId === item.assessmentId

    previewItem.value = item
    previewOpen.value = true
    previewLoading.value = true
    previewDetail.value = null
    previewWindow.value = null
    try {
      const detailRequest = history.detail(item.assessmentId)
      const taskId = item.taskId || (await detailRequest)?.taskId
      const [detail, window] = await Promise.all([
        detailRequest, history.predictionWindow(taskId).catch(() => null)
      ])
      if (isCurrent()) {
        previewDetail.value = detail
        previewWindow.value = window
        if (taskId) reportWindows.value[taskId] = window
      }
    } catch {
      if (isCurrent()) previewDetail.value = null
    } finally {
      if (isCurrent()) previewLoading.value = false
    }
  }

  watch([drawerTab, () => selected.value?.id, reportScope, drawerOpen], ([tab]) => {
    const current = archive
    if (!current || !isOpen(current)) return
    if (tab === 'research') loadResearchArchive(current)
    else loadArchiveTab(tab)
  })

  watch(drawerOpen, open => {
    if (open) return
    clearArchive()
    drawerTab.value = 'overview'
  })

  onScopeDispose(() => { archive = null })

  return {
    visits, archiveFeatures, followUps, followUpLoading, subjectCapabilities,
    drawerTab, researchArchive, researchLoading, researchError, reportLibrary, reportWindows,
    timeline, timelineLoading, activeEvent, assessmentDetail, assessmentDetailLoading,
    reviewHistoryLoading, reviewHistoryFailedCount, previewOpen, previewItem, previewDetail,
    previewLoading, previewWindow, openArchive, loadTimeline,
    retryReviewHistory: () => loadArchiveTab('lifecycle'), selectEvent, openPreview
  }
}
