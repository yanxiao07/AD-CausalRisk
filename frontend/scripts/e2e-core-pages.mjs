import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import puppeteer from 'puppeteer-core'

const BASE = process.env.E2E_BASE_URL || 'http://127.0.0.1:5173'
const CHROME = process.env.E2E_CHROME
  || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'
const OUT = path.resolve(process.cwd(), '.tmp/e2e-core')
fs.mkdirSync(OUT, { recursive: true })

const ACCOUNTS = {
  doctor: { id: 11, username: 'doctor', roles: ['DOCTOR'], menus: [] },
  admin: { id: 1, username: 'admin', roles: ['ADMIN'], menus: [] },
  researcher: { id: 12, username: 'researcher', roles: ['RESEARCHER'], menus: [] },
  patient: { id: 21, username: 'patient', roles: ['PATIENT'], menus: [] }
}

const SUBJECT = {
  id: 101,
  subjectCode: 'CARE-E2E-101',
  alias: '慢病随访演示档案',
  status: 'ACTIVE',
  dataVersion: 'care-e2e-101',
  archiveType: 'CARE',
  createdAt: '2026-01-08T09:10:00+08:00'
}

function envelope(data) {
  return {
    code: 0,
    message: 'OK',
    data,
    errorCode: null,
    traceId: 'e2e-trace',
    timestamp: new Date().toISOString()
  }
}

function createMockState() {
  const state = {
    session: null,
    requests: [],
    patientSummary: { subjectCode: SUBJECT.subjectCode, state: 'NO_TASK' },
    dueCards: [],
    workflowStatus: 'PENDING_ADMIN',
    consent: {
      bound: true,
      decided: true,
      researchUse: true,
      followUpContact: false,
      history: [
        { recordedAt: '2026-01-10T10:00:00+08:00', researchUse: true, followUpContact: false }
      ],
      updatedAt: '2026-01-10T10:00:00+08:00'
    },
    workflows: {
      'enr-e2e-1': {
        enrollmentId: 'enr-e2e-1',
        subjectCode: 'CARE-E2E-101',
        project: '真实世界验证项目',
        status: 'PENDING_ADMIN',
        history: [
          {
            id: 1, action: 'CREATE', fromStatus: null, toStatus: 'DRAFT',
            actorName: '医生', comment: '门诊发现认知下降', nextRole: 'DOCTOR',
            createdAt: '2026-01-12T09:00:00+08:00'
          },
          {
            id: 2, action: 'ACCEPT', fromStatus: 'DRAFT', toStatus: 'PENDING_ADMIN',
            actorName: '管理员', comment: '受理', nextRole: 'ADMIN',
            createdAt: '2026-01-12T10:00:00+08:00'
          }
        ]
      }
    }
  }
  return state
}

function workbench() {
  const queue = (count, target, title) => ({
    count,
    target,
    items: count
      ? [{ alias: '高危患者甲', subjectCode: 'CARE-E2E-101', subjectId: 101, title, target }]
      : []
  })
  return {
    pendingReview: queue(3, '/reviews?tab=research&status=PENDING', '待复核结果'),
    highRiskResearch: queue(2, '/reviews?tab=research', '研究复核'),
    highRiskLegacy: queue(1, '/reviews?tab=legacy', '旧规则复核'),
    followUpOverdue: queue(3, '/follow-ups', '随访逾期'),
    qualityExceptions: queue(4, '/quality?status=ISSUES', '质控异常'),
    reportsUnsigned: queue(0, '/reports', '报告待签字'),
    failedAssessments: queue(0, '/tasks?status=FAILED', '评估失败')
  }
}

function careGaps() {
  return {
    gaps: [
      {
        code: 'APOE_E4_MISSING',
        label: '补充 APOE ε4 基因检测',
        severity: 'WARN',
        detail: '当前档案缺少 APOE ε4，补录后才能用于研究模型评估。',
        nextAction: { type: 'ADD_FEATURE_APOE', label: '补录 APOE ε4' }
      },
      {
        code: 'FOLLOW_UP_DUE',
        label: '安排 24 个月结局随访',
        severity: 'INFO',
        detail: '用于验证队列的结局随访尚未安排。',
        nextAction: { type: 'SCHEDULE_FOLLOW_UP', label: '安排随访' }
      }
    ]
  }
}

function eventBody(req) {
  try {
    return req.postData() ? JSON.parse(req.postData()) : null
  } catch {
    return req.postData()
  }
}

