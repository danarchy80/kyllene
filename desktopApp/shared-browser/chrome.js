const address = document.querySelector('input')
const status = document.querySelector('#status')
const sharing = status.textContent
document.querySelector('form').addEventListener('submit', async event => {
  event.preventDefault()
  if (!await window.sharedBrowser.go(address.value)) status.textContent = 'Enter a public HTTP or HTTPS address.'
})
document.querySelector('#stop').addEventListener('click', () => window.sharedBrowser.stop())
window.sharedBrowser.onState(state => {
  if (document.activeElement !== address) address.value = state.url
  status.textContent = state.error || (state.working ? 'Hermes is using the shared browser.' : sharing)
})
