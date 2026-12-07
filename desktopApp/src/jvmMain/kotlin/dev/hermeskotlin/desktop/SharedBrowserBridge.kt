package dev.hermeskotlin.desktop

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.hermeskotlin.core.chat.ChatState
import dev.hermeskotlin.core.connection.ConnectionState
import dev.hermeskotlin.core.connection.GatewayConnection
import dev.hermeskotlin.core.rpc.GatewayEvent
import dev.hermeskotlin.core.network.HermesJson
import dev.hermeskotlin.core.rpc.JsonRpcClient
import dev.hermeskotlin.core.rpc.ServerRequest
import dev.hermeskotlin.designsystem.components.Button
import com.composeunstyled.Text
import dev.hermeskotlin.ui.chat.ChatTarget
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.*

/** All ownership decisions are made on the Compose dispatcher. No gateway URL or token goes to Electron. */
internal class SharedBrowserBridge(private val connection: GatewayConnection) {
    private class Share(val owner: Any, val socket: JsonRpcClient, val stored: String, var runtime: String?) {
        var child: Child? = null
        fun matches(id: String?) = id != null && (id == stored || id == runtime)
    }

    private var share by mutableStateOf<Share?>(null)
    private var ready by mutableStateOf(false)
    private var problem by mutableStateOf<String?>(null)
    private var nextId = 0L
    private val windows = System.getProperty("os.name").startsWith("Windows")
    private val executable = (System.getProperty("kyllene.browser.dir")
        ?: System.getProperty("compose.application.resources.dir")?.let { Path.of(it, "shared-browser").toString() })
        ?.let { Path.of(it, if (windows) "electron.exe" else "electron") }
    val header: (@Composable (ChatTarget, ChatState) -> Unit)? = if (windows || System.getProperty("kyllene.browser.dir") != null) {
        { target, state -> Controls(target, state) }
    } else null

