import assert from 'node:assert/strict'
import { writeFile } from 'node:fs/promises'
import puppeteer from 'puppeteer-core'

const base = process.env.E2E_BASE_URL || 'http://127.0.0.1:5198'
const clockFile = process.env.E2E_CLOCK_FILE
assert.ok(clockFile, 'Start PatientCardBrowserFixture and set E2E_CLOCK_FILE')
assert.ok(['localhost', '127.0.0.1', '[::1]'].includes(new URL(base).hostname))
const api = '/api/patients/me/memos'
const dueApi = '/api/patients/me/flash-cards/due'

const setClock = time => writeFile(clockFile, new Date(time).toISOString(), 'utf8')
await setClock('2026-12-11T08:00:00.000Z')

const browser = await puppeteer.launch({
  executablePath: process.env.E2E_CHROME || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  headless: true
})

async function patientWindow() {
  const context = await browser.createBrowserContext()
  const page = await context.newPage()
  await page.goto(base + '/login')
  await page.waitForSelector('.role-card[data-role="patient"]')
  await page.click('.role-card[data-role="patient"]')
  for (const [selector, value] of [['#username', 'patient'],
    ['#password', process.env.E2E_DEMO_PASSWORD || 'DemoPass!2026']]) {
    await page.$eval(selector, input => input.select())
    await page.type(selector, value)
  }
  await page.click('#submit-btn')
  await page.waitForFunction(() => location.pathname !== '/login')
  return page
}

async function request(page, path, body) {
  return page.evaluate(async ({ path, body }) => {
    const init = {}
    if (body !== undefined) {
      const token = (await (await fetch('/api/auth/csrf')).json()).data
      init.method = 'POST'
      init.headers = { 'Content-Type': 'application/json', [token.headerName]: token.token }
      init.body = JSON.stringify(body)
    }
    const response = await fetch(path, init)
    return { status: response.status, ...(await response.json()) }
  }, { path, body })
}

async function click(page, label) {
  const button = await page.waitForFunction(label =>
    [...document.querySelectorAll('button')].find(node =>
      node.textContent.trim() === label && !node.disabled && node.getClientRects().length), {}, label)
  await button.evaluate(node => node.click())
}

const responseFor = (page, path, method) =>
  page.waitForResponse(res => new URL(res.url()).pathname === path && res.request().method() === method)

async function clickAndRead(page, label, path) {
  const [response] = await Promise.all([responseFor(page, path, 'POST'), click(page, label)])
  assert.equal(response.status(), 200)
  return (await response.json()).data
}

async function openMemo(page, id) {
  const [response] = await Promise.all([
    responseFor(page, api + '/' + id + '/cards', 'GET'),
    page.goto(base + '/patient/memos/' + id)
  ])
  assert.equal(response.status(), 200)
  return (await response.json()).data
}

async function createMemo(page, content) {
  const created = await request(page, api, { content })
  assert.equal(created.status, 200)
  return created.data.id
}

async function submitTogether(pages, path, label, version) {
  const waiting = pages.map(page => responseFor(page, path, 'POST'))
  await Promise.all(pages.map(page => page.waitForSelector('.flashcard')))
  await Promise.all(pages.map(page => click(page, label)))
  const results = await Promise.all(waiting)
  assert.deepEqual(results.map(res => res.status()).sort(), [200, 409])
  for (const res of results) assert.equal(JSON.parse(await res.request().fetchPostData()).reviewVersion, version)
  const rejected = await results.find(res => res.status() === 409).json()
  assert.equal(rejected.errorCode, 'CARD_REVIEW_STALE')
  return (await results.find(res => res.status() === 200).json()).data
}

