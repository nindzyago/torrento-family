package io.github.nindzyago.torrentofamily.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address

/** A file server of the home network: a NAS or a computer that shares folders. [address] has ":port" when it is not 445. */
internal class FoundNas(val name: String, val address: String)

/** Where the server that calls itself [name] is now; null when it does not announce itself. */
internal suspend fun findNas(context: Context, name: String): String? = withContext(Dispatchers.Main) {
    val found = CompletableDeferred<String>()
    val search = NasSearch(context, wanted = name) { found.complete(it.address) }
    search.start()
    try {
        withTimeoutOrNull(SEARCH_MS) { found.await() }
    } finally {
        search.stop()
    }
}

private const val SEARCH_MS = 4_000L

/** Bonjour search for SMB servers, or for the one that is called [wanted]. The system resolves one name at a time, so the others wait in [queue]. Main thread only. */
internal class NasSearch(context: Context, private val wanted: String? = null, private val onFound: (FoundNas) -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var stopped = false

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
                if (wanted == null || info.serviceName == wanted) queue += info
                resolveNext()
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
    }

    /** Without the search the address can still be typed, so its failures are not worth a word. */
    fun start() {
        runCatching { nsd?.discoverServices("_smb._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun stop() {
        stopped = true
        runCatching { nsd?.stopServiceDiscovery(listener) }
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || stopped) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        val answer = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) = done(null)
            override fun onServiceResolved(info: NsdServiceInfo) {
                val address = (info.host as? Inet4Address)?.hostAddress
                done(address?.let { FoundNas(info.serviceName, if (info.port in setOf(0, Nas.SMB_PORT)) it else "$it:${info.port}") })
            }
        }
        if (runCatching { nsd?.resolveService(info, answer) }.isFailure) done(null)
    }

    private fun done(box: FoundNas?) {
        main.post {
            resolving = false
            if (box != null && !stopped) onFound(box)
            resolveNext()
        }
    }
}
