package project.kosh.core.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orchestrates native Android Multicast DNS (mDNS / DNS-SD) server discovery over UDP 5353.
 *
 * ### Android Hardware & Concurrency Invariants
 * 1. **Multicast Lock:** Android Wi-Fi chipsets drop multicast UDP frames while idle unless a
 *    [WifiManager.MulticastLock] is held during active discovery.
 * 2. **Sequential Resolution Queue:** Pre-API 34 `NsdManager.resolveService` fails with
 *    `FAILURE_ALREADY_ACTIVE` on concurrent calls, so discovered services are serialized
 *    through an unbounded [Channel].
 */
@Singleton
class MdnsDiscoveryManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val nsdManager: NsdManager? by lazy {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }

    private val wifiManager: WifiManager? by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    }

    private var multicastLock: WifiManager.MulticastLock? = null
    private var lockRefCount = 0

    /**
     * Acquires the Wi-Fi multicast lock to permit reception of UDP 5353 multicast frames.
     */
    @Synchronized
    fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock(MULTICAST_LOCK_TAG)?.apply {
                    setReferenceCounted(false)
                }
            }
            lockRefCount++
            if (lockRefCount == 1) {
                multicastLock?.acquire()
                Log.d(TAG, "Acquired Wi-Fi MulticastLock")
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to acquire MulticastLock: ${error.message}")
        }
    }

    /**
     * Releases the active Wi-Fi multicast lock once reference count returns to zero.
     */
    @Synchronized
    fun releaseMulticastLock() {
        runCatching {
            if (lockRefCount <= 0) return
            lockRefCount--
            if (lockRefCount == 0 && multicastLock?.isHeld == true) {
                multicastLock?.release()
                Log.d(TAG, "Released Wi-Fi MulticastLock")
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to release MulticastLock: ${error.message}")
        }
    }

    /**
     * Emits the active list of Kosh servers discovered via `_https._tcp` and `_http._tcp`.
     */
    fun discoverServers(): Flow<List<DiscoveredServer>> = callbackFlow {
        val manager = nsdManager
        if (manager == null) {
            Log.w(TAG, "NsdManager is null; mDNS discovery unavailable")
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        acquireMulticastLock()
        val discoveredServers = ConcurrentHashMap<String, DiscoveredServer>()
        val resolveQueue = Channel<NsdServiceInfo>(Channel.UNLIMITED)

        val resolutionWorker = launch(Dispatchers.IO) {
            for (serviceInfo in resolveQueue) {
                val resolved = MdnsServiceResolver.resolveSafely(manager, serviceInfo) ?: continue
                val existing = discoveredServers[resolved.name]
                if (existing != null && existing.isTls && !resolved.isTls &&
                    existing.host == resolved.host
                ) {
                    continue
                }
                discoveredServers[resolved.name] = resolved
                registerResolvedHosts(resolved)
                Log.d(TAG, "Discovered server: ${resolved.name} at ${resolved.baseUrl}")
                trySend(discoveredServers.values.toList())
            }
        }

        val listeners = listOf(SERVICE_TYPE_HTTPS, SERVICE_TYPE_HTTP).map { serviceType ->
            createDiscoveryListener(serviceType, discoveredServers, resolveQueue) { updated ->
                trySend(updated)
            }.also { listener ->
                runCatching {
                    manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                }.onFailure { error ->
                    Log.w(TAG, "discoverServices failed for $serviceType: ${error.message}")
                }
            }
        }

        awaitClose {
            listeners.forEach { listener ->
                runCatching { manager.stopServiceDiscovery(listener) }
            }
            resolveQueue.close()
            resolutionWorker.cancel()
            releaseMulticastLock()
        }
    }

    /**
     * Parses a raw [NsdServiceInfo] into a [DiscoveredServer], or `null` if unroutable.
     */
    fun parseServiceInfo(info: NsdServiceInfo): DiscoveredServer? =
        MdnsServiceResolver.parseServiceInfo(info)

    private fun registerResolvedHosts(server: DiscoveredServer) {
        KoshDns.setAddress(server.name, server.host)
        KoshDns.setAddress("${server.name}.local", server.host)
        KoshDns.setAddress(server.domain, server.host)
        val hostname = server.hostname
        if (!hostname.isNullOrBlank()) {
            KoshDns.setAddress(hostname, server.host)
            KoshDns.setAddress("$hostname.local", server.host)
        }
    }

    private fun createDiscoveryListener(
        serviceType: String,
        discoveredServers: ConcurrentHashMap<String, DiscoveredServer>,
        resolveQueue: Channel<NsdServiceInfo>,
        onServerListChanged: (List<DiscoveredServer>) -> Unit
    ): NsdManager.DiscoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {
            Log.d(TAG, "Discovery started for $regType")
        }

        override fun onServiceFound(service: NsdServiceInfo) {
            Log.d(TAG, "Service found: name=${service.serviceName}, type=${service.serviceType}")
            resolveQueue.trySend(service)
        }

        override fun onServiceLost(service: NsdServiceInfo) {
            val serviceName = service.serviceName ?: return
            val existing = discoveredServers[serviceName] ?: return
            val isHttpsLoss = serviceType == SERVICE_TYPE_HTTPS ||
                service.serviceType?.contains("_https", ignoreCase = true) == true
            if (existing.isTls == isHttpsLoss) {
                discoveredServers.remove(serviceName)
                onServerListChanged(discoveredServers.values.toList())
            }
        }

        override fun onDiscoveryStopped(stoppedType: String) {
            Log.d(TAG, "Discovery stopped for $stoppedType")
        }

        override fun onStartDiscoveryFailed(failedType: String, errorCode: Int) {
            Log.w(TAG, "Start discovery failed for $failedType: errorCode=$errorCode")
        }

        override fun onStopDiscoveryFailed(failedType: String, errorCode: Int) {
            Log.w(TAG, "Stop discovery failed for $failedType: errorCode=$errorCode")
        }
    }

    companion object {
        const val SERVICE_TYPE_HTTPS = "_https._tcp"
        const val SERVICE_TYPE_HTTP = "_http._tcp"
        const val MULTICAST_LOCK_TAG = "kosh_mdns_lock"
        private const val TAG = "MdnsDiscovery"
    }
}
