# Docked Shared Browser implementation

**Goal:** Replace the floating Electron prototype with one isolated JCEF session presented in the chat rail or a pop-out.

**Architecture:** A second JVM with the bundled JBR/JCEF holds only the public browser. The existing restricted JCEF used for gateway pages is unchanged. The app owns the gateway connection, chat grant, one-time approvals, and presenter; a bounded private pipe exchanges browser commands and raw pixels.

**Spec:** `docs/superpowers/specs/2026-12-07-docked-shared-browser-design.md`, with the approved separate-process refinement.

- [ ] Add the isolated worker and bounded pipe. Verify with the bundled JBR by loading and resizing a fixture, applying native input, and reading its new state.
- [ ] Replace Electron bridge with owner/socket-bound sharing and one-time approvals. Unit-test revocation, origin, host restrictions and stale approvals. Run `:desktopApp:jvmTest :shared:core:jvmTest --tests '*JsonRpcClientTest'` as separate tasks when filtering.
- [ ] Put the browser icon beside the mic and reuse one right-hand rail. Test present/detach without reopening the browser and Stop without changing the page.
- [ ] Add a fork-only Windows CI run, CLI smoke and MSI artifact. Download the MSI and verify its filename, type and checksum; distinguish live gateway checks from CI.
