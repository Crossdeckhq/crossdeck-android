package com.crossdeck

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build

/**
 * The slice of [ConnectivityManager] that [Reachability] needs. Split
 * out so the API-level and permission handling can be exercised in JVM
 * unit tests (ConnectivityManager has no accessible constructor).
 */
internal interface ConnectivityPort {
    /** True when the device currently has a usable internet connection. */
    fun isOnline(): Boolean

    /**
     * Register for network changes. Returns an opaque handle for
     * [unregister]. May throw [SecurityException] when the host app
     * lacks `ACCESS_NETWORK_STATE`.
     */
    fun register(onChange: () -> Unit): Any

    fun unregister(handle: Any)
}

/**
 * [ConnectivityPort] over the platform [ConnectivityManager], gated by
 * API level so nothing newer than minSdk 21 is called on older devices:
 *
 *   * `activeNetwork` and `NET_CAPABILITY_VALIDATED` are API 23+. On
 *     API 21–22 the online check falls back to the (deprecated but
 *     present) `activeNetworkInfo.isConnected`.
 *   * `registerDefaultNetworkCallback` is API 24+. Below that we use
 *     `registerNetworkCallback` with an INTERNET request (API 21).
 */
internal class AndroidConnectivityPort(
    private val cm: ConnectivityManager,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : ConnectivityPort {

    override fun isOnline(): Boolean =
        if (usesActiveNetworkApi(sdkInt)) {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            caps != null &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } else {
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.isConnected == true
        }

    override fun register(onChange: () -> Unit): Any {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onChange()
            override fun onLost(network: Network) = onChange()
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) = onChange()
        }
        if (sdkInt >= Build.VERSION_CODES.N) {
            cm.registerDefaultNetworkCallback(cb)
        } else {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, cb)
        }
        return cb
    }

    override fun unregister(handle: Any) {
        (handle as? ConnectivityManager.NetworkCallback)?.let { cm.unregisterNetworkCallback(it) }
    }

    companion object {
        /** `ConnectivityManager.activeNetwork` exists from API 23 (M). */
        fun usesActiveNetworkApi(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.M

        fun from(context: Context): AndroidConnectivityPort? {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            return AndroidConnectivityPort(cm)
        }
    }
}

/**
 * Watches network reachability and fires a callback on
 * `offline → online` transitions. Drives the event-queue's "flush
 * when connectivity returns" behaviour.
 *
 * Mirrors Swift's [Reachability] (NWPathMonitor-based) — same
 * contract, different platform plumbing.
 *
 * Contract:
 *   * The callback fires only on the OFFLINE→ONLINE edge, never on
 *     ONLINE→ONLINE (which would spam flushes on every WiFi roam).
 *   * Never crashes the host app. A missing `ACCESS_NETWORK_STATE`
 *     permission ([SecurityException]) or any other platform failure
 *     turns reachability-driven flushing off and reports it through
 *     the debug logger; the periodic flush keeps delivering events.
 */
internal class Reachability internal constructor(
    private val port: ConnectivityPort?,
    private val logger: DebugLogger,
    private val onReachable: () -> Unit,
) {
    constructor(context: Context, logger: DebugLogger, onReachable: () -> Unit) :
        this(AndroidConnectivityPort.from(context), logger, onReachable)

    private val lock = Any()
    private var registered: Boolean = false
    private var lastReachable: Boolean = false
    private var handle: Any? = null

    fun start() {
        val p = port ?: return
        synchronized(lock) {
            if (registered) return
            registered = true
        }
        try {
            // Seed initial state so we don't fire right after register
            // when the app is already online.
            val online = p.isOnline()
            synchronized(lock) { lastReachable = online }
            val h = p.register { handleNetworkChange(p) }
            synchronized(lock) { handle = h }
        } catch (e: SecurityException) {
            disable("security_exception", e)
        } catch (e: RuntimeException) {
            disable("platform_error", e)
        }
    }

    fun stop() {
        val h = synchronized(lock) {
            if (!registered) return
            registered = false
            val current = handle
            handle = null
            current
        } ?: return
        try {
            port?.unregister(h)
        } catch (_: Throwable) {
            // Best-effort.
        }
    }

    private fun disable(reason: String, e: Throwable) {
        synchronized(lock) {
            registered = false
            handle = null
        }
        logger(
            DebugSignal.SDK_CONFIGURED,
            mapOf(
                "reachability" to "disabled",
                "reason" to reason,
                "error" to (e.message ?: e::class.java.simpleName),
            ),
        )
    }

    private fun handleNetworkChange(p: ConnectivityPort) {
        val nowReachable = try {
            p.isOnline()
        } catch (_: RuntimeException) {
            // Runs on a ConnectivityManager callback thread — a throw
            // here would crash the host process.
            return
        }
        val edge = synchronized(lock) {
            val edge = nowReachable && !lastReachable
            lastReachable = nowReachable
            edge
        }
        if (edge) {
            try {
                onReachable()
            } catch (_: Throwable) {
                // Listener errors must never bubble to the OS.
            }
        }
    }
}
