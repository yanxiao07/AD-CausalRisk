import assert from 'node:assert/strict'
import puppeteer from 'puppeteer-core'

const base = process.env.E2E_BASE_URL || 'http://127.0.0.1:5224'
assert.ok(['127.0.0.1', 'localhost', '[::1]'].includes(new URL(base).hostname))

const output = process.env.PRINT_SAMPLE_DIR
const browser = await puppeteer.launch({
  executablePath: process.env.E2E_CHROME || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  headless: true
})
const next = { id: 1, scheduledAt: '2026-12-20T02:00:00Z', purpose: '复诊核对', visitLocation: '演示门诊',
  preparation: '请携带预约单', canRespond: true, responseStatus: 'RESCHEDULE_REQUESTED' }
const errors = []
let longMessage = false
let bound = true
let suppressed = false
const scope = { project: 'DEMO-STUDY', model: 'DEMO', artifactSha256: 'b'.repeat(64) }
function fixture(path, role) {
  if (path === '/api/auth/login' || path === '/api/me') return { id: 1, username: role, roles: [role.toUpperCase()], menus: [] }
  if (path === '/api/auth/csrf') return { token: 'fixture', headerName: 'X-CSRF-TOKEN' }
  if (path.endsWith('/me/follow-up')) return { bound, next, appointments: [next,
    { id: 2, purpose: '旧预约', scheduledAt: next.scheduledAt, status: 'CANCELLED' }] }
  if (path.endsWith('/me/research-summary')) return { subjectCode: 'DEMO-001', publishedAt: '2026-12-14T02:00:00Z',
    publishedMessage: longMessage ? '演示说明'.repeat(900) + '末段标识' : '请在复诊时带上上次的检查报告。', riskScore: 0.82345 }
  if (path.endsWith('/me/doctor')) return { department: '演示科室', phone: '00000000' }
  if (path.endsWith('/me/memos/summary')) return { totalMemos: 17 }
  if (path.endsWith('/workflow/todos')) return []
  if (path.endsWith('/validation-cohort/scopes')) return [scope]
  if (path.endsWith('/validation-cohort/report')) return {
    ...scope, id: 'DEMO-REPORT', status: suppressed ? 'SUPPRESSED' : 'COMPLETED', includedCases: 30,
    snapshotSha256: 'c'.repeat(64), createdAt: '2026-12-14T02:00:00Z',
    metrics: { knownCases: 25, unknownCases: 5, knownSubsetAuc: 0.765, knownSubsetBrier: 0.123, meanPrediction: 0.21 }
  }
  if (path === '/api/reports/7') return { assessmentId: 7, subjectId: 4, reviewStatus: 'PENDING',
    agentResult: { riskLevel: 'UNAVAILABLE', riskScore: null, qualityStatus: 'BLOCKED', modelVersion: 'demo-v1' } }
  if (path.includes('/table-assessment-tasks/reports/')) return {
    taskId: 9, subjectCode: 'DEMO-001', status: path.endsWith('/8') ? 'BLOCKED' : 'COMPLETED',
    snapshotId: 19, dataScope: 'CONSTRUCTED_VALIDATION', reviewStatus: 'PENDING', createdAt: '2026-12-14T02:00:00Z',
    result: { dataScope: 'CONSTRUCTED_VALIDATION', indexDate: '2026-12-10', dataVersion: 'demo-v1',
      admission: {}, prediction: { adCif24m: 0.052, otherDementiaCif24m: 0.13 },
      model: { family: 'DEMO', artifactSha256: 'a'.repeat(64) },
      predictionWindowMonths: 24,
      binding: { referencePolicy: 'SAVED_TABLE_MEDIAN', causeOrder: ['AD', 'OTHER_DEMENTIA'],
        referenceSha256: 'd'.repeat(64), predictionWindowMonths: 24 },
      explanation: { groups: ['mmse', 'faq__faqtotal', 'age_years'], referenceCif: [[0.04, 0.16]],
        contributions: [[[0.01, -0.02], [-0.004, 0.005], [0.006, -0.015]]] } }
  }
  return { items: [], total: 0 }
}

async function login(role) {
  const context = await browser.createBrowserContext()
  const page = await context.newPage()
  page.setDefaultTimeout(15000)
  page.on('pageerror', error => errors.push(role + ': ' + error.message))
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

  return page
}

