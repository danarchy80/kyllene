package dev.hermeskotlin.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import com.composeunstyled.Text
import dev.hermeskotlin.core.chat.ChatState
import dev.hermeskotlin.core.connection.ConnectionState
import dev.hermeskotlin.core.connection.GatewayConnection
import dev.hermeskotlin.core.rpc.GatewayEvent
import dev.hermeskotlin.core.rpc.JsonRpcClient
import dev.hermeskotlin.core.rpc.ServerRequest
import dev.hermeskotlin.desktop.web.*
import dev.hermeskotlin.designsystem.components.Button
import dev.hermeskotlin.designsystem.components.ButtonVariant
import dev.hermeskotlin.ui.chat.ChatBrowserPresentation
import dev.hermeskotlin.ui.chat.ChatTarget
import dev.hermeskotlin.ui.chat.SharedBrowserDockMinimum
import java.awt.event.KeyEvent as AwtKey
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

internal class ShareGrant(val origin: Any, val stored: String, val runtime: String?) {
    fun allows(socket: Any, id: String?) = socket === origin && id != null && (id == stored || id == runtime)
}
internal class ShareConsent {
    private val grant = AtomicReference<ShareGrant?>()
    fun current(): ShareGrant? = grant.get()
    fun start(socket: Any, stored: String?, runtime: String?): Boolean {
        val next = stored?.takeIf { it.isNotBlank() }?.let { ShareGrant(socket, it, runtime) }
        grant.set(next)
        return next != null
    }
    fun stop() { grant.set(null) }
    fun accepts(ticket: ShareGrant): Boolean = grant.get() === ticket
}

/** Window/controller ownership stays on Compose Main. Only consent tokens are read from the pipe dispatcher. */
internal class SharedBrowserBridge(private val connection: GatewayConnection) {
    private class Approval(val action: String, val target: JsonObject, val detail: String?) {
        val decision = CompletableDeferred<Boolean>()
        val valid = AtomicBoolean(true)
        fun cancel() { valid.set(false); decision.complete(false) }
    }
    private class Session(val owner: Any, val gateway: String, val scope: CoroutineScope) {
        var stored by mutableStateOf<String?>(null)
        var runtime: String? = null
        var shown = true
        var popped by mutableStateOf(false)
        var raise by mutableIntStateOf(0)
        var connected by mutableStateOf(false)
        var shareOn by mutableStateOf(false)
        var pipe by mutableStateOf<BrowserWorkerPipe?>(null)
        var approval by mutableStateOf<Approval?>(null)
        var remoteBusy by mutableStateOf(false)
        var image by mutableStateOf<BrowserPixels?>(null)
        var status by mutableStateOf("Starting isolated Chromium…")
        var url by mutableStateOf("")
        var run: Job? = null
        var inputJobs = 0
        val consent = ShareConsent()
        var active: RemoteRequest? = null
        fun revoke() { consent.stop(); shareOn = false; cancelAction() }
        fun cancelAction() { active?.allowed?.set(false); approval?.cancel(); approval = null }
    }
    private class RemoteRequest(val id: String) { val allowed = AtomicBoolean(true) }
    private var current by mutableStateOf<Session?>(null)
    private val enabled = Jcef.available && (java.lang.Boolean.getBoolean("kyllene.prototype") || java.lang.Boolean.getBoolean("kyllene.dockedBrowser.dev"))
    val presenter: (@Composable (ChatTarget, ChatState, Dp, Boolean) -> ChatBrowserPresentation?)? =
        if (enabled) { target, state, width, visible -> Present(target, state, width, visible) } else null

