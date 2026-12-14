/**
 * P4 浏览器冒烟：管理员大屏（真实接口形状）+ 患者端三种降级路径。
 *
 * 接口用桩响应（不依赖 8080），验证渲染、统计口径与降级文案。
 *   node scripts/e2e-p4.mjs   （需先 npm run dev -- --port 5199）
 */
import puppeteer from 'puppeteer-core'
import { mkdirSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE = process.env.E2E_BASE || 'http://127.0.0.1:5199'
const CHROME =
  process.env.E2E_CHROME || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'

const projectRoot = join(dirname(fileURLToPath(import.meta.url)), '..')
const shotDir = join(projectRoot, '.shots')
mkdirSync(shotDir, { recursive: true })

const pathOf = (url) => {
  try {
    return new URL(url).pathname
  } catch {
    return url
  }
}

const envelope = (data) =>
  JSON.stringify({
    code: 0,
    message: 'success',
    data,
    errorCode: null,
    traceId: 'e2e-trace',
    timestamp: new Date().toISOString()
  })

const USERS = {
  admin: { id: 1, username: 'admin', roles: ['ADMIN'], menus: ['audit', 'system', 'users'] },
  patient: { id: 5, username: 'patient', roles: ['PATIENT'], menus: ['followups', 'summary'] }
}

const daysAgo = (n) => {
  const d = new Date()
  d.setDate(d.getDate() - n)
  return d.toISOString()
}

const ADMIN_SUBJECTS = {
  items: [
    { id: 1, subjectCode: 'DEMO-001', alias: '张样本', status: 'ACTIVE', dataVersion: 'demo-2026', createdAt: daysAgo(0) },
    { id: 2, subjectCode: 'DEMO-002', alias: '李样本', status: 'ACTIVE', dataVersion: 'demo-2026', createdAt: daysAgo(1) },
    { id: 3, subjectCode: 'DEMO-003', alias: '王样本', status: 'ACTIVE', dataVersion: 'demo-2026', createdAt: daysAgo(1) },
    { id: 4, subjectCode: 'DEMO-004', alias: '赵样本', status: 'ARCHIVED', dataVersion: 'demo-2026', createdAt: daysAgo(3) },
    { id: 5, subjectCode: 'DEMO-005', alias: '陈样本', status: 'ACTIVE', dataVersion: 'demo-2026', createdAt: daysAgo(5) }
  ],
  page: 1,
  pageSize: 100,
  total: 42
}

const QC_STATS = { pendingCount: 3, approvedCount: 18, rejectedCount: 2 }

/** GET /api/dashboard/summary 的形状（与 BusinessQueries.dashboard 一致）。 */
const DASHBOARD = {
  subjects: 42,
  pendingReview: 3,
  highRisk: 2,
  todayFollowups: 5,
  overdueFollowups: 1,
  followupPreviewLimit: 100,
  subjectStates: [
    { status: 'ACTIVE', total: 5 },
    { status: 'ARCHIVED', total: 1 }
  ],
  trend: [
    { date: daysAgo(0).slice(0, 10), total: 1 },
    { date: daysAgo(1).slice(0, 10), total: 2 },
    { date: daysAgo(3).slice(0, 10), total: 1 },
    { date: daysAgo(5).slice(0, 10), total: 1 }
  ],
  followups: []
}

const AUDIT = [
  { id: 9, actorId: 4, eventType: 'ASSESSMENT_REVIEW', traceId: 'trace-9', summary: '记录人工业务复核', timestamp: daysAgo(0) },
  { id: 8, actorId: 1, eventType: 'ASSESSMENT_REVIEW', traceId: 'trace-8', summary: '记录人工业务复核', timestamp: daysAgo(0) },
  { id: 7, actorId: 3, eventType: 'IMPORT_COMMIT', traceId: 'trace-7', summary: 'CSV 入库 12 行', timestamp: daysAgo(1) },
  { id: 6, actorId: 2, eventType: 'VISIT_CREATE', traceId: 'trace-6', summary: '新增访视 V3', timestamp: daysAgo(2) },
  { id: 5, actorId: 1, eventType: 'SUBJECT_CREATE', traceId: 'trace-5', summary: '建档 DEMO-001', timestamp: daysAgo(3) }
]

const checks = []
let failed = 0
const check = (name, ok, detail) => {
  checks.push({ name, ok, detail })
  if (!ok) failed += 1
}

const browser = await puppeteer.launch({
  executablePath: CHROME,
  headless: 'new',
  args: ['--no-sandbox', '--disable-dev-shm-usage']
})

async function loginAs(role, handler) {
  const context = await browser.createBrowserContext()
  const page = await context.newPage()
  let signedIn = false
  await page.setViewport({ width: 1600, height: 1000 })
  const errors = []
  page.on('pageerror', (err) => errors.push(String(err).slice(0, 160)))
  await page.setRequestInterception(true)
  page.on('request', (req) => {
    const path = pathOf(req.url())
    if (req.url().includes('cdn.jsdelivr.net')) return req.abort()
    const custom = handler?.(path, req)
    if (custom) {
      return req.respond({
        status: custom.status || 200,
        contentType: 'application/json',
        body: envelope(custom.body)
      })
    }
    if (path === '/api/auth/login') signedIn = true
    if (path === '/api/me' && !signedIn) {
      return req.respond({ status: 401, contentType: 'application/json', body: envelope(null) })
    }
    if (path === '/api/auth/login' || path === '/api/me') {
      return req.respond({ status: 200, contentType: 'application/json', body: envelope(USERS[role]) })
    }
    // 未桩的业务接口：后端 8080 在线时若放行会拿到 401 → request.js 跳登录，断言全部失效。
    // 这里统一回 403（有权限提示、不跳登录），与本套件的桩策略一致。
    if (path.startsWith('/api/')) {
      return req.respond({ status: 403, contentType: 'application/json', body: envelope(null) })
    }
    return req.continue()
  })

  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector(`button[data-role="${role}"]`)
  await page.click(`button[data-role="${role}"]`)
  await page.waitForSelector('#username', { visible: true })
  await page.type('#username', role)
  await page.type('#password', 'DemoPass!2026')
  await Promise.all([
    page.waitForFunction(() => location.pathname !== '/login', { timeout: 20000 }),
    page.click('#submit-btn')
  ])
  return { page, errors }
}

try {
  // ---------------- 管理员大屏 ----------------
  const { page, errors } = await loginAs('admin', (path) => {
    if (path === '/api/dashboard/summary') return { body: DASHBOARD }
    if (path === '/api/research/table-assessment-tasks/metrics') {
      return { body: { tasksToday: 8, completed: 6, blocked: 0, failed: 2, running: 0,
        pendingReview: 3, syncedSnapshots: 8, averageSeconds: 1 } }
    }
    if (path === '/api/subjects') return { body: ADMIN_SUBJECTS }
    if (path === '/api/qc/stats') return { body: QC_STATS }
    if (path === '/api/audit-logs/page') {
      return { body: { items: AUDIT, page: 1, pageSize: 8, total: AUDIT.length } }
    }
    return null
  })

  await page.waitForSelector('.metric__value', { timeout: 20000 })
  await page.waitForFunction(
    () => document.querySelectorAll('.echart canvas').length === 2,
    { timeout: 20000 }
  )
  const metricValues = await page.evaluate(() =>
    [...document.querySelectorAll('.metric__value')].map((n) => n.textContent.trim())
  )
  check('工作台使用档案、随访和研究评估指标', metricValues.join(',') === '42,3,2,5', metricValues.join(','))
  check('两个 ECharts 图表渲染', true, 'canvas=2')
  const auditRows = await page.evaluate(() => document.querySelectorAll('.audit .el-table__row').length)
  check('审计流渲染（上限 8 条）', auditRows === 5, `rows=${auditRows}`)
  // Wait for the initial dashboard transitions before asking Edge for a full-page frame.
  await page.evaluate(async () => {
    await document.fonts.ready
    const finite = document.getAnimations().filter(a => Number.isFinite(a.effect?.getComputedTiming().endTime))
    await Promise.allSettled(finite.map(a => a.finished))
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
  })
  await page.screenshot({ path: join(shotDir, 'p4-admin.png'), fullPage: true })

  // 侧边栏导航：审计日志
  await page.evaluate(() => {
    const item = [...document.querySelectorAll('.el-menu-item')].find((n) =>
      n.textContent.includes('审计日志')
    )
    item?.click()
  })
  await page.waitForFunction(() => location.pathname === '/admin/audit', { timeout: 15000 })
  await page.waitForSelector('.audit__table .el-table__row', { timeout: 15000 })
  const auditPageRows = await page.evaluate(
    () => document.querySelectorAll('.audit__table .el-table__row').length
  )
  check('审计页导航成功且行数正确', auditPageRows === 5, `rows=${auditPageRows}`)
  await page.screenshot({ path: join(shotDir, 'p4-audit-page.png') })

  check('管理员无页面异常', errors.length === 0, errors[0] || 'none')
  await page.close()

  // ---------------- 患者：A 未绑定档案 ----------------
  const a = await loginAs('patient', (path) => {
    if (path === '/api/patients/me/research-summary') {
      return {
        body: {
          subjectId: null,
          summary: '您的账号还没有绑定健康档案，绑定后这里会显示医生复核过的结论。',
          followUpSummary: '绑定档案后，这里会显示医生安排的复诊时间。',
          limitations: ['如需绑定，请联系您的主治医生。']
        }
      }
    }
    return null
  })
  await a.page.waitForSelector('.hcard__status', { timeout: 20000 })
  await a.page.waitForFunction(
    () => document.body.textContent.includes('绑定健康档案后，可在这里查看医生发布的说明'),
    { timeout: 15000 }
  )
  const aText = await a.page.evaluate(() => document.querySelector('.patient-home')?.textContent.replace(/\s+/g, ' '))
  check('患者未绑定 → 绑定提示文案', aText.includes('绑定健康档案后，可在这里查看医生发布的说明'), aText.slice(0, 40))
  check('患者未绑定 → 无侧边栏', !(await a.page.evaluate(() => !!document.querySelector('aside.shell__aside'))), '')
  await a.page.screenshot({ path: join(shotDir, 'p4-patient-unbound.png'), fullPage: true })
  await a.page.close()

  // ---------------- 患者：B 已绑定 + 有复诊 ----------------
  const b = await loginAs('patient', (path) => {
    if (path === '/api/patients/me/research-summary') {
      return {
        body: {
          subjectId: 1,
          subjectCode: 'DEMO-001',
          alias: '张样本',
          state: 'CONFIRMED',
          summary: '医生已复核研究验证结果。',
          followUpSummary: '下次复诊：2026-12-15 09:00',
          limitations: ['课程演示结果，不构成诊断。']
        }
      }
    }
    if (path === '/api/patients/me/follow-up') {
      return {
        body: {
          next: { id: 1, scheduledAt: '2026-12-15T01:00:00Z', purpose: '认知量表复查 + 影像', status: 'PLANNED' },
          overdueCount: 0
        }
      }
    }
    if (path === '/api/patients/me/doctor') {
      return { body: { name: '李医生', department: '神经内科', phone: '010-0000' } }
    }
    return null
  })
  await b.page.waitForFunction(() => document.body.textContent.includes('张样本'), { timeout: 20000 })
  const bVisit = await b.page.evaluate(() => document.querySelector('.hcard__value')?.textContent.trim())
  check('患者已绑定 → 显示复诊日期', /2026/.test(bVisit || ''), bVisit || '(empty)')
  const visitPurpose = await b.page.$eval('.hcard--visit', (element) => element.innerText)
  check('患者已绑定 → 显示复诊事项', visitPurpose.includes('认知量表复查 + 影像'), '')
  const dialLink = await b.page.$('a[href="tel:0100000"]')
  check('患者有联系方式 → 显示拨号链接', Boolean(dialLink), '')
  await b.page.screenshot({ path: join(shotDir, 'p4-patient-bound.png'), fullPage: true })
  await b.page.close()

  // ---------------- 患者：C 403 降级 ----------------
  const c = await loginAs('patient', (path) => {
    if (path === '/api/patients/me/research-summary') return { status: 403, body: null }
    return null
  })
  await c.page.waitForFunction(
    () => document.body.textContent.includes('暂时无法读取医生说明'),
    { timeout: 20000 }
  )
  const cText = await c.page.evaluate(() => document.querySelector('.hcard--research button')?.textContent.trim())
  check('患者 403 → 可重试', /重新加载/.test(cText || ''), (cText || '').slice(0, 40))
  const cStatus = await c.page.evaluate(() => document.querySelector('.hcard--research .hcard__status')?.textContent.trim())
  check('患者 403 → 状态文案一致', /暂时无法读取医生说明/.test(cStatus || ''), cStatus || '')
  await c.page.screenshot({ path: join(shotDir, 'p4-patient-403.png'), fullPage: true })
  await c.page.close()
} finally {
  await browser.close()
}

console.log(JSON.stringify({ ok: failed === 0, failed, checks }, null, 2))
process.exit(failed === 0 ? 0 : 1)