async function capture(page, name) {
  await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => !b.disabled && b.innerText.includes('打印')))
  assert.equal(await page.$eval('.print-sheet', el => el.offsetHeight), 0)
  if (output) await page.screenshot({ path: output + '/' + name + '.png', fullPage: true })
  await page.emulateMediaType('print')
  const text = await page.evaluate(() => document.body.innerText)
  assert.doesNotMatch(text, /我的备忘|旧预约|0.82345|授权中心|打开档案|刷新|退出登录|去复核/)
  const pdf = await page.pdf({ preferCSSPageSize: true, path: output ? output + '/' + name + '.pdf' : undefined })
  assert.ok(pdf.length > 1000)
  await page.emulateMediaType('screen')
  console.log(name, pdf.length)
  return text
}

try {
  const patient = await login('patient')
  await patient.waitForSelector('.appointment-list')
  await patient.setViewport({ width: 375, height: 812 })
  await patient.click('.patient__size')
  assert.equal(await patient.evaluate(() => document.documentElement.scrollWidth), 375)
  assert.equal(await patient.$eval('.patient__size', el => el.getAttribute('aria-pressed')), 'true')
  await patient.click('.patient__size')
  await patient.setViewport({ width: 1280, height: 900 })
  const initial = await capture(patient, 'patient-home')
  await patient.$eval('details', node => { node.open = true })
  await patient.click('.appointment-list button')
  const summary = await capture(patient, 'patient')
  const withoutTime = text => text.replace(/打印于 [^\n]+/, '')
  assert.equal(withoutTime(initial), withoutTime(summary))
  assert.match(summary, /复诊核对/)
  assert.match(summary, /改期申请已提交/)
  assert.match(summary, /请在复诊时/)
  longMessage = true
  await patient.reload()
  assert.match(await capture(patient, 'patient-long'), /末段标识/)
  bound = false
  await patient.reload()
  await patient.waitForFunction(() => document.querySelector('.print-actions')?.innerText.includes('绑定健康档案'))
  assert.equal(await patient.$eval('.print-actions button', el => el.disabled), true)
  await patient.emulateMediaType('print')
  assert.doesNotMatch(await patient.evaluate(() => document.body.innerText), /末段标识|复诊核对|我的备忘|DEMO-001/)
  for (const role of ['doctor', 'researcher']) {
    const page = await login(role)
    if (role === 'doctor') {
      await page.setViewport({ width: 375, height: 812 })
      await page.goto(base + '/reviews')
      await page.waitForSelector('.boundary-alert')
      assert.ok(await page.$eval('.boundary-alert', el =>
        el.getBoundingClientRect().right <= el.parentElement.getBoundingClientRect().right))
      await page.setViewport({ width: 1024, height: 800 })
      await page.goto(base + '/subjects')
      await page.waitForSelector('.page-header__extra')
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 1024)
    }
    if (role === 'researcher') {
      await page.goto(base + '/research')
      assert.match(await capture(page, 'cohort'), /0.765/)
      suppressed = true
      await page.reload()
      const hidden = await capture(page, 'cohort-suppressed')
      assert.match(hidden, /本报告不展示验证指标/)
      assert.doesNotMatch(hidden, /0.765|0.123|21.00%/)
    }
    await page.goto(base + '/reports/research/9')
    const text = await capture(page, role)
    assert.match(text, /5.20%/)
    if (role === 'doctor') await page.click('details.report-evidence > summary:has(span)')
    await page.waitForSelector('.balance .equation')
    assert.match(await page.$eval('.equation', el => el.innerText), /5.20%/)
    await page.click('.balance-head button:last-child')
    assert.match(await page.$eval('.equation', el => el.innerText), /13.00%/)
    assert.match(await page.$eval('.balance p', el => el.innerText), /为 0 个百分点/)
    if (output && role === 'researcher') await (await page.$('.balance')).screenshot({ path: output + '/balance.png' })
    assert.match(text, /\+0.010000/)
    assert.equal(text.includes('a'.repeat(64)), role === 'researcher')
    assert.equal(text.includes('医生复核'), role === 'doctor')
    await page.goto(base + '/reports/research/8')
    const blocked = await capture(page, role + '-blocked')
    assert.match(blocked, /资料核验未通过/)
    assert.doesNotMatch(blocked, /5.20%|0.010000/)
    await page.goto(base + '/reports/7')
    assert.match(await capture(page, role + '-history'), /演示排序分数 不可用/)
  }
  assert.deepEqual(errors, [])
} finally {
  await browser.close()
}