    @Composable private fun Present(target: ChatTarget, state: ChatState, width: Dp, visible: Boolean): ChatBrowserPresentation? {
        val stored = state.storedSessionId
        val gateway = target.gateway.gatewayUrl.value
        val owner = remember(gateway, target.profile, target.nonce, target.storedSessionId) { Any() }
        val scope = rememberCoroutineScope()
        val connected = connection.state.collectAsState().value as? ConnectionState.Connected
        val socket = connected?.takeIf { it.gateway.value == gateway }?.client
        DisposableEffect(owner) { onDispose { if (current?.owner === owner) stop() } }
        val browser = current?.takeIf { it.owner === owner }
        val wide = width >= SharedBrowserDockMinimum
        SideEffect {
            if (browser != null) {
                if ((browser.stored != stored || browser.runtime != state.runtimeSessionId) && browser.shareOn) browser.revoke()
                browser.stored = stored
                browser.runtime = state.runtimeSessionId
                browser.shown = visible
                browser.connected = socket != null
                if (!visible || socket == null || browser.consent.current()?.let { it.origin !== socket } == true) browser.revoke()
                if (!wide && !browser.popped && width > 0.dp) browser.popped = true
            }
        }
        if (browser?.popped == true) {
            Window(onCloseRequest = { if (current === browser) stop() }, title = "Kyllene Shared Browser",
                state = rememberWindowState(width = 880.dp, height = 710.dp)) {
                val awtWindow = window
                LaunchedEffect(awtWindow) { awtWindow.minimumSize = java.awt.Dimension(500, 420) }
                LaunchedEffect(browser.raise) {
                    if (browser.raise > 0) { awtWindow.toFront(); awtWindow.requestFocus() }
                }
                DisposableEffect(awtWindow, browser) {
                    val listener = object : java.awt.event.WindowAdapter() {
                        override fun windowIconified(event: java.awt.event.WindowEvent) { browser.revoke() }
                    }
                    awtWindow.addWindowListener(listener)
                    onDispose { awtWindow.removeWindowListener(listener) }
                }
                dev.hermeskotlin.ui.HeraldTheme { BrowserPanel(browser, wide) }
            }
        }
        return ChatBrowserPresentation(open = {
            if (browser == null) {
                stop()
                val fresh = Session(owner, gateway, scope).also {
                    it.stored = stored
                    it.runtime = state.runtimeSessionId; it.popped = !wide; it.connected = socket != null; it.shown = visible
                }
                current = fresh
                fresh.run = scope.launch { run(fresh) }
            } else browser.raise++
        }, panel = browser?.takeUnless { it.popped }?.let { { BrowserPanel(it, true) } })
    }

    fun stop() {
        val old = current ?: return
        old.revoke()
        current = null
        old.pipe?.close()
        old.run?.cancel()
    }
    fun revoke() { current?.revoke() }

