package project.kosh.core.network

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton


import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager

/**
 * Dagger/Hilt qualifier identifying the unauthenticated [OkHttpClient] instance.
 *
 * Injected into public API clients such as [AuthClient] that must communicate with
 * `/api/auth` endpoints without attaching bearer tokens.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PublicOkHttpClient

/**
 * Dagger/Hilt qualifier identifying the authenticated [OkHttpClient] instance.
 *
 * Configured with [AuthInterceptor] to inject bearer authentication headers.
 * Injected into protected vault clients such as [AssetClient].
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AuthOkHttpClient

/**
 * Dagger Hilt dependency injection module providing configured [OkHttpClient] instances.
 *
 * ### Architectural Architecture: Dual-Client Design
 * The network architecture maintains two distinct HTTP client pipelines:
 * 1. **Public Client ([PublicOkHttpClient]):** Dedicated to anonymous auth flows (challenge,
 *    registration, login) with no token interceptor so stale headers never leak.
 * 2. **Authenticated Client ([AuthOkHttpClient]):** Shares socket pools and TLS state from the
 *    public client while adding [AuthInterceptor] for the 118-byte bearer token.
 *
 * ### Transport Security & Dynamic Routing
 * OkHttp instances are configured with:
 * - [DynamicHostInterceptor] rewriting outgoing requests to the active [ServerConfigurationStore].
 * - [KoshPinnedTrustManager] via [SSLSocketFactory] pinning the server's X.509 SHA-256 leaf hash.
 * - Permissive hostname verifier for self-signed certs bound to RFC 1918 private LAN IPs.
 *
 * ### Hardware Realities & Heap Protection
 * Logging is fixed to [HttpLoggingInterceptor.Level.HEADERS]. Setting `Level.BODY` is forbidden
 * because it buffers entire request/response payloads on the JVM heap, causing immediate
 * `OutOfMemoryError` crashes on multi-gigabyte Content-Addressable Storage (CAS) transfers.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    /**
     * Provides the singleton unauthenticated [OkHttpClient].
     *
     * Configured with dynamic endpoint routing, TOFU pinning, 15s connect, and 30s I/O timeouts.
     *
     * @param dynamicHostInterceptor Interceptor rewriting requests to the active server endpoint.
     * @param trustManager Custom X509TrustManager validating leaf certificates against pins.
     * @return The configured base [OkHttpClient].
     */
    @Provides
    @Singleton
    @PublicOkHttpClient
    fun provideOkHttpClient(
        dynamicHostInterceptor: DynamicHostInterceptor,
        trustManager: KoshPinnedTrustManager
    ): OkHttpClient {
        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.HEADERS
        }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustManager), null)

        return OkHttpClient.Builder()
            .dns(KoshDns)
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .addInterceptor(dynamicHostInterceptor)
            .addInterceptor(loggingInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Provides the singleton authenticated [OkHttpClient].
     *
     * Extends [publicClient] via [OkHttpClient.newBuilder] to share connection pools and executors
     * and TLS state while appending [AuthInterceptor] for session token management.
     *
     * @param publicClient The base unauthenticated client.
     * @param authInterceptor The bearer token interceptor.
     * @return The authenticated [OkHttpClient].
     */
    @Provides
    @Singleton
    @AuthOkHttpClient
    fun provideAuthOkHttpClient(
        @PublicOkHttpClient publicClient: OkHttpClient,
        authInterceptor: AuthInterceptor
    ): OkHttpClient {
        return publicClient.newBuilder()
            .addInterceptor(authInterceptor)
            .build()
    }
}

