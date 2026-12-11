<template>
  <DataCard title="实验配置下载" subtitle="供复现登记使用。配置包仅含研究元数据，不授予执行许可。">
    <p v-if="!packages.length">当前目录未提供实验配置包。</p>
    <ul v-else class="packages">
      <li v-for="item in packages" :key="item.kind" class="package">
        <div class="package__info">
          <strong>{{ titles[item.kind] }}</strong>
          <details v-if="item.available">
            <summary>查看 SHA-256</summary>
            <code>{{ item.sha256 }}</code>
          </details>
          <span v-else>暂无可用配置包</span>
          <p v-if="messages[item.kind]?.error" role="alert" class="package__error">
            {{ messages[item.kind].error }}
          </p>
          <p v-if="messages[item.kind]?.success" role="status">{{ messages[item.kind].success }}</p>
        </div>
        <el-button v-if="item.available" :loading="loading[item.kind]" :data-testid="`download-config-${item.kind}`"
          :aria-label="`下载${titles[item.kind]}`" @click="download(item)">
          下载 JSON
        </el-button>
      </li>
    </ul>
  </DataCard>
</template>

<script setup>
import { reactive } from 'vue'
import DataCard from '@/components/common/DataCard.vue'
import { fetchExperimentConfig } from '@/api/research.js'

defineProps({ packages: { type: Array, default: () => [] } })

const titles = { table: '表格实验配置', graph: '图实验配置' }
const loading = reactive({})
const messages = reactive({})

async function download(item) {
  loading[item.kind] = true
  messages[item.kind] = null
  try {
    const blob = await fetchExperimentConfig(item)
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = item.filename
    document.body.appendChild(link)
    link.click()
    link.remove()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
    messages[item.kind] = { success: 'SHA-256 核验通过，已开始下载。' }
  } catch (error) {
    messages[item.kind] = { error: error?.message || '下载失败，请稍后重试' }
  } finally {
    loading[item.kind] = false
  }
}
</script>

<style scoped>
.packages {
  display: grid;
  gap: var(--space-3, 12px);
  padding: 0;
  margin: 0;
  list-style: none;
}
.package {
  display: flex;
  flex-wrap: wrap;
  align-items: start;
  justify-content: space-between;
  gap: var(--space-3, 12px);
}
.package__info {
  display: grid;
  gap: var(--space-2, 8px);
  min-width: 0;
}
.package__info p {
  margin: 0;
}
.package__info code {
  overflow-wrap: anywhere;
}
.package__error {
  color: var(--el-color-danger);
}
</style>