    private suspend fun run(s: Session) {
        var transport: BrowserWorkerPipe? = null
        try {
            transport = BrowserWorkerPipe.open()
            if (current !== s) return
            s.pipe = transport
            s.status = "Not sharing"
            var cycle = 0
            var revision = -1L
            while (current === s) {
                val frame = transport.frame(s.image?.id ?: 0)
                if (frame != null) s.image = frame
                if (cycle++ % 8 == 0) {
                    val state = transport.call(command("state"))
                    s.url = state.word("url").orEmpty()
                    val now = (state["revision"] as? JsonPrimitive)?.longOrNull ?: 0
                    if (revision != now && revision >= 0 && s.approval != null) s.cancelAction()
                    revision = now
                }
                delay(if (frame == null) 55 else 38)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            if (current === s) { s.revoke(); s.pipe = null; s.status = "Chromium closed or could not start. Close this panel and open it again." }
        } finally { transport?.close() }
    }

    private fun user(s: Session, op: JsonObject, takesOver: Boolean = false) {
        val pipe = s.pipe ?: return
        if (takesOver) s.cancelAction()
        if (s.inputJobs >= 16) return
        s.inputJobs++
        s.scope.launch {
            try {
                val result = pipe.call(op)
                if (op.word("op") == "go") s.status = result.word("error").orEmpty()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { s.status = "The browser is not responding." }
            finally { s.inputJobs-- }
        }
    }

    suspend fun request(origin: JsonRpcClient, request: ServerRequest): JsonObject? = withContext(Dispatchers.Main.immediate) {
        val s = current ?: return@withContext null
        val transport = s.pipe ?: return@withContext null
        val ticket = s.consent.current() ?: return@withContext null
        val id = request.params.word("session_id")
        if (!ticket.allows(origin, id) || !valid(s, ticket)) return@withContext null
        if (s.remoteBusy) return@withContext answer(browserFailure("The shared browser is handling another request."))
        s.remoteBusy = true
        val remote = RemoteRequest(request.id)
        s.active = remote
        val permitted = { remote.allowed.get() && valid(s, ticket) }
        try {
            val params = request.params
            val kind = if (request.method == "preview.read") "read" else params.word("action")?.trim()?.lowercase()
            val payload = when (kind) {
                "read", "elements", "scroll" -> transport.call(command(kind) {
                    for (key in listOf("start", "count", "amount")) params.number(key)?.let { put(key, it) }
                    if (kind == "scroll") params.word("to")?.let { put("to", it) }
                }, permitted)
                "click", "type", "press" -> {
                    val query = command("target") { params.word("ref")?.let { put("ref", it.take(24)) }; params.word("selector")?.let { put("selector", it.take(240)) } }
                    val target = transport.call(query, permitted)
                    if (!permitted()) return@withContext null
                    if (target.number("x") == null) return@withContext answer(target)
                    val detail = when(kind) { "type" -> params.word("text")?.take(2048); "press" -> params.word("key")?.take(30); else -> null }
                    if (kind != "click" && detail.isNullOrEmpty()) return@withContext answer(browserFailure("No text or key was supplied."))
                    val approval = Approval(kind, target, detail)
                    s.approval = approval
                    try {
                        val yes = withTimeoutOrNull(20_000) { approval.decision.await() } == true
                        if (!yes || !approval.valid.get()) browserFailure("The user did not approve that action.")
                        else transport.call(command("approved") {
                            put("action", kind); put("target", target)
                            query.word("ref")?.let { put("ref", it) }; query.word("selector")?.let { put("selector", it) }
                            if (kind == "type" && detail != null) put("text", detail)
                            if (kind == "press" && detail != null) put("key", detail)
                        }) { approval.valid.get() && permitted() }
                    } finally { if (s.approval === approval) s.approval = null; approval.cancel() }
                }
                else -> browserFailure("That action is not available in the docked browser prototype.")
            }
            if (permitted()) answer(payload) else null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (permitted()) answer(browserFailure("The shared browser didn't respond.")) else null }
        finally { s.remoteBusy = false; if (s.active === remote) s.active = null }
    }

    private fun valid(s: Session, ticket: ShareGrant): Boolean = s.consent.accepts(ticket) &&
        (connection.state.value as? ConnectionState.Connected)?.client === ticket.origin

    fun event(origin: JsonRpcClient, event: GatewayEvent) {
        val s = current ?: return
        val transport = s.pipe ?: return
        val ticket = s.consent.current() ?: return
        if (!valid(s, ticket) || ticket.origin !== origin) return
        val payload = event.payload as? JsonObject ?: JsonObject(emptyMap())
        if (event.type == "request.cancel") {
            if (s.active?.id == payload.word("id")) s.cancelAction()
            return
        }
        if (!ticket.allows(origin, event.sessionId)) return
        if (event.type !in setOf("preview.open","preview.close")) return
        val url = payload.word("url")
        if (event.type == "preview.open" && (url == null || browserAddress(url) == null)) return
        if (event.type == "preview.close" && !url.isNullOrEmpty() && url.trimEnd('/') != s.url.trimEnd('/')) return
        s.cancelAction()
        s.scope.launch {
            try {
                val reply = transport.call(if (event.type == "preview.open") command("go") { put("url", url!!) } else command("clear")) { valid(s,ticket) }
                s.status = reply.word("error").orEmpty()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { s.status = "Hermes could not change the browser page." }
        }
    }

    @Composable private fun BrowserPanel(s: Session, canDock: Boolean) {
        val pipe = s.pipe
        var entry by remember(s, s.url) { mutableStateOf(s.url) }
        fun go() = user(s, command("go") { put("url",entry) }, takesOver = true)
        Column(Modifier.fillMaxSize().background(Color(0xfff2f4f7))) {
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(text = if (s.shareOn) "Stop sharing" else "Share with Hermes", enabled = s.shareOn || (s.stored != null && s.connected && pipe != null && s.shown),
                    onClick = {
                        if (s.shareOn) s.revoke()
                        else (connection.state.value as? ConnectionState.Connected)?.takeIf { it.gateway.value == s.gateway && s.shown }?.let {
                            s.shareOn = s.consent.start(it.client, s.stored, s.runtime)
                        }
                    })
                Button(text = if (s.popped) "Dock" else "Pop out", enabled = !s.popped || canDock,
                    variant = ButtonVariant.Secondary, onClick = { s.popped = !s.popped })
                Button(text = "Close", variant = ButtonVariant.Secondary, onClick = ::stop)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicTextField(entry, onValueChange = { entry = it.take(2048) }, singleLine = true,
                    textStyle = TextStyle(color = Color(0xff1b2430)), modifier = Modifier.weight(1f).background(Color.White).padding(9.dp)
                        .onPreviewKeyEvent { event -> (event.type == KeyEventType.KeyDown && event.key == Key.Enter).also { if (it) go() } },
                    decorationBox = { inner -> Box { if (entry.isEmpty()) Text("https://example.com", color = Color(0xff657282)); inner() } })
                Button(text = "Go", enabled = pipe != null, onClick = ::go)
            }
            val status = when {
                s.approval != null -> "Hermes is waiting for your approval."
                s.remoteBusy -> "Hermes is using this page."
                s.status != "Not sharing" && s.status.isNotBlank() -> s.status
                s.stored == null -> "Send a message in this chat to enable sharing."
                s.shareOn -> "Shared with this chat"
                else -> "Not sharing"
            }
            Text(status, color = Color(0xff263645), modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
            s.approval?.let { pending ->
                Column(Modifier.fillMaxWidth().background(Color(0xffffe8b3)).padding(8.dp)) {
                    val site = browserAddress(pending.target.word("url").orEmpty())?.host.orEmpty()
                    val label = pending.target.word("label").orEmpty().take(100)
                    Text("${pending.action.replaceFirstChar { it.uppercase() }} on $site · $label", color = Color(0xff2b241a))
                    pending.detail?.let { Text(it.take(120), color = Color(0xff2b241a)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(text = "Deny", variant = ButtonVariant.Secondary, onClick = { pending.cancel() })
                        Button(text = "Allow once", enabled = !pending.decision.isCompleted, onClick = { pending.decision.complete(true) })
                    }
                }
            }
            val focus = remember { FocusRequester() }
            var viewSize by remember { mutableStateOf(IntSize.Zero) }
            LaunchedEffect(pipe, viewSize) {
                if (pipe != null && viewSize.width > 0 && viewSize.height > 0) user(s, command("resize") {
                    put("w", viewSize.width.coerceAtMost(BROWSER_MAX_EDGE)); put("h", viewSize.height.coerceAtMost(BROWSER_MAX_EDGE))
                })
            }
            val frame by rememberUpdatedState(s.image)
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.White)
                .onSizeChanged { viewSize = it }
                .focusRequester(focus).focusable()
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown || pipe == null) return@onKeyEvent false
                    val awt = event.awtEventOrNull ?: return@onKeyEvent false
                    if (awt.isControlDown || awt.isAltDown || awt.isMetaDown) return@onKeyEvent false
                    val key = manualKeys[awt.keyCode]
                    if (key != null) { user(s, command("userKey") { put("key", key) }, true); true }
                    else if (!awt.keyChar.isISOControl() && awt.keyChar != AwtKey.CHAR_UNDEFINED) {
                        user(s, command("userText") { put("text", awt.keyChar.toString()) }, true); true
                    } else false
                }
                .pointerInput(s, pipe) {
                    detectTapGestures { point ->
                        focus.requestFocus()
                        val page = frame ?: return@detectTapGestures
                        user(s, command("pointer") { put("x", (point.x * page.width / size.width).roundToInt()); put("y", (point.y * page.height / size.height).roundToInt()) }, true)
                    }
                }
                .pointerInput(s, pipe) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Scroll) continue
                            val first = event.changes.firstOrNull() ?: continue
                            user(s, command("scroll") { put("amount", (first.scrollDelta.y * 58).roundToInt()) }, true)
                            event.changes.forEach { it.consume() }
                        }
                    }
                }) { frame?.let { Image(it.image, contentDescription = "Browser page", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) } }
        }
    }
}