async function handleApi(state, req) {
  const url = new URL(req.url())
  const pathname = url.pathname
  const method = req.method()
  const body = eventBody(req)
  state.requests.push({ method, path: pathname, body, headers: req.headers(), query: Object.fromEntries(url.searchParams) })

  if (pathname.includes('/timepoint-graph/examples/')) {
    if (state.unavailable) throw Object.assign(new Error('test unavailable'), { fixtureStatus: 503 })
    const examples = JSON.parse(fs.readFileSync('src/data/constructedTimepointReplay.json', 'utf8'))
    const receipt = examples[pathname.split('/').at(-1)]
    if (state.mismatch) receipt.nodes[0].sourceRef = 'changed'
    return envelope(receipt)
  }
  if (pathname === '/api/auth/login' && method === 'POST') {
    const username = String(body?.username || '')
    const user = ACCOUNTS[username]
    assert.ok(user, `unknown mocked account: ${username}`)
    state.session = user
    return envelope(user)
  }
  if (pathname === '/api/me') {
    assert.ok(state.session, 'unauthorized /api/me without login')
    return envelope(state.session)
  }
  if (pathname === '/api/auth/csrf') {
    return envelope({ token: 'e2e-csrf-token', headerName: 'X-CSRF-TOKEN' })
  }
  if (pathname === '/api/auth/logout') {
    state.session = null
    return envelope(null)
  }
  if (pathname === '/api/notifications/unread-count') {
    return envelope({ count: 0 })
  }
  if (pathname === '/api/audit-logs/page' && state.auditPreview) {
    return envelope({ items: state.auditPreview, page: 1, pageSize: 8, total: 12 })
  }
  if (pathname === '/api/doctor/workbench') {
    const queues = workbench()
    if (state.sameName) {
      queues.followUpOverdue.items.push({ ...queues.followUpOverdue.items[0], subjectId: 102, subjectCode: 'CARE-E2E-102' })
      queues.failedAssessments.items.push({ alias: '无档案标识', title: '不可归并', target: '/tasks' })
    }
    return envelope(queues)
  }
  if (pathname === '/api/subjects' && method === 'GET') {
    if (state.followUpSearch) {
      const match = url.searchParams.get('keyword') === state.followUpSearch.subjectCode
      return envelope({ items: match ? [state.followUpSearch] : [SUBJECT], page: 1, pageSize: 20, total: match ? 1 : 101 })
    }
    return envelope({ items: [SUBJECT], page: 1, pageSize: 20, total: 1 })
  }
  if (pathname === '/api/follow-ups' && state.followUpPlan) {
    const items = state.followUpPlan.status === 'PLANNED' ? [state.followUpPlan] : []
    return envelope({ items, page: 1, pageSize: 20, total: items.length })
  }
  if (pathname === '/api/subjects/201/follow-ups') {
    return envelope(state.followUpRead ? await state.followUpRead() : [])
  }
  if (pathname === '/api/follow-ups/7' && method === 'PATCH' && state.followUpPlan) {
    if (body.appointmentRevision !== state.followUpPlan.appointmentRevision) {
      throw Object.assign(new Error('预约版本已变化'), { fixtureStatus: 409 })
    }
    state.followUpPlan = { ...state.followUpPlan, status: body.status }
    return envelope(state.followUpPlan)
  }
  if (pathname === '/api/research/table-assessment-tasks/reports' && state.taskPages) {
    const rows = url.searchParams.get('dataScope') === 'CONSTRUCTED_VALIDATION'
      ? [{ taskId: 33, subjectCode: 'PAGE-SAMPLE', status: 'BLOCKED' }] : state.taskPages
    const page = Number(url.searchParams.get('page'))
    const pageSize = Number(url.searchParams.get('pageSize'))
    if (page === 2 && state.failSecondResearchPage) {
      state.failSecondResearchPage = false
      throw Object.assign(new Error('人工分页故障'), { fixtureStatus: 503 })
    }
    return envelope({ items: rows.slice((page - 1) * pageSize, page * pageSize), page, pageSize, total: rows.length })
  }
  if (state.taskPages && ['/api/research/assessment-requests', '/api/research/supplements'].includes(pathname)) {
    return envelope({ items: [], total: 0, page: 1 })
  }
  if (pathname === '/api/patient-account-requests' && state.handoffDoctors) {
    return envelope([{ id: 44, subjectId: 101, subjectCode: state.applicationCode || SUBJECT.subjectCode, status: 'ISSUED' }])
  }
  if (pathname === '/api/patient-account-requests/44/responsible-doctor/candidates') {
    if (state.handoffUnavailable) throw Object.assign(new Error('候选医生暂时无法读取'), { fixtureStatus: 503 })
    return envelope(state.handoffDoctors)
  }
  if (pathname === '/api/patient-account-requests/44/responsible-doctor' && method === 'POST') {
    return envelope({ status: 'ISSUED' })
  }
  if (pathname === '/api/subjects/101' && method === 'GET') {
    return envelope({ subject: SUBJECT, visits: [], features: [] })
  }
  if (pathname === '/api/subjects/101/capabilities') {
    return envelope({
      readRaw: true, manage: true, record: true, writeClinical: true, requestAssessment: true
    })
  }
  if (pathname === '/api/subjects/101/care-gaps') {
    return envelope(careGaps())
  }
  if (pathname === '/api/patient-account-requests/status') {
    return envelope({ canApply: false, qualityStatus: 'PASS', accountStatus: 'ISSUED' })
  }
  if (pathname === '/api/doctor/validation-candidates/options') {
    return envelope([
      {
        projectCode: 'E2E-PROJECT',
        name: '真实世界验证项目',
        researchers: [{ userId: 12, username: 'researcher', displayName: '研究医生' }]
      }
    ])
  }
  if (pathname === '/api/doctor/validation-candidates' && method === 'POST') {
    return envelope({ enrollmentId: 'enr-draft-1', status: 'DRAFT' })
  }
  if (pathname === '/api/admin/research-projects') {
    return envelope([])
  }
  if (pathname === '/api/admin/research-projects/expiring') {
    return envelope([])
  }
  if (pathname === '/api/quality-checks') {
    const subjectId = url.searchParams.get('subjectId')
    const items = subjectId ? [{
      id: Number(subjectId), subjectId: Number(subjectId), subjectCode: `CARE-E2E-${subjectId}`,
      qualityStatus: 'WARN', issues: []
    }] : []
    return envelope({ items, page: 1, pageSize: 20, total: items.length })
  }
  if (pathname === '/api/import-jobs') {
    return envelope({ items: [], page: 1, pageSize: 1, total: 0 })
  }
  if (pathname === '/api/research/table-assessment-tasks/summary') {
    return envelope({ tasksToday: 0, completedToday: 0, failedToday: 0, recent: [] })
  }
  if (pathname === '/api/research/validation-cohort') {
    return envelope({ items: [], page: 1, pageSize: 20, total: 0 })
  }
  if (pathname === '/api/research/validation-cohort/workflow/todos') {
    const roles = state.session?.roles || []
    const status = roles.includes('ADMIN') ? 'PENDING_ADMIN'
      : roles.includes('DOCTOR') ? state.workflows['enr-e2e-1'].status : 'AUTHORIZED'
    return envelope([
      {
        enrollmentId: 'enr-e2e-1',
        subjectCode: 'CARE-E2E-101',
        alias: '慢病随访演示档案',
        project: '真实世界验证项目',
        status,
        nextAction: status === 'PENDING_ADMIN' ? 'AUTHORIZE' : roles.includes('DOCTOR') ? 'START_REVIEW' : 'START'
      }
    ])
  }
  if (pathname === '/api/research/validation-cohort/enr-e2e-1/workflow') {
    if (method === 'POST') {
      const action = String(body?.action || '')
      const map = {
        ACCEPT: 'PENDING_ADMIN',
        AUTHORIZE: 'AUTHORIZED',
        START: 'IN_ANALYSIS',
        REPORT: 'REPORTED',
        START_REVIEW: 'DOCTOR_REVIEW',
        CLOSE: 'CLOSED',
        RETURN: 'RETURNED',
        REVOKE: 'REVOKED'
      }
      const workflow = state.workflows['enr-e2e-1']
      if (action === 'START_REVIEW' && body.reportId === workflow.reviewReport?.id) {
        workflow.reviewReport.started = true
      }
      workflow.status = map[action] || workflow.status
      if (action === 'CLOSE') workflow.reviewReport = null
      workflow.history = [
        ...workflow.history,
        {
          id: workflow.history.length + 1,
          action,
          fromStatus: workflow.history.at(-1)?.toStatus || null,
          toStatus: workflow.status,
          actorName: state.session?.username || 'tester',
          comment: body?.comment || '',
          nextRole: 'ADMIN',
          createdAt: new Date().toISOString()
        }
      ]
      return envelope(workflow)
    }
    return envelope(state.workflows['enr-e2e-1'])
  }
  if (pathname === '/api/patients/me/research-summary') {
    return envelope(state.patientSummary)
  }
  if (pathname === '/api/patients/me/memos') {
    return envelope([{ id: 5, content: '复诊前记得带上检查材料' }])
  }
  if (pathname === '/api/patients/me/flash-cards/due') {
    return envelope(state.dueCards)
  }
  if (pathname === '/api/patients/me/consent' && method === 'GET') {
    return envelope(state.consent)
  }
  if (pathname === '/api/patients/me/consent' && method === 'PUT') {
    state.consent = {
      ...state.consent,
      researchUse: Boolean(body?.researchUse),
      followUpContact: Boolean(body?.followUpContact),
      updatedAt: new Date().toISOString(),
      history: [
        {
          recordedAt: new Date().toISOString(),
          researchUse: Boolean(body?.researchUse),
          followUpContact: Boolean(body?.followUpContact)
        },
        ...state.consent.history
      ]
    }
    return envelope(state.consent)
  }
  if (pathname === '/api/patients/me/timeline') {
    return envelope({
      bound: true,
      subjectCode: 'CARE-E2E-101',
      alias: '慢病随访演示档案',
      events: [
        {
          type: 'FOLLOW_UP',
          occurredAt: '2026-06-01T09:00:00+08:00',
          title: '医生安排了 24 个月结局随访',
          detail: '随访日期：2026-12-01；请按时到记忆门诊复查。',
          status: '已确认'
        },
        {
          type: 'ASSESSMENT',
          occurredAt: '2026-02-10T10:00:00+08:00',
          title: '医生说明：目前风险可控',
          detail: '建议保持规律作息，按计划复诊。',
          status: '已发布'
        },
        {
          type: 'VISIT',
          occurredAt: '2026-01-08T09:10:00+08:00',
          title: '完成基线访视',
          detail: 'MMSE 26 / MoCA 22 / CDR-SB 0.5',
          values: [
            { label: 'MMSE', value: '26' },
            { label: 'MoCA', value: '22' }
          ]
        }
      ]
    })
  }
  if (pathname === '/api/patients/me/consent-history') {
    return envelope({ items: state.consent.history })
  }
  return envelope({})
}

