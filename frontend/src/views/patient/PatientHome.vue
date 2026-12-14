<template>
  <div class="patient-home">
    <div class="patient-grid">
      <section class="hcard hcard--visit" aria-labelledby="visit-title">
        <h1 id="visit-title" class="hcard__label">{{ selectedAppointmentId ? '复诊详情' : '下次复诊' }}</h1>
        <p class="hcard__value" :class="{ 'is-empty': !appointment }" aria-live="polite">
          {{ followUpText }}
        </p>
        <p v-if="followUpState === 'ready' && followUp?.bound === false" class="hcard__note">
          请联系医院核对档案。绑定后，这里会显示复诊安排。
        </p>
        <p v-if="appointment?.purpose" class="hcard__note">
          <strong>复诊事项</strong> {{ appointment.purpose }}
        </p>
        <template v-if="appointment">
          <dl class="visit-details">
            <div><dt>去哪里</dt><dd>{{ appointment.visitLocation || '请查看医院通知或联系就诊科室。' }}</dd></div>
            <div><dt>带什么</dt><dd>{{ appointment.preparation || '暂无具体准备事项，请以医院通知为准。' }}</dd></div>
          </dl>
          <p v-if="responseText" class="hcard__note booking-feedback" role="status">{{ responseText }}</p>
          <p v-if="bookingError" class="hcard__note booking-error" role="alert">{{ bookingError }}</p>
          <div v-if="appointment.canRespond && !rescheduleOpen && !waitingForClinic" class="booking-actions">
            <button v-if="appointment.responseStatus !== 'CONFIRMED'" type="button" class="booking-button primary"
              :disabled="bookingBusy" @click="sendResponse('CONFIRM')">确认按时复诊</button>
            <button type="button" class="booking-button" :disabled="bookingBusy" @click="openReschedule">申请改期</button>
          </div>
          <form v-if="appointment.canRespond && rescheduleOpen && !waitingForClinic" class="booking-form" @submit.prevent="sendResponse('REQUEST_RESCHEDULE')">
            <label for="reschedule-note">希望什么时候复诊（选填）</label>
            <textarea id="reschedule-note" ref="rescheduleInput" v-model="rescheduleNote" maxlength="280" rows="3"
              aria-describedby="reschedule-hint" />
            <p id="reschedule-hint" class="hcard__note">请填写方便到院的日期或时段。医院回复前，原复诊时间仍然有效。</p>
            <div class="booking-actions">
              <button type="submit" class="booking-button primary" :disabled="bookingBusy">提交改期申请</button>
              <button type="button" class="booking-button" :disabled="bookingBusy" @click="rescheduleOpen = false">返回</button>
            </div>
          </form>
        </template>
        <div v-if="selectedAppointmentId" class="booking-actions">
          <button type="button" class="booking-button" :disabled="bookingBusy" @click="selectAppointment(null)">返回下次复诊</button>
        </div>
        <details v-else-if="otherAppointments.length" class="research-notes">
          <summary>其他复诊和医院回复</summary>
          <ul class="appointment-list">
            <li v-for="item in otherAppointments" :key="item.id">
              <button type="button" class="booking-button" :disabled="bookingBusy" @click="selectAppointment(item.id)">
                {{ formatDateTime(item.scheduledAt) }} · {{ item.purpose }} · {{ appointmentState(item) }}
              </button>
            </li>
          </ul>
        </details>
        <p v-if="followUp?.overdueCount > 0" class="hcard__note">
          有 {{ followUp.overdueCount }} 次复诊已过原定时间，请向医院确认安排。
        </p>
        <el-button v-if="followUpState === 'degraded'" class="hcard__retry" @click="loadFollowUp">
          重新读取复诊安排
        </el-button>
      </section>

      <section class="hcard hcard--research" aria-labelledby="research-title">
        <div class="hcard__heading">
          <h2 id="research-title" class="hcard__label">医生说明</h2>
          <span class="research-use">研究资料，仅供参考</span>
        </div>
        <div v-if="research?.publishedMessage" class="patient-message" aria-live="polite">
          <p class="published-note">{{ research.publishedMessage }}</p>
          <p v-if="research.publishedAt" class="hcard__note">发布于 {{ formatDateTime(research.publishedAt) }}</p>
        </div>
        <p v-else class="hcard__status" aria-live="polite">{{ researchText }}</p>
        <el-button v-if="researchState === 'degraded'" class="hcard__retry" @click="loadResearch">重新加载</el-button>
        <p v-if="research?.subjectCode" class="hcard__note">
          当前查看的档案 {{ research.alias && research.alias !== research.subjectCode ? research.alias + "（" + research.subjectCode + "）" : research.subjectCode }}
        </p>
      </section>

    </div>

    <div class="print-actions">
      <div>
        <p role="status">{{ printHint }}</p>
      </div>
      <el-button size="large" :icon="Printer" :disabled="!printReady" @click="printSummary">打印摘要 / 保存 PDF</el-button>
    </div>
    <div class="patient-grid patient-grid--support">
      <section class="hcard" aria-labelledby="doctor-title">
        <h2 id="doctor-title" class="hcard__label">联系医院</h2>
        <p v-if="doctorState === 'loading'" class="hcard__note" role="status">正在读取联系方式…</p>
        <template v-else-if="doctorState === 'degraded'">
          <p class="hcard__note" role="status">暂时无法读取联系方式。</p>
          <el-button class="hcard__retry" @click="loadDoctor">重新读取联系方式</el-button>
        </template>
        <template v-else>
          <p v-if="doctor?.name" class="hcard__value">{{ doctor.name }}</p>
          <p v-if="doctor?.department || doctor?.officeHours" class="hcard__note">
            {{ [doctor.department, doctor.officeHours].filter(Boolean).join(' · ') }}
          </p>
          <a v-if="phoneNumber" class="call-link" :href="`tel:${phoneNumber}`">拨打电话 <span>{{ doctor.phone }}</span></a>
          <p v-else class="hcard__note">这里暂未提供联系电话。请查看医院的复诊通知或联系原就诊科室。</p>
        </template>
      </section>
      <section class="hcard hcard--memo-entry" aria-labelledby="memo-entry-title">
        <h2 id="memo-entry-title" class="hcard__label">我的备忘</h2>
        <p v-if="memoState === 'loading'" class="hcard__note" role="status">正在读取备忘…</p>
        <template v-else-if="memoState === 'ready'">
          <p v-if="memoCount === 0" class="hcard__note">还没有备忘。点下面的按钮记下想记住的事。</p>
          <p v-else class="hcard__note">已有 {{ memoCount }} 条备忘。可将备忘生成卡片，方便复习。</p>
        </template>
        <div v-else class="hcard__note" role="status">
          暂时无法读取备忘数量。
          <el-button text class="hcard__retry" @click="loadMemos">重新读取</el-button>
        </div>
        <div class="memo-entry-actions">
          <el-button type="primary" size="large" @click="$router.push('/patient/memos')">进入我的备忘</el-button>
        </div>
      </section>

    </div>

    <section class="hcard hcard--services" aria-labelledby="services-title">
      <h2 id="services-title" class="hcard__label">常用服务</h2>
      <div class="service-actions">
        <el-button size="large" :icon="Calendar" @click="$router.push('/patient/follow-up')">复诊自助</el-button>
        <el-button size="large" :icon="Clock" @click="$router.push('/patient/timeline')">健康时间轴</el-button>
        <el-button size="large" :icon="Lock" @click="$router.push('/patient/consent')">授权中心</el-button>
      </div>
    </section>

    <PrintSheet patient title="个人健康与复诊摘要" kind="患者留存"
      :identity="printReady && research?.subjectCode ? '档案 ' + research.subjectCode : '本人健康档案'"
      notice="研究资料仅供参考，不能替代诊断。复诊安排如有变动，请以医院最新通知为准。请妥善保管本页。">
      <p v-if="!printReady" role="status">资料尚未就绪，请返回首页核对后再打印。</p>
      <template v-else>
        <h2>下次复诊</h2>
        <template v-if="nextVisit">
          <p class="print-lead">{{ formatDateTime(nextVisit.scheduledAt, { weekday: 'long' }) }}</p>
          <p>{{ appointmentState(nextVisit) }}</p>
          <table><tbody>
            <tr v-if="nextVisit.purpose"><th scope="row">复诊事项</th><td>{{ nextVisit.purpose }}</td></tr>
            <tr><th scope="row">去哪里</th><td>{{ nextVisit.visitLocation || '请联系就诊科室确认。' }}</td></tr>
            <tr><th scope="row">带什么</th><td>{{ nextVisit.preparation || '请以医院通知为准。' }}</td></tr>
          </tbody></table>
        </template>
        <p v-else>{{ noUpcomingVisit }}</p>
        <p v-if="followUp?.overdueCount">有 {{ followUp.overdueCount }} 次复诊已过原定时间，请联系医院确认。</p>
        <h2>医生说明</h2>
        <p>{{ research?.publishedMessage || researchText }}</p>
        <p v-if="research?.publishedMessage && research.publishedAt">发布于 {{ formatDateTime(research.publishedAt) }}</p>
        <h2>联系医院</h2>
        <p v-if="doctorState === 'degraded'">暂时无法读取联系方式，请查看医院通知。</p>
        <template v-else>
          <p>{{ [doctor?.department, doctor?.name, doctor?.officeHours].filter(Boolean).join(' · ') }}</p>
          <p>{{ phoneNumber ? '联系电话 ' + doctor.phone : '请查看医院通知或联系原就诊科室。' }}</p>
        </template>
      </template>
    </PrintSheet>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import PrintSheet from '@/components/common/PrintSheet.vue'
