<template>
  <div class="doctor-home">
    <PageHeader
      title="医生工作台"
      subtitle="今天需要处理的复核、随访、质控和报告，按负责档案聚合。"
      :terms="['review', 'followup']"
    >
      <template #extra>
        <el-button v-if="workbench" :aria-pressed="byArchive" @click="byArchive = !byArchive">
          {{ byArchive ? '按任务查看' : '按档案查看' }}
        </el-button>
        <el-button @click="router.push('/subjects')">我的患者</el-button>
        <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <el-alert
      v-if="loadError"
      :title="loadError"
      type="warning"
      show-icon
      :closable="false"
      class="load-alert"
    />

    <div v-if="loading && !workbench" class="queue-grid">
      <el-skeleton v-for="n in 5" :key="n" :rows="4" animated class="queue-skeleton" />
    </div>

    <ArchiveQueues v-else-if="byArchive && workbench" :workbench="workbench" :cards="cards"
      :key="workbench.generatedAt" @open="goQueueItem" />
    <div v-else-if="workbench" class="queue-grid">
      <section v-if="totalHighRisk > 0" class="queue-card queue-card--risk">
        <header class="queue-card__head">
          <span class="queue-card__label"><el-icon><Warning /></el-icon>高危未复核</span>
          <strong class="queue-card__count">{{ totalHighRisk }}</strong>
        </header>
        <p class="queue-card__hint">研究复核与旧规则复核分开统计，不混算。</p>
        <div class="split-links">
          <button type="button" class="split-link" @click="go(workbench.highRiskResearch.target)">
            <span>研究复核</span><b>{{ workbench.highRiskResearch.count }}</b>
          </button>
          <button type="button" class="split-link" @click="go(workbench.highRiskLegacy.target)">
            <span>旧规则复核</span><b>{{ workbench.highRiskLegacy.count }}</b>
          </button>
        </div>
        <ul class="queue-items">
          <li v-for="item in highRiskItems" :key="item.target">
            <button type="button" @click="go(item.target)">
              <span class="queue-items__main">{{ item.alias || item.subjectCode }}</span>
              <span class="queue-items__side">{{ item.title }}</span>
            </button>
          </li>
        </ul>
      </section>

      <p v-else class="queue-normal"><el-icon><CircleCheck /></el-icon>当前没有高危未复核</p>

      <section v-for="card in cards" :key="card.key" class="queue-card">
        <header class="queue-card__head">
          <span class="queue-card__label">
            <el-icon><component :is="card.icon" /></el-icon>{{ card.label }}
          </span>
          <strong class="queue-card__count">{{ card.queue.count }}</strong>
        </header>
        <p class="queue-card__hint">{{ card.hint }}</p>
        <ul class="queue-items">
          <li v-for="item in card.queue.items" :key="item.target + item.subjectId">
            <button type="button" @click="goQueueItem(card.key, item)">
              <span class="queue-items__main">{{ item.alias || item.subjectCode }}</span>
              <span v-if="card.key === 'quality'" class="queue-items__side" :title="item.detail">
                {{ qualitySummary(item.detail || item.title) }}
              </span>
              <span v-else class="queue-items__side">{{ item.detail || item.title }}</span>
            </button>
          </li>
          <li v-if="!card.queue.items.length" class="queue-items__empty">{{ card.empty }}</li>
        </ul>
        <template v-if="card.key === 'pendingReview'">
          <button type="button" class="queue-card__all" @click="go(card.queue.target)">研究待复核</button>
          <button type="button" class="queue-card__all"
            @click="go('/reviews?tab=legacy&managedOnly=true&status=PENDING')">旧规则待复核</button>
        </template>
        <button v-else type="button" class="queue-card__all" @click="go(card.queue.target)">
          查看全部<el-icon><ArrowRight /></el-icon>
        </button>
      </section>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  ArrowRight,
  CircleCheck,
  Document,
  DocumentChecked,
  FirstAidKit,
  Refresh,
  Timer,
  Warning,
  WarningFilled
} from '@element-plus/icons-vue'
import ArchiveQueues from '@/components/assessment/ArchiveQueues.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import { getDoctorWorkbench } from '@/api/dashboard.js'
import { featureFields } from '@/components/subject/featureFields.js'

const router = useRouter()
const loading = ref(true)
const loadError = ref('')
const workbench = ref(null)
const byArchive = ref(false)

const totalHighRisk = computed(
  () =>
    Number(workbench.value?.highRiskResearch?.count || 0) +
    Number(workbench.value?.highRiskLegacy?.count || 0)
)

const highRiskItems = computed(() => [
  ...(workbench.value?.highRiskResearch?.items || []),
  ...(workbench.value?.highRiskLegacy?.items || [])
].slice(0, 4))

