<template>
  <div class="patient-identity">
    <PageHeader
      back
      title="多档案身份核对"
      subtitle="把同一自然人的多个 care 档案归到患者主索引下；合并可回滚，并写入审计。"
    >
      <template #extra>
        <el-button :icon="Refresh" :loading="loading" @click="reload">刷新</el-button>
        <el-button type="primary" :icon="Connection" :disabled="selected.length < 2" @click="openMerge">
          合并所选（{{ selected.length }}）
        </el-button>
      </template>
    </PageHeader>

    <DataCard title="待核对档案" padding="none">
      <div class="toolbar">
        <el-input v-model="keyword" clearable placeholder="按档案编号 / 别名筛选" class="toolbar__search" />
        <span class="toolbar__hint">勾选至少 2 个属于同一自然人的档案</span>
      </div>
      <el-table :data="filteredSubjects" v-loading="loading" row-key="subjectId" @selection-change="selected = $event">
        <el-table-column type="selection" width="46" :selectable="row => !row.patientId" />
        <el-table-column prop="subjectCode" label="档案编号" min-width="150" />
        <el-table-column prop="alias" label="档案别名" min-width="160" />
        <el-table-column prop="status" label="状态" width="90" />
        <el-table-column label="患者主索引" min-width="180">
          <template #default="{ row }">
            <el-tag v-if="row.patientId" size="small" type="success">{{ row.patientCode }}</el-tag>
            <span v-else class="muted">未建立主索引</span>
          </template>
        </el-table-column>
      </el-table>
    </DataCard>

    <DataCard title="患者主索引" padding="none" class="patients-card">
      <el-table :data="patients" v-loading="loading" row-key="patientId">
        <el-table-column prop="patientCode" label="主索引编号" min-width="150" />
        <el-table-column prop="displayName" label="显示名" min-width="140" />
        <el-table-column prop="subjectCount" label="关联档案" width="100" />
        <el-table-column prop="status" label="状态" width="90" />
        <el-table-column label="创建时间" min-width="160">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="warning" :disabled="row.status !== 'ACTIVE'" @click="openRollback(row)">
              回滚合并
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </DataCard>

    <el-dialog v-model="mergeOpen" title="建立患者主索引" width="520px">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="合并只改变档案归属，不删除任何档案、访视或研究授权。"
      />
      <el-form label-width="96px" class="dialog-form">
        <el-form-item label="档案">
          <span>{{ selected.map(s => s.subjectCode).join('、') }}</span>
        </el-form-item>
        <el-form-item label="显示名">
          <el-input v-model="mergeForm.displayName" maxlength="100" placeholder="例如：张三" />
        </el-form-item>
        <el-form-item label="合并原因" required>
          <el-input v-model="mergeForm.reason" type="textarea" :rows="3" maxlength="500" show-word-limit
            placeholder="例如：门诊发现同一患者历史档案重复建档" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="mergeOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitMerge">确认合并</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rollbackOpen" title="回滚患者主索引" width="480px">
      <p class="dialog-copy">将 {{ rollbackTarget?.patientCode }} 下所有档案恢复到合并前归属。</p>
      <el-input v-model="rollbackReason" type="textarea" :rows="3" maxlength="500" show-word-limit
        placeholder="请填写回滚原因" />
      <template #footer>
        <el-button @click="rollbackOpen = false">取消</el-button>
        <el-button type="warning" :loading="submitting" @click="submitRollback">确认回滚</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Connection, Refresh } from '@element-plus/icons-vue'
import DataCard from '../../components/common/DataCard.vue'
import PageHeader from '../../components/common/PageHeader.vue'
import {
  listPatientIndex,
  listPatientIndexSubjects,
  mergePatientArchives,
  rollbackPatientMerge
} from '../../api/patientIndex'

const loading = ref(false)
const submitting = ref(false)
const subjects = ref([])
const patients = ref([])
const selected = ref([])
const keyword = ref('')
const mergeOpen = ref(false)
const rollbackOpen = ref(false)
const rollbackTarget = ref(null)
const rollbackReason = ref('')
const mergeForm = reactive({ displayName: '', reason: '' })

const filteredSubjects = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  if (!q) return subjects.value
  return subjects.value.filter(s =>
    `${s.subjectCode} ${s.alias}`.toLowerCase().includes(q)
  )
})

function formatTime(value) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
}

async function reload() {
  loading.value = true
  try {
    const [subjectRows, patientRows] = await Promise.all([
      listPatientIndexSubjects(),
      listPatientIndex()
    ])
    if (!Array.isArray(subjectRows) || !Array.isArray(patientRows)) {
      throw new Error('档案列表不完整，请刷新重试。')
    }
    subjects.value = subjectRows
    patients.value = patientRows
    selected.value = selected.value.filter(s => subjects.value.some(x => x.subjectId === s.subjectId))
  } catch (error) {
    ElMessage.error(error?.message || '加载患者主索引失败')
  } finally {
    loading.value = false
  }
}

function openMerge() {
  mergeForm.displayName = selected.value.map(s => s.alias).filter(Boolean)[0] || ''
  mergeForm.reason = ''
  mergeOpen.value = true
}

async function submitMerge() {
  if (mergeForm.reason.trim().length < 2) {
    ElMessage.warning('请填写合并原因')
    return
  }
  submitting.value = true
  try {
    const result = await mergePatientArchives({
      subjectIds: selected.value.map(s => s.subjectId),
      displayName: mergeForm.displayName,
      reason: mergeForm.reason
    })
    mergeOpen.value = false
    selected.value = []
    ElMessage.success(`已建立患者主索引 ${result.patientCode}`)
    await reload()
  } catch (error) {
    ElMessage.error(error?.message || '合并失败')
  } finally {
    submitting.value = false
  }
}

function openRollback(row) {
  rollbackTarget.value = row
  rollbackReason.value = ''
  rollbackOpen.value = true
}

async function submitRollback() {
  if (rollbackReason.value.trim().length < 2) {
    ElMessage.warning('请填写回滚原因')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认回滚 ${rollbackTarget.value.patientCode}？档案将恢复合并前归属。`,
      '回滚合并',
      { type: 'warning' }
    )
  } catch {
    return
  }
  submitting.value = true
  try {
    await rollbackPatientMerge(rollbackTarget.value.patientId, rollbackReason.value)
    rollbackOpen.value = false
    ElMessage.success('已回滚合并')
    await reload()
  } catch (error) {
    ElMessage.error(error?.message || '回滚失败')
  } finally {
    submitting.value = false
  }
}

onMounted(reload)
</script>

<style scoped>
.toolbar { display: flex; align-items: center; gap: 12px; padding: 12px 0; flex-wrap: wrap; }
.toolbar__search { max-width: 280px; }
.toolbar__hint { color: var(--muted, #6b7280); font-size: 12px; }
.muted { color: var(--muted, #6b7280); font-size: 12px; }
.patients-card { margin-top: 16px; }
.dialog-form { margin-top: 16px; }
.dialog-copy { color: var(--muted, #6b7280); margin: 0 0 12px; }
@media (max-width: 767px) {
  .toolbar__search { max-width: none; width: 100%; }
}
</style>