import { Printer, Calendar, Clock, Lock } from '@element-plus/icons-vue'
import { getMyDoctor, getMyFollowUp, getResearchSummary, respondToFollowUp, getMyMemoSummary } from '@/api/patients.js'
import { noPatientArchive, noUpcomingVisit, visitUnavailable } from '@/utils/patientFollowUpStatus.js'
import { formatDateTime } from '@/utils/datetime.js'

const doctor = ref(null)
const doctorState = ref('loading')
const followUp = ref(null)
const followUpState = ref('loading')
const research = ref(null)
const researchState = ref('loading')
const memoCount = ref(0)
const memoState = ref('loading')
const bookingBusy = ref(false)
const bookingError = ref('')
const rescheduleOpen = ref(false)
const rescheduleNote = ref('')
const rescheduleInput = ref(null)
const selectedAppointmentId = ref(null)
const otherAppointments = computed(() => (followUp.value?.appointments || []).filter(row => row.id !== followUp.value?.next?.id))
const appointment = computed(() => selectedAppointmentId.value == null ? followUp.value?.next
  : followUp.value?.appointments?.find(row => row.id === selectedAppointmentId.value))

const waitingForClinic = computed(() => appointment.value?.responseStatus === 'RESCHEDULE_REQUESTED')
const responseMessages = {
  CONFIRMED: '您已确认按时复诊。',
  RESCHEDULE_REQUESTED: '改期申请已提交，正在等医院处理。原复诊时间仍然有效。',
  RESCHEDULE_DECLINED: '医院回复：暂时无法改期，请按原时间复诊。',
}
function appointmentState(item) {
  if (item.status === 'CANCELLED') return '医院已取消本次复诊，请留意新的安排。'
  if (item.status === 'COMPLETED') return '本次复诊已完成。'
  if (!item.canRespond) return '原复诊时间已过，请联系医院确认。'
  return responseMessages[item.responseStatus] || (item.rescheduled ? '医院已更新复诊时间，请确认新安排。' : '待确认')
}
const responseText = computed(() => appointment.value ? appointmentState(appointment.value) : '')

