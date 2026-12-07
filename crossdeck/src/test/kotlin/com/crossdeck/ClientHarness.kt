package com.crossdeck

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/**
 * End-to-end harness for JVM unit tests that need a real
 * [Crossdeck.start]: a minimal [Application] (the android.jar stubs
 * return default values) plus a local HTTP server standing in for the
 * Crossdeck API, so tests assert on what actually goes over the wire.
 */
internal class TestApplication(private val dir: File) : Application() {
    override fun getApplicationContext(): Context = this
    override fun getPackageName(): String = "com.example.crossdecktest"
    override fun getFilesDir(): File = dir
    override fun getSystemService(name: String): Any? = null
    override fun getPackageManager(): PackageManager? = null
}

internal class RecordedRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
) {
    fun header(name: String): String? = headers[name.lowercase()]
    fun json(): JSONObject = JSONObject(body)
}

/**
 * Minimal HTTP/1.1 server on a plain [ServerSocket] (the JDK's
 * com.sun.net.httpserver isn't on the Android unit-test compile
 * classpath). One request per connection, `Connection: close`.
 */
internal class FakeBackend : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val recorded = mutableListOf<RecordedRequest>()

    /** Response for POST /purchases/sync — overridable per test. */
    @Volatile
    var purchaseResponse: Pair<Int, String> =
        200 to """{"crossdeckCustomerId":"cdcust_test","env":"sandbox","entitlements":[]}"""

    private val acceptor = Thread({
        while (!socket.isClosed) {
            val conn = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            try {
                conn.use { handle(it) }
            } catch (_: Exception) {
                // A test client hanging up mid-request is not our problem.
            }
        }
    }, "fake-crossdeck-backend").apply {
        isDaemon = true
        start()
    }

    private fun handle(conn: Socket) {
        val input = BufferedInputStream(conn.getInputStream())
        val requestLine = readLine(input) ?: return
        val (method, target) = requestLine.split(" ").let { it[0] to it[1] }
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(bodyBytes, read, length - read)
            if (n < 0) break
            read += n
        }
        val path = target.substringBefore('?').removePrefix("/v1")
        synchronized(recorded) {
            recorded.add(RecordedRequest(method, path, headers, String(bodyBytes, Charsets.UTF_8)))
        }
        val (status, response) = when (path) {
            "/purchases/sync" -> purchaseResponse
            "/sdk/heartbeat" ->
                200 to """{"ok":true,"projectId":"p","appId":"a","env":"sandbox","serverTime":0}"""
            "/identity/alias" -> 200 to """{"crossdeckCustomerId":"cdcust_test"}"""
            else -> 200 to """{"ok":true}"""
        }
        val bytes = response.toByteArray(Charsets.UTF_8)
        val out = conn.getOutputStream()
        out.write(
            ("HTTP/1.1 $status X\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
        )
        out.write(bytes)
        out.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    val baseUrl: String get() = "http://127.0.0.1:${socket.localPort}/v1"

    fun requests(path: String? = null): List<RecordedRequest> = synchronized(recorded) {
        recorded.filter { path == null || it.path == path }.toList()
    }

    /** Every event (as JSON) delivered to POST /events so far. */
    fun events(): List<JSONObject> = requests("/events").flatMap { req ->
        val arr = req.json().getJSONArray("events")
        (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun eventsNamed(name: String): List<JSONObject> = events().filter { it.getString("name") == name }

    override fun close() {
        socket.close()
        acceptor.join(1_000)
    }
}

internal class RecordingLogger {
    private val signals = mutableListOf<Pair<DebugSignal, Map<String, String>>>()
    val logger: DebugLogger = { s, p -> synchronized(signals) { signals.add(s to p) } }
    fun all(): List<Pair<DebugSignal, Map<String, String>>> = synchronized(signals) { signals.toList() }
    fun has(signal: DebugSignal, predicate: (Map<String, String>) -> Boolean = { true }): Boolean =
        all().any { it.first == signal && predicate(it.second) }
}

internal fun newTempDir(): File = Files.createTempDirectory("crossdeck-test").toFile()

internal fun testOptions(
    backend: FakeBackend,
    logger: DebugLogger = NoopDebugLogger,
    autoTrack: AutoTrackConfig = AutoTrackConfig.OFF,
    respectDnt: Boolean = false,
    captureUncaughtExceptions: Boolean = false,
    enableCrashOnRelaunch: Boolean = true,
    beforeSendError: BeforeSendErrorHandler? = null,
): CrossdeckOptions = CrossdeckOptions(
    appId = "app_android_test",
    publicKey = "cd_pub_test_abc123",
    environment = Environment.SANDBOX,
    baseUrl = backend.baseUrl,
    storage = MemoryStorage(),
    debugLogger = logger,
    autoTrack = autoTrack,
    respectDnt = respectDnt,
    captureUncaughtExceptions = captureUncaughtExceptions,
    enableCrashOnRelaunch = enableCrashOnRelaunch,
    beforeSendError = beforeSendError,
    // Reachability needs a ConnectivityManager the JVM can't provide.
    enableReachabilityFlush = false,
)

/** Flush repeatedly until [condition] holds or the timeout passes. */
internal fun Crossdeck.flushUntil(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        runBlocking { flush() }
        if (condition()) return true
        Thread.sleep(25)
    }
    return condition()
}

/** Give background work a chance to run, then flush once more. */
internal fun Crossdeck.settle(ms: Long = 300) {
    Thread.sleep(ms)
    runBlocking { flush() }
}