async function installMock(page, state) {
  await page.setRequestInterception(true)
  page.on('request', req => {
    let requested
    try { requested = new URL(req.url()) } catch { requested = null }
    if (!requested || requested.origin !== new URL(BASE).origin || !requested.pathname.startsWith('/api/')) {
      void req.continue()
      return
    }
    void (async () => {
      try {
        if (requested.pathname === '/api/patients/me/flash-cards/due' && state.dueCardsUnavailable) {
          await req.respond({
            status: 503,
            contentType: 'application/json; charset=utf-8',
            body: JSON.stringify(envelope(null))
          })
          return
        }
        const data = await handleApi(state, req)
        await req.respond({
          status: 200,
          contentType: 'application/json; charset=utf-8',
          body: JSON.stringify(data)
        })
      } catch (err) {
        await req.respond({
          status: err.fixtureStatus || 500,
          contentType: 'application/json; charset=utf-8',
          body: JSON.stringify({ code: err.fixtureStatus || 500, message: String(err?.message || err) })
        })
      }
    })()
  })
}

async function login(page, role, { start = '/login', destination } = {}) {
  await page.goto(`${BASE}${start}`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector(`.role-card[data-role="${role}"]`)
  await page.click(`.role-card[data-role="${role}"]`)
  await page.click('#username', { clickCount: 3 })
  await page.keyboard.press('Backspace')
  await page.type('#username', role)
  await page.click('#password', { clickCount: 3 })
  await page.keyboard.press('Backspace')
  await page.type('#password', 'DemoPass!2026')
  await page.click('#submit-btn')
  const home = role === 'doctor' ? '/doctor'
    : role === 'admin' ? '/admin'
      : role === 'researcher' ? '/researcher' : '/patient'
  await page.waitForFunction(target => location.pathname + location.search + location.hash === target,
    {}, destination ?? home)
}

async function selectFirstOption(page, index) {
  const wrappers = await page.$$('.el-dialog .el-select__wrapper')
  assert.ok(wrappers[index], `select ${index} not found`)
  await wrappers[index].click()
  await page.keyboard.press('ArrowDown')
  await page.keyboard.press('Enter')
}

async function clickButtonByText(page, selector, text) {
  await page.waitForFunction(
    (sel, label) => [...document.querySelectorAll(sel)].some(
      el => el.textContent.trim().includes(label)
    ),
    {},
    selector,
    text
  )
  const clicked = await page.evaluate((sel, label) => {
    const target = [...document.querySelectorAll(sel)].find(
      el => el.textContent.trim().includes(label)
    )
    if (!target) return false
    target.click()
    return true
  }, selector, text)
  assert.equal(clicked, true, `button not found: ${text}`)
}

async function bodyText(page) {
  return page.evaluate(() => document.body?.innerText || '')
}

async function runTest(browser, name, fn) {
  const context = await browser.createBrowserContext()
  const page = await context.newPage()
  await page.setViewport({ width: 1440, height: 1000 })
  const state = createMockState()
  await installMock(page, state)
  const pageErrors = []
  page.on('pageerror', err => pageErrors.push(String(err?.message || err)))
  try {
    await fn(page, state)
    if (pageErrors.length) {
      throw new Error(`pageerror: ${pageErrors.join(' | ')}`)
    }
    console.log(`PASS ${name}`)
    return true
  } catch (err) {
    const shot = path.join(OUT, `${name.replace(/[^a-z0-9-]+/gi, '-')}.png`)
    try { await page.screenshot({ path: shot, fullPage: true }) } catch { /* ignore */ }
    console.error(`FAIL ${name}: ${err?.message || err}`)
    console.error(`     screenshot: ${shot}`)
    return false
  } finally {
    await context.close()
  }
}

const browser = await puppeteer.launch({
  executablePath: CHROME,
  headless: 'new',
  args: ['--no-sandbox', '--disable-dev-shm-usage']
})

const cases = [
  ['replay-evidence-switch-and-route-diagnostic', async (page, state) => {
    await page.goto(BASE + '/evidence-replay')
    await page.waitForSelector('.hero-toggle')
    assert.equal(await page.$('.receipt-check'), null)
    assert.equal((await page.$$('.dial-ok')).length, 10)
    await page.click('.route-lab button')
    await page.waitForSelector('.route-lab button[aria-pressed=true]')
    assert.equal(await page.$eval('.lab-reading strong', el => el.innerText), '63.03%')
    assert.equal(await page.$eval('[data-testid=sample-cif]', el => el.innerText), '63.20%')
    await page.click('.hero-toggle button:nth-child(2)')
    await page.waitForSelector('.case-result.is-blocked')
    assert.equal((await page.$$('.dial-missing')).length, 2)
    assert.equal(await page.$('.route-lab'), null)
    assert.equal(await page.$('[data-testid=sample-cif]'), null)
    assert.equal(state.requests.filter(r => r.path.includes('timepoint-graph')).length, 0)
    await page.goBack()
    await page.waitForSelector('.route-lab button[aria-pressed=false]')
    await page.setViewport({ width: 375, height: 820 })
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 375)
  }],
  ['research-receipt-check-mismatch-and-outage', async (page, state) => {
    await login(page, 'researcher')
    await page.goto(BASE + '/evidence-replay')
    await page.waitForSelector('.receipt-check button')
    for (const [flag, message] of [['normal', '逐字段一致'], ['mismatch', '回执有差异'], ['unavailable', '未核实']]) {
      state[flag] = true
      await page.click('.receipt-check button')
      await page.waitForFunction(t => document.querySelector('.receipt-check').innerText.includes(t), {}, message)
      state[flag] = false
    }
    assert.equal(state.requests.filter(r => r.path.includes('timepoint-graph/examples/')).length, 6)
    assert.equal(await page.$eval('[data-testid=sample-cif]', el => el.innerText), '63.20%')
  }],
  ['doctor-archive-queues-keep-identities-separate', async (page, state) => {
    state.sameName = true
    await login(page, 'doctor')
    await clickButtonByText(page, 'button', '按档案查看')
    await page.waitForSelector('.archive-split nav button')
    assert.equal((await page.$$('.archive-split nav button')).length, 2)
    assert.equal((await page.$$('.archive-body .lane')).length, 5)
    if (process.env.OUT) await page.screenshot({ path: path.join(process.env.OUT, 'archive.png') })
    await clickButtonByText(page, '.archive-split nav button', 'CARE-E2E-102')
    assert.equal((await page.$$('.archive-body .lane')).length, 1)
    assert.ok(!(await page.$eval('.archive-body', el => el.innerText)).includes('质控异常'))
    await clickButtonByText(page, '.archive-split nav button', 'CARE-E2E-101')
    await clickButtonByText(page, '.archive-body button', '质控异常')
    await page.waitForFunction(() => location.pathname === '/quality' && location.search.includes('subjectId=101'))
  }],
  ['researcher-cannot-open-clinical-booking-tools', async (page) => {
    await login(page, 'researcher')
    await page.goto(`${BASE}/followups`, { waitUntil: 'domcontentloaded' })
    await page.waitForFunction(() => location.pathname === '/401')
    assert.ok((await bodyText(page)).includes('没有访问权限'))
  }],

  ['replay-shareable-case-and-labeled-prediction', async (page) => {
    await page.goto(`${BASE}/evidence-replay?case=unknown-availability#case`)
    await page.waitForSelector('.case-result.is-blocked')
    assert.equal(await page.$('[data-testid="sample-cif"]'), null)
    await page.click('#case-title + a')
    await clickButtonByText(page, '.hero-toggle button', '提前一天可用')
    await page.waitForSelector('[data-testid="sample-cif"]')
    assert.match(await page.$eval('.case-result', el => el.innerText), /人工样例预测/)
    assert.equal(new URL(page.url()).searchParams.get('case'), 'before-index')
    await page.goBack()
    await page.waitForSelector('.case-result.is-blocked')
  }],

  ['replay-catalog-login-returns-to-requested-tab', async (page) => {
    await page.goto(`${BASE}/evidence-replay#handoff`)
    await page.waitForSelector('.history-link')
    await page.click('.history-link')
    await page.waitForFunction(() => location.pathname === '/login')
    const loginUrl = new URL(page.url())
    assert.equal(loginUrl.searchParams.get('redirect'), '/research?tab=catalog')
    await login(page, 'researcher', { start: loginUrl.pathname + loginUrl.search, destination: '/research?tab=catalog' })
    await page.waitForSelector('#tab-catalog[aria-selected="true"]')
  }],

  ['replay-catalog-login-respects-role', async (page) => {
    await login(page, 'doctor', { start: '/research?tab=catalog' })
    await page.goto(`${BASE}/evidence-replay#handoff`)
    await page.waitForSelector('.replay-footer')
    assert.equal(await page.$('.history-link'), null)
  }],

  ['replay-catalog-keeps-destination-after-peer-login', async (page, state) => {
    await page.goto(`${BASE}/research?tab=catalog`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('#username')
    const peer = await page.browserContext().newPage()
    try {
      await installMock(peer, state)
      await login(peer, 'researcher')
      await page.waitForSelector('#tab-catalog[aria-selected="true"]')
      const destination = new URL(page.url())
      assert.equal(destination.pathname + destination.search, '/research?tab=catalog')
    } finally {
      await peer.close()
    }
  }],

  ['D1-doctor-workbench-pending-and-risk-queues', async (page) => {
    await login(page, 'doctor')
    await page.waitForSelector('.queue-card')
    const cards = await page.$$eval('.queue-card', nodes => nodes.map(node => ({
      label: node.querySelector('.queue-card__label')?.textContent?.trim() || '',
      count: node.querySelector('.queue-card__count')?.textContent?.trim() || ''
    })))
    assert.equal(cards.length, 6, 'expected risk card plus five aggregated cards')
    assert.equal(cards[0].count, '3', 'risk card must sum research + legacy')
    assert.ok(cards.some(card => card.label.includes('高危未复核')), 'missing risk queue')
    assert.ok(cards.some(card => card.label.includes('待复核结果')), 'missing merged pending queue')
    assert.ok(cards.some(card => card.label.includes('随访逾期')), 'missing follow-up queue')
    await page.click('.queue-card--risk .split-link')
    await page.waitForFunction(() => location.pathname === '/reviews')
  }],

  ['doctor-quality-queue-opens-the-authorized-quality-list', async (page) => {
    await login(page, 'doctor')
    for (const [selector, expectedSubject] of [['.queue-card__all', null], ['.queue-items button', '101']]) {
      await page.goto(`${BASE}/doctor`, { waitUntil: 'domcontentloaded' })
      const target = await page.waitForFunction(selector => {
        const card = [...document.querySelectorAll('.queue-card')].find(
          item => item.querySelector('.queue-card__label')?.textContent.includes('质控异常')
        )
        return card?.querySelector(selector)
      }, {}, selector)
      await target.asElement().click()
      await page.waitForFunction(() => location.pathname === '/quality')
      await page.waitForSelector('.qc-page')
      const url = new URL(page.url())
      assert.equal(url.searchParams.get('status'), 'ISSUES')
      assert.equal(url.searchParams.get('subjectId'), expectedSubject)
      assert.ok(!(await bodyText(page)).includes('生成测试快照'))
    }
  }],

  ['doctor-quality-filter-follows-same-page-navigation-and-history', async (page) => {
    await login(page, 'doctor')
    const subjectInput = '.qc-page input[placeholder="受试者 ID"]'
    const requests = []
    page.on('request', request => {
      const url = new URL(request.url())
      if (url.pathname === '/api/quality-checks') {
        requests.push([url.searchParams.get('subjectId'), url.searchParams.get('status'), url.searchParams.get('page')])
      }
    })

    async function assertSubject(subjectId) {
      await page.waitForFunction((input, id) => {
        const query = new URLSearchParams(location.search)
        const codes = [...document.querySelectorAll('.qc-page .subject__code')].map(node => node.textContent.trim())
        return location.pathname === '/quality' && query.get('subjectId') === id && query.get('status') === 'ISSUES'
          && document.querySelector(input)?.value === id && codes.length === 1 && codes[0] === `CARE-E2E-${id}`
      }, { timeout: 5000 }, subjectInput, subjectId).catch(async cause => {
        const inputValue = await page.$eval(subjectInput, input => input.value)
        throw new Error(`QC subject ${subjectId}: URL=${page.url()}, input=${inputValue}, requests=${JSON.stringify(requests)}`, { cause })
      })
      assert.deepEqual(requests.at(-1), [subjectId, 'ISSUES', '1'])
    }

    await page.goto(`${BASE}/quality?status=ISSUES&subjectId=101`, { waitUntil: 'domcontentloaded' })
    await assertSubject('101')
    await page.evaluate(() => document.querySelector('#app').__vue_app__.config.globalProperties.$router.push({
      name: 'QcList', query: { status: 'ISSUES', subjectId: '202' }
    }))
    await assertSubject('202')
    await page.goBack()
    await assertSubject('101')
    await page.goForward()
    await assertSubject('202')

    await page.focus(subjectInput)
    await page.keyboard.down('Control')
    await page.keyboard.press('KeyA')
    await page.keyboard.up('Control')
    await page.type(subjectInput, '303')
    assert.equal(await page.$eval(subjectInput, input => input.value), '303')
    await page.keyboard.press('Enter')
    await assertSubject('303')
    await page.goBack()
    await assertSubject('202')
    await page.goForward()
    await assertSubject('303')

    assert.deepEqual(requests, ['101', '202', '101', '202', '303', '202', '303']
      .map(id => [id, 'ISSUES', '1']))
  }],

  ['D2-care-gap-and-doctor-draft', async (page, state) => {
    await login(page, 'doctor')
    await page.goto(`${BASE}/subjects?subjectId=101`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.care-gap__item')
    const titles = await page.$$eval('.care-gap__title-row strong', nodes => nodes.map(n => n.textContent.trim()))
    assert.ok(titles.some(text => text.includes('APOE')), 'APOE care gap not rendered')
    assert.ok(titles.some(text => text.includes('随访')), 'follow-up care gap not rendered')
    await clickButtonByText(page, '.care-gap__item .el-button', '补录 APOE')
    await page.waitForSelector('.el-dialog', { visible: true })
    assert.ok((await bodyText(page)).includes('补录检验和影像结果'), 'feature dialog did not open')
    await page.click('.el-dialog .el-button');
    await page.waitForSelector('.el-dialog', { visible: false }).catch(() => {})

    await page.waitForSelector('.drawer__actions')
    await clickButtonByText(page, '.drawer__actions .el-button', '标记为验证病例')
    await page.waitForSelector('.el-dialog', { visible: true })
    await selectFirstOption(page, 0)
    await selectFirstOption(page, 1)
    await page.type('.el-dialog textarea', '门诊发现认知下降，建议纳入验证队列。')
    await clickButtonByText(page, '.el-dialog .el-button', '确认标记')
    await page.waitForFunction(() => document.body.innerText.includes('已标记为验证病例'))
    const candidate = state.requests.find(r => r.path === '/api/doctor/validation-candidates' && r.method === 'POST')
    assert.ok(candidate, 'candidate POST was not sent')
    assert.equal(candidate.body.subjectId, 101)
    assert.equal(candidate.body.projectCode, 'E2E-PROJECT')
  }],

  ['X1-admin-approves-workflow', async (page, state) => {
    await login(page, 'admin')
    await page.goto(`${BASE}/admin/validation`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.todo-row')
    assert.ok(!(await bodyText(page)).includes('研究复核'), 'administrator sees a doctor-only shortcut')
    await page.click('.todo-row')
    await page.waitForSelector('.workflow-buttons')
    await clickButtonByText(page, '.workflow-buttons .el-button', '批准授权')
    await page.waitForFunction(() => document.body.innerText.includes('已授权'))
    const post = state.requests.find(r => r.path === '/api/research/validation-cohort/enr-e2e-1/workflow' && r.method === 'POST')
    assert.ok(post, 'workflow POST was not sent')
    assert.equal(post.body.action, 'AUTHORIZE')
    assert.equal(state.workflows['enr-e2e-1'].status, 'AUTHORIZED')
  }],

  ['X1-researcher-starts-analysis', async (page, state) => {
    state.workflows['enr-e2e-1'].status = 'AUTHORIZED'
    await login(page, 'researcher')
    await page.goto(`${BASE}/researcher`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.todo-row')
    assert.ok(!(await bodyText(page)).includes('研究复核'), 'researcher sees a doctor-only shortcut')
    await page.click('.todo-row')
    await page.waitForSelector('.workflow-buttons')
    await clickButtonByText(page, '.workflow-buttons .el-button', '开始验证分析')
    await page.waitForFunction(() => document.body.innerText.includes('验证分析中'))
    const post = state.requests.find(r => r.path === '/api/research/validation-cohort/enr-e2e-1/workflow' && r.method === 'POST')
    assert.ok(post, 'researcher workflow POST was not sent')
    assert.equal(post.body.action, 'START')
  }],

  ['X1-doctor-reviews-replacement-report', async (page, state) => {
    const workflow = state.workflows['enr-e2e-1']
    workflow.status = 'DOCTOR_REVIEW'
    workflow.reviewReport = {
      id: 'replacement-report', cohortVersionId: 'frozen-cohort-v2',
      createdAt: '2026-01-13T10:00:00+08:00', includedCases: 10,
      meanPrediction: 0.4, brierLower: 0.1, brierUpper: 0.2, started: false
    }
    await login(page, 'doctor')
    await page.goto(`${BASE}/reviews?tab=research`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.todo-row')
    await page.click('.todo-row')
    await page.waitForSelector('.workflow-report')
    assert.match(await page.$eval('.workflow-report', el => el.textContent), /replacement-report/)
    await clickButtonByText(page, '.workflow-buttons .el-button', '复核当前报告')
    await page.waitForFunction(() => document.querySelector('.workflow-buttons')?.innerText.includes('确认该报告并结案'))
    await clickButtonByText(page, '.workflow-buttons .el-button', '确认该报告并结案')
    await page.waitForFunction(() => document.querySelector('.workflow-head')?.innerText.includes('已关闭'))
    const posts = state.requests.filter(r => r.path === '/api/research/validation-cohort/enr-e2e-1/workflow' && r.method === 'POST')
    assert.deepEqual(posts.map(r => [r.body.action, r.body.reportId]), [
      ['START_REVIEW', 'replacement-report'], ['CLOSE', 'replacement-report']
    ])
  }],

  ['doctor-follow-up-status-conflict-refreshes-and-requires-confirmation', async (page, state) => {
    await login(page, 'doctor')
    const patchCalls = () => state.requests.filter(r => r.method === 'PATCH' && r.path === '/api/follow-ups/7')
    const confirm = async date => {
      const button = await page.waitForFunction(date => [...document.querySelectorAll('.el-message-box')]
        .find(dialog => dialog.getClientRects().length && dialog.innerText.includes(date))
        ?.querySelector('.el-message-box__btns button.el-button--primary'), {}, date)
      await button.evaluate(el => el.click())
    }
    for (const [index, status, label] of [[0, 'CANCELLED', '取消'], [1, 'COMPLETED', '标记完成']]) {
      state.followUpPlan = {
        id: 7, subjectId: 101, subjectCode: SUBJECT.subjectCode, status: 'PLANNED', appointmentRevision: 4,
        scheduledAt: '2030-01-08T02:00:00Z', purpose: '版本冲突人工随访'
      }
      await page.goto(`${BASE}/followups?view=ALL`)
      await clickButtonByText(page, '.followup-page .el-table button', label)
      state.followUpPlan.appointmentRevision = 5
      state.followUpPlan.scheduledAt = '2030-01-09T02:00:00Z'
      await confirm('2030/01/08')
      await page.waitForFunction(() => document.body.innerText.includes('请核对最新记录后重新确认')
        && document.querySelector('.followup-page .el-table')?.innerText.includes('2030/01/09'))
      assert.equal(patchCalls().length, index * 2 + 1)
      assert.deepEqual(patchCalls().at(-1).body, { status, appointmentRevision: 4 })
      await clickButtonByText(page, '.followup-page .el-table button', label)
      await confirm('2030/01/09')
      await page.waitForFunction(() => document.body.innerText.includes('没有待处理的随访'))
      assert.deepEqual(patchCalls().at(-1).body, { status, appointmentRevision: 5 })
      assert.equal(patchCalls().length, index * 2 + 2)
    }
  }],

  ['doctor-follow-up-subject-search-uses-server', async (page, state) => {
    state.followUpSearch = { id: 201, subjectCode: 'CASE-OUTSIDE-FIRST-PAGE', alias: '人工远程档案' }
    await login(page, 'doctor')
    await page.goto(`${BASE}/followups`)
    const input = await page.waitForSelector('.picker__select input', { visible: true })
    await input.click()
    await input.type(state.followUpSearch.subjectCode)
    await clickButtonByText(page, '.el-select-dropdown__item', state.followUpSearch.subjectCode)
    await page.waitForFunction(() => document.querySelector('.picker__select')?.innerText.includes('CASE-OUTSIDE-FIRST-PAGE'))
    assert.ok(state.requests.some(r => r.path === '/api/subjects' && r.query.keyword === state.followUpSearch.subjectCode))
    await page.waitForFunction(() => document.querySelector('.followup-page')?.innerText.includes('按计划时间升序'))
    assert.ok(state.requests.some(r => r.path === '/api/subjects/201/follow-ups'))
  }],

  ['doctor-clears-subject-during-follow-up-read', async (page, state) => {
    state.followUpSearch = { id: 201, subjectCode: 'CLEAR-DURING-READ', alias: '人工档案' }
    await login(page, 'doctor')
    for (const shouldFail of [false, true]) {
      await page.goto(`${BASE}/followups`)
      let release
      const pending = new Promise(resolve => { release = resolve })
      state.followUpRead = async () => {
        await pending
        if (shouldFail) throw Object.assign(new Error('旧随访请求失败'), { fixtureStatus: 503 })
        return [{ id: 99, purpose: '旧随访内容', status: 'PLANNED', scheduledAt: '2030-01-08T09:00:00Z' }]
      }
      const isFollowUpRead = request => new URL(request.url()).pathname.endsWith('/201/follow-ups')
      const input = await page.waitForSelector('.picker__select input', { visible: true })
      await input.click()
      await input.type(state.followUpSearch.subjectCode)
      await clickButtonByText(page, '.el-select-dropdown__item', state.followUpSearch.subjectCode)
      await page.waitForFunction(() => document.querySelector('.followup-page .el-skeleton'))
      try {
        await page.hover('.picker__select')
        await page.waitForSelector('.picker__select .el-select__clear', { visible: true })
        await page.click('.picker__select .el-select__clear')
        await page.waitForFunction(() => document.querySelector('.followup-page')?.innerText.includes('还没有选择受试者'))
        const completed = page.waitForResponse(response => isFollowUpRead(response.request()))
        release()
        const response = await completed
        assert.equal(response.status(), shouldFail ? 503 : 200)
        await response.text()
      } finally {
        release()
      }
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      const currentText = await bodyText(page)
      assert.ok(currentText.includes('还没有选择受试者'))
      assert.doesNotMatch(currentText, /旧随访内容|旧随访请求失败|随访加载失败/)
    }
  }],

  ['research-task-pagination-and-scope-reset', async (page, state) => {
    state.taskPages = Array.from({ length: 21 }, (_, i) =>
      ({ taskId: i + 1, subjectCode: 'PAGE-TASK-' + (i + 1), status: 'COMPLETED' }))
    state.failSecondResearchPage = true
    await login(page, 'researcher')
    await page.goto(`${BASE}/tasks`)
    await page.waitForFunction(() => document.querySelectorAll('.research-tasks .el-table__row').length === 20)
    await page.click('.research-tasks .el-pagination .btn-next')
    await page.waitForFunction(() => document.querySelector('.research-tasks')?.innerText.includes('人工分页故障'))
    await clickButtonByText(page, '.research-tasks button', '重试')
    await page.waitForFunction(() => document.querySelector('.research-tasks .el-table')?.innerText.includes('PAGE-TASK-21'))
    await clickButtonByText(page, '.research-tasks .scope-switch button', '查看测试样例')
    await page.waitForFunction(() => document.querySelector('.research-tasks .el-table')?.innerText.includes('PAGE-SAMPLE'))
    const reads = state.requests.filter(r => r.path === '/api/research/table-assessment-tasks/reports')
    assert.equal(reads.at(-2).query.page, '2')
    assert.equal(reads.at(-3).query.page, '2')
    assert.equal(reads.at(-1).query.page, '1')
    assert.equal(reads.at(-1).query.dataScope, 'CONSTRUCTED_VALIDATION')
  }],

  ['admin-home-loads-only-the-latest-audit-page', async (page, state) => {
    state.auditPreview = Array.from({ length: 8 }, (_, index) => ({
      id: 12 - index, eventType: 'AUDIT_FIXTURE', summary: '审计记录 ' + (12 - index),
      timestamp: '2026-12-12T08:00:00Z'
    }))
    await login(page, 'admin')
    await page.waitForFunction(() => document.querySelectorAll('.audit__table .audit__row').length === 8)
    const reads = state.requests.filter(request => request.path.startsWith('/api/audit-logs'))
    assert.ok(reads.length > 0)
    assert.ok(reads.every(request => request.path === '/api/audit-logs/page'
      && request.query.page === '1' && request.query.pageSize === '8'))
  }],

  ['admin-account-request-header-refreshes-active-list', async (page, state) => {
    state.handoffDoctors = []
    await login(page, 'admin')
    const initialOptions = page.waitForResponse(response => {
      const url = new URL(response.url())
      return url.pathname === '/api/users' && url.searchParams.get('pageSize') === '100'
    })
    await page.goto(`${BASE}/admin/users?tab=patientRequests`)
    await page.waitForFunction(code => document.querySelector('.users-page .el-table')?.innerText.includes(code), {}, SUBJECT.subjectCode)
    await initialOptions
    const before = state.requests.length
    state.applicationCode = 'UPDATED-APPLICATION'
    await clickButtonByText(page, '.page-header button', '刷新')
    await page.waitForFunction(() => document.querySelector('.users-page .el-table')?.innerText.includes('UPDATED-APPLICATION'))
    const reads = state.requests.slice(before).filter(r => r.method === 'GET' && r.path !== '/api/notifications/unread-count')
    assert.deepEqual(reads.map(r => r.path), ['/api/patient-account-requests'])
  }],

  ['admin-handoff-uses-application-candidates-and-recovers-query-error', async (page, state) => {
    state.handoffDoctors = [{ id: 201, username: 'doctor-outside-page', displayName: '人工接手医生' }]
    state.handoffUnavailable = true
    await login(page, 'admin')
    await page.goto(`${BASE}/admin/users?tab=patientRequests`)
    await clickButtonByText(page, '.users-page .el-table button', '交接责任医生')
    await page.waitForFunction(() => document.querySelector('.el-dialog [role="alert"]')?.innerText.includes('候选医生暂时无法读取'))
    assert.ok(!(await bodyText(page)).includes('暂无可选医生'))
    state.handoffUnavailable = false
    await clickButtonByText(page, '.el-dialog [role="alert"] button', '重新读取')
    await page.waitForFunction(() => {
      const input = document.querySelector('.el-dialog [aria-label="接手医生"]')
      return input && !input.disabled
    })
    await page.click('.el-dialog .el-select__wrapper')
    await clickButtonByText(page, '.el-select-dropdown__item', '人工接手医生')
    await clickButtonByText(page, '.el-dialog button', '确认交接')
    await page.waitForFunction(() => document.body.innerText.includes('责任医生已更新'))
    const calls = state.requests.filter(r => r.path.startsWith('/api/patient-account-requests/44/responsible-doctor'))
    assert.deepEqual(calls.map(r => r.method), ['GET', 'GET', 'POST'])
    assert.deepEqual(calls.at(-1).body, { doctorId: 201, identityVerified: true })
  }],

  ['patient-summary-states-and-publication', async (page, state) => {
    await page.setViewport({ width: 390, height: 844 })
    await login(page, 'patient')
    for (const [status, text] of [
      ['NO_TASK', '目前还没有研究评估结论'],
      ['IN_PROGRESS', '评估正在进行'],
      ['PENDING', '医生正在复核'],
      ['NEEDS_DATA', '评估还需要补充资料'],
      ['REJECTED', '本次评估未通过复核'],
      ['CONFIRMED', '医生已完成复核，目前没有可查看的说明'],
      ['UNAVAILABLE', '本次评估暂未提供结果'],
      ['FUTURE_STATE', '目前没有可查看的医生说明']
    ]) {
      state.patientSummary.state = status
      await page.goto(`${BASE}/patient`)
      await page.waitForFunction(text => document.querySelector('.hcard__status')?.textContent.includes(text), {}, text)
    }
    const note = '请携带已有检查材料。'
    Object.assign(state.patientSummary, {
      state: 'CONFIRMED', publishedMessage: note, publishedAt: '2026-12-11T07:00:00Z'
    })
    await page.goto(`${BASE}/patient`)
    await page.waitForFunction(note => document.querySelector('.patient-message')?.textContent.includes(note), {}, note)
    state.patientSummary.publishedMessage = null
    await page.goto(`${BASE}/patient`)
    await page.waitForFunction(() => document.querySelector('.hcard__status')?.textContent.includes('没有可查看的说明'))
    assert.equal(await page.$('.patient-message'), null)
  }],

  ['patient-due-cards-error-retries-independently', async (page, state) => {
    await page.setViewport({ width: 320, height: 780 })
    await login(page, 'patient')
    state.dueCardsUnavailable = true
    await page.goto(`${BASE}/patient/memos`)
    await page.waitForSelector('.memo-text', { visible: true })
    const retry = await page.waitForSelector('.hcard [role="alert"] button', { visible: true })
    assert.ok((await bodyText(page)).includes('暂时无法检查到期卡片'))
    const memoReads = state.requests.filter(r => r.path === '/api/patients/me/memos').length
    state.dueCardsUnavailable = false
    state.dueCards = Array.from({ length: 20 }, (_, index) => ({ id: index + 1, memoId: 5 }))
    await retry.focus()
    await page.keyboard.press('Enter')
    await page.waitForFunction(() => document.querySelector('.review-tip')?.textContent.includes('本次查到 20 张'))
    assert.equal(state.requests.filter(r => r.path === '/api/patients/me/memos').length, memoReads)
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
    state.dueCards = []
    await page.reload()
    await page.waitForFunction(() => document.body.innerText.includes('目前没有到期的卡片'))
  }],

  ['patient-consent-toggle', async (page, state) => {
    await login(page, 'patient')
    await page.goto(`${BASE}/patient/consent`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.switch-row')
    const switches = await page.$$('.switch-row .el-switch__core')
    assert.equal(switches.length, 2, 'expected two consent switches')
    await switches[0].click()
    await switches[1].click()
    await page.waitForFunction(() => {
      const items = [...document.querySelectorAll('.switch-row .el-switch')]
      return items.length === 2 && !items[0].classList.contains('is-checked') && items[1].classList.contains('is-checked')
    })
    await page.click('.consent-actions .el-button')
    await page.waitForFunction(() => document.body.innerText.includes('已保存'))
    const put = state.requests.find(r => r.path === '/api/patients/me/consent' && r.method === 'PUT')
    assert.ok(put, 'consent PUT was not sent')
    assert.equal(put.body.researchUse, false)
    assert.equal(put.body.followUpContact, true)
    assert.equal(put.headers['x-csrf-token'], 'e2e-csrf-token')
  }],

  ['patient-timeline-events', async (page) => {
    await login(page, 'patient')
    await page.goto(`${BASE}/patient/timeline`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.timeline-item')
    const items = await page.$$eval('.timeline-item', nodes => nodes.map(node => ({
      kind: node.querySelector('.timeline-kind')?.textContent?.trim() || '',
      title: node.querySelector('.timeline-title')?.textContent?.trim() || ''
    })))
    assert.equal(items.length, 3, 'expected three timeline events')
    assert.ok(items[0].kind.includes('复诊'), 'follow-up event should be first')
    assert.ok(items[0].title.includes('结局随访'), 'follow-up title missing')
    assert.ok(items[1].title.includes('医生说明'), 'doctor statement missing')
    assert.ok(items[2].kind.includes('访视'), 'baseline visit should be last')
  }],

  ['patient-cannot-open-doctor-page', async (page) => {
    await login(page, 'patient')
    await page.goto(`${BASE}/doctor`, { waitUntil: 'domcontentloaded' })
    await page.waitForFunction(() => location.pathname === '/401')
    assert.ok((await bodyText(page)).includes('没有访问权限'), 'missing 401 permission message')
  }]
]

let failed = 0
for (const [name, fn] of cases) {
  const ok = await runTest(browser, name, fn)
  if (!ok) failed += 1
}
await browser.close()
console.log(`\nE2E core pages: ${cases.length - failed}/${cases.length} passed`)
if (failed > 0) process.exitCode = 1