function selectAppointment(id) {
  selectedAppointmentId.value = id
  bookingError.value = ''
  rescheduleOpen.value = false
  rescheduleNote.value = ''
}

async function openReschedule() {
  bookingError.value = ''
  rescheduleNote.value = ''
  rescheduleOpen.value = true
  await nextTick()
  rescheduleInput.value?.focus()
}

async function sendResponse(action) {
  const current = appointment.value
  if (!current?.canRespond || bookingBusy.value) return
  bookingBusy.value = true
  bookingError.value = ''
  try {
    followUp.value = await respondToFollowUp(current.id, current.appointmentRevision, action, rescheduleNote.value.trim())
    rescheduleOpen.value = false
  } catch (problem) {
    bookingError.value = problem?.message || '提交失败，请稍后再试。'
    if (problem?.status === 409 || problem?.code === 409) {
      rescheduleOpen.value = false
      await loadFollowUp()
    }
  } finally {
    bookingBusy.value = false
  }
}

const followUpText = computed(() => {
  if (followUpState.value === 'loading') return '正在读取复诊安排…'
  if (followUpState.value === 'degraded') return visitUnavailable
  if (followUp.value?.bound === false) return noPatientArchive
  if (appointment.value?.scheduledAt) {
    return formatDateTime(appointment.value.scheduledAt, { weekday: 'long' })
  }
  return noUpcomingVisit
})

