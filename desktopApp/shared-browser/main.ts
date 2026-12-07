import { app, BrowserWindow, ipcMain } from 'electron'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createInterface } from 'node:readline'
import { createConnection } from 'node:net'
import { installSharedBrowser } from './conduit/src/main/sharedBrowserApp'
import { IPC } from './conduit/src/shared/ipc'
import { botAddress, browserKey } from './conduit/src/shared/sharedBrowser'

const profile = mkdtempSync(join(tmpdir(), 'kyllene-browser-'))
app.setPath('userData', profile)
app.setPath('sessionData', profile)
app.once('quit', () => { try { rmSync(profile, { recursive: true, force: true }) } catch { /* Chromium may still have files open on Windows. */ } })

const host = 'https://kyllene-sidecar.invalid'
const key = browserKey(host, 'default')
const sessionId = 'shared-chat'
const failure = (error: string) => ({ value: JSON.stringify({ success: false, error }) })
const port = Number(process.env.KYLLENE_BROWSER_PORT)
const token = process.env.KYLLENE_BROWSER_TOKEN
delete process.env.KYLLENE_BROWSER_PORT
delete process.env.KYLLENE_BROWSER_TOKEN
const actions = new Set(['elements', 'click', 'hover', 'type', 'press', 'scroll', 'back', 'forward', 'reload'])

async function main() {
  if (!Number.isInteger(port) || port < 1 || port > 65535 || !token || !/^[0-9a-f-]{36}$/i.test(token)) { app.exit(1); return }
  const socket = createConnection({ host: '127.0.0.1', port })
  socket.on('error', () => app.quit())
  socket.on('close', () => app.quit())
  const reply = (data: object) => socket.write(JSON.stringify(data) + '\n')
  await app.whenReady()
  const browser = installSharedBrowser()
  browser.browser.session(key).on('will-download', event => event.preventDefault())
  const window = new BrowserWindow({
    title: 'Kyllene Shared Browser', width: 980, height: 730, minWidth: 500, minHeight: 350,
    autoHideMenuBar: true, show: false,
    webPreferences: { preload: join(__dirname, 'preload.cjs'), sandbox: true, contextIsolation: true, nodeIntegration: false, devTools: false }
  })
  window.removeMenu()
  window.webContents.on('will-navigate', e => e.preventDefault())
  window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }))
  await window.loadFile(join(__dirname, 'chrome.html'))
  const fromChrome = { sender: window.webContents }
  const attach = () => ipcMain.emit(IPC.browserChat, fromChrome, { key, sessionId })
  const layout = () => {
    const [width, height] = window.getContentSize()
    browser.browser.present(window.webContents, key, { x: 0, y: 76, width, height: Math.max(0, height - 76) })
  }
  let sharing = true
  function stop() {
    if (!sharing) return
    sharing = false
    browser.browser.command(key, { kind: 'pause', paused: true })
    ipcMain.emit(IPC.browserChat, fromChrome, null)
    app.quit()
  }
  window.on('close', stop)
  window.on('resize', layout)
  ipcMain.on('kyllene-stop', e => { if (e.sender === window.webContents) stop() })
  ipcMain.handle('kyllene-go', (e, raw: unknown) => {
    if (e.sender !== window.webContents || !sharing || typeof raw !== 'string') return false
    const url = botAddress(raw.trim())
    if (!url) return false
    const active = browser.browser.active(key)
    if (active) browser.browser.command(key, {kind: 'go', tabId: active.tabId, address: url})
    else browser.openLink(window.webContents.id, url)
    return true
  })
  attach()
  window.show()
  layout()
  const input = createInterface({ input: socket, crlfDelay: Infinity })
  input.on('close', stop)
  input.on('line', async line => {
    if (!sharing || line.length > 131072) return
    let msg: Record<string, unknown>
    try { msg = JSON.parse(line); if (!msg || typeof msg !== 'object') return } catch { return }
    const payload = msg.payload && typeof msg.payload === 'object' ? msg.payload : {}
    if (msg.event === 'request.cancel') {
      browser.event(host, { type: 'request.cancel', payload })
    } else if (msg.event === 'preview.open' || msg.event === 'preview.close') {
      if (!window.isMinimized()) browser.event(host, { type: msg.event, session_id: sessionId, payload })
    } else if (typeof msg.id === 'string' && (msg.method === 'preview.read' || msg.method === 'preview.act')) {
      const params = { ...(msg.params && typeof msg.params === 'object' ? msg.params : {}), session_id: sessionId } as Record<string, unknown>
      let result
      if (!window.isVisible() || window.isMinimized()) result = failure('The shared browser window is not visible.')
      else if (msg.method === 'preview.act' && !actions.has(String(params.action ?? '').trim().toLowerCase())) {
        result = failure('Action not available in the Shared Browser prototype.')
      } else {
        try { result = await browser.request(host, msg.method, params, typeof msg.gatewayId === 'string' ? msg.gatewayId : undefined) }
        catch { result = failure('The shared browser could not complete that request.') }
      }
      if (sharing) reply({ id: msg.id, result })
    }
  })
  reply({ ready: true, token })
}

void main().catch(err => { console.error(err); app.exit(1) })
