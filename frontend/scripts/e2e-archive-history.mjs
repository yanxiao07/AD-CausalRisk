import assert from 'node:assert/strict'
import puppeteer from 'puppeteer-core'

const base = process.env.E2E_BASE_URL || 'http://127.0.0.1:5199'
const chrome = process.env.E2E_CHROME || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const baseline = process.argv.includes('--baseline')
const partialFailure = process.argv.includes('--partial-failure')
const browser = await puppeteer.launch({ executablePath: chrome, headless: true })
const seen = []
let reviewFailureInjected = false
const doctor = { id: 4, username: 'doctor', roles: ['DOCTOR'], menus: ['subjects'] }
const subject = { id: 101, subjectCode: 'DEMO-ARCHIVE-101', alias: '人工档案', status: 'ACTIVE',
  dataVersion: 'demo-history', createdAt: '2026-01-01T08:00:00Z' }
const otherSubject = { ...subject, id: 102, subjectCode: 'DEMO-ARCHIVE-102', alias: '第二份人工档案' }
const assessments = Array.from({ length: 20 }, (_, index) => ({
  assessmentId: 320 - index, taskId: 420 - index, subjectId: subject.id, riskScore: 0.25, riskLevel: 'LOW',
  reviewStatus: 'APPROVED', createdAt: new Date(Date.UTC(2026, 1, 20 - index)).toISOString()
}))
const otherAssessment = { ...assessments[0], subjectId: 102, assessmentId: 510, taskId: 610, riskScore: 0.61 }
const findAssessment = id => [...assessments, otherAssessment].find(item => item.assessmentId === Number(id))
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))
let releaseSlowDetail
const slowDetailGate = new Promise(resolve => { releaseSlowDetail = resolve })
let holdFirstArchive = false
let releaseFirstArchive
const firstArchiveGate = new Promise(resolve => { releaseFirstArchive = resolve })
let markFirstArchiveHeld
const firstArchiveHeld = new Promise(resolve => { markFirstArchiveHeld = resolve })
const pageOf = items => ({ items, total: items.length, page: 1, pageSize: 100 })
const count = pattern => seen.filter(path => pattern.test(path)).length
const details = /^\/api\/assessments\/\d+$/
const reviews = /^\/api\/assessments\/\d+\/reviews$/
const failingReview = '/api/assessments/320/reviews'
const inputs = /^\/api\/assessment-tasks\/\d+\/input$/
const baseReads = /^\/api\/(subjects\/101|assessments|assessment-tasks|subjects\/101\/follow-ups)$/

async function mock({ pathname: path, searchParams }) {
  if (path === '/api/auth/login' || path === '/api/me') return doctor
  if (path === '/api/auth/csrf') return { token: 'fixture', headerName: 'X-CSRF-TOKEN' }
  if (path === '/api/subjects') return pageOf([subject, otherSubject])
  if (path === '/api/subjects/101') {
    if (holdFirstArchive) {
      markFirstArchiveHeld()
      await firstArchiveGate
    }
    return { subject, visits: [], features: [] }
  }
  if (path === '/api/subjects/102') return { subject: otherSubject, visits: [], features: [] }
  if (/^\/api\/subjects\/10[12]\/capabilities$/.test(path)) return { readRaw: true, manage: true }
  const matchingAssessments = searchParams.get('subjectId') === '102' ? [otherAssessment] : assessments
  if (path === '/api/assessments') return pageOf(matchingAssessments)
  if (path === '/api/assessment-tasks') {
    return pageOf(matchingAssessments.map(item => ({ taskId: item.taskId, status: 'COMPLETED' })))
  }
  if (/^\/api\/subjects\/10[12]\/follow-ups$/.test(path)) return []
  if (reviews.test(path)) {
    await delay(25)
    const item = findAssessment(path.split('/')[3])
    return [{ id: item.assessmentId + 1000, assessmentId: item.assessmentId,
      decision: 'APPROVED', reviewerName: '演练医生', comment: '保留复核备注', reviewedAt: item.createdAt }]
  }
  if (inputs.test(path)) {
    const taskId = Number(path.split('/')[3])
    return taskId === 401 ? { available: false } : { request: { predictionWindowMonths: 24 } }
  }
  if (details.test(path)) {
    const item = findAssessment(path.split('/')[3])
    if (item.assessmentId === 319) await slowDetailGate
    return { ...item, agentResult: { riskLevel: 'LOW', riskScore: 0.25,
      modelVersion: 'fixture-' + item.assessmentId, qualityStatus: 'PASS' } }
  }
  return {}
}

