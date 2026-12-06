<template>
  <el-popover placement="bottom-end" :width="340" trigger="click" @show="load">
    <template #reference>
      <button class="notification-bell" type="button" aria-label="站内消息">
        <el-badge :value="unread" :hidden="unread === 0" :max="99">
          <el-icon :size="18"><Bell /></el-icon>
        </el-badge>
      </button>
    </template>

    <div class="notification-panel">
      <div class="notification-panel__head">
        <strong>站内消息</strong>
        <button v-if="unread > 0" class="link-button" type="button" @click="readAll">全部已读</button>
      </div>
      <p v-if="loading" class="notification-panel__hint">正在加载…</p>
      <p v-else-if="items.length === 0" class="notification-panel__hint">暂无消息</p>
      <ul v-else class="notification-list">
        <li
          v-for="item in items"
          :key="item.id"
          :class="['notification-item', { 'is-unread': !item.readAt }]"
          @click="open(item)"
        >
          <div class="notification-item__title">{{ item.title }}</div>
          <div v-if="item.detail" class="notification-item__detail">{{ item.detail }}</div>
          <div class="notification-item__meta">{{ formatTime(item.createdAt) }}</div>
        </li>
      </ul>
    </div>
  </el-popover>
</template>

<script setup>
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Bell } from '@element-plus/icons-vue'
import {
  listNotifications,
  getUnreadNotificationCount,
  markNotificationRead,
  markAllNotificationsRead
} from '@/api/notifications.js'

const router = useRouter()
const items = ref([])
const unread = ref(0)
const loading = ref(false)
let timer = null

async function load() {
  loading.value = true
  try {
    const page = await listNotifications(10)
    items.value = page?.items ?? []
    unread.value = page?.unread ?? 0
  } catch {
    // 静默失败：消息中心不应影响主流程
  } finally {
    loading.value = false
  }
}

async function loadUnread() {
  try {
    const data = await getUnreadNotificationCount()
    unread.value = data?.count ?? 0
  } catch {
    // ignore
  }
}

async function open(item) {
  if (!item.readAt) {
    try {
      await markNotificationRead(item.id)
      item.readAt = new Date().toISOString()
      unread.value = Math.max(0, unread.value - 1)
    } catch {
      // ignore
    }
  }
  if (item.target) {
    const target = item.target
    if (target.startsWith('/')) {
      await router.push(target)
    } else {
      window.location.assign(target)
    }
  }
}

async function readAll() {
  try {
    await markAllNotificationsRead()
    items.value = items.value.map((item) => ({ ...item, readAt: item.readAt || new Date().toISOString() }))
    unread.value = 0
  } catch {
    // ignore
  }
}

function formatTime(value) {
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(date.getTime())
    ? ''
    : date.toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })
}

onMounted(() => {
  loadUnread()
  timer = window.setInterval(loadUnread, 60000)
})

onBeforeUnmount(() => {
  if (timer) window.clearInterval(timer)
})
</script>

<style scoped>
.notification-bell {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--color-text-secondary);
  cursor: pointer;
}

.notification-bell:hover {
  background: var(--color-fill-soft);
  color: var(--color-brand-600);
}

.notification-panel__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.notification-panel__hint {
  margin: 18px 0;
  text-align: center;
  color: var(--color-text-muted);
  font-size: 13px;
}

.notification-list {
  max-height: 360px;
  overflow-y: auto;
  margin: 0;
  padding: 0;
  list-style: none;
}

.notification-item {
  padding: 10px 8px;
  border-radius: 8px;
  cursor: pointer;
}

.notification-item:hover {
  background: var(--color-fill-soft);
}

.notification-item.is-unread .notification-item__title::before {
  content: '';
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 6px;
  border-radius: 50%;
  background: var(--color-brand-600);
  vertical-align: middle;
}

.notification-item__title {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text-primary);
}

.notification-item__detail {
  margin-top: 3px;
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.notification-item__meta {
  margin-top: 4px;
  color: var(--color-text-muted);
  font-size: 11px;
}

.link-button {
  border: 0;
  background: transparent;
  color: var(--color-brand-600);
  font-size: 12px;
  cursor: pointer;
}
</style>
