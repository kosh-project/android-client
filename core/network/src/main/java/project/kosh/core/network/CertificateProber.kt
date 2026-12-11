package project.kosh.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import project.kosh.core.crypto.Bip39Sas
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Result representing the outcome of a TOFU certificate probe to a Kosh server node.
 */
data class CertificateProbeResult(
    val host: String,
    val port: Int,
    val isTls: Boolean,
    val fingerprintBytes: ByteArray,
    val fingerprintHex: String,
    val sasWords: List<String>,
    val subject: String,
    val issuer: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as CertificateProbeResult
        return host == other.host &&
            port == other.port &&
            isTls == other.isTls &&
            fingerprintBytes.contentEquals(other.fingerprintBytes) &&
            fingerprintHex == other.fingerprintHex &&
            sasWords == other.sasWords &&
            subject == other.subject &&
            issuer == other.issuer
    }

    override fun hashCode(): Int {
        var result = host.hashCode()
        result = 31 * result + port
        result = 31 * result + isTls.hashCode()
        result = 31 * result + fingerprintBytes.contentHashCode()
        result = 31 * result + fingerprintHex.hashCode()
        result = 31 * result + sasWords.hashCode()
        result = 31 * result + subject.hashCode()
        result = 31 * result + issuer.hashCode()
        return result
    }
}

/**
 * Network service executing Trust-On-First-Use (TOFU) certificate inspection.
 *
 * Performs an unpinned handshake to `/health` using a capturing [X509TrustManager] to
 * intercept the peer leaf certificate, compute its 32-byte SHA-256 digest, and derive
 * 12 BIP-39 SAS words for out-of-band verification.
 */
@Singleton
class CertificateProber @Inject constructor() {

    /**
     * Probes [host]:[port] and extracts the leaf certificate fingerprint if [useTls] is true.
     */
    suspend fun probeServer(
        host: String,
        port: Int,
        useTls: Boolean
    ): Result<CertificateProbeResult> = withContext(Dispatchers.IO) {
        try {
            val cleanHost = host.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .trimEnd('/')

            require(cleanHost.isNotBlank() && port in 1..65535) {
                "Invalid server host or port: $host:$port"
            }

            val result = if (useTls) {
                probeTlsEndpoint(cleanHost, port)
            } else {
                probePlaintextEndpoint(cleanHost, port)
            }
            Result.success(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /**
     * Probes [host]:[port] over TLS first and falls back to plaintext HTTP if TLS fails.
     */
    suspend fun autoProbe(host: String, port: Int): Result<CertificateProbeResult> =
        withContext(Dispatchers.IO) {
            val tlsResult = probeServer(host, port, useTls = true)
            if (tlsResult.isSuccess) return@withContext tlsResult

            val httpResult = probeServer(host, port, useTls = false)
            if (httpResult.isSuccess) httpResult else tlsResult
        }

    private fun probePlaintextEndpoint(host: String, port: Int): CertificateProbeResult {
        val client = OkHttpClient.Builder()
            .dns(KoshDns)
            .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

        executeHealthGet(client, "http://$host:$port/health")
        return CertificateProbeResult(
            host = host,
            port = port,
            isTls = false,
            fingerprintBytes = ByteArray(0),
            fingerprintHex = "",
            sasWords = emptyList(),
            subject = "Plaintext HTTP",
            issuer = "None"
        )
    }

    private fun probeTlsEndpoint(host: String, port: Int): CertificateProbeResult {
        var capturedLeafCert: X509Certificate? = null
        val capturingTrustManager = object : X509TrustManager {
            override fun checkClientTrusted(
                chain: Array<out X509Certificate>?,
                authType: String?
            ) = Unit

            override fun checkServerTrusted(
                chain: Array<out X509Certificate>?,
                authType: String?
            ) {
                capturedLeafCert = chain?.firstOrNull()
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(capturingTrustManager), SecureRandom())
        }

        val probeClient = OkHttpClient.Builder()
            .dns(KoshDns)
            .sslSocketFactory(sslContext.socketFactory, capturingTrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

        executeHealthGet(probeClient, "https://$host:$port/health")

        val leafCert = capturedLeafCert
            ?: throw IllegalStateException(
                "TLS handshake completed but no certificate was captured"
            )

        val fingerprintBytes = MessageDigest.getInstance("SHA-256").digest(leafCert.encoded)
        return CertificateProbeResult(
            host = host,
            port = port,
            isTls = true,
            fingerprintBytes = fingerprintBytes,
            fingerprintHex = ServerConfigurationStore.bytesToHex(fingerprintBytes),
            sasWords = Bip39Sas.deriveWords(fingerprintBytes),
            subject = leafCert.subjectDN?.name.orEmpty(),
            issuer = leafCert.issuerDN?.name.orEmpty()
        )
    }

    private fun executeHealthGet(client: OkHttpClient, url: String) {
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Server returned HTTP ${response.code} on /health")
            }
        }
    }

    private companion object {
        private const val PROBE_TIMEOUT_SECONDS = 5L
    }
}
