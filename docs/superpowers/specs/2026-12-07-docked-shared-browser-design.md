# Kyllene docked Shared Browser — Windows prototype

## User experience

- Remove the `Shared Browser` text pill below the chat header. Use a browser icon with an accessible label and tooltip beside the microphone in the composer. On narrow windows keep the control reachable without moving the Send button.
- The icon opens a browser canvas in the existing right-side chat rail, with an address field and clear sharing status. The rail displays one surface at a time; the browser and a file preview never compete for width. The dock divider is resizable and constrained so the composer remains usable. If there is not enough width, the same browser can open as a separate window.
- `Pop out` and `Dock` move the **same tab**, preserving URL, scroll, history, input, and browser session. No second browser is created. The browser toolbar owns `Share with Hermes` / `Stop sharing`; the composer icon opens or focuses the browser, rather than doubling as a sharing toggle.
- Opening a browser does not automatically grant access. `Stop sharing` revokes access and cancels pending actions without closing the canvas, navigating the tab, or changing its docked/popped-out state. Closing the browser destroys the test session. Switching chats, disconnecting, or hiding the browser revokes sharing and never transfers the grant to another chat. Resume is explicit.

## Architecture and boundaries

Use the bundled JetBrains Chromium (JCEF) in a separate JVM with a fresh temporary profile: the existing widget/browser JVM has a process-wide gateway-only network policy, which must remain unchanged. The public browser has one live instance independent of its Compose presenter. A private pipe carries bounded frames and commands to either the docked rail or the separate Compose window. Do not copy cookies, vault entries, or sign-ins; do not enable downloads. Accept public HTTP(S) pages with the prototype's address restrictions. Render page content as untrusted; an untrusted page must not gain access to any privileged app commands, connection credentials, or gateway cookies.

Keep the existing gateway contract: scoped `preview.open` / `preview.close` events and `preview.read` / `preview.act` requests. The owning chat and the exact live gateway connection must both match an explicit, current grant. When sharing is off or the chat/view is not eligible, decline requests without claiming the request away from another valid client and ignore navigation events. Recheck the grant before executing and before responding; cancel queued work on revoke, navigation, detach, or gateway cancellation. Moving a shown browser between dock and pop-out must not grant a different chat access. No arbitrary JavaScript operation is exposed to Hermes.

## Remote controls for the first build

- While shared and visible, Hermes can load a supplied URL in the same tab, read visible text, discover page elements, and scroll. Reads identify returned text as untrusted page content. The browser toolbar visibly indicates when Hermes is using the page.
- Hermes can request clicks, typing, or key presses against the visible page. The browser chrome shows the proposed action and requires an explicit **Allow once** before sending input. Deny, timeout, navigation, or a changed grant means no input. No remembered approvals or background browser operation in this build. Keep trusted approval controls outside page content.
- The same window remains interactive for the user when sharing is off. Do not advertise Conduit features that are outside this scope (vault, downloads, visual annotations, screenshots, unrestricted automation).

## Acceptance checks

1. On Windows x64, the chat has one browser icon beside composer controls and no browser bubble beneath the header. Open, resize, pop out, and dock a test page with a visible state counter; the same page and state survive each move.
2. Through an authenticated gateway, have Hermes open a test URL, read a distinctive title, discover a counter button, then request a click. Deny one action and confirm no change; approve the next and confirm the same visible page changes. Refuse requests from a different chat or replaced socket.
3. Press `Stop sharing` in both layouts while a remote action is pending. The page remains visible and manually interactive, the pending action never lands, and subsequent remote open/read/act requests cannot reach it. Resume from the same toolbar and confirm sharing requires an explicit grant.
4. Build and smoke-test a separate unsigned Windows x64 prototype MSI. Report separately what CI verifies and what requires a live gateway or a Windows interactive test. Keep the prior Electron prototype artifact available as a fallback while this design is tested.
