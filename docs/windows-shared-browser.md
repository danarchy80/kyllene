# Windows docked Shared Browser prototype

Download the **Kyllene Docked Browser Prototype** x64 MSI artifact from the `feat/windows-docked-browser` Actions run. This unsigned build upgrades the earlier **Kyllene Browser Prototype** test install, not regular Kyllene.

1. Connect to a test Hermes gateway and open an existing chat. Click the globe beside the microphone to open a browser canvas. With less room, it opens as a pop-out.
2. Enter a public HTTP(S) URL, or click **Share with Hermes** and ask Hermes to open one. **Pop out** and **Dock** move the live page. **Stop sharing** leaves the browser open and revokes gateway requests. Navigation, reading and scroll are permitted while shared. Approve click, type and press requests once from the browser toolbar, or deny them.
3. Test with a page without an account. Vault handling, downloads, sign-in importing, screenshots and annotations are not included.

Build with Git Bash, JetBrains Runtime SDK with JCEF 25.0.5, and WiX on PATH:

```bash
./gradlew :desktopApp:jvmTest --tests '*DockedBrowserTest' -PdockedBrowserSmoke=true
HERALD_PACKAGING_JDK="$JAVA_HOME" ./gradlew :desktopApp:packageReleaseMsi -PsharedBrowserPrototype=true -PappVersion=0.2.0
```

The browser lives in an isolated JVM with a temporary profile. The parent owns gateway authentication and per-chat consent. The worker receives bounded browser requests and returns page data/raw Chromium frames via private process pipes. Kyllene's existing authenticated widget/browser network rules are unchanged. The earlier Electron-based version remains available in the original branch and its Windows artifact.
