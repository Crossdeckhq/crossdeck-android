package com.crossdeck

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Behaviour that depends on the order `Crossdeck.start` wires its
 * modules: crash-on-relaunch persistence, the beforeSendError hook and
 * the respectDnt opt-out. Runs a real client against a local HTTP
 * server and asserts on the wire.
 */
class StartPipelineTest {

    private val backends = mutableListOf<FakeBackend>()
    private val clients = mutableListOf<Crossdeck>()

    @Before
    fun resetProcessState() {
        AutoTracker.shared.resetForTesting()
        ErrorCapture.shared.resetForTesting()
    }

    @After
    fun tearDown() {
        clients.forEach { runCatching { it.stop() } }
        backends.forEach { it.close() }
        AutoTracker.shared.resetForTesting()
        ErrorCapture.shared.resetForTesting()
    }

    private fun backend(): FakeBackend = FakeBackend().also { backends.add(it) }

    private fun start(dir: File, options: CrossdeckOptions): Crossdeck =
        Crossdeck.start(TestApplication(dir), options).also { clients.add(it) }

    // ---- 1. Crash-on-relaunch ----------------------------------------

    @Test
    fun `fatal crash is written to disk and reported on the next launch`() {
        val dir = newTempDir()
        val crashFile = File(dir, "crossdeck-fatal.json")
        val original = Thread.getDefaultUncaughtExceptionHandler()
        // Benign prior handler so the SDK's chained forward is harmless.
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        try {
            val first = start(dir, testOptions(backend(), captureUncaughtExceptions = true))
            val sdkHandler = Thread.getDefaultUncaughtExceptionHandler()!!

            sdkHandler.uncaughtException(Thread.currentThread(), IllegalStateException("boom on launch"))

            assertTrue("fatal must be persisted by the uncaught handler", crashFile.exists())
            assertTrue(crashFile.readText().contains("boom on launch"))
            first.stop()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }

        // Next launch: the persisted fatal ships as $error.recovered.
        val relaunchBackend = backend()
        val second = start(dir, testOptions(relaunchBackend))
        assertTrue(second.flushUntil { relaunchBackend.eventsNamed("\$error.recovered").isNotEmpty() })
        val props = relaunchBackend.eventsNamed("\$error.recovered").single().getJSONObject("properties")
        assertEquals(true, props.getBoolean("recovered"))
        assertEquals("boom on launch", props.getString("message"))
        assertEquals(IllegalStateException::class.java.name, props.getString("type"))
        assertFalse("file is consumed exactly once", crashFile.exists())
    }

    @Test
    fun `no crash file is written when crash-on-relaunch is off`() {
        val dir = newTempDir()
        val original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        try {
            start(dir, testOptions(backend(), captureUncaughtExceptions = true, enableCrashOnRelaunch = false))
            Thread.getDefaultUncaughtExceptionHandler()!!
                .uncaughtException(Thread.currentThread(), IllegalStateException("x"))
            assertFalse(File(dir, "crossdeck-fatal.json").exists())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    // ---- 2. beforeSendError ------------------------------------------

    @Test
    fun `beforeSendError return value is what ships`() {
        val server = backend()
        val cd = start(
            newTempDir(),
            testOptions(server, beforeSendError = { e ->
                e.copy(message = "rewritten by hook", fingerprint = "fp_custom")
            }),
        )

        cd.captureError(IllegalArgumentException("original message"))

        assertTrue(cd.flushUntil { server.eventsNamed("\$error").isNotEmpty() })
        val props = server.eventsNamed("\$error").single().getJSONObject("properties")
        assertEquals("rewritten by hook", props.getString("error.message"))
        assertEquals("fp_custom", props.getString("error.fingerprint"))
    }

    @Test
    fun `runtime setErrorBeforeSend return value is what ships`() {
        val server = backend()
        val cd = start(newTempDir(), testOptions(server))
        cd.setErrorBeforeSend { it.copy(type = "Redacted", message = "redacted") }

        cd.captureError(RuntimeException("secret detail"))

        assertTrue(cd.flushUntil { server.eventsNamed("\$error").isNotEmpty() })
        val props = server.eventsNamed("\$error").single().getJSONObject("properties")
        assertEquals("Redacted", props.getString("error.type"))
        assertEquals("redacted", props.getString("error.message"))
    }

    @Test
    fun `beforeSendError returning null drops the error`() {
        val server = backend()
        val log = RecordingLogger()
        val cd = start(newTempDir(), testOptions(server, logger = log.logger, beforeSendError = { null }))

        cd.captureError(RuntimeException("dropped"))
        cd.track("marker")

        assertTrue(cd.flushUntil { server.eventsNamed("marker").isNotEmpty() })
        cd.settle()
        assertTrue(server.eventsNamed("\$error").isEmpty())
        assertTrue(log.has(DebugSignal.SDK_CONSENT_DENIED) { it["reason"] == "beforeSend_returned_nil" })
    }

    @Test
    fun `a throwing beforeSendError falls back to the original error`() {
        val server = backend()
        val cd = start(
            newTempDir(),
            testOptions(server, beforeSendError = { throw IllegalStateException("buggy hook") }),
        )

        cd.captureError(RuntimeException("still reported"))

        assertTrue(cd.flushUntil { server.eventsNamed("\$error").isNotEmpty() })
        val props = server.eventsNamed("\$error").single().getJSONObject("properties")
        assertEquals("still reported", props.getString("error.message"))
    }

    // ---- 3. respectDnt -----------------------------------------------

    @Test
    fun `control - without respectDnt the first session started is sent`() {
        val server = backend()
        val cd = start(newTempDir(), testOptions(server, autoTrack = AutoTrackConfig.DEFAULT))
        assertTrue(cd.flushUntil { server.eventsNamed("session.started").isNotEmpty() })
    }

    @Test
    fun `respectDnt denies consent before auto-track emits session started`() {
        val server = backend()
        val log = RecordingLogger()
        val cd = start(
            newTempDir(),
            testOptions(server, logger = log.logger, autoTrack = AutoTrackConfig.DEFAULT, respectDnt = true),
        )

        // The auto-tracked session.started hit the consent gate…
        assertTrue(log.has(DebugSignal.SDK_CONSENT_DENIED) { it["event"] == "session.started" })
        assertTrue(log.has(DebugSignal.SDK_CONSENT_DNT_APPLIED))
        assertEquals(ConsentState(analytics = false, errors = false), cd.consentStatus())

        // …and nothing reaches the wire, errors included.
        cd.track("after_start")
        cd.captureError(RuntimeException("not reported"))
        cd.settle()
        assertTrue(server.events().isEmpty())
    }

    @Test
    fun `respectDnt opt-out cannot be undone with setConsent`() {
        val server = backend()
        val log = RecordingLogger()
        val cd = start(newTempDir(), testOptions(server, logger = log.logger, respectDnt = true))

        cd.setConsent(ConsentState(analytics = true, errors = true))

        assertEquals(ConsentState(analytics = false, errors = false), cd.consentStatus())
        assertTrue(log.has(DebugSignal.SDK_CONSENT_DNT_APPLIED) { it["ignored"] == "setConsent" })
        cd.track("still_denied")
        cd.settle()
        assertTrue(server.events().isEmpty())
    }
}
