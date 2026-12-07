package com.crossdeck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Reachability must never crash the host app: API 21–22 devices lack
 * `ConnectivityManager.activeNetwork`, and an app without
 * `ACCESS_NETWORK_STATE` gets a SecurityException from the platform.
 */
class ReachabilityTest {

    private class FakePort(
        var online: Boolean = false,
        var throwOnIsOnline: RuntimeException? = null,
        var throwOnRegister: RuntimeException? = null,
    ) : ConnectivityPort {
        var listener: (() -> Unit)? = null
        var unregistered = false

        override fun isOnline(): Boolean {
            throwOnIsOnline?.let { throw it }
            return online
        }

        override fun register(onChange: () -> Unit): Any {
            throwOnRegister?.let { throw it }
            listener = onChange
            return "handle"
        }

        override fun unregister(handle: Any) {
            unregistered = true
        }
    }

    private class RecordingLogger {
        val signals = mutableListOf<Pair<DebugSignal, Map<String, String>>>()
        val logger: DebugLogger = { s, p -> synchronized(signals) { signals.add(s to p) } }
    }

    @Test
    fun `SecurityException from the online check degrades silently with a debug signal`() {
        val port = FakePort(throwOnIsOnline = SecurityException("ACCESS_NETWORK_STATE denied"))
        val log = RecordingLogger()
        val reach = Reachability(port, log.logger) {}

        reach.start() // must not throw

        val hit = log.signals.single { it.second["reachability"] == "disabled" }
        assertEquals(DebugSignal.SDK_CONFIGURED, hit.first)
        assertEquals("security_exception", hit.second["reason"])
        reach.stop() // safe after a failed start
    }

    @Test
    fun `SecurityException from callback registration degrades silently`() {
        val port = FakePort(throwOnRegister = SecurityException("denied"))
        val log = RecordingLogger()
        Reachability(port, log.logger) {}.start()
        assertEquals("security_exception", log.signals.single().second["reason"])
    }

    @Test
    fun `fires only on the offline to online edge`() {
        val port = FakePort(online = false)
        var fired = 0
        val reach = Reachability(port, NoopDebugLogger) { fired++ }
        reach.start()

        port.listener!!.invoke() // still offline
        assertEquals(0, fired)
        port.online = true
        port.listener!!.invoke() // offline → online
        assertEquals(1, fired)
        port.listener!!.invoke() // online → online
        assertEquals(1, fired)

        reach.stop()
        assertTrue(port.unregistered)
    }

    @Test
    fun `a throwing online check inside a network callback is swallowed`() {
        val port = FakePort(online = false)
        val reach = Reachability(port, NoopDebugLogger) {}
        reach.start()
        port.throwOnIsOnline = SecurityException("revoked")
        port.listener!!.invoke() // must not throw on the callback thread
    }

    @Test
    fun `activeNetwork is only used from API 23`() {
        assertFalse(AndroidConnectivityPort.usesActiveNetworkApi(21))
        assertFalse(AndroidConnectivityPort.usesActiveNetworkApi(22))
        assertTrue(AndroidConnectivityPort.usesActiveNetworkApi(23))
        assertTrue(AndroidConnectivityPort.usesActiveNetworkApi(34))
    }

    @Test
    fun `library manifest declares ACCESS_NETWORK_STATE`() {
        // Unit tests run with the module directory as the working dir.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(
            manifest.contains("""<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />"""),
        )
    }
}
