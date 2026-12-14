import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdtemp, readFile, readdir } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import puppeteer from 'puppeteer-core'

const base = process.env.E2E_BASE_URL || 'http://127.0.0.1:5221'
assert.ok(['127.0.0.1', 'localhost', '[::1]'].includes(new URL(base).hostname))
const output = await mkdtemp(join(tmpdir(), 'adcr-attachments-'))
const browser = await puppeteer.launch({
  executablePath: process.env.E2E_CHROME || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  headless: true
})
const pdf = Buffer.from('%PDF-1.4\nconstructed report\n')
const csv = Buffer.from('\uFEFFrow,message\r\n2,人工错误\r\n')
const research = Buffer.from('{"taskId":9,"status":"BLOCKED"}')
const config = Buffer.from('{"schemaVersion":"research-experiment-config-v1","clinicalUse":false}')
const sha256 = createHash('sha256').update(config).digest('hex')
const endpoints = {
  '/api/reports/7/download': {
    body: pdf, type: 'application/pdf',
    header: "attachment; filename=plain.pdf; filename*=UTF-8''%E4%BA%BA%E5%B7%A5%E6%8A%A5%E5%91%8A.pdf"
  },
  '/api/import-jobs/8/errors.csv': {
    body: csv, type: 'text/csv; charset=utf-8',
    header: 'attachment; filename="errors;rows.csv"; filename*=UTF-8\'\'%INVALID'
  },
  '/api/research/table-assessment-tasks/9/export': { body: research, type: 'application/json' },
  '/api/research/evidence/experiment-configs/table': { body: config, type: 'application/json', sha256 }
}
const modes = new Map()
const verified = []
const originalAppointment = {
  id: 5, status: 'PLANNED', canRespond: true, appointmentRevision: 1,
  scheduledAt: '2026-12-13T02:00:00Z', purpose: '人工复诊'
}
let appointment = originalAppointment

function mock(path, account) {
  if (path === '/api/auth/login' || path === '/api/me') return account
  if (path === '/api/auth/csrf') return { token: 'fixture', headerName: 'X-CSRF-TOKEN' }
  if (path === '/api/reports/7') return { assessmentId: 7, riskLevel: 'LOW', reviewStatus: 'APPROVED' }
  if (path === '/api/import-jobs') return {
    items: [{ jobId: 8, status: 'PREVIEW', invalidRows: 1, validRows: 0 }], total: 1
  }
  if (path === '/api/research/table-assessment-tasks/reports/9') return { taskId: 9, status: 'BLOCKED' }
  if (path === '/api/research/evidence') return {
    reports: [], models: [],
    experimentConfigs: [{ kind: 'table', available: true, filename: 'table-package.json', sha256 }]
  }
  if (path === '/api/patients/me/follow-up') return {
    bound: true, next: appointment.canRespond ? appointment : null, appointments: [appointment]
  }
  return {}
}