try {
  const pages = await Promise.all([patientWindow(), patientWindow()])
  const [first, second] = pages
  const baselineReads = process.argv.includes('--read-baseline')
  const fixtureNote = '备忘读取人工样例'
  let lastMemo
  for (let index = 1; index <= 24; index++) {
    lastMemo = await createMemo(first, fixtureNote + index)
  }
  const detailRead = baselineReads ? api : api + '/' + lastMemo
  const homeRead = baselineReads ? api : api + '/summary'
  const observed = []
  const recordMemoRead = req => {
    const path = new URL(req.url()).pathname
    if (req.method() === 'GET' && path.startsWith(api)) observed.push(path)
  }
  first.on('request', recordMemoRead)
  const [detailResponse] = await Promise.all([
    responseFor(first, detailRead, 'GET'),
    openMemo(first, lastMemo)
  ])
  const detailPayload = (await detailResponse.json()).data
  assert.deepEqual(observed, [detailRead, api + '/' + lastMemo + '/cards'])
  await first.waitForFunction(text => document.body.textContent.includes(text), {}, fixtureNote + '24')
  if (baselineReads) assert.equal(detailPayload.length, 24)
  else assert.equal(detailPayload.id, lastMemo)

  observed.length = 0
  const [homeResponse] = await Promise.all([
    responseFor(first, homeRead, 'GET'),
    first.goto(base + '/summary')
  ])
  const homePayload = (await homeResponse.json()).data
  await first.waitForFunction(() => document.querySelector('.hcard--memo-entry')?.textContent.includes('24 条备忘'))
  assert.deepEqual(observed, [homeRead])
  first.off('request', recordMemoRead)
  const readEvidence = {
    detailMemoObjects: baselineReads ? detailPayload.length : 1,
    homeMemoObjects: baselineReads ? homePayload.length : 0,
    homeCount: baselineReads ? homePayload.length : homePayload.totalMemos
  }
  if (baselineReads) {
    console.log(JSON.stringify({ readEvidence }, null, 2))
    process.exitCode = 0
  } else {

    const safeSamples = [
      '只有哥哥在家，才去公园。',
      '除非有人陪同，否则不要一个人去超市。',
      '明天上午去社区，不用带钥匙。',
      '不要再一个人去超市。',
      '原定周五去社区。现在改成周六。',
      '如果外面下雨；不要去公园。'
    ]
    for (const text of safeSamples) {
      const id = await createMemo(first, text)
      await openMemo(first, id)
      const preview = await clickAndRead(first, '生成记忆卡片', api + '/' + id + '/card-drafts')
      assert.equal(preview.drafts.length, 1, text)
      const { backText } = preview.drafts[0]
      assert.equal(backText.replace(/。$/, ''), text.replace(/。$/, ''), text)
      await first.waitForFunction(answer => document.querySelector('.card-list-answer')?.textContent.includes(answer)
        || document.querySelector('.card-list-item')?.textContent.includes(answer), {}, backText)
    }

    const schedule = await createMemo(first, '周三下午和小明到楼下下棋，周四早上去买菜，记得按时吃药')
    const scheduleApi = api + '/' + schedule
    await openMemo(first, schedule)
    const scheduleDraft = await clickAndRead(first, '生成记忆卡片', scheduleApi + '/card-drafts')
    assert.equal(scheduleDraft.drafts.length, 3)
    const questions = ['周三下午有什么安排？', '周四早上有什么安排？', '要记得做什么？']
    await first.waitForSelector('.card-list-front')
    assert.deepEqual(await first.$$eval('.card-list-front', nodes => nodes.map(node => node.textContent.trim())),
      questions)
    const scheduleCards = await clickAndRead(first, '确认卡片，开始复习', scheduleApi + '/generate-cards')
    assert.deepEqual(scheduleCards.map(card => card.backText), ['周三下午和小明到楼下下棋', '周四早上去买菜', '按时吃药'])
    await openMemo(first, schedule)
    await first.waitForSelector('.flashcard-face--front .card-text')
    assert.equal(await first.$eval('.flashcard-face--front .card-text', node => node.textContent.trim()), questions[0])
    await click(first, '下一张')
    assert.equal(await first.$eval('.flashcard-face--front .card-text', node => node.textContent.trim()), questions[1])
    await click(first, '下一张')
    assert.equal(await first.$eval('.flashcard-face--front .card-text', node => node.textContent.trim()), questions[2])

    await click(first, '查看全部卡片')
    await first.waitForSelector('.card-list-front')
    assert.deepEqual(await first.$$eval('.card-list-front', nodes => nodes.map(node => node.textContent.trim())),
      questions)

    const notes = await createMemo(first, '楼道灯很亮，门口树很高')
    await openMemo(first, notes)
    await clickAndRead(first, '生成记忆卡片', api + '/' + notes + '/card-drafts')
    await first.waitForSelector('.card-list-front')
    assert.deepEqual(await first.$$eval('.card-list-front', nodes => nodes.map(node => node.textContent.trim())),
      ['备忘里的第 1 件事是什么？', '备忘里的第 2 件事是什么？'])

    const id = await createMemo(first, '眼镜放在客厅抽屉。')
    const memo = api + '/' + id
    await openMemo(first, id)
    const preview = await clickAndRead(first, '生成记忆卡片', memo + '/card-drafts')
    const generated = await clickAndRead(first, '确认卡片，开始复习', memo + '/generate-cards')
    assert.equal(generated.length, 1)
    const initial = generated[0]
    assert.equal(initial.reviewVersion, 0)
    assert.equal(initial.due, true)
    assert.equal((await openMemo(second, id))[0].due, true)
    const review = memo + '/cards/' + initial.id + '/review'

    const firstAnswer = await submitTogether(pages, review, '记住了', 0)
    assert.equal(firstAnswer.reviewCount, 1)
    assert.equal(firstAnswer.reviewVersion, 1)
    assert.equal(firstAnswer.due, false)

    const confirmation = { previewId: preview.previewId, memoVersion: preview.memoVersion, drafts: preview.drafts }
    const replay = await request(first, memo + '/generate-cards', confirmation)
    assert.equal(replay.status, 200)
    assert.deepEqual(replay.data, [firstAnswer])

    const due = Date.parse(firstAnswer.nextReviewAt)
    // Keep the browser timer short while independently checking Java's exact due boundary.
    const browserClocks = await Promise.all(pages.map(page => page.evaluateOnNewDocument(now => {
      Date.now = () => now
    }, due - 3000)))
    await setClock(due - 1)
    const beforeDue = await Promise.all(pages.map(page => openMemo(page, id)))
    assert.deepEqual(beforeDue.map(cards => cards[0].due), [false, false])
    await Promise.all(pages.map(page => page.waitForSelector('.review-done', { visible: true })))
    const documents = await Promise.all(pages.map(page => page.evaluate(() => performance.timeOrigin)))
    assert.ok(!(await request(first, dueApi)).data.some(card => card.id === initial.id))
    const early = await request(first, review, { action: 'GOT_IT', reviewVersion: 1 })
    assert.equal(early.status, 409)
    assert.equal(early.errorCode, 'CARD_NOT_DUE')
    assert.equal((await request(first, memo + '/cards')).data[0].reviewVersion, 1)
    assert.deepEqual(await Promise.all(pages.map(page => page.$('.flashcard'))), [null, null])

    await setClock(due)
    await Promise.all(pages.map(page => page.evaluate(now => { Date.now = () => now }, due)))
    await Promise.all(pages.map(page => page.waitForSelector('.flashcard', { visible: true, timeout: 12000 })))
    assert.deepEqual(await Promise.all(pages.map(page => page.evaluate(() => performance.timeOrigin))), documents)
    await Promise.all(pages.map(page => page.waitForFunction(() =>
      document.querySelector('.review-count')?.textContent.includes('当前进度 1'))))
    await Promise.all(pages.map((page, index) =>
      page.removeScriptToEvaluateOnNewDocument(browserClocks[index].identifier)))
    assert.ok((await request(first, dueApi)).data.some(card => card.id === initial.id))
    const retry = await submitTogether(pages, review, '再看一次', 1)
    assert.equal(retry.reviewVersion, 2)
    assert.equal(retry.reviewCount, 0)
    assert.equal(retry.due, true)
    assert.deepEqual((await request(first, memo + '/cards')).data, [retry])

    await clickAndRead(first, '记住了', review).then(updated => {
      assert.equal(updated.reviewVersion, 3)
      assert.equal(updated.reviewCount, 1)
      assert.equal(updated.due, false)
    })
    console.log(JSON.stringify({
      readEvidence, intactPreviewSamples: safeSamples.length, distinctSchedulePrompts: questions, samePreviewRetainedCardAndProgress: true,
      concurrentGotIt: [200, 409], concurrentAgain: [200, 409],
      oneMillisecondBeforeDue: 'hidden and rejected',
      exactlyDue: 'shown in both open pages without navigation, progress retained',
      freshAttemptAfterAgain: 'advanced once'
    }, null, 2))
  }
} finally {
  await browser.close()
}
