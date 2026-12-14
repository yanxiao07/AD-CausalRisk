import { spawn } from 'node:child_process'
import { createServer } from 'vite'

function run(args, env = process.env) {
  console.log('\n> node ' + args.join(' '))
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, args, { env, stdio: 'inherit' })
    child.once('error', reject)
    child.once('close', (code, signal) => {
      if (code === 0) resolve()
      else reject(new Error(args.join(' ') + ' failed (' + (signal || 'exit ' + code) + ')'))
    })
  })
}

await run(['--test', 'scripts/business-dates.test.mjs'])

const server = await createServer({ server: { host: '127.0.0.1', port: 5227, strictPort: false } })
try {
  await server.listen()
  const { port } = server.httpServer.address()
  const env = { ...process.env, E2E_BASE_URL: 'http://127.0.0.1:' + port }
  await run(['scripts/e2e-business-dates.mjs'], env)
  await run(['scripts/e2e-archive-history.mjs'], env)
  await run(['scripts/e2e-archive-history.mjs', '--partial-failure'], env)
  await run(['scripts/e2e-attachment-downloads.mjs'], env)
  await run(['scripts/e2e-role-print.mjs'], env)
} finally {
  await server.close()
}