async function openAccount(context, role) {
  const page = await context.newPage()
  await page.evaluateOnNewDocument(() => {
    const create = URL.createObjectURL.bind(URL)
    const revoke = URL.revokeObjectURL.bind(URL)
    window.downloadUrls = { created: [], released: [] }
    URL.createObjectURL = blob => {
      const url = create(blob)
      window.downloadUrls.created.push(url)
      return url
    }
    URL.revokeObjectURL = url => {
      window.downloadUrls.released.push(url)
      revoke(url)
    }
  })
  await page.setRequestInterception(true)
  const account = { id: 1, username: role, roles: [role.toUpperCase()], menus: [] }
  page.on('request', req => {
    const url = new URL(req.url())
    if (url.origin !== new URL(base).origin) return req.abort()
    if (!url.pathname.startsWith('/api/')) return req.continue()
    const file = endpoints[url.pathname]
    const mode = modes.get(url.pathname)
    if (file && typeof mode === 'number') {
      return req.respond({ status: mode, contentType: 'text/plain', body: 'fixture' })
    }
    if (file && mode === 'denied') {
      return req.respond({ status: 403, contentType: 'application/json',
        body: JSON.stringify({ message: '人工报告无导出权限' }) })
    }
    if (file) {
      const headers = {}
      if (file.header) headers['Content-Disposition'] = file.header
      if (file.sha256) headers['X-Content-SHA256'] = file.sha256
      const body = mode === 'tampered' ? Buffer.concat([file.body, Buffer.from(' ')]) : file.body
      return req.respond({ status: 200, headers, contentType: file.type, body })
    }
    return req.respond({ status: 200, contentType: 'application/json',
      body: JSON.stringify({ code: 0, message: 'OK', data: mock(url.pathname, account) }) })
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
  return page
}

async function clickText(page, selector, text) {
  const target = await page.waitForFunction((selector, text) => [...document.querySelectorAll(selector)]
    .find(node => node.getClientRects().length && !node.disabled && node.textContent.trim() === text), {}, selector, text)
  await target.evaluate(node => node.click())
}

async function saveAndCheck(page, click, filename, expected) {
  const before = await page.evaluate(() => window.downloadUrls.created.length)
  await click()
  await page.waitForFunction(before => {
    const { created, released } = window.downloadUrls
    return created.length > before && released.includes(created[before])
  }, {}, before)
  const events = await page.evaluate(() => window.downloadUrls)
  assert.equal(events.created.length, before + 1)
  assert.equal(events.released.filter(url => url === events.created.at(-1)).length, 1)
  const bytes = await readFile(join(output, filename))
  if (Buffer.isBuffer(expected)) assert.deepEqual(bytes, expected)
  else assert.match(bytes.toString('utf8'), expected)
  verified.push(filename)
}

async function rejectAndCheck(page, click, endpoint, mode, message) {
  const before = await readdir(output)
  const urlCount = await page.evaluate(() => window.downloadUrls.created.length)
  modes.set(endpoint, mode)
  await click()
  await page.waitForFunction(text => [...document.querySelectorAll('.el-message__content, [role="alert"]')]
    .some(node => node.textContent.includes(text)), {}, message)
  assert.equal(await page.evaluate(() => window.downloadUrls.created.length), urlCount)
  assert.deepEqual(await readdir(output), before)
  modes.delete(endpoint)
}

try {
  const context = await browser.createBrowserContext({ downloadBehavior: { policy: 'allow', downloadPath: output } })
  const page = await openAccount(context, 'researcher')
  await page.goto(base + '/reports/7')
  const ordinary = async () => {
    await clickText(page, 'button', '下载报告')
    await clickText(page, '[role="menuitem"]', 'PDF')
  }
  await saveAndCheck(page, ordinary, '人工报告.pdf', pdf)
  await rejectAndCheck(page, ordinary, '/api/reports/7/download', 403, '当前账号无权导出该报告')
  await rejectAndCheck(page, ordinary, '/api/reports/7/download', 401, '登录已过期，请重新登录后再导出')

  await page.goto(base + '/imports')
  const errors = () => clickText(page, 'button', '导出错误 CSV')
  await saveAndCheck(page, errors, 'errors;rows.csv', csv)
  await rejectAndCheck(page, errors, '/api/import-jobs/8/errors.csv', 403, '当前账号无权导出该任务的错误明细')
  await rejectAndCheck(page, errors, '/api/import-jobs/8/errors.csv', 401, '登录已过期，请重新登录后再导出')
  await saveAndCheck(page, () => clickText(page, 'button', '下载档案模板'), 'demo-subjects.csv', /DEMO-CSV-001/)

  await page.goto(base + '/reports/research/9')
  const report = async () => {
    await page.mouse.move(0, 0)
    const menu = await page.waitForFunction(() => [...document.querySelectorAll('button')]
      .find(node => !node.disabled && node.textContent.trim() === '下载报告'))
    await menu.asElement().click()
    await clickText(page, '[role="menuitem"]', 'JSON')
  }
  await saveAndCheck(page, report, 'research-task-9.json', research)
  await rejectAndCheck(page, report, '/api/research/table-assessment-tasks/9/export', 'denied', '人工报告无导出权限')
  await rejectAndCheck(page, report, '/api/research/table-assessment-tasks/9/export', 503, '报告导出失败，请稍后重试')

  await page.goto(base + '/research?tab=catalog')
  const bundle = () => clickText(page, '[data-testid="download-config-table"]', '下载 JSON')
  const bundleEndpoint = '/api/research/evidence/experiment-configs/table'
  await saveAndCheck(page, bundle, 'table-package.json', config)
  await rejectAndCheck(page, bundle, bundleEndpoint, 403, '当前账号无权下载实验配置')
  await rejectAndCheck(page, bundle, bundleEndpoint, 401, '登录已过期，请重新登录后下载')
  await rejectAndCheck(page, bundle, bundleEndpoint, 'tampered', '未通过 SHA-256 核验')
  await context.close()

  const patientContext = await browser.createBrowserContext({ downloadBehavior: { policy: 'allow', downloadPath: output } })
  const patient = await openAccount(patientContext, 'patient')
  await patient.goto(base + '/patient/follow-up')
  const addCalendar = () => clickText(patient, 'button', '加入手机日历')
  await saveAndCheck(patient, addCalendar,
    '复诊提醒-2026-12-13.ics', /BEGIN:VCALENDAR[\s\S]*DTSTART:20261213T020000Z/)

  const changed = {
    ...originalAppointment, appointmentRevision: 2, scheduledAt: '2026-12-14T02:00:00Z', rescheduled: true
  }
  appointment = changed
  await addCalendar()
  await patient.waitForFunction(() => document.querySelector('.booking-feedback')?.textContent.includes('已更新'))
  assert.equal(await patient.evaluate(() => window.downloadUrls.created.length), 1)
  await saveAndCheck(patient, addCalendar,
    '复诊提醒-2026-12-14.ics', /DTSTART:20261214T020000Z/)

  appointment = { ...changed, status: 'CANCELLED', canRespond: false }
  await addCalendar()
  await patient.waitForSelector('.other-appointments summary', { visible: true })
  await patient.waitForFunction(() => !document.querySelector('.travel-actions'))
  assert.equal(await patient.evaluate(() => window.downloadUrls.created.length), 2)
  await patient.click('.other-appointments summary')
  await patient.click('.appointment-list button')
  await patient.waitForFunction(() => document.querySelector('.state-chip')?.textContent.includes('已取消'))
  assert.equal(await patient.$('.travel-actions'), null)
  console.log(JSON.stringify({
    verified, surfacedErrors: 9, rejectedDownloadsCreatedNoBlobUrl: true,
    outdatedCalendarRefused: true, cancelledAppointmentCalendarHidden: true
  }, null, 2))
} finally {
  await browser.close()
}