private inline fun command(op: String, rest: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("op", op); rest() }
private fun answer(result: JsonObject) = buildJsonObject { put("value", result.toString()) }
private val manualKeys = mapOf(AwtKey.VK_ENTER to "Enter", AwtKey.VK_TAB to "Tab", AwtKey.VK_BACK_SPACE to "Backspace",
    AwtKey.VK_DELETE to "Delete", AwtKey.VK_ESCAPE to "Escape", AwtKey.VK_LEFT to "ArrowLeft", AwtKey.VK_RIGHT to "ArrowRight",
    AwtKey.VK_UP to "ArrowUp", AwtKey.VK_DOWN to "ArrowDown", AwtKey.VK_HOME to "Home", AwtKey.VK_END to "End")

@Composable internal fun SharedBrowserWindowVisibility(window: java.awt.Window, browser: SharedBrowserBridge) {
    DisposableEffect(window, browser) {
        val adapter = object : java.awt.event.WindowAdapter() {
            override fun windowIconified(e: java.awt.event.WindowEvent) { browser.revoke() }
        }
        val hidden = object : java.awt.event.ComponentAdapter() {
            override fun componentHidden(e: java.awt.event.ComponentEvent) { browser.revoke() }
        }
        window.addWindowListener(adapter); window.addComponentListener(hidden)
        onDispose { window.removeWindowListener(adapter); window.removeComponentListener(hidden) }
    }
}

@Composable internal fun SharedBrowserLifecycle(browser: SharedBrowserBridge, connection: GatewayConnection) {
    DisposableEffect(browser, connection) {
        connection.browserRequests.value = browser::request
        onDispose { connection.browserRequests.value = null; browser.stop() }
    }
    LaunchedEffect(browser, connection) {
        connection.state.collectLatest { state ->
            try { if (state is ConnectionState.Connected) state.client.events.collect { browser.event(state.client, it) } }
            finally { browser.revoke() }
        }
    }
}
