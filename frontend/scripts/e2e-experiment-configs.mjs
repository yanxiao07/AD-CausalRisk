/** Real browser and Java integration with two artificial packages on an isolated instance. */
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdtemp, readFile, readdir } from 'node:fs/promises'
import { resolve, join } from 'node:path'
import { tmpdir } from 'node:os'
import puppeteer from 'puppeteer-core'

const base = process.env.E2E_BASE_URL || 'http://127.0.0.1:5173'
assert.ok(['127.0.0.1', 'localhost', '[::1]'].includes(new URL(base).hostname), 'use an isolated loopback instance')
const chrome = process.env.E2E_CHROME || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const output = process.env.E2E_DOWNLOAD_ROOT
  ? resolve(process.env.E2E_DOWNLOAD_ROOT)
  : await mkdtemp(join(tmpdir(), 'adcr-experiment-configs-'))
const password = process.env.E2E_DEMO_PASSWORD || 'DemoPass!2026'
const endpoint = '/api/research/evidence/experiment-configs'
const expectedSchemas = { table: 'research-experiment-config-v1', graph: 'research-graph-experiment-config-v1' }
const browser = await puppeteer.launch({ executablePath: chrome, headless: true, args: ['--no-sandbox'] })

async function login(page, role, destination) {
  await page.goto(base + '/login')
  await page.waitForSelector(`.role-card[data-role="${role}"]`)
  await page.click(`.role-card[data-role="${role}"]`)
  for (const [selector, value] of [['#username', role], ['#password', password]]) {
    await page.$eval(selector, input => input.select())
    await page.type(selector, value)
  }
  await page.click('#submit-btn')
  await page.waitForFunction(path => location.pathname === path, {}, destination)
}

async function artifact(path) {
  for (let attempt = 0; attempt < 80; attempt++) {
    try {
      return await readFile(path)
    } catch (error) {
      if (error.code !== 'ENOENT') throw error
      await new Promise(resolve => setTimeout(resolve, 100))
    }
  }
  assert.fail(`Download missing: ${path}`)
}

const packages = []
try {
  const researcher = await browser.createBrowserContext({
    downloadBehavior: { policy: 'allow', downloadPath: output }
  })
  const page = await researcher.newPage()
  await page.setViewport({ width: 390, height: 844 })
  await login(page, 'researcher', '/researcher')
  await page.goto(base + '/research?tab=catalog')
  const descriptors = await page.evaluate(async () => {
    const response = await fetch('/api/research/evidence')
    if (!response.ok) throw new Error('Catalog refused')
    return (await response.json()).data.experimentConfigs
  })

  for (const kind of ['table', 'graph']) {
    const descriptor = descriptors.find(item => item.kind === kind)
    assert.equal(descriptor?.available, true)
    assert.equal(descriptor.schemaVersion, expectedSchemas[kind])
    assert.match(descriptor.sha256, /^[a-f0-9]{64}$/)

    const selector = `[data-testid="download-config-${kind}"]`
    await page.waitForSelector(selector, { visible: true })
    const [response] = await Promise.all([
      page.waitForResponse(r => new URL(r.url()).pathname === `${endpoint}/${kind}`),
      page.click(selector)
    ])
    assert.equal(response.status(), 200)
    assert.equal(response.headers()['x-content-sha256'], descriptor.sha256)
    assert.match(response.headers()['content-disposition'], new RegExp(`attachment.*${kind}-package\.json`))
    assert.match(response.headers()['cache-control'], /no-store/)
    const bytes = await artifact(join(output, descriptor.filename))
    assert.equal(createHash('sha256').update(bytes).digest('hex'), descriptor.sha256)
    const config = JSON.parse(bytes)
    assert.equal(config.schemaVersion, expectedSchemas[kind])
    assert.equal(config.executionAuthorized, false)
    assert.equal(config.clinicalUse, false)
    packages.push({ kind, filename: descriptor.filename, sha256: descriptor.sha256 })
  }

  const cdp = await page.createCDPSession()
  let altered = false
  await cdp.send('Fetch.enable', { patterns: [{ urlPattern: `*${endpoint}/table`, requestStage: 'Response' }] })
  cdp.on('Fetch.requestPaused', async event => {
    const payload = await cdp.send('Fetch.getResponseBody', { requestId: event.requestId })
    const bytes = Buffer.from(payload.body, payload.base64Encoded ? 'base64' : 'utf8')
    await cdp.send('Fetch.fulfillRequest', {
      requestId: event.requestId,
      responseCode: event.responseStatusCode,
      responseHeaders: event.responseHeaders.filter(header => header.name.toLowerCase() !== 'content-length'),
      body: Buffer.concat([bytes, Buffer.from(' ')]).toString('base64')
    })
    altered = true
  })
  await page.click('[data-testid="download-config-table"]')
  await page.waitForFunction(() => [...document.querySelectorAll('[role="alert"]')]
    .some(node => node.textContent.includes('未通过 SHA-256 核验')))
  assert.equal(altered, true)
  assert.deepEqual((await readdir(output)).sort(), ['graph-package.json', 'table-package.json'])
  await cdp.send('Fetch.disable')
  await cdp.detach()
  await researcher.close()

  const access = {}
  for (const [role, home, expected] of [
    ['anonymous', '/login', 401], ['doctor', '/doctor', 403], ['patient', '/patient', 403], ['admin', '/admin', 200]
  ]) {
    const session = await browser.createBrowserContext()
    try {
      const tab = await session.newPage()
      if (role === 'anonymous') await tab.goto(base + home)
      else await login(tab, role, home)
      const statuses = await tab.evaluate(async path => Promise.all(['table', 'graph'].map(async kind =>
        (await fetch(`${path}/${kind}`, { cache: 'no-store' })).status)), endpoint)
      assert.deepEqual(statuses, [expected, expected], role)
      access[role] = statuses
    } finally {
      await session.close()
    }
  }
  console.log(JSON.stringify({ packages, access, tamperedResponseRejected: true, downloadDirectory: output }, null, 2))
} finally {
  await browser.close()
}
