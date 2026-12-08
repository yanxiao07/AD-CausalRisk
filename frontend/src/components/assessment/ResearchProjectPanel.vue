<template>
  <DataCard title="研究项目与授权主数据"
    subtitle="项目须启用、批件须在有效期内，且研究员为有效成员。旧授权需重新核验。">
    <template #header-extra>
      <el-button type="primary" @click="openCreate">新建项目</el-button>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </template>
    <el-alert v-if="error" type="error" :title="error" :closable="false" />
    <el-skeleton v-else-if="loading && !projects.length" :rows="3" animated />
    <p v-else-if="compact && !projects.length" class="form-hint">暂无研究项目。请先新建项目，再登记批件并加入成员。</p>
    <el-empty v-else-if="!projects.length" description="还没有研究项目。先创建项目、登记批件并加入研究员成员。" />
    <el-table v-else :data="projects" row-key="projectCode" v-loading="loading">
      <el-table-column prop="projectCode" label="项目编号" min-width="140" />
      <el-table-column prop="name" label="项目名称" min-width="180" />
      <el-table-column label="状态" width="118">
        <template #default="{ row }">
          <el-tag :type="statusType(row.status)" effect="plain">{{ statusLabels[row.status] || row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="批件" min-width="190">
        <template #default="{ row }">
          <span>{{ row.ethicsRef || '未登记' }}</span>
          <small class="muted">有效期至 {{ row.approvalExpiresAt || '未登记' }}</small>
          <el-tag v-if="row.status === 'ACTIVE' && !row.approvalValid" type="danger" size="small">已过期</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="授权" width="150">
        <template #default="{ row }">
          <span class="grant-count">{{ row.approvedGrants }} 已通过</span>
          <span class="grant-count review">{{ row.reviewRequiredGrants }} 待复核</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="230" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button link type="primary" @click="openMembers(row)">成员</el-button>
          <el-button link type="warning" @click="revalidate(row)">重新核验</el-button>
        </template>
      </el-table-column>
    </el-table>
  </DataCard>

  <el-dialog v-model="editorOpen" :title="editing ? '编辑研究项目' : '新建研究项目'" width="min(560px, 92vw)">
    <el-form ref="editorForm" :model="editor" :rules="rules" label-position="top">
      <el-form-item label="项目编号" prop="projectCode">
        <el-input v-model.trim="editor.projectCode" :disabled="editing" maxlength="50"
          placeholder="例如 ADNI-VALIDATION" />
      </el-form-item>
      <el-form-item label="项目名称" prop="name">
        <el-input v-model.trim="editor.name" maxlength="150" />
      </el-form-item>
      <el-form-item label="状态" prop="status">
        <el-select v-model="editor.status" style="width: 100%">
          <el-option label="启用" value="ACTIVE" />
          <el-option label="暂停" value="SUSPENDED" />
          <el-option label="归档" value="ARCHIVED" />
          <el-option label="待复核" value="REVIEW_REQUIRED" />
        </el-select>
      </el-form-item>
      <el-form-item label="伦理批件编号" prop="ethicsRef">
        <el-input v-model.trim="editor.ethicsRef" maxlength="150" />
      </el-form-item>
      <el-form-item label="批件有效期" prop="approvalExpiresAt">
        <el-date-picker v-model="editor.approvalExpiresAt" type="date" value-format="YYYY-MM-DD"
          placeholder="YYYY-MM-DD" style="width: 100%" />
      </el-form-item>
      <p class="form-hint">状态为“启用”时，批件编号和未过期的有效期必填。</p>
    </el-form>
    <template #footer>
      <el-button @click="editorOpen = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="saveProject">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="membersOpen" :title="`成员 · ${memberProject?.projectCode || ''}`"
    width="min(640px, 94vw)">
    <el-table :data="memberProject?.members || []" row-key="userId" max-height="300">
      <el-table-column prop="username" label="账号" min-width="120" />
      <el-table-column label="角色" width="120">
        <template #default="{ row }">{{ roleLabels[row.memberRole] || row.memberRole }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.active ? 'success' : 'info'" size="small">{{ row.active ? '有效' : '已停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90">
        <template #default="{ row }">
          <el-button link :type="row.active ? 'danger' : 'primary'" :loading="saving" @click="toggleMember(row)">
            {{ row.active ? '停用' : '启用' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-form :model="member" label-position="top" class="member-form" @submit.prevent="addMember">
      <el-form-item label="成员账号">
        <el-input v-model.trim="member.username" maxlength="80" placeholder="输入已存在的账号" />
      </el-form-item>
      <el-form-item label="成员角色">
        <el-select v-model="member.memberRole" style="width: 100%">
          <el-option label="研究员" value="RESEARCHER" />
          <el-option label="医生" value="DOCTOR" />
          <el-option label="管理员" value="ADMIN" />
        </el-select>
      </el-form-item>
      <el-button type="primary" native-type="submit" :loading="saving" :disabled="!member.username">加入项目</el-button>
    </el-form>
    <el-alert v-if="memberError" type="error" :title="memberError" :closable="false" />
    <template #footer>
      <el-button @click="membersOpen = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import DataCard from '@/components/common/DataCard.vue'
import {
  createResearchProject,
  listResearchProjects,
  revalidateResearchProject,
  setResearchProjectMember,
  updateResearchProject
} from '@/api/researchProjects.js'

const statusLabels = { ACTIVE: '启用', SUSPENDED: '暂停', ARCHIVED: '归档', REVIEW_REQUIRED: '待复核' }
const roleLabels = { RESEARCHER: '研究员', DOCTOR: '医生', ADMIN: '管理员' }
defineProps({ compact: { type: Boolean, default: false } })

const projects = ref([])
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const editorOpen = ref(false)
const editing = ref(false)
const editorForm = ref()
const editor = reactive({ projectCode: '', name: '', status: 'ACTIVE', ethicsRef: '', approvalExpiresAt: '' })
const rules = {
  projectCode: [{ required: true, message: '请输入项目编号', trigger: 'blur' }],
  name: [{ required: true, message: '请输入项目名称', trigger: 'blur' }],
  status: [{ required: true, message: '请选择状态', trigger: 'change' }],
  ethicsRef: [{
    validator: (_rule, value, callback) => {
      if (editor.status !== 'ACTIVE' || value) callback()
      else callback(new Error('启用项目必须登记伦理批件'))
    },
    trigger: 'blur'
  }],
  approvalExpiresAt: [{
    validator: (_rule, value, callback) => {
      if (editor.status !== 'ACTIVE' || value) callback()
      else callback(new Error('启用项目必须登记批件有效期'))
    },
    trigger: 'change'
  }]
}
const membersOpen = ref(false)
const memberProject = ref(null)
const member = reactive({ username: '', memberRole: 'RESEARCHER' })
const memberError = ref('')

function statusType(status) {
  if (status === 'ACTIVE') return 'success'
  if (status === 'REVIEW_REQUIRED') return 'warning'
  if (status === 'ARCHIVED') return 'info'
  return 'danger'
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    projects.value = await listResearchProjects()
  } catch (problem) {
    error.value = problem.message || '研究项目读取失败。'
  } finally {
    loading.value = false
  }
}

function resetEditor() {
  Object.assign(editor, { projectCode: '', name: '', status: 'ACTIVE', ethicsRef: '', approvalExpiresAt: '' })
}

function openCreate() {
  editing.value = false
  resetEditor()
  editorOpen.value = true
}

function openEdit(row) {
  editing.value = true
  Object.assign(editor, {
    projectCode: row.projectCode,
    name: row.name,
    status: row.status,
    ethicsRef: row.ethicsRef || '',
    approvalExpiresAt: row.approvalExpiresAt || ''
  })
  editorOpen.value = true
}

async function saveProject() {
  if (saving.value) return
  try {
    await editorForm.value?.validate()
  } catch {
    return
  }
  saving.value = true
  try {
    const payload = {
      projectCode: editor.projectCode,
      name: editor.name,
      status: editor.status,
      ethicsRef: editor.ethicsRef || null,
      approvalExpiresAt: editor.approvalExpiresAt || null
    }
    if (editing.value) {
      await updateResearchProject(editor.projectCode, payload)
    } else {
      await createResearchProject(payload)
    }
    editorOpen.value = false
    ElMessage.success(editing.value ? '项目已更新' : '项目已创建')
    await load()
  } catch (problem) {
    ElMessage.error(problem.message || '项目保存失败')
  } finally {
    saving.value = false
  }
}

function openMembers(row) {
  memberProject.value = row
  member.username = ''
  member.memberRole = 'RESEARCHER'
  memberError.value = ''
  membersOpen.value = true
}

async function refreshMemberProject(code) {
  const next = await listResearchProjects()
  projects.value = next
  memberProject.value = next.find(project => project.projectCode === code) || null
}

async function addMember() {
  if (!memberProject.value || !member.username || saving.value) return
  saving.value = true
  memberError.value = ''
  try {
    await setResearchProjectMember(memberProject.value.projectCode, {
      username: member.username,
      memberRole: member.memberRole,
      active: true
    })
    member.username = ''
    ElMessage.success('成员已加入项目')
    await refreshMemberProject(memberProject.value.projectCode)
  } catch (problem) {
    memberError.value = problem.message || '成员保存失败'
  } finally {
    saving.value = false
  }
}

async function toggleMember(row) {
  if (!memberProject.value || saving.value) return
  saving.value = true
  memberError.value = ''
  try {
    await setResearchProjectMember(memberProject.value.projectCode, {
      username: row.username,
      memberRole: row.memberRole,
      active: !row.active
    })
    await refreshMemberProject(memberProject.value.projectCode)
  } catch (problem) {
    memberError.value = problem.message || '成员状态更新失败'
  } finally {
    saving.value = false
  }
}

async function revalidate(row) {
  try {
    await ElMessageBox.confirm(
      `将按当前同意、批件、成员和快照重新核验 ${row.projectCode} 的旧授权。合格授权转为已通过，其余保留待复核。`,
      '重新核验项目授权',
      { confirmButtonText: '开始核验', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    const result = await revalidateResearchProject(row.projectCode)
    ElMessage.success(`已通过 ${result.approved} 条，待复核 ${result.reviewRequired} 条`)
    await load()
  } catch (problem) {
    ElMessage.error(problem.message || '重新核验失败')
  }
}

load()
</script>

<style scoped>
.muted { display: block; color: var(--text-secondary); font-size: 12px; }
.grant-count { display: block; font-size: 12px; }
.grant-count.review { color: var(--el-color-warning); }
.form-hint { margin: 0; color: var(--text-secondary); font-size: 12px; }
.member-form { margin-top: 16px; display: grid; grid-template-columns: minmax(0, 1fr) 160px auto; gap: 12px; align-items: end; }
@media (max-width: 640px) {
  .member-form { grid-template-columns: 1fr; }
}
</style>
