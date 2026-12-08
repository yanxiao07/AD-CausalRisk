import assert from 'node:assert/strict'
import puppeteer from 'puppeteer-core'

const base = new URL(process.env.E2E_BASE || 'http://127.0.0.1:5173')
assert.equal(base.protocol, 'http:', 'Use the local HTTP Vite server')
assert(['127.0.0.1', 'localhost', '[::1]'].includes(base.hostname), 'Use a loopback address in E2E_BASE')
assert(process.env.E2E_CHROME, 'Set E2E_CHROME to the Edge executable')
const password = process.env.E2E_DEMO_PASSWORD
assert(password, 'Set E2E_DEMO_PASSWORD for the synthetic test instance')
const browser = await puppeteer.launch({
  executablePath: process.env.E2E_CHROME,
  headless: true,
  args: ['--disable-webgl', '--disable-background-timer-throttling'],
  defaultViewport: { width: 1440, height: 900 }
})
const context = browser.defaultBrowserContext()
const errors = []
const watch = page => page.on('pageerror', error => errors.push(error.message))

async function account(page) {
  return page.evaluate(async () => {
    const response = await fetch('/api/me', { cache: 'no-store' })
    const body = await response.json()
    return { status: response.status, username: body.data?.username ?? null }
  })
}

async function login(page, role) {
  await page.bringToFront()
  await page.waitForSelector(`button[data-role="${role}"]`, { visible: true })
  await page.click(`button[data-role="${role}"]`)
  await page.type('#username', role)
  await page.type('#password', password)
  await page.click('#submit-btn')
  await page.waitForFunction(() => location.pathname !== '/login', { polling: 100, timeout: 10000 })
  assert.deepEqual(await account(page), { status: 200, username: role })
  console.log('Signed in:', role)
}

async function openWindow(role) {
  const url = new URL('/login', base)
  url.hostname = `adcr-${role}-${url.port || 80}.localhost`
  const page = await context.newPage()
  watch(page)
  const response = await page.goto(url.href)
  assert.equal(response.status(), 200)
  assert.equal(page.url(), url.href)
  await page.waitForSelector('#submit-btn', { visible: true })
  assert.deepEqual(await account(page), { status: 401, username: null })
  return page
}

try {
  const doctor = await openWindow('doctor')
  await doctor.setViewport({ width: 320, height: 844 })
  assert(await doctor.evaluate(() => {
    const brand = document.querySelector('.brand-word strong').getBoundingClientRect()
    const tools = document.querySelector('.top-tools').getBoundingClientRect()
    return document.documentElement.scrollWidth <= innerWidth && brand.right <= tools.left
  }), 'login brand and header controls should fit at 320 px')
  await doctor.setViewport({ width: 1440, height: 900 })
  await login(doctor, 'doctor')
  const admin = await openWindow('admin')
  await login(admin, 'admin')
  const researcher = await openWindow('researcher')
  await login(researcher, 'researcher')
  const patient = await openWindow('patient')
  await patient.setViewport({ width: 320, height: 844, hasTouch: true, isMobile: true })
  await login(patient, 'patient')
  assert(await patient.evaluate(() => document.documentElement.scrollWidth <= innerWidth))

  const pages = [[doctor, 'doctor'], [admin, 'admin'], [researcher, 'researcher'], [patient, 'patient']]
  assert.equal(new Set(pages.map(([page]) => new URL(page.url()).hostname)).size, 4)
  for (const [page, role] of pages) {
    await page.bringToFront()
    await page.reload()
    assert.deepEqual(await account(page), { status: 200, username: role })
    const cookies = await context.cookies()
    const host = new URL(page.url()).hostname
    const session = cookies.find(cookie => cookie.name === 'JSESSIONID' && cookie.domain === host)
    assert(session?.httpOnly, 'expected host-scoped HttpOnly session cookie')
  }
  const adminResourceStatus = page => page.evaluate(async () => (await fetch('/api/admin/research-projects')).status)
  assert.equal(await adminResourceStatus(admin), 200)
  assert.equal(await adminResourceStatus(patient), 403)
  const confirm = await patient.waitForSelector('.patient__logout', { visible: true })
  await confirm.click()
  await patient.click('.el-message-box__btns .el-button--primary')
  await patient.waitForFunction(() => location.pathname === '/login', { polling: 100, timeout: 10000 })
  assert.deepEqual(await account(patient), { status: 401, username: null })
  for (const [page, role] of pages.slice(0, 3)) {
    assert.deepEqual(await account(page), { status: 200, username: role })
  }
  assert.deepEqual(errors, [])
  console.log('PASS four fixed addresses in one Edge profile, independent refresh and logout, patient permission and 320 px layout')
} finally {
  await browser.close()
}
