import { createRouter, createWebHistory } from 'vue-router'
import { useUserStore } from '../stores/user.js'
import { loginDestination } from '../utils/loginDestination.js'

/**
 * 路由表约定：
 * - meta.public：未登录也可访问（登录页、异常页）
 * - meta.roles：允许访问的角色，未声明表示"登录即可"
 * - meta.layout：P1 接入布局后由 AppShell 读取（blank / sidebar / patient）
 */
const routes = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('../views/LoginView.vue'),
    meta: { title: '登录', layout: 'blank', public: true }
  },
  {
    path: '/evidence-replay',
    name: 'EvidenceReplay',
    component: () => import('../views/EvidenceReplay.vue'),
    meta: { title: '个案证据回放', layout: 'blank', public: true }
  },
  {
    path: '/401',
    name: 'Exception401',
    component: () => import('../views/exception/401.vue'),
    meta: { title: '无权限', layout: 'blank', public: true }
  },
  {
    path: '/500',
    name: 'Exception500',
    component: () => import('../views/exception/500.vue'),
    meta: { title: '服务器错误', layout: 'blank', public: true }
  },
  {
    // 登录后按角色落到各自工作台
    path: '/',
    redirect: () => useUserStore().homePath
  },
  {
    path: '/doctor',
    name: 'DoctorHome',
    component: () => import('../views/doctor/DoctorHome.vue'),
    meta: { title: '医生工作台', layout: 'sidebar', roles: ['DOCTOR'] }
  },
  {
    path: '/workbench/failures',
    name: 'FailureQueue',
    component: () => import('../views/doctor/FailureQueue.vue'),
    meta: { title: '失败任务明细', layout: 'sidebar', roles: ['DOCTOR'] }
  },
  {
    path: '/researcher',
    name: 'ResearcherHome',
    component: () => import('../views/researcher/ResearchHome.vue'),
    meta: { title: '研究员工作台', layout: 'sidebar', roles: ['RESEARCHER'] }
  },
  {
    path: '/admin',
    name: 'AdminHome',
    component: () => import('../views/admin/AdminHome.vue'),
    meta: { title: '管理工作台', layout: 'sidebar', roles: ['ADMIN'] }
  },
  {
    path: '/admin/audit',
    name: 'AuditLog',
    component: () => import('../views/admin/AuditLog.vue'),
    meta: { title: '审计日志', layout: 'sidebar', roles: ['ADMIN'] }
  },
  {
    path: '/patient',
    name: 'PatientHome',
    component: () => import('../views/patient/PatientHome.vue'),
    meta: { title: '我的健康档案', layout: 'patient', roles: ['PATIENT'] }
  },
  {
    path: '/patient/memos',
    name: 'PatientMemos',
    component: () => import('../views/patient/MyMemos.vue'),
    meta: { title: '我的备忘', layout: 'patient', roles: ['PATIENT'] }
  },
  {
    path: '/patient/memos/:memoId(\\d+)',
    name: 'patient-memo-detail',
    component: () => import('../views/patient/MemoDetail.vue'),
    meta: { title: '备忘详情', layout: 'patient', roles: ['PATIENT'] }
  },
  {
    path: '/patient/follow-up',
    name: 'PatientFollowUp',
    component: () => import('../views/patient/PatientFollowUp.vue'),
    meta: { title: '复诊自助', layout: 'patient', roles: ['PATIENT'] }
  },
  {
    path: '/patient/timeline',
    name: 'PatientTimeline',
    component: () => import('../views/patient/PatientTimeline.vue'),
    meta: { title: '健康时间轴', layout: 'patient', roles: ['PATIENT'] }
  },
  {
    path: '/patient/consent',
    name: 'PatientConsent',
    component: () => import('../views/patient/PatientConsent.vue'),
    meta: { title: '授权中心', layout: 'patient', roles: ['PATIENT'] }
  },
  {
    // MenuCatalog 仍给患者下发 summary；这里落到同一个患者摘要页面，避免死菜单。
    path: '/summary',
    name: 'PatientSummary',
    component: () => import('../views/patient/PatientHome.vue'),
    meta: { title: '我的摘要', layout: 'patient', roles: ['PATIENT'] }
  },
  {
    path: '/subjects',
    name: 'PatientList',
    component: () => import('../views/doctor/PatientList.vue'),
    meta: { title: '受试者档案', layout: 'sidebar', roles: ['DOCTOR', 'RESEARCHER'] }
  },
  {
    path: '/imports',
    name: 'ImportCenter',
    component: () => import('../views/researcher/ImportCenter.vue'),
    meta: { title: '数据导入', layout: 'sidebar', roles: ['RESEARCHER'] }
  },
  {
    path: '/followups',
    name: 'FollowUpList',
    component: () => import('../views/doctor/FollowUpList.vue'),
    meta: { title: '随访计划', layout: 'sidebar', roles: ['DOCTOR', 'RESEARCHER'] }
  },
  {
    path: '/reviews',
    name: 'ReviewBoard',
    component: () => import('../views/doctor/ReviewBoard.vue'),
    meta: { title: '待办复核', layout: 'sidebar', roles: ['DOCTOR', 'RESEARCHER'] }
  },
  {
    path: '/admin/users',
    name: 'UserAdmin',
    component: () => import('../views/admin/UserAdmin.vue'),
    meta: { title: '账号管理', layout: 'sidebar', roles: ['ADMIN'] }
  },
  {
    path: '/admin/validation',
    name: 'ValidationAuthorization',
    component: () => import('../views/admin/ValidationAuthorization.vue'),
    meta: { title: '验证资料授权', layout: 'sidebar', roles: ['ADMIN'] }
  },
  {
    path: '/admin/patients',
    name: 'PatientIdentity',
    component: () => import('../views/admin/PatientIdentity.vue'),
    meta: { title: '多档案身份核对', layout: 'sidebar', roles: ['ADMIN'] }
  },
  {
    path: '/reports',
    name: 'ReportList',
    beforeEnter: to => {
      const id = Number(to.query.assessmentId)
      if (Number.isSafeInteger(id) && id > 0) return { name: 'ReportDetail', params: { assessmentId: id } }
      if (useUserStore().primaryRole === 'ADMIN') return { name: 'AdminHome' }
      if (to.query.tab) return { name: 'ReportList', query: { ...to.query, tab: undefined } }
    },
    component: () => import('../views/doctor/ReportList.vue'),
    meta: { title: '评估报告', layout: 'sidebar', roles: ['DOCTOR', 'RESEARCHER', 'ADMIN'] }
  },
  {
    path: '/reports/research/:taskId(\\d+)',
    name: 'ResearchReportDetail',
    component: () => import('../views/doctor/ResearchReportDetail.vue'),
    meta: { title: '模型验证报告', layout: 'sidebar', roles: ['DOCTOR', 'RESEARCHER'] }
  },
  {
    path: '/reports/:assessmentId(\\d+)',
    name: 'ReportDetail',
    component: () => import('../views/doctor/ReportDetail.vue'),
    meta: { title: '评估报告', layout: 'sidebar', roles: ['DOCTOR', 'RESEARCHER', 'ADMIN'] }
  },
  {
    path: '/settings/profile',
    name: 'ProfileSettings',
    component: () => import('../views/common/ProfileSettings.vue'),
    meta: { title: '个人设置', layout: 'sidebar', roles: ['ADMIN', 'RESEARCHER', 'DOCTOR'] }
  },
  {
    path: '/graph',
    name: 'GraphView',
    beforeEnter: to => {
      const id = Number(to.query.assessmentId)
      if (Number.isSafeInteger(id) && id > 0) return { name: 'ReportDetail', params: { assessmentId: id } }
    },
    component: () => import('../views/doctor/GraphView.vue'),
    meta: { title: '评估贡献图', layout: 'sidebar', roles: ['DOCTOR', 'RESEARCHER'] }
  },
  {
    path: '/admin/system',
    name: 'SystemSettings',
    component: () => import('../views/admin/SystemSettings.vue'),
    meta: { title: '系统设置', layout: 'sidebar', roles: ['ADMIN'] }
  },
  {
    path: '/quality',
    name: 'QcList',
    component: () => import('../views/researcher/QcList.vue'),
    meta: { title: '数据质控', layout: 'sidebar', roles: ['RESEARCHER', 'ADMIN'] }
  },
  {
    path: '/tasks',
    name: 'TaskList',
    component: () => import('../views/researcher/TaskList.vue'),
    meta: { title: '评估任务', layout: 'sidebar', roles: ['RESEARCHER', 'DOCTOR', 'ADMIN'] }
  },
  {
    path: '/research',
    name: 'ResearchEvidence',
    component: () => import('../views/researcher/ResearchEvidence.vue'),
    meta: { title: '模型验证与更新', layout: 'sidebar', roles: ['RESEARCHER', 'ADMIN'] }
  },
  {
    path: '/research/cohorts',
    name: 'ResearchCohorts',
    component: () => import('../views/researcher/ResearchCohorts.vue'),
    meta: { title: '项目队列与结局完整性', layout: 'sidebar', roles: ['RESEARCHER'] }
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'Exception404',
    component: () => import('../views/exception/404.vue'),
    meta: { title: '页面不存在', layout: 'blank', public: true }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  // 浏览器后退时恢复原来的滚动位置；普通跳转回到顶部
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    if (to.name === 'EvidenceReplay') {
      if (from.name === to.name && from.hash === to.hash) return false
      if (['#case', '#handoff'].includes(to.hash)) return { el: to.hash }
    }
    return { top: 0 }
  }
})

router.beforeEach((to) => {
  document.title = to.meta?.title
    ? `${to.meta.title} · AD-CausalRisk`
    : 'AD-CausalRisk · 因果风险评估平台'

  const userStore = useUserStore()

  if (to.meta?.public) {
    if (to.name === 'Login' && userStore.isLoggedIn) {
      return loginDestination(router, to.query.redirect, userStore)
    }
    return true
  }

  if (!userStore.isLoggedIn) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }

  if (Array.isArray(to.meta?.roles) && !userStore.hasRole(to.meta.roles)) {
    return '/401'
  }

  return true
})

export default router
