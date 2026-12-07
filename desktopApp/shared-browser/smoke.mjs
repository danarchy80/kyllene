import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { createInterface } from 'node:readline'

const [exe, ...args] = process.argv.slice(2)
assert(exe, 'Pass the staged Electron binary path')
const child = spawn(exe, args, { stdio: ['pipe', 'pipe', 'inherit'] })
const exit = once(child, 'exit')
const timer = setTimeout(() => { child.kill(); console.error('Shared Browser smoke timed out'); process.exitCode = 1 }, 30_000)
const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]()
const read = async () => {
  for (;;) {
    const line = await lines.next()
    assert(!line.done, 'Sidecar exited before replying')
    // Windows Electron can emit a blank line on startup before the first protocol frame.
    if (line.value.trim()) return JSON.parse(line.value)
  }
}
const send = msg => child.stdin.write(JSON.stringify(msg) + '\n')
try {
  assert.deepEqual(await read(), { ready: true })
  send({ id: '1', method: 'preview.read' })
  const first = await read()
  assert.equal(first.id, '1')
  assert.match(JSON.parse(first.result.value).error, /no page/i)
  send({ id: '2', method: 'preview.act', params: { action: 'vault' } })
  const second = await read()
  assert.equal(second.id, '2')
  assert.match(JSON.parse(second.result.value).error, /not available/i)
  child.stdin.end()
  assert.deepEqual(await exit, [0, null])
  console.log('PASS: packaged browser launches, answers preview.read, rejects vault, and stops on pipe closure')
} finally { clearTimeout(timer); if (child.exitCode === null) child.kill() }