const cards = computed(() => [
  {
    key: 'pendingReview',
    label: '待复核结果',
    icon: Document,
    queue: workbench.value?.pendingReview || emptyQueue('pendingReview'),
    hint: '旧规则与研究结果合并统计；高风险仍单独置顶。',
    empty: '没有待复核结果。'
  },
  {
    key: 'followUps',
    label: '随访逾期',
    icon: Timer,
    queue: workbench.value?.followUpOverdue || emptyQueue('followUpOverdue'),
    hint: '截至昨天仍未处理的随访，按北京时间统计。',
    empty: '没有逾期随访。'
  },
  {
    key: 'quality',
    label: '质控异常',
    icon: FirstAidKit,
    queue: workbench.value?.qualityExceptions || emptyQueue('qualityExceptions'),
    hint: '当前负责档案的最新质控为需关注或阻断。',
    empty: '没有质控异常。'
  },
  {
    key: 'reports',
    label: '报告待签字',
    icon: DocumentChecked,
    queue: workbench.value?.reportsUnsigned || emptyQueue('reportsUnsigned'),
    hint: '结果已确认，但还没有发布给患者的说明。',
    empty: '没有待签字报告。'
  },
  {
    key: 'failures',
    label: '评估失败/宿主不可用',
    icon: WarningFilled,
    queue: workbench.value?.failedAssessments || emptyQueue('failedAssessments'),
    hint: '评估任务失败，需检查输入或评估服务。',
    empty: '没有失败任务。'
  }
].sort((left, right) => Number(right.queue.count > 0) - Number(left.queue.count > 0)))

function emptyQueue(key) {
  return { key, count: 0, items: [], target: '' }
}

function go(target) {
  if (target) router.push(target)
}

function goQueueItem(key, item) {
  if (key === 'quality' && item.subjectId) {
    router.push({ name: 'QcList', query: { status: 'ISSUES', subjectId: item.subjectId } })
    return
  }
  go(item.target)
}

function qualitySummary(value) {
  if (!value) return '请查看档案的质控记录'
  let items = [value]
  try {
    const parsed = JSON.parse(value)
    if (Array.isArray(parsed)) items = parsed
  } catch {
    // Older workbench responses may already contain a readable message.
  }
  const issues = items.filter(item => typeof item === 'string' && item.trim())
  const translated = issues.map(issue => issue.replace(
    /\b[A-Z][A-Z0-9_]+\b/g, key => featureFields[key]?.label || key
  ))
  return translated.join('、') || '请查看档案的质控记录'
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    workbench.value = await getDoctorWorkbench({ limit: 5 })
  } catch (problem) {
    workbench.value = null
    loadError.value = problem?.message || '工作台待办读取失败，请稍后刷新重试。'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.doctor-home {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.load-alert {
  border-radius: var(--r-lg);
}

.queue-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.queue-normal {
  display: flex; grid-column: 1 / -1; align-items: center; gap: 8px;
  margin: 0; padding: 9px 12px; border: 1px solid var(--line); border-radius: var(--r-sm);
  color: var(--ink-700); background: var(--surface); font-size: .87rem;
}
.queue-normal .el-icon { color: var(--success); }

.queue-skeleton {
  padding: 18px;
  background: #fff;
  border: 1px solid var(--line);
  border-radius: var(--r-lg);
}

.queue-card {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 8px;
  padding: 16px 18px;
  background: #fff;
  border: 1px solid var(--line);
  border-radius: var(--r-lg);
  box-shadow: var(--shadow-card);
}

.queue-card--risk {
  grid-column: span 2;
  background: linear-gradient(135deg, #fff 0%, #fff8f6 100%);
  border-color: rgba(198, 40, 40, 0.18);
}

.queue-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.queue-card__label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink);
}

.queue-card__count {
  font-family: var(--font-display);
  font-size: 30px;
  line-height: 1;
  color: var(--ink);
}

.queue-card--risk .queue-card__count {
  color: #b42318;
}

.queue-card__hint {
  margin: 0;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.5;
}

.split-links {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.split-link {
  display: flex;
  min-height: 42px;
  align-items: center;
  justify-content: space-between;
  padding: 8px 10px;
  color: var(--ink);
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  cursor: pointer;
  text-align: left;
}

.split-link span {
  font-size: 12px;
}

.split-link b {
  color: #b42318;
  font-size: 18px;
}

.queue-items {
  display: flex;
  min-height: 0;
  flex-direction: column;
  gap: 1px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.queue-items li {
  min-width: 0;
}

.queue-items button {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 7px 2px;
  color: inherit;
  background: transparent;
  border: 0;
  border-top: 1px solid var(--line);
  cursor: pointer;
  text-align: left;
}

.queue-items button:hover .queue-items__main {
  color: var(--brand);
}

.queue-items__main {
  overflow: hidden;
  color: var(--ink);
  font-size: 12px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.queue-items__side {
  overflow: hidden;
  max-width: 52%;
  color: var(--muted);
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.queue-items__empty {
  padding: 9px 2px;
  color: var(--soft);
  font-size: 12px;
}

.queue-card__all {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  align-self: flex-start;
  margin-top: auto;
  padding: 4px 0;
  color: var(--brand);
  background: transparent;
  border: 0;
  cursor: pointer;
  font-size: 12px;
}

@media (max-width: 900px) {
  .queue-grid {
    grid-template-columns: 1fr;
  }

  .queue-card--risk {
    grid-column: auto;
  }
}

@media (max-width: 480px) {
  .queue-items button {
    align-items: flex-start;
    flex-direction: column;
    gap: 2px;
  }

  .queue-items__side {
    max-width: 100%;
  }
}
</style>
