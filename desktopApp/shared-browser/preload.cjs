const { ipcRenderer, contextBridge } = require('electron')
contextBridge.exposeInMainWorld('sharedBrowser', {
  go: url => ipcRenderer.invoke('kyllene-go', url),
  stop: () => ipcRenderer.send('kyllene-stop'),
  onState: update => ipcRenderer.on('conduit:browser-state-changed', (_event, state) => {
    const page = state?.tabs?.find(tab => tab.id === state.activeId)
    update({ url: page?.url ?? '', working: !!state?.working, error: page?.error ?? '' })
  })
})
