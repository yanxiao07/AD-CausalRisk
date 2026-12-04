<template>
  <el-dialog
    v-model="open"
    title="标记为验证病例"
    width="620px"
    :close-on-click-modal="false"
    @open="loadOptions"
  >
    <div v-if="!subject" class="candidate-empty">请先选择一份患者档案。</div>
    <template v-else>
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="仅可标记自己负责、已签署科研同意且存在医生 handoff 快照的档案。"
        class="candidate-alert"
      />
      <el-form label-position="top" class="candidate-form">
        <el-form-item label="患者档案">
          <el-input :model-value="`${subject.alias || '未命名'}（${subject.subjectCode}）`" disabled />
        </el-form-item>
        <el-form-item label="研究项目" required>
          <el-select v-model="form.projectCode" placeholder="选择 ACTIVE 项目" style="width: 100%" @change="onProjectChange">
            <el-option
              v-for="project in projects"
              :key="project.projectCode"
              :label="`${project.name}（${project.projectCode}）`"
              :value="project.projectCode"
            />
          </el-select>
          <span v-if="!loading && projects.length === 0" class="candidate-hint">当前没有可用的研究项目。</span>
        </el-form-item>
        <el-form-item label="研究员" required>
          <el-select v-model="form.researcherId" placeholder="选择项目研究员" style="width: 100%" :disabled="!form.projectCode">
            <el-option
              v-for="researcher in researchers"
              :key="researcher.userId"
              :label="`${researcher.displayName}（${researcher.username}）`"
              :value="researcher.userId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="标记说明">
          <el-input
            v-model="form.note"
            type="textarea"
            :rows="3"
            maxlength="150"
            show-word-limit
            placeholder="例如：门诊发现认知下降，建议纳入验证队列。"
          />
        </el-form-item>
      </el-form>
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    </template>
    <template #footer>
      <el-button @click="open = false">取消</el-button>
      <el-button type="primary" :loading="submitting" :disabled="!canSubmit" @click="submit">
        确认标记
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { createValidationCandidate, getValidationCandidateOptions } from '@/api/validationCandidates.js'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  subject: { type: Object, default: null }
})
const emit = defineEmits(['update:modelValue', 'created'])
const open = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value)
})

const projects = ref([])
const loading = ref(false)
const submitting = ref(false)
const error = ref('')
const form = reactive({ projectCode: '', researcherId: null, note: '' })

const researchers = computed(() => {
  const project = projects.value.find(item => item.projectCode === form.projectCode)
  return project?.researchers || []
})
const canSubmit = computed(() =>
  Boolean(props.subject?.id && form.projectCode && form.researcherId && !submitting.value)
)

async function loadOptions() {
  loading.value = true
  error.value = ''
  try {
    projects.value = await getValidationCandidateOptions()
  } catch (problem) {
    error.value = problem.message || '项目选项读取失败'
  } finally {
    loading.value = false
  }
}

function onProjectChange() {
  form.researcherId = null
}

async function submit() {
  if (!canSubmit.value) return
  submitting.value = true
  error.value = ''
  try {
    const candidate = await createValidationCandidate({
      subjectId: props.subject.id,
      projectCode: form.projectCode,
      researcherId: form.researcherId,
      note: form.note
    })
    ElMessage.success(`已标记为验证病例（${candidate.status}），等待管理员受理`)
    emit('created', candidate)
    open.value = false
  } catch (problem) {
    error.value = problem.message || '标记失败，请重试'
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.candidate-alert { margin-bottom: 16px; }
.candidate-form { display: grid; gap: 2px; }
.candidate-hint { color: var(--text-secondary); font-size: 12px; }
.candidate-empty { color: var(--text-secondary); padding: 16px 0; }
</style>