async function clickText(page, selector, text) {
  const node = await page.waitForFunction((selector, text) =>
    [...document.querySelectorAll(selector)].find(el =>
      el.textContent.trim() === text && el.getClientRects().length && !el.disabled), {}, selector, text)
  await node.evaluate(el => el.click())
}

let phase = 'opening browser'
const page = await browser.newPage()
try {
  await page.setViewport({ width: 1500, height: 1000 })
  await page.setRequestInterception(true)
  page.on('request', async req => {
    const url = new URL(req.url())
    if (url.origin !== base) return req.abort()
    if (!url.pathname.startsWith('/api/')) return req.continue()
    seen.push(url.pathname)
    if (partialFailure && url.pathname === failingReview && !reviewFailureInjected) {
      reviewFailureInjected = true
      return req.respond({ status: 503, contentType: 'application/json',
        body: JSON.stringify({ message: '人工临时故障' }) })
    }
    const data = await mock(url)
    await req.respond({ status: 200, contentType: 'application/json',
      body: JSON.stringify({ code: 0, message: 'OK', data }) })
  })
  phase = 'signing in'
  await page.goto(base + '/login')
  await page.waitForSelector('.role-card[data-role="doctor"]')
  await page.click('.role-card[data-role="doctor"]')
  for (const [selector, value] of [['#username', 'doctor'], ['#password', 'DemoPass!2026']]) {
    await page.$eval(selector, node => node.select())
    await page.type(selector, value)
  }
  await page.click('#submit-btn')
  await page.waitForFunction(() => location.pathname !== '/login')
  phase = 'opening the archive overview'
  await page.goto(base + '/subjects?tab=legacy&subjectId=101')
  await page.waitForSelector('.el-drawer [role="tab"]')
  for (let i = 0; i < 50 && (count(baseReads) < 4 || (baseline && count(inputs) < 20)); i++) {
    await delay(100)
  }
  await delay(400)
  const overview = { base: count(baseReads), details: count(details), reviews: count(reviews), inputs: count(inputs) }
  if (baseline) {
    assert.deepEqual(overview, { base: 4, details: 20, reviews: 20, inputs: 20 })
    console.log(JSON.stringify({ overview }, null, 2))
  } else {
    assert.deepEqual(overview, { base: 4, details: 0, reviews: 0, inputs: 0 })
    phase = 'loading report summaries and preview'
    await clickText(page, '[role="tab"]', '历史报告')
    await page.waitForFunction(() => [...document.querySelectorAll('.report-card__window')]
      .filter(el => el.textContent.includes('24')).length === 19)
    assert.equal(await page.$$eval('.report-card__window', nodes => nodes.at(-1).textContent.trim()), '预测窗口 — 个月')
    assert.equal(count(inputs), 20)
    assert.equal(count(details), 0)
    assert.equal(count(reviews), 0)

    await clickText(page, '.report-card button', '快速预览')
    await page.waitForSelector('.report-preview .preview-facts')
    assert.equal(count(details), 1)
    assert.equal(count(inputs), 20)
    await clickText(page, '.report-preview button', '关闭')

    phase = 'loading reviews and switching active details'
    await clickText(page, '[role="tab"]', '档案记录')
    const expectedReviewRequests = partialFailure ? 21 : 20
    if (partialFailure) {
      phase = 'showing partial history and retrying the failed review'
      const notice = '.timeline__review-warning'
      await page.waitForFunction(selector => document.querySelector(selector)?.textContent
        .includes('还有 1 份评估的复核记录未能加载'), { timeout: 8000 }, notice)
      assert.equal(await page.$$eval('.timeline__type',
        nodes => nodes.filter(el => el.textContent.trim() === '复核').length), 19)
      assert.equal(count(reviews), 20)
      const beforeRetry = seen.length
      await clickText(page, `${notice} button`, '重试失败记录')
      await page.waitForSelector(notice, { hidden: true })
      assert.deepEqual(seen.slice(beforeRetry), [failingReview])
    }
    await page.waitForFunction(() => [...document.querySelectorAll('.timeline__type')]
      .filter(el => el.textContent.trim() === '复核').length === 20)
    assert.equal(count(reviews), expectedReviewRequests)
    await page.evaluate(() => [...document.querySelectorAll('.timeline__type')]
      .find(el => el.textContent.trim() === '复核').closest('.el-timeline-item').click())
    await page.waitForFunction(() => document.querySelector('.event-detail__comment')
      ?.textContent.includes('保留复核备注'))
    const selectAssessment = id => page.evaluate(id =>
      [...document.querySelectorAll('.timeline__summary')]
        .find(el => el.textContent.startsWith('评估 #' + id + ' ·'))
        .closest('.el-timeline-item').click(), id)
    const slowResponse = page.waitForResponse(response => new URL(response.url()).pathname === '/api/assessments/319')
    await selectAssessment(319)
    await selectAssessment(320)
    await page.waitForFunction(() => document.querySelector('.event-detail__facts')?.textContent.includes('fixture-320'))
    releaseSlowDetail()
    await (await slowResponse).buffer()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    assert.match(await page.$eval('.event-detail__facts', node => node.textContent), /fixture-320/)
    assert.equal(count(details), 2)

    await clickText(page, '[role="tab"]', '历史报告')
    await clickText(page, '.report-card button', '快速预览')
    await page.waitForSelector('.report-preview .preview-facts')
    assert.equal(count(details), 2)
    assert.equal(count(inputs), 20)
    assert.equal(count(reviews), expectedReviewRequests)
    await clickText(page, '.report-preview button', '关闭')
    await clickText(page, '.reports-head button', '刷新')
    for (let i = 0; i < 50 && count(inputs) < 40; i++) await delay(100)
    assert.equal(count(inputs), 40)
    assert.equal(count(details), 2)
    await clickText(page, '.report-card button', '快速预览')
    await page.waitForSelector('.report-preview .preview-facts')
    assert.equal(count(details), 3)

    phase = 'holding the first archive refresh'
    await clickText(page, '.report-preview button', '关闭')
    await page.waitForSelector('.report-preview', { hidden: true })
    holdFirstArchive = true
    const lateArchive = page.waitForResponse(response => new URL(response.url()).pathname === '/api/subjects/101')
    await clickText(page, '.reports-head button', '刷新')
    await Promise.race([firstArchiveHeld, delay(5000).then(() => assert.fail('The first archive was not held'))])
    phase = 'closing the first archive with its request still pending'
    await page.$eval('.patient-drawer .el-drawer__close-btn', button => button.click())
    await page.waitForFunction(() => !new URLSearchParams(location.search).has('subjectId'))
    phase = 'opening the second archive before releasing the first response'
    await page.evaluate(() => {
      const row = [...document.querySelectorAll('.el-table__row')]
        .find(item => item.textContent.includes('DEMO-ARCHIVE-102'))
      const open = [...row.querySelectorAll('button')].find(button => button.textContent.trim() === '查看档案')
      open.click()
    })
    await page.waitForFunction(() => document.querySelector('.drawer__code')?.textContent.includes('DEMO-ARCHIVE-102'))
    await clickText(page, '[role="tab"]', '历史报告')
    await page.waitForFunction(() => document.querySelector('.report-card__score')?.textContent.trim() === '61.0%')
    releaseFirstArchive()
    await (await lateArchive).buffer()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    assert.deepEqual(await page.$$eval('.report-card__score', nodes => nodes.map(node => node.textContent.trim())),
      ['61.0%'])
    await clickText(page, '[role="tab"]', '档案记录')
    await page.waitForFunction(() => [...document.querySelectorAll('.timeline__summary')]
      .some(node => node.textContent.includes('复核 #510')))
    assert.equal(await page.$eval('.patient-drawer .drawer__code', node => node.textContent.trim()), 'DEMO-ARCHIVE-102')
    assert.equal(await page.$$eval('.timeline__summary', nodes => nodes.some(node =>
      node.textContent.includes('DEMO-ARCHIVE-101') || node.textContent.includes('#320'))), false)

    console.log(JSON.stringify({ overview, reportWindows: 20, timelineReviews: 20,
      ...(partialFailure && { partialFailure: { status: 503, visibleBeforeRetry: 19,
        newRequests: [failingReview], visibleAfterRetry: 20 } }),
      cachedPreview: true, reusedAcrossTabs: true, lateResponseIgnored: true,
      manualRefreshInvalidatesCache: true, lateResponseFromPreviousArchiveIgnored: true }, null, 2))
  }
} catch (error) {
  console.error(JSON.stringify({ phase, location: page.url(), endpoints: seen.slice(-12) }))
  throw error
} finally {
  await browser.close()
}