const researchMessages = {
  NO_TASK: '目前还没有研究评估结论。',
  IN_PROGRESS: '评估正在进行。医生发布说明后，您可在这里查看。',
  PENDING: '医生正在复核。医生发布说明后，您可在这里查看。',
  NEEDS_DATA: '评估还需要补充资料。如需您配合，请留意医院通知。',
  REJECTED: '本次评估未通过复核。如有疑问，请联系医院。',
  CONFIRMED: '医生已完成复核，目前没有可查看的说明。',
  UNAVAILABLE: '本次评估暂未提供结果。如有疑问，请联系医院。',
}

const researchText = computed(() => {
  if (researchState.value === 'loading') return '正在读取医生说明…'
  if (researchState.value === 'degraded') return '暂时无法读取医生说明，请稍后重试。'
  if (!research.value?.subjectCode) return '绑定健康档案后，可在这里查看医生发布的说明。'
  return researchMessages[research.value.state] ?? '目前没有可查看的医生说明。'
})

const phoneNumber = computed(() => {
  const phone = String(doctor.value?.phone || '').replace(/[\s()-]/g, '')
  return /^\+?\d{3,20}$/.test(phone) ? phone : ''
})

async function loadSection(request, data, state) {
  data.value = null
  state.value = 'loading'
  try {
    data.value = await request()
    state.value = 'ready'
  } catch {
    state.value = 'degraded'
  }
}

const loadFollowUp = () => loadSection(getMyFollowUp, followUp, followUpState)
const loadDoctor = () => loadSection(getMyDoctor, doctor, doctorState)
const loadResearch = () => loadSection(getResearchSummary, research, researchState)

const loadMemos = () => loadSection(
  async () => (await getMyMemoSummary()).totalMemos, memoCount, memoState
)

const nextVisit = computed(() => {
  const next = followUp.value?.next
  return next?.scheduledAt && !['CANCELLED', 'COMPLETED'].includes(next.status) ? next : null
})
const printHint = computed(() => {
  if (bookingBusy.value || [followUpState, doctorState, researchState].some(state => state.value === 'loading')) {
    return '正在更新摘要，请稍候。'
  }
  if (followUpState.value !== 'ready' || researchState.value !== 'ready') return '请先重新读取复诊安排和医生说明。'
  if (followUp.value?.bound !== true) return '绑定健康档案后可以打印摘要。'
  return '摘要只列下次复诊、医生说明和联系方式。'
})
const printReady = computed(() => !bookingBusy.value && followUpState.value === 'ready' &&
  followUp.value?.bound === true && researchState.value === 'ready' && doctorState.value !== 'loading')
function printSummary() {
  if (printReady.value) window.print()
}

onMounted(() => {
  loadFollowUp()
  loadDoctor()
  loadResearch()
  loadMemos()
})
</script>

<style scoped>
.patient-home {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.print-actions {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}
.print-actions p { font-size: 1rem; color: var(--muted); line-height: 1.6; margin: 6px 0 0; }
.print-actions .el-button, .service-actions .el-button { min-height: 48px; margin: 0; }
@media (max-width: 600px) {
  .print-actions .el-button, .service-actions .el-button { width: 100%; }
}

.patient-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 20px;
}

