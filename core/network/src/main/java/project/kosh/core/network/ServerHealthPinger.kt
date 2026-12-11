package project.kosh.core.network

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Outcome of a server `/health` connectivity and latency probe.
 */
sealed interface PingResult {
    data class Success(
        val latencyMs: Long,
        val statusCode: Int,
        val isTls: Boolean
    ) : PingResult

    data class Failure(
        val error: String,
        val isTls: Boolean
    ) : PingResult
}

/**
 * Measures round-trip latency and reachability to Kosh storage nodes via `GET /health`.
 *
 * Uses [SystemClock.elapsedRealtime] so measurements remain monotonic even if wall-clock
 * time shifts mid-request.
 */
@Singleton
class ServerHealthPinger @Inject constructor() {

    private val permissiveTrustManager = object : X509TrustManager {
        override fun checkClientTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?
        ) = Unit

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>?,
            authType: String?
        ) = Unit

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val sslSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(permissiveTrustManager), SecureRandom())
        }.socketFactory
    }

    private val probeClient by lazy {
        OkHttpClient.Builder()
            .dns(KoshDns)
            .sslSocketFactory(sslSocketFactory, permissiveTrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(PING_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(PING_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(PING_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Probes `/health` at [host]:[port] and returns round-trip latency or a classified failure.
     */
    suspend fun ping(host: String, port: Int, useTls: Boolean): PingResult =
        withContext(Dispatchers.IO) {
            val cleanHost = host.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .trimEnd('/')

            if (cleanHost.isBlank() || port !in 1..65535) {
                return@withContext PingResult.Failure("Invalid host or port", useTls)
            }

            val scheme = if (useTls) "https" else "http"
            val request = Request.Builder().url("$scheme://$cleanHost:$port/health").get().build()

            val startElapsedMs = SystemClock.elapsedRealtime()
            try {
                probeClient.newCall(request).execute().use { response ->
                    val latencyMs = SystemClock.elapsedRealtime() - startElapsedMs
                    if (response.isSuccessful) {
                        PingResult.Success(
                            latencyMs = latencyMs,
                            statusCode = response.code,
                            isTls = useTls
                        )
                    } else {
                        PingResult.Failure(
                            error = "HTTP ${response.code} ${response.message}",
                            isTls = useTls
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                PingResult.Failure(error = classifyError(error), isTls = useTls)
            }
        }

    private fun classifyError(error: Exception): String = when (error) {
        is ConnectException -> "Connection refused"
        is SocketTimeoutException -> "Timeout (3s)"
        is UnknownHostException -> "Host unresolvable"
        is SSLException -> "TLS error: ${error.message ?: error.javaClass.simpleName}"
        else -> error.message ?: error.javaClass.simpleName
    }

    private companion object {
        private const val PING_TIMEOUT_SECONDS = 3L
    }
}
