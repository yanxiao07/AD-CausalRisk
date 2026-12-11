/** Real Edge, Java, isolated H2 and Python monitoring worker. */
import assert from 'node:assert/strict'
import puppeteer from 'puppeteer-core'

const base = process.env.E2E_BASE_URL || 'http://127.0.0.1:5197'
assert.ok(['127.0.0.1', 'localhost', '[::1]'].includes(new URL(base).hostname), 'use the isolated local instance')
const executablePath = process.env.E2E_CHROME || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const password = process.env.E2E_DEMO_PASSWORD || 'DemoPass!2026'
const api = '/api/research/monitoring'
const panel = '/research?tab=monitoring'
const browser = await puppeteer.launch({ executablePath, headless: true, args: ['--no-sandbox'] })

async function session(role, username = role) {
  const context = await browser.createBrowserContext()
  const page = await context.newPage()
  await page.setViewport({ width: 390, height: 844 })
  await page.goto(base + '/login')
  if (role) {
    await page.waitForSelector(`.role-card[data-role="${role}"]`)
    await page.click(`.role-card[data-role="${role}"]`)
    for (const [selector, value] of [['#username', username], ['#password', password]]) {
      await page.$eval(selector, input => input.select())
      await page.type(selector, value)
    }
    await page.click('#submit-btn')
    await page.waitForFunction(() => location.pathname !== '/login')
  }
  return { page, context }
}

const records = {}
try {
  const { page, context } = await session('researcher')
  await page.goto(base + panel)
  await page.waitForSelector('[data-testid=monitor-reference]')
  await page.select('[data-testid=monitor-reference]', 'synthetic-reference-v1')
  const sequence = [
    ['synthetic-current-v1', 'COMPLETE', '已完成'],
    ['synthetic-small-cell-v1', 'SUPPRESSED', '已抑制'],
    ['synthetic-mismatched-v1', 'BLOCKED', '已阻断']
  ]
  for (const [batch, status, label] of sequence) {
    await page.select('[data-testid=monitor-current]', batch)
    const [response] = await Promise.all([
      page.waitForResponse(r => r.request().method() === 'POST' && new URL(r.url()).pathname === api + '/runs'),
      page.click('[data-testid=monitor-submit]')
    ])
    assert.equal(response.status(), 200)
    const run = (await response.json()).data
    assert.equal(run.status, status)
    assert.equal(run.referenceBatchId, 'synthetic-reference-v1')
    assert.equal(run.currentBatchId, batch)
    await page.waitForFunction((expected, id) => new URLSearchParams(location.search).get('monitorRun') === id
      && document.querySelector('[data-testid=monitor-result] [role=status]')?.textContent.includes(expected),
      {}, label, run.id)
    if (status === 'COMPLETE') {
      assert.equal(run.result.featureReport.featureResults.length, 10)
      assert.equal(run.result.performanceReport.batchResults.length, 2)
      assert.deepEqual(Object.values(run.result.operations), [1, 1, 1, 1])
      await page.waitForSelector('[data-testid=monitor-feature-results]')
      await page.waitForSelector('[data-testid=monitor-performance-results]')
    } else {
      assert.equal(await page.$('[data-testid=monitor-feature-results]'), null)
      assert.equal(await page.$('[data-testid=monitor-performance-results]'), null)
      if (status === 'SUPPRESSED') {
        assert.equal(run.reasonCode, 'JOINT_SMALL_CELL')
        assert.deepEqual(Object.values(run.result.operations), [0, 0, 0, 0])
        assert.equal(run.result.featureReport, null)
        assert.equal(run.result.performanceReport, null)
      } else {
        assert.equal(run.reasonCode, 'BATCH_BINDING_MISMATCH')
        assert.equal(run.result, null)
      }
    }
    const [reloaded] = await Promise.all([
      page.waitForResponse(r => r.request().method() === 'GET' && new URL(r.url()).pathname === `${api}/runs/${run.id}`),
      page.reload()
    ])
    assert.equal(reloaded.status(), 200)
    assert.deepEqual((await reloaded.json()).data, run)
    await page.waitForFunction(expected =>
      document.querySelector('[data-testid=monitor-result] [role=status]')?.textContent.includes(expected), {}, label)
    await page.waitForSelector('[data-testid=monitor-reference]')
    await page.select('[data-testid=monitor-reference]', 'synthetic-reference-v1')
    records[status] = run.id
  }

  const replayStatus = await page.evaluate(async root => {
    const token = (await (await fetch('/api/auth/csrf')).json()).data
    const send = async body => {
      const response = await fetch(root + '/runs', { method: 'POST',
        headers: { 'Content-Type': 'application/json', [token.headerName]: token.token },
        body: JSON.stringify(body) })
      return { status: response.status, data: (await response.json()).data }
    }
    return {
      replay: await send({ referenceBatchId: 'synthetic-reference-v1', currentBatchId: 'synthetic-current-v1' }),
      rejected: await send({ referenceBatchId: 'synthetic-reference-v1', currentBatchId: 'not-registered' }),
      extraField: await send({ referenceBatchId: 'synthetic-reference-v1',
        currentBatchId: 'synthetic-current-v1', rows: [] })
    }
  }, api)
  assert.equal(replayStatus.replay.status, 200)
  assert.equal(replayStatus.replay.data.id, records.COMPLETE)
  assert.equal(replayStatus.rejected.status, 400)
  assert.equal(replayStatus.extraField.status, 400)
  await context.close()

  const access = {}
  for (const [role, account, expected] of [[null, null, 401], ['doctor', 'doctor', 403],
    ['patient', 'patient', 403], ['admin', 'admin', 403], ['researcher', 'research_doctor', 403]]) {
    const { page: other, context: profile } = await session(role, account)
    try {
      const paths = [api + '/runs/' + records.COMPLETE]
      if (account !== 'research_doctor') paths.push(api)
      const statuses = await other.evaluate(p => Promise.all(p.map(async path => (await fetch(path)).status)), paths)
      assert.deepEqual(statuses, paths.map(() => expected), account || 'anonymous')
      access[account || 'anonymous'] = { reads: statuses }
      if (account && account !== 'research_doctor') {
        const writeStatus = await other.evaluate(async path => {
          const token = (await (await fetch('/api/auth/csrf')).json()).data
          return (await fetch(path + '/runs', { method: 'POST',
            headers: { 'Content-Type': 'application/json', [token.headerName]: token.token },
            body: JSON.stringify({ referenceBatchId: 'synthetic-reference-v1', currentBatchId: 'synthetic-current-v1' })
          })).status
        }, api)
        assert.equal(writeStatus, 403, account)
        access[account].write = writeStatus
      }
      if (account === 'research_doctor') {
        const history = await other.evaluate(async path => (await (await fetch(path)).json()).data.runs, api)
        assert.deepEqual(history, [])
      }
    } finally {
      await profile.close()
    }
  }
  console.log(JSON.stringify({ resultIds: records, access, samePairReplayed: true,
    threeExactRefreshReads: true, unknownAndExtraInputRejected: true }, null, 2))
} finally {
  await browser.close()
}
