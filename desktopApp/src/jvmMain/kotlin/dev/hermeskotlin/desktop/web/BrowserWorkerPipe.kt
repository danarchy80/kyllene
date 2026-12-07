package dev.hermeskotlin.desktop.web

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.net.URLClassLoader
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/** Java's launcher expands backslashes inside quoted @argfile tokens, including Windows paths. */
internal fun browserJavaArgument(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

internal data class BrowserPixels(val id: Int, val width: Int, val height: Int, val image: ImageBitmap)
internal class BrowserWorkerPipe private constructor(private val process: Process) : AutoCloseable {
    private val input = DataInputStream(process.inputStream.buffered(64 * 1024))
    private val output = DataOutputStream(process.outputStream.buffered())
    private val mutex = Mutex()
    private suspend fun <T> exchange(timeout: Long = 8, block: () -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            val timer = deadlines.schedule({ process.destroyForcibly() }, timeout, TimeUnit.SECONDS)
            try { block() } finally { timer.cancel(false) }
        }
    }
    suspend fun call(command: JsonObject, stillAllowed: () -> Boolean = { true }): JsonObject = mutex.withLock {
        if (!stillAllowed()) return@withLock browserFailure("Sharing stopped before the request ran.")
        withContext(Dispatchers.IO) {
            if (!stillAllowed()) return@withContext browserFailure("Sharing stopped before the request ran.")
            val timer = deadlines.schedule({ process.destroyForcibly() }, 8, TimeUnit.SECONDS)
            try { output.browserJson(command); output.flush(); input.browserJson() } finally { timer.cancel(false) }
        }
    }
    suspend fun frame(last: Int): BrowserPixels? = exchange {
        output.browserJson(buildJsonObject { put("op", "frame"); put("since", last) }); output.flush()
        val id = input.readInt()
        if (id == 0) return@exchange null
        val w = input.readInt(); val h = input.readInt()
        require(w in 1..BROWSER_MAX_EDGE && h in 1..BROWSER_MAX_EDGE)
        val bytes = ByteArray(w * h * 4).also(input::readFully)
        val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val bitmap = Bitmap().apply { require(installPixels(info, bytes, w * 4)); setImmutable() }
        BrowserPixels(id, w, h, bitmap.asComposeImageBitmap())
    }
    override fun close() {
        process.destroy()
        process.onExit().completeOnTimeout(process, 2, TimeUnit.SECONDS).thenAccept { if (it.isAlive) it.destroyForcibly() }
    }
    companion object {
        private val deadlines = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "browser-pipe-deadline").apply { isDaemon = true } }
        suspend fun open(fixture: String? = null): BrowserWorkerPipe {
            var pipe: BrowserWorkerPipe? = null
            try {
                withContext(Dispatchers.IO) {
                    val windows = System.getProperty("os.name").startsWith("Windows")
                    val java = File(System.getProperty("java.home"), "bin/${if (windows) "java.exe" else "java"}")
                    val profile = Files.createTempDirectory("kyllene-shared-chromium-").toFile()
                    val process = try {
                        val paths = System.getProperty("java.class.path").split(File.pathSeparator).toMutableSet()
                        generateSequence(DockedBrowserWorker::class.java.classLoader) { it.parent }.forEach { loader ->
                            (loader as? URLClassLoader)?.urLs?.filter { it.protocol == "file" }?.forEach { paths.add(File(it.toURI()).path) }
                        }
                        // Passing the entire Gradle/installed class path to CreateProcess can exceed Windows' limit.
                        val args = listOf("-Xmx192m", "--add-modules=jcef", "--enable-native-access=jcef", "-cp",
                            paths.joinToString(File.pathSeparator), DockedBrowserWorker::class.java.name, profile.absolutePath) + listOfNotNull(fixture)
                        val launch = profile.resolve("java-arguments.txt")
                        launch.writeText(args.joinToString("\n", postfix = "\n", transform = ::browserJavaArgument), Charsets.UTF_8)
                        ProcessBuilder(java.absolutePath, "@${launch.absolutePath}").apply {
                            val allowed = setOf("SYSTEMROOT", "WINDIR", "PATH", "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL", "DISPLAY", "XAUTHORITY", "XDG_RUNTIME_DIR", "HOME")
                            environment().keys.removeIf { it.uppercase() !in allowed }
                            redirectError(if (fixture == null) ProcessBuilder.Redirect.DISCARD else ProcessBuilder.Redirect.INHERIT)
                        }.start()
                    } catch (e: Exception) { profile.deleteRecursively(); throw e }
                    process.onExit().thenRun { runCatching { profile.deleteRecursively() } }
                    pipe = BrowserWorkerPipe(process)
                }
                val result = checkNotNull(pipe)
                result.exchange(26) { require(result.input.readInt() == BROWSER_MAGIC) }
                return result
            } catch (e: Exception) { pipe?.close(); throw e }
        }
    }
}
