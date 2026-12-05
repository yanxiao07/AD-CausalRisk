<template>
  <section v-if="items.length" class="expiry-card">
    <header class="expiry-card__head">
      <div>
        <h3>到期授权预警</h3>
        <p>未来 {{ days }} 天内到期的 ACTIVE 项目；到期后每日 00:10 自动置为失效。</p>
      </div>
      <el-button text size="small" :loading="loading" @click="load">刷新</el-button>
    </header>
    <el-table :data="items" size="small">
      <el-table-column prop="projectCode" label="项目编号" min-width="130" />
      <el-table-column prop="name" label="名称" min-width="180" show-overflow-tooltip />
      <el-table-column prop="ethicsRef" label="伦理批件" min-width="150" show-overflow-tooltip />
      <el-table-column prop="approvalExpiresAt" label="到期日" width="120" />
      <el-table-column label="剩余" width="90">
        <template #default="{ row }">
          <el-tag :type="row.daysLeft <= 7 ? 'danger' : 'warning'" size="small">{{ row.daysLeft }} 天</el-tag>
        </template>
      </el-table-column>
    </el-table>
  </section>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { listExpiringResearchProjects } from '@/api/researchProjects'

const days = 30
const items = ref([])
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    items.value = await listExpiringResearchProjects(days)
  } catch {
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.expiry-card { background: var(--color-surface); border: 1px solid var(--color-border); border-radius: var(--radius-lg); padding: 18px 20px; }
.expiry-card__head { display: flex; justify-content: space-between; gap: 16px; align-items: flex-start; margin-bottom: 8px; }
.expiry-card__head h3 { margin: 0 0 4px; font-size: 16px; }
.expiry-card__head p { margin: 0; color: var(--color-text-secondary); font-size: 13px; }
</style>
