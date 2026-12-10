<template>
  <DataCard v-if="visible" title="验证病例待办" subtitle="按当前角色展示需要处理的验证病例；每次流转都记录审计。" padding="none">
    <template #header-extra>
      <el-button v-if="user.hasRole('DOCTOR')" text type="primary"
        @click="router.push('/reviews?tab=research')">研究复核</el-button>
      <el-button text type="primary" :loading="loading" @click="load">刷新待办</el-button>
    </template>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <el-skeleton v-else-if="loading && items.length === 0" :rows="3" animated />
    <p v-else-if="compact && items.length === 0" class="todo-empty">当前没有待处理的验证病例。</p>
    <el-empty v-else-if="items.length === 0" description="当前没有待处理的验证病例。" :image-size="80" />
    <div v-else class="todo-list">
      <button v-for="item in items" :key="item.enrollmentId" class="todo-row" @click="open(item)">
        <span class="todo-row__main">
          <strong>{{ item.subjectCode }}</strong>
          <span>{{ item.alias || '未命名档案' }} · {{ item.project }}</span>
        </span>
        <span class="todo-row__state">
          <el-tag size="small" effect="light">{{ statusLabel(item.status) }}</el-tag>
          <span>{{ actionLabel(item.nextAction) }}</span>
        </span>
        <span class="todo-row__arrow">›</span>
      </button>
    </div>
    <ValidationWorkflowPanel
      v-model="panelOpen"
      :enrollment-id="selectedId"
      @changed="load"
    />
  </DataCard>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import DataCard from '@/components/common/DataCard.vue'
import ValidationWorkflowPanel from './ValidationWorkflowPanel.vue'
import { listWorkflowTodos } from '@/api/workflow.js'
import { useUserStore } from '@/stores/user.js'

const props = defineProps({
  refreshKey: { type: Number, default: 0 },
  compact: { type: Boolean, default: false }
})
const user = useUserStore()
const router = useRouter()
const items = ref([])
const loading = ref(false)
const error = ref('')
const panelOpen = ref(false)
const selectedId = ref('')
const visible = computed(() => user.hasRole('ADMIN') || user.hasRole('DOCTOR') || user.hasRole('RESEARCHER'))

const labels = {
  DRAFT: '草稿', PENDING_ADMIN: '待审批', AUTHORIZED: '已授权', IN_ANALYSIS: '分析中',
  REPORTED: '报告已提交', DOCTOR_REVIEW: '待复核', CLOSED: '已关闭', RETURNED: '已退回', REVOKED: '已撤销'
}
const actionLabels = {
  CREATE: '医生标记', ACCEPT: '受理进入审批', SUBMIT: '提交审批', AUTHORIZE: '批准授权',
  START: '开始分析', REPORT: '提交报告', START_REVIEW: '进入复核', CLOSE: '关闭',
  RETURN: '退回', REVOKE: '撤销'
}
const statusLabel = value => labels[value] || value
const actionLabel = value => actionLabels[value] || value

async function load() {
  if (!visible.value) return
  loading.value = true
  error.value = ''
  try {
    items.value = await listWorkflowTodos()
  } catch (problem) {
    error.value = problem.message || '验证待办读取失败，请重试。'
  } finally {
    loading.value = false
  }
}

function open(item) {
  selectedId.value = item.enrollmentId
  panelOpen.value = true
}

onMounted(load)
</script>

<style scoped>
.todo-empty { margin: 0; padding: 10px 24px 16px; color: var(--ink-700); }
.todo-list { display: grid; }
.todo-row { display: flex; align-items: center; gap: 12px; padding: 12px 16px; border: 0; border-bottom: 1px solid var(--border-color); background: transparent; text-align: left; cursor: pointer; }
.todo-row:last-child { border-bottom: 0; }
.todo-row:hover { background: var(--surface-subtle); }
.todo-row__main { display: grid; gap: 2px; flex: 1; min-width: 0; }
.todo-row__main strong { color: var(--text-primary); }
.todo-row__main span { color: var(--text-secondary); font-size: 12px; }
.todo-row__state { display: flex; align-items: center; gap: 8px; color: var(--text-secondary); font-size: 12px; }
.todo-row__arrow { color: var(--text-secondary); font-size: 20px; }
</style>
