# Windows Shared Browser prototype

Use the x64 MSI artifact from the **Windows Shared Browser prototype** Actions run on `feat/windows-shared-browser`. It is an unsigned, separate **Kyllene Browser Prototype** install, with its own Windows app-data directory and installer upgrade identity. Sign in to a test Hermes gateway that supports the `desktop_preview`/`drive_preview` gateway messages. Open an existing chat and click **Shared Browser**. Enter a public HTTP(S) address or ask Hermes to open one. Use pages without accounts or sensitive data.

This prototype reuses Conduit's Electron shared browser and acts on the page you see. It supports page text, element discovery, click, hover, type, press, scroll and browser history. It does not support vault actions, sign-in importing, downloads, annotations or screenshots. Conduit's action approval guard is retained; the prototype does not show its approval prompts, so actions that require approval are refused. Clicking **Stop sharing**, closing the browser or leaving the chat ends sharing and closes the test browser. A reconnect requires reopening it. Only one chat can share at a time.

## Build on Windows x64

With Git Bash, pnpm 10.28.0, JetBrains Runtime SDK with JCEF (25), and WiX on PATH:

```bash
bash desktopApp/shared-browser/build.sh
node desktopApp/shared-browser/smoke.mjs build/shared-browser-resources/windows/shared-browser/electron.exe
HERALD_PACKAGING_JDK="$JAVA_HOME" ./gradlew :desktopApp:packageReleaseMsi "-PsharedBrowserResources=$(cygpath -m "$PWD/build/shared-browser-resources")"
```

`build.sh` checks out the pinned MIT-licensed Conduit commit using the lockfile. Electron receives only preview messages over a short-lived, authenticated loopback connection, never the gateway URL or credentials. The gateway connection and chat ownership stay in Kyllene. The browser uses a new temporary profile for each launch; do not rely on a crashed process deleting it.
