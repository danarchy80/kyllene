import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { once } from 'node:events'
import { createServer } from 'node:net'
import { createInterface } from 'node:readline'

const [exe, ...args] = process.argv.slice(2)
assert(exe, 'Pass the staged Electron binary path')
const token = randomUUID()
const server = createServer()
const accepted = once(server, 'connection')
server.listen(0, '127.0.0.1')
await once(server, 'listening')
const child = spawn(exe, args, {
  stdio: ['ignore', 'inherit', 'inherit'],
  env: { ...process.env, KYLLENE_BROWSER_PORT: String(server.address().port), KYLLENE_BROWSER_TOKEN: token }
})
const exit = once(child, 'exit')
const timer = setTimeout(() => {
  child.kill()
  server.close()
  console.error('Shared Browser smoke timed out')
  process.exitCode = 1
}, 30_000)
let socket
try {
  ;[socket] = await Promise.race([accepted, exit.then(([code]) => { throw Error(`Sidecar exited before connecting (${code})`) })])
  server.close()
  const lines = createInterface({input:socket})[Symbol.asyncIterator]()
  const read = async () => {
    const line = await lines.next()
    assert(!line.done, 'Sidecar disconnected before replying')
    return JSON.parse(line.value)
  }
  const send = msg => socket.write(JSON.stringify(msg) + '\n')
  assert.deepEqual(await read(), { ready:true, token })
  send({ id:'1', method:'preview.read' })
  const first = await read()
  assert.equal(first.id, '1')
  assert.match(JSON.parse(first.result.value).error, /no page/i)
  send({ id:'2', method:'preview.act', params:{action:'vault'} })
  const second = await read()
  assert.equal(second.id, '2')
  assert.match(JSON.parse(second.result.value).error, /not available/i)
  socket.end()
  assert.deepEqual(await exit, [0, null])
  console.log('PASS: packaged browser launches, authenticates, answers preview.read, rejects vault, and exits when disconnected')
} finally {
  clearTimeout(timer)
  socket?.destroy()
  server.close()
  if (child.exitCode === null) child.kill()
}