@media (min-width: 900px) {
  .patient-grid {
    grid-template-columns: minmax(0, 1.2fr) minmax(0, 1fr);
  }
  .patient-grid--support {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.hcard {
  min-width: 0;
  padding: clamp(18px, 4vw, 28px);
  overflow-wrap: anywhere;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--r-xl);
  box-shadow: var(--shadow-card);
}

.hcard--visit { border-top: 3px solid var(--brand-700); }
.hcard--visit .hcard__value:not(.is-empty) { color: var(--brand-700); }
.visit-details > div { display: grid; grid-template-columns: 4em minmax(0, 1fr); gap: 8px; }
.visit-details { border-block: 1px solid var(--line); padding-block: 14px; }
.published-note { border-left: 4px solid var(--brand-600); padding: 12px 16px; background: var(--bg-soft); }
.service-actions .el-button { flex: 1 1 10rem; }
@media (max-width: 600px) {
  .service-actions .el-button { flex-basis: 100%; }
  .print-actions p { font-size: .95rem; }
  .print-actions .el-button { min-height: 48px; height: auto; padding: 12px; }
}
.hcard--research { border-top: 3px solid var(--brand-600); }

.memo-entry-actions {
  margin-top: 16px;
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}

.service-actions {
  margin-top: 16px;
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}

.hcard__heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 16px;
  margin-bottom: 12px;
}

.hcard__heading .hcard__label {
  margin: 0;
}

.hcard__label {
  margin: 0 0 12px;
  font-size: 1.25rem;
  font-weight: 700;
  color: var(--ink);
}

.hcard__status {
  margin: 0;
  font-size: 1.25rem;
  line-height: 1.5;
  font-weight: 700;
  color: var(--brand-700);
}

.hcard__value {
  margin: 0;
  font-size: clamp(1.5rem, 4.2vw, 1.875rem);
  font-weight: 700;
  color: var(--ink);
  line-height: 1.5;
}

.hcard__value.is-empty {
  font-size: 1.25rem;
  color: var(--muted);
}

.hcard__note,
.research-notes {
  margin: 12px 0 0;
  font-size: 1.125rem;
  line-height: 1.65;
  color: var(--muted);
}

.patient-message { margin-top: 1rem; font-size: 1.125rem; line-height: 1.65; }
.patient-message p { white-space: pre-wrap; }

.research-notes summary {
  padding: 10px 0;
  cursor: pointer;
  color: var(--brand-700);
}

.research-use {
  color: var(--muted);
  font-size: 1rem;
}

.hcard__retry {
  margin-top: 14px;
  min-height: 48px;
  max-width: 100%;
  white-space: normal;
}

.visit-details { display: grid; gap: .75rem; margin: 1rem 0; font-size: 1.125rem; line-height: 1.5; }
.visit-details dt, .booking-form label { color: var(--ink); font-weight: 700; }
.visit-details dd { margin: 0; color: var(--muted); white-space: pre-line; }
.booking-actions { display: flex; flex-wrap: wrap; gap: 12px; margin-top: 16px; }
.appointment-list { padding: 0; list-style: none; }
.appointment-list li + li { margin-top: .6rem; }
.appointment-list button { text-align: start; overflow-wrap: anywhere; }
.booking-button { min-height: 48px; max-width: 100%; padding: .6rem 1rem; border: 1px solid var(--brand-700);
  border-radius: 8px; background: var(--surface); color: var(--brand-700); font: inherit; font-size: 1rem; cursor: pointer; }
.booking-button.primary { background: var(--brand-700); color: white; }
.booking-button:focus-visible, .booking-form textarea:focus-visible { outline: 3px solid var(--ink); outline-offset: 3px; }
.booking-button:disabled { opacity: .65; cursor: wait; }
.booking-form { margin-top: 16px; }
.booking-form textarea { display: block; box-sizing: border-box; width: 100%; min-height: 68px; margin-top: 8px;
  padding: .65rem; border: 1px solid var(--muted); border-radius: 8px; font: inherit; font-size: 1rem; resize: vertical; }
.booking-feedback { color: var(--ink); font-weight: 650; }
.booking-error { color: var(--el-color-danger-dark-2); }
@media (max-width: 440px) {
  .booking-actions { flex-direction: column; }
  .booking-actions .booking-button { width: 100%; }
}


.call-link {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 0 10px;
  margin-top: 16px;
  padding: 10px 14px;
  min-height: 56px;
  font-size: 1.25rem;
  font-weight: 700;
  color: #fff;
  background: var(--brand-700);
  border-radius: var(--r-lg);
  text-align: center;
}

.call-link:focus-visible,
.research-notes summary:focus-visible {
  outline: 3px solid var(--brand-700);
  outline-offset: 4px;
}

</style>
