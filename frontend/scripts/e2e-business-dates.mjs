import assert from 'node:assert/strict'
import puppeteer from 'puppeteer-core'

const base = process.env.E2E_BASE_URL || 'http://127.0.0.1:5224'
assert.ok(['127.0.0.1', 'localhost', '[::1]'].includes(new URL(base).hostname))
const boundary = '2026-12-11T00:30:00Z'
const samples = [boundary, '2026-12-11T00:30:00', '2026-12-11T08:30:00+08:00',
  '2026-12-11T16:05:00Z', null, '', 'invalid-date']
const full = ['2026/12/11 08:31', '2026/12/11 08:30', '2026/12/11 08:30', '2026/12/12 00:05', '—', '—', '—']
const short = ['12/11 08:30', '12/11 08:30', '12/11 08:30', '12/12 00:05', '—', '—', '—']
const subject = { id: 27, subjectCode: 'DEMO-DATES', alias: '人工时间', status: 'ACTIVE', createdAt: boundary }
const rows = samples.map((value, index) => ({
  ...subject, id: index + 1, subjectId: subject.id, taskId: index + 1, assessmentId: index + 1,
  jobId: index + 1, createdAt: value, checkedAt: value, scheduledAt: value,
  status: 'BLOCKED', reviewStatus: 'PENDING', qualityStatus: 'WARN', issues: []
}))
const report = { ...rows[0], taskId: 1, subjectId: subject.id, createdAt: boundary, updatedAt: null }
const subjects = { items: [subject], total: 1, page: 1 }
const results = { items: rows, total: rows.length, page: 1 }

function fixture(path, role) {
  if (path === '/api/auth/login' || path === '/api/me') return { id: 1, username: role, roles: [role.toUpperCase()], menus: [] }
  if (path === '/api/auth/csrf') return { token: 'fixture', headerName: 'X-CSRF-TOKEN' }
  if (path === '/api/subjects') return subjects
  if (path === '/api/subjects/27') return { subject, visits: [{ id: 101, visitDate: '2026-12-11', visitCode: 'BL' }] }
  if (path === '/api/subjects/27/capabilities') return { readRaw: true, manage: true }
  if (path === '/api/reports/1' || path === '/api/research/table-assessment-tasks/reports/1') return report
  if (['/api/assessments', '/api/assessment-tasks', '/api/research/table-assessment-tasks/reports',
    '/api/research/table-assessment-tasks/reviews', '/api/quality-checks', '/api/import-jobs',
    '/api/follow-ups'].includes(path)) return results
  if (path.endsWith('/follow-ups')) return []
  return {}
}

const browser = await puppeteer.launch({
  executablePath: process.env.E2E_CHROME || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  headless: true
})

async function signIn(context, timezone, role) {
  const page = await context.newPage()
  await page.emulateTimezone(timezone)
  await page.evaluateOnNewDocument(fixed => {
    const NativeDate = Date
    globalThis.Date = class extends NativeDate {
      constructor(...args) { super(...(args.length ? args : [fixed])) }
    }
  }, boundary)
  await page.setRequestInterception(true)
  page.on('request', req => {
    const url = new URL(req.url())
    if (url.origin !== new URL(base).origin) return req.abort()
    if (!url.pathname.startsWith('/api/')) return req.continue()
    return req.respond({ status: 200, contentType: 'application/json',
      body: JSON.stringify({ code: 0, message: 'OK', data: fixture(url.pathname, role) }) })
  })
  await page.goto(base + '/login')
  const roleCard = '.role-card[data-role="' + role + '"]'
  await page.waitForSelector(roleCard)
  await page.click(roleCard)
  for (const [selector, value] of [['#username', role], ['#password', 'DemoPass!2026']]) {
    await page.$eval(selector, node => node.select())
    await page.type(selector, value)
  }
  await page.click('#submit-btn')
  await page.waitForFunction(() => location.pathname !== '/login')
  assert.equal(await page.evaluate(() => Intl.DateTimeFormat().resolvedOptions().timeZone), timezone)
  return page
}

async function checkColumn(page, timezone, path, title, expected, activate) {
  await page.goto(base + path)
  if (activate) await activate(page)
  const cells = await page.waitForFunction((title, count) => {
    for (const table of document.querySelectorAll('.el-table')) {
      if (!table.getClientRects().length) continue
      const columns = [...table.querySelectorAll('thead th')]
      const index = columns.findIndex(cell => cell.textContent.trim() === title)
      if (index === -1) continue
      const rows = [...table.querySelectorAll('tbody tr.el-table__row')]
      if (rows.length === count) return rows.map(row => row.cells[index].textContent.trim())
    }
  }, {}, title, expected.length)
  assert.deepEqual(await cells.jsonValue(), expected, timezone + ' ' + path + ' ' + title)
}

async function clickLabel(page, selector, text) {
  const target = await page.waitForFunction((selector, text) => [...document.querySelectorAll(selector)]
    .find(node => node.getClientRects().length && node.textContent.trim() === text), {}, selector, text)
  await target.evaluate(node => node.click())
}

try {
  for (const timezone of ['America/Los_Angeles', 'Asia/Shanghai', 'UTC']) {
    const doctorContext = await browser.createBrowserContext()
    try {
      const doctor = await signIn(doctorContext, timezone, 'doctor')
      await checkColumn(doctor, timezone, '/reports', '创建时间', full)
      await doctor.goto(base + '/reports/1')
      const stamp = await doctor.waitForSelector('.sheet__sub')
      assert.match(await stamp.evaluate(el => el.textContent), /生成于 2026\/12\/11 08:30/)
      await doctor.goto(base + '/reports/research/1')
      await doctor.waitForFunction(() => document.querySelector('.page-header__subtitle')?.textContent.includes('2026/12/11 08:30'))
      await checkColumn(doctor, timezone, '/reviews?tab=legacy', '创建时间', short)
      await checkColumn(doctor, timezone, '/followups', '计划时间', full,
        page => clickLabel(page, 'label', '全部待办'))
      await doctor.goto(base + '/subjects?tab=legacy&subjectId=27')
      await doctor.waitForSelector('.drawer__desc')
      assert.match(await doctor.$eval('.drawer__desc', el => el.textContent), /建档时间\s*2026\/12\/11 08:30/)
      await clickLabel(doctor, '[role="tab"]', '档案记录')
      const visit = await doctor.waitForFunction(() => [...document.querySelectorAll('.el-timeline-item')]
        .find(item => item.querySelector('.timeline__summary')?.textContent.trim() === '就诊 BL'))
      assert.equal(await visit.evaluate(item => item.querySelector('.el-timeline-item__timestamp').textContent.trim()), '2026/12/11')
    } finally {
      await doctorContext.close()
    }

    const researcherContext = await browser.createBrowserContext()
    try {
      const researcher = await signIn(researcherContext, timezone, 'researcher')
      await checkColumn(researcher, timezone, '/quality', '检查时间', short)
      await checkColumn(researcher, timezone, '/imports', '创建时间', short)
      await checkColumn(researcher, timezone, '/tasks', '创建时间', short)
    } finally {
      await researcherContext.close()
    }
    console.log('PASS ' + timezone + ' · 9 pages · full/short dates, UTC inputs, offsets, midnight and missing values')
  }
} finally {
  await browser.close()
}
