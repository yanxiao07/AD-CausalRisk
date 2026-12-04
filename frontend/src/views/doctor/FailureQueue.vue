<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useRouter } from 'vue-router'
import PageHeader from '../../components/common/PageHeader.vue'
import DataCard from '../../components/common/DataCard.vue'
import { listFailureQueue } from '../../api/failureQueue'

const router = useRouter()
const loading = ref(false)
const error = ref('')
const queue = ref({ total: 0, page: 1, pageSize: 20, items: [] })
const type = ref('ALL')
const status = ref('ALL')
const page = ref(1)
const pageSize = 20

const typeLabel = { LEGACY: '旧规则', RESEARCH: '研究验证' }
const statusLabel = { FAILED: '失败', OUTCOME_UNKNOWN: '结果未知', PENDING: '等待中' }

async function load() {
  loading.value = true
  error.value = ''
  try {
    queue.value = await listFailureQueue({
      type: type.value,
      status: status.value,
      page: page.value,
      pageSize
    })
  } catch (err) {
    error.value = err?.response?.data?.message || err.message || '读取失败任务失败'
    ElMessage.error(error.value)
  } finally {
    loading.value = false
  }
}

function resetAndLoad() {
  page.value = 1
  load()
}

function openTarget(item) {
  if (item.target) router.push(item.target)
}

onMounted(load)
</script>

<template>
  <div class="failure-queue">
    <PageHeader title="失败任务明细" subtitle="汇总旧规则评估失败与研究验证失败；只显示当前账号负责的档案。">
      <template #extra>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </template>
    </PageHeader>

    <DataCard title="失败任务">
      <div class="failure-queue__filters">
        <el-select v-model="type" aria-label="任务类型" @change="resetAndLoad">
          <el-option label="全部任务" value="ALL" />
          <el-option label="旧规则评估" value="LEGACY" />
          <el-option label="研究验证" value="RESEARCH" />
        </el-select>
        <el-select v-model="status" aria-label="任务状态" @change="resetAndLoad">
          <el-option label="全部状态" value="ALL" />
          <el-option label="失败" value="FAILED" />
          <el-option label="结果未知" value="OUTCOME_UNKNOWN" />
        </el-select>
        <span class="failure-queue__count">共 {{ queue.total }} 条</span>
      </div>

      <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />

      <el-table v-else :data="queue.items" v-loading="loading" stripe>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ typeLabel[row.type] || row.type }}</template>
        </el-table-column>
        <el-table-column prop="subjectCode" label="档案编号" min-width="150" />
        <el-table-column prop="alias" label="别名" min-width="150" />
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="row.status === 'FAILED' ? 'danger' : 'warning'">
              {{ statusLabel[row.status] || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="失败原因" min-width="240">
          <template #default="{ row }">{{ row.errorMessage || row.errorCode || '未返回原因' }}</template>
        </el-table-column>
        <el-table-column label="发生时间" width="180">
          <template #default="{ row }">{{ row.occurredAt ? new Date(row.occurredAt).toLocaleString('zh-CN') : '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openTarget(row)">查看</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="当前筛选下没有失败任务" />
        </template>
      </el-table>

      <div v-if="queue.total > pageSize" class="failure-queue__pager">
        <el-pagination
          v-model:current-page="page"
          :page-size="pageSize"
          :total="queue.total"
          layout="prev, pager, next"
          @current-change="load"
        />
      </div>
    </DataCard>
  </div>
</template>

<style scoped>
.failure-queue__filters {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
  margin-bottom: 16px;
}
.failure-queue__count {
  margin-left: auto;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.failure-queue__pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