    @Composable
    private fun Controls(target: ChatTarget, state: ChatState) {
        val stored = state.storedSessionId ?: return
        val gateway = target.gateway.gatewayUrl.value
        val owner = remember(gateway, target.profile, stored) { Any() }
        val scope = rememberCoroutineScope()
        DisposableEffect(owner) { onDispose { if (share?.owner === owner) stop() } }
        SideEffect { share?.takeIf { it.owner === owner }?.runtime = state.runtimeSessionId }
        val own = share?.owner === owner
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Button(text = if (!own) "Shared Browser" else if (ready) "Stop sharing" else "Cancel browser launch", onClick = {
                if (own) stop() else {
                    val socket = (connection.state.value as? ConnectionState.Connected)
                        ?.takeIf { it.gateway.value == gateway }?.client ?: return@Button
                    stop()
                    problem = null
                    val current = Share(owner, socket, stored, state.runtimeSessionId)
                    share = current
                    scope.launch { launchBrowser(current) }
                }
            })
            problem?.let { Text(it, Modifier.padding(start = 8.dp)) }
        }
    }

    private suspend fun launchBrowser(current: Share) = coroutineScope {
        var child: Child? = null
        try {
            withContext(Dispatchers.IO) {
                val exe = executable?.takeIf(Files::isRegularFile) ?: error("Missing browser runtime")
                // GUI-subsystem Electron on Windows does not reliably inherit stdin. Use a private,
                // short-lived loopback listener, authenticating the child before exchanging any data.
                ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
                    listener.soTimeout = 10_000
                    val token = UUID.randomUUID().toString()
                    val process = ProcessBuilder(exe.toAbsolutePath().toString()).apply {
                        environment()["KYLLENE_BROWSER_PORT"] = listener.localPort.toString()
                        environment()["KYLLENE_BROWSER_TOKEN"] = token
                        redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        redirectError(ProcessBuilder.Redirect.DISCARD)
                    }.start()
                    try {
                        val socket = listener.accept()
                        try {
                            socket.soTimeout = 10_000
                            val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                            val hello = buildString {
                                for (i in 0 until 256) {
                                    val c = reader.read()
                                    if (c == '\n'.code) return@buildString
                                    check(c != -1) { "Browser disconnected" }
                                    append(c.toChar())
                                }
                                error("Oversized browser handshake")
                            }
                            val handshake = HermesJson.parseToJsonElement(hello).jsonObject
                            check((handshake["token"] as? JsonPrimitive)?.content == token && handshake["ready"] == JsonPrimitive(true))
                            socket.soTimeout = 0
                            child = Child(process, socket, reader)
                        } catch (e: Exception) {
                            socket.close()
                            throw e
                        }
                    } catch (e: Exception) {
                        process.destroyForcibly()
                        throw e
                    }
                }
            }
            val running = checkNotNull(child)
            if (share !== current) return@coroutineScope
            current.child = running
            val writer = launch(Dispatchers.IO) {
                try {
                    running.socket.getOutputStream().bufferedWriter(Charsets.UTF_8).use { out ->
                        for (line in running.outbound) { out.write(line); out.newLine(); out.flush() }
                    }
                } catch (_: java.io.IOException) { running.stop() }
            }
            val reader = launch(Dispatchers.IO) {
                try {
                    running.reader.useLines { lines ->
                        lines.forEach { line ->
                            val obj = runCatching { HermesJson.parseToJsonElement(line).jsonObject }.getOrNull()
                            if (obj != null) withContext(Dispatchers.Main.immediate) { running.receive(obj) }
                        }
                    }
                } catch (_: java.io.IOException) {
                    // Normal when sharing is stopped or the browser exits.
                } finally {
                    withContext(NonCancellable + Dispatchers.Main.immediate) { running.closed() }
                }
            }
            if (share === current && running.process.isAlive) ready = true
            reader.join()
            running.outbound.close()
            writer.join()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (share === current) problem = "Could not start Shared Browser. Use the prototype installer."
        } finally {
            if (share === current) stop()
            child?.stop()
        }
    }

    fun stop() {
        val previous = share
        share = null
        ready = false
        previous?.child?.stop()
    }

    suspend fun request(origin: JsonRpcClient, request: ServerRequest): JsonObject? = withContext(Dispatchers.Main.immediate) {
        val current = share ?: return@withContext null
        val child = current.child ?: return@withContext null
        if (!ready || origin !== current.socket || !current.matches((request.params["session_id"] as? JsonPrimitive)?.contentOrNull) || !isCurrent(current)) return@withContext null
        val action = (request.params["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
        if (request.method == "preview.act" && action !in ALLOWED_ACTIONS) {
            return@withContext buildJsonObject { put("value", """{"success":false,"error":"Action not available in the Shared Browser prototype."}""") }
        }
        if (child.pending.size >= 8) return@withContext null
        val id = (++nextId).toString()
        val response = CompletableDeferred<JsonObject?>()
        child.pending[id] = response
        try {
            if (!child.send(buildJsonObject {
                put("id", id); put("method", request.method); put("gatewayId", request.id)
                put("params", JsonObject(request.params - "session_id"))
            })) return@withContext null
            val result = withTimeoutOrNull(40_000) { response.await() }
            result?.takeIf { isCurrent(current) }
        } finally {
            child.pending.remove(id)
            if (!response.isCompleted) child.cancel(request.id)
        }
    }

    private fun isCurrent(current: Share) = share === current &&
        (connection.state.value as? ConnectionState.Connected)?.client === current.socket

    fun event(origin: JsonRpcClient, event: GatewayEvent) {
        val current = share ?: return
        val child = current.child ?: return
        if (!ready || current.socket !== origin || !isCurrent(current)) return
        val payload = event.payload as? JsonObject ?: JsonObject(emptyMap())
        if (event.type == "request.cancel") {
            (payload["id"] as? JsonPrimitive)?.contentOrNull?.let(child::cancel)
        } else if (current.matches(event.sessionId) && event.type in setOf("preview.open", "preview.close")) {
            child.send(buildJsonObject { put("event", event.type); put("payload", payload) })
        }
    }

    private class Child(val process: Process, val socket: Socket, val reader: java.io.BufferedReader) {
        val outbound = Channel<String>(32)
        val pending = mutableMapOf<String, CompletableDeferred<JsonObject?>>()
        fun send(value: JsonObject) = outbound.trySend(value.toString()).isSuccess
        fun cancel(id: String) { send(buildJsonObject { put("event", "request.cancel"); put("payload", buildJsonObject { put("id", id) }) }) }
        fun receive(obj: JsonObject) {
            (obj["id"] as? JsonPrimitive)?.contentOrNull?.let { id -> pending[id]?.complete(obj["result"] as? JsonObject) }
        }
        fun closed() {
            outbound.close()
            pending.values.forEach { it.complete(null) }
        }
        // Closing the socket revokes the bridge and tells the sidecar to quit. Kill a hung process as a fallback.
        fun stop() {
            outbound.cancel()
            runCatching { socket.close() }
            process.onExit().completeOnTimeout(process, 2, java.util.concurrent.TimeUnit.SECONDS)
                .thenAccept { if (it.isAlive) it.destroyForcibly() }
        }
    }

    private companion object {
        val ALLOWED_ACTIONS = setOf("elements", "click", "hover", "type", "press", "scroll", "back", "forward", "reload")
    }
}

@Composable
internal fun SharedBrowserLifecycle(browser: SharedBrowserBridge, connection: GatewayConnection) {
    DisposableEffect(browser, connection) {
        connection.browserRequests.value = browser::request
        onDispose { connection.browserRequests.value = null; browser.stop() }
    }
    LaunchedEffect(browser, connection) {
        connection.state.collectLatest { state ->
            try {
                if (state is ConnectionState.Connected) state.client.events.collect { browser.event(state.client, it) }
            } finally { browser.stop() }
        }
    }
}
