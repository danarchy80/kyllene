package dev.hermeskotlin.desktop

import com.sun.net.httpserver.HttpServer
import dev.hermeskotlin.desktop.web.BrowserWorkerPipe
import dev.hermeskotlin.desktop.web.browserAddress
import dev.hermeskotlin.desktop.web.browserJavaArgument
import dev.hermeskotlin.desktop.web.number
import dev.hermeskotlin.desktop.web.word
import java.net.InetSocketAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import kotlin.test.*

class DockedBrowserTest {
    @Test fun draftCannotShareUntilItHasAStoredChatId() {
        val consent = ShareConsent()
        val socket = Any()
        assertFalse(consent.start(socket, null, "runtime"))
        assertNull(consent.current())
        assertTrue(consent.start(socket, "stored", "runtime"))
        assertTrue(assertNotNull(consent.current()).allows(socket, "stored"))
    }

    @Test fun grantMatchesOnlyTheSocketAndExactChat() {
        val owner = Any()
        val grant = ShareGrant(owner, "stored-id", "runtime-id")
        assertTrue(grant.allows(owner, "stored-id"))
        assertTrue(grant.allows(owner, "runtime-id"))
        assertFalse(grant.allows(Any(), "runtime-id"))
        assertFalse(grant.allows(owner, "other-id"))
        assertFalse(grant.allows(owner, null))
    }

    @Test fun escapesWindowsClasspathForJavaArgumentFiles() {
        val path = """C:\Program Files\Kyllene\app.jar;D:\App\other.jar"""
        assertEquals("\"C:\\\\Program Files\\\\Kyllene\\\\app.jar;D:\\\\App\\\\other.jar\"", browserJavaArgument(path))
    }

    @Test fun preventsLocalAndNonHttpAddresses() {
        assertEquals("https://example.com", browserAddress("example.com").toString())
        for (url in listOf("file:///test", "javascript:alert(1)", "http://127.0.0.1", "http://127.1", "http://[::1]/",
            "http://localhost", "http://site.local", "https://foo.ts.net", "https://user:secret@example.com")) assertNull(browserAddress(url), url)
    }

    @Test fun isolatedProcessKeepsTabAcrossResizeAndEnforcesTheHostGate() {
        assumeTrue(java.lang.Boolean.getBoolean("kyllene.browser.smoke"))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val releaseResponse = java.util.concurrent.CountDownLatch(1)
        server.createContext("/") { exchange ->
            releaseResponse.await(15, java.util.concurrent.TimeUnit.SECONDS)
            val body = """<!doctype html><title>Browser fixture</title><button id="counter" onclick="document.querySelector('p').textContent='Tap '+(++window.n)">Count</button><p>Tap 0</p><script>window.n=0</script>""".encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/"
        try {
            runBlocking {
                withTimeout(45_000) {
                    BrowserWorkerPipe.open(fixture = url).use { pipe ->
                        assertEquals("No page is open in the shared browser.", pipe.call(cmd("read")).word("error"))
                        assertEquals(JsonPrimitive(true), pipe.call(cmd("go") { put("url", url) })["success"])
                        assertEquals("Page is loading; retry shortly.", pipe.call(cmd("read")).word("error"))
                        releaseResponse.countDown()
                        await { pipe.call(cmd("read")).word("text")?.contains("Tap 0") == true }
                        var frame = 0
                        for ((w,h) in listOf(460 to 610, 780 to 540)) {
                            assertEquals(JsonPrimitive(true), pipe.call(cmd("resize") { put("w", w); put("h", h) })["success"])
                            await {
                                val image = pipe.frame(frame) ?: return@await false
                                println("Browser raster ${image.width}x${image.height}; want ${w}x${h}")
                                frame = image.id
                                image.width == w && image.height == h
                            }
                            assertContains(pipe.call(cmd("read")).word("text").orEmpty(), "Tap 0")
                        }
                        val target = pipe.call(cmd("target") { put("selector", "#counter") })
                        assertNotNull(target.number("x"))
                        val control = cmd("approved") { put("selector", "#counter"); put("action", "click"); put("target", target) }
                        val consent = ShareConsent()
                        val socket = Any()
                        consent.start(socket, "fixture", null)
                        val old = assertNotNull(consent.current())
                        consent.stop()
                        assertEquals(JsonPrimitive(false), pipe.call(control) { consent.accepts(old) }["success"])
                        assertContains(pipe.call(cmd("read")).word("text").orEmpty(), "Tap 0")
                        consent.start(socket, "fixture", null)
                        val fresh = assertNotNull(consent.current())
                        assertFalse(consent.accepts(old))
                        assertEquals(JsonPrimitive(true), pipe.call(control) { consent.accepts(fresh) }["success"])
                        await { pipe.call(cmd("read")).word("text")?.contains("Tap 1") == true }
                        assertEquals("Browser fixture", pipe.call(cmd("read")).word("title"))
                        assertEquals(JsonPrimitive(false), pipe.call(cmd("go") { put("url", "http://127.0.0.1:10/") })["success"])
                        pipe.call(cmd("clear"))
                        assertEquals("No page is open in the shared browser.", pipe.call(cmd("read")).word("error"))
                    }
                }
            }
        } finally { releaseResponse.countDown(); server.stop(0) }
    }

    private suspend fun await(test: suspend () -> Boolean) = withTimeout(12_000) { while (!test()) delay(65) }
    private inline fun cmd(op: String, rest: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("op", op); rest() }
}
