<template>
  <el-dialog :model-value="modelValue" title="更正特征记录" width="520px" @close="$emit('update:modelValue', false)">
    <el-alert type="warning" :closable="false" show-icon
      title="更正会追加新版本，原记录保留在版本历史中，不会覆盖。"
      class="correction-tip" />
    <el-form label-width="96px" class="correction-form">
      <el-form-item label="指标">
        <span>{{ label }}</span>
      </el-form-item>
      <el-form-item label="更正后数值">
        <el-input v-model="value" inputmode="decimal" placeholder="留空表示缺失" />
      </el-form-item>
      <el-form-item label="记录日期">
        <el-date-picker v-model="recordedAt" type="date" value-format="YYYY-MM-DD" :clearable="false" />
      </el-form-item>
      <el-form-item label="更正原因" required>
        <el-input v-model="reason" type="textarea" :rows="3" maxlength="500" show-word-limit
          placeholder="例如核对原始检验报告、补录漏项等" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="$emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!reason.trim()" @click="submit">保存更正</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { correctSubjectFeature } from '@/api/subjects'
import { featureFields } from '@/components/subject/featureFields.js'

const props = defineProps({
  modelValue: Boolean,
  subjectId: { type: Number, required: true },
  feature: { type: Object, default: null }
})
const emit = defineEmits(['update:modelValue', 'saved'])

const value = ref('')
const recordedAt = ref('')
const reason = ref('')
const saving = ref(false)
const label = computed(() => featureFields[props.feature?.featureName]?.label || props.feature?.featureName || '特征')

watch(() => props.modelValue, (open) => {
  if (!open) return
  value.value = props.feature?.featureValue == null ? '' : String(props.feature.featureValue)
  recordedAt.value = props.feature?.recordedAt || new Date().toISOString().slice(0, 10)
  reason.value = ''
})

async function submit() {
  if (!props.feature?.id || !props.subjectId) return
  saving.value = true
  try {
    await correctSubjectFeature(props.subjectId, props.feature.id, {
      featureValue: value.value.trim() === '' ? null : Number(value.value),
      recordedAt: recordedAt.value,
      unit: props.feature.unit,
      reason: reason.value.trim()
    })
    ElMessage.success('更正已追加，原记录保留在版本历史中')
    emit('saved')
    emit('update:modelValue', false)
  } catch (error) {
    ElMessage.error(error?.message || '更正失败')
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.correction-tip { margin-bottom: 16px; }
.correction-form :deep(.el-input-number) { width: 100%; }
</style>
