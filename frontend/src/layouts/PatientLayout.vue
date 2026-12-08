<template>
  <!-- 适老布局：不挂载侧边栏，单列、大字号、大触控目标 -->
  <div class="patient">
    <header class="patient__bar">
      <div class="patient__brand">
        <span class="patient__mark" aria-hidden="true">AD</span>
        <div>
          <strong>我的健康档案</strong>
        </div>
      </div>

      <div class="patient__actions">
        <NotificationBell />
        <el-button class="patient__logout" size="large" text aria-label="退出登录" @click="onLogout">
          <span class="patient__logout-full">退出登录</span>
          <span class="patient__logout-short" aria-hidden="true">退出</span>
        </el-button>
      </div>
    </header>

    <main class="patient__main">
      <slot />
    </main>

    <footer class="patient__foot">
      如有不适请及时就医；页面信息不能替代医生面诊。
    </footer>
  </div>
</template>

<script setup>
import { useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { logout } from '@/api/auth.js'
import NotificationBell from '@/components/common/NotificationBell.vue'

const router = useRouter()

async function onLogout() {
  try {
    await ElMessageBox.confirm('确定要退出吗？', '退出登录', {
      confirmButtonText: '退出',
      cancelButtonText: '再想想',
      type: 'warning'
    })
  } catch {
    return
  }
  await logout()
  router.replace('/login')
}
</script>

<style scoped>
.patient {
  /* 适老化：基础字号 20px，控件高度同步放大（Element Plus 变量在本容器内生效） */
  --el-font-size-base: 20px;
  --el-font-size-medium: 20px;
  --el-component-size: 56px;
  --el-component-size-large: 64px;

  display: flex;
  flex-direction: column;
  min-height: 100vh;
  background: var(--page-glow), var(--bg-soft);
  color: var(--ink);
}

.patient__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.patient__bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 20px clamp(20px, 5vw, 48px);
  background: rgba(255, 255, 255, 0.82);
  border-bottom: 1px solid var(--line);
  -webkit-backdrop-filter: var(--glass-blur);
  backdrop-filter: var(--glass-blur);
}

.patient__brand {
  display: flex;
  align-items: center;
  min-width: 0;
  gap: 14px;
}

.patient__mark {
  display: grid;
  place-items: center;
  width: 48px;
  height: 48px;
  flex: 0 0 48px;
  border-radius: 14px;
  background: linear-gradient(135deg, var(--brand-600), var(--brand-700));
  color: #fff;
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
}

.patient__brand strong {
  display: block;
  font-size: 1.375rem;
  font-weight: 700;
  overflow-wrap: anywhere;
}

.patient__logout {
  font-size: 1rem;
  color: var(--muted);
}

.patient__logout-short { display: none; }

.patient__main {
  flex: 1;
  width: 100%;
  max-width: 960px;
  margin: 0 auto;
  padding: 28px clamp(20px, 5vw, 32px) 40px;
}

.patient__foot {
  padding: 0 24px 28px;
  text-align: center;
  font-size: 14px;
  line-height: 1.8;
  color: var(--soft);
}
@media (max-width: 480px) {
  .patient__bar { gap: 8px; padding: 9px 14px; }
  .patient__brand { gap: 9px; }
  .patient__brand strong { white-space: nowrap; font-size: 1.1rem; }
  .patient__mark { width: 34px; height: 34px; flex-basis: 34px; border-radius: 9px; font-size: .76rem; }
  .patient__actions { gap: 3px; }
  .patient__logout { padding-inline: 8px; min-width: 44px; }
  .patient__logout-full { display: none; }
  .patient__logout-short { display: inline; }
  .patient__main { padding-top: 15px; }
}
</style>
