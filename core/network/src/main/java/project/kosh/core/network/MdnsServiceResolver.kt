package project.kosh.core.network

import android.annotation.SuppressLint
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import kotlin.coroutines.resume

/**
 * Resolves discovered Android [NsdServiceInfo] records into [DiscoveredServer] descriptors.
 *
 * ### Platform & Dual-Stack Invariants
 * 1. Uses `NsdManager.registerServiceInfoCallback` on API 34+ and falls back to the legacy
 *    listener on older Android versions, bounded by a 5-second timeout.
 * 2. Prefers routable IPv4 addresses over IPv6 to avoid broken link-local IPv6 routing
 *    on consumer Wi-Fi routers, rejecting `fe80::` link-local addresses without scope IDs.
 */
internal object MdnsServiceResolver {

    private const val TAG = "MdnsDiscovery"
    private const val RESOLVE_TIMEOUT_MS = 5_000L

    suspend fun resolveSafely(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo
    ): DiscoveredServer? = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            resolveModern(manager, serviceInfo)
        } else {
            resolveLegacy(manager, serviceInfo)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun resolveModern(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo
    ): DiscoveredServer? = suspendCancellableCoroutine { continuation ->
        val executor = Dispatchers.IO.asExecutor()
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceUpdated(resolvedInfo: NsdServiceInfo) {
                Log.d(TAG, "Service updated: ${resolvedInfo.serviceName}")
                val server = parseServiceInfo(resolvedInfo) ?: return
                runCatching { manager.unregisterServiceInfoCallback(this) }
                if (continuation.isActive) {
                    continuation.resume(server)
                }
            }

            override fun onServiceLost() {
                runCatching { manager.unregisterServiceInfoCallback(this) }
                if (continuation.isActive) {
                    continuation.resume(null)
                }
            }

            override fun onServiceInfoCallbackRegistered() = Unit

            override fun onServiceInfoCallbackUnregistered() = Unit

            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(TAG, "ServiceInfoCallback registration failed: errorCode=$errorCode")
                if (continuation.isActive) {
                    continuation.resume(null)
                }
            }
        }

        continuation.invokeOnCancellation {
            runCatching { manager.unregisterServiceInfoCallback(callback) }
        }

        try {
            manager.registerServiceInfoCallback(serviceInfo, executor, callback)
        } catch (error: Exception) {
            Log.w(TAG, "registerServiceInfoCallback failed: ${error.message}")
            if (continuation.isActive) {
                continuation.resume(null)
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveLegacy(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo
    ): DiscoveredServer? = suspendCancellableCoroutine { continuation ->
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
                Log.w(TAG, "Legacy resolveService failed: errorCode=$errorCode")
                if (continuation.isActive) {
                    continuation.resume(null)
                }
            }

            override fun onServiceResolved(resolvedInfo: NsdServiceInfo?) {
                Log.d(TAG, "Legacy resolveService resolved: ${resolvedInfo?.serviceName}")
                if (continuation.isActive) {
                    continuation.resume(resolvedInfo?.let(::parseServiceInfo))
                }
            }
        }

        try {
            manager.resolveService(serviceInfo, resolveListener)
        } catch (error: Exception) {
            Log.w(TAG, "Legacy resolveService error: ${error.message}")
            if (continuation.isActive) {
                continuation.resume(null)
            }
        }
    }

    @Suppress("DEPRECATION")
    fun parseServiceInfo(info: NsdServiceInfo): DiscoveredServer? {
        val hostAddress = resolveHostAddress(info) ?: return null
        val port = info.port.takeIf { it in 1..65535 } ?: ServerConfig.DEFAULT_PORT
        val txtAttributes = extractTxtAttributes(info)

        val isTls = txtAttributes["tls"]?.equals("true", ignoreCase = true) == true ||
            info.serviceType?.contains("_https", ignoreCase = true) == true

        return DiscoveredServer(
            name = info.serviceName?.ifBlank { null } ?: "kosh-server",
            host = hostAddress,
            port = port,
            isTls = isTls,
            version = txtAttributes["version"],
            hostname = txtAttributes["hostname"],
            txtRecords = txtAttributes
        )
    }

    private fun extractTxtAttributes(info: NsdServiceInfo): Map<String, String> {
        val attributes = mutableMapOf<String, String>()
        runCatching {
            for ((key, valueBytes) in info.attributes) {
                if (valueBytes != null) {
                    attributes[key] = String(valueBytes, Charsets.UTF_8)
                }
            }
        }
        return attributes
    }

    @Suppress("DEPRECATION")
    private fun resolveHostAddress(info: NsdServiceInfo): String? {
        val candidates = collectCandidateAddresses(info)
        Log.d(
            TAG,
            "resolveHostAddress candidates: " +
                candidates.map { "${it.javaClass.simpleName}:${it.hostAddress}" }
        )

        candidates.firstOrNull {
            it is Inet4Address && !it.isLoopbackAddress && !it.isAnyLocalAddress
        }?.hostAddress?.takeIf { it.isNotBlank() }?.let { return it }

        candidates.firstOrNull { it is Inet4Address }
            ?.hostAddress?.takeIf { it.isNotBlank() }?.let { return it }

        candidates.firstOrNull {
            it is Inet6Address &&
                !it.isLinkLocalAddress &&
                !it.isLoopbackAddress &&
                !it.isAnyLocalAddress
        }?.hostAddress?.substringBefore('%')?.takeIf { it.isNotBlank() }?.let { return it }

        candidates.firstOrNull { it is Inet6Address && !it.isLinkLocalAddress }
            ?.hostAddress?.substringBefore('%')?.takeIf { it.isNotBlank() }?.let { return it }

        val serviceName = info.serviceName
        if (!serviceName.isNullOrBlank()) {
            val cachedIp = KoshDns.getResolvedIp(serviceName)
                ?: KoshDns.getResolvedIp("$serviceName.local")
            if (!cachedIp.isNullOrBlank() && !cachedIp.startsWith("fe80:", ignoreCase = true)) {
                return cachedIp
            }
        }
        return null
    }

    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    private fun collectCandidateAddresses(info: NsdServiceInfo): List<InetAddress> {
        val candidates = mutableListOf<InetAddress>()
        runCatching {
            info.hostAddresses.takeIf { it.isNotEmpty() }?.let(candidates::addAll)
        }
        runCatching {
            info.host?.takeIf { it !in candidates }?.let(candidates::add)
        }
        return candidates
    }
}
