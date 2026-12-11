package project.kosh.core.model

/**
 * Typed algebraic outcome for network calls, bridging low-level transport exceptions, HTTP
 * status codes, and actionable UI messages.
 *
 * @param T Payload type returned on [Success].
 */
sealed interface NetworkResult<out T> {

    /** Successful response containing the parsed [data] payload. */
    data class Success<T>(val data: T) : NetworkResult<T>

    /** Root sealed interface for all typed network failures. */
    sealed interface Failure : NetworkResult<Nothing> {
        /** Human-readable guidance suitable for direct UI display. */
        val userMessage: String

        /** Underlying exception for diagnostic logging, if any. */
        val cause: Throwable?
    }

    /** Reachability, DNS/mDNS resolution, and TCP handshake failures. */
    sealed interface Connectivity : Failure {

        /** Device has no active network interface or local route. */
        data class NetworkUnavailable(
            override val userMessage: String = "No network connection. Please check your Wi-Fi",
            override val cause: Throwable? = null
        ) : Connectivity

        /** DNS or mDNS/Avahi resolution failed for [host]. */
        data class HostUnreachable(
            val host: String,
            override val userMessage: String =
                "Cannot resolve server address ($host). Is mDNS/Avahi running?",
            override val cause: Throwable? = null
        ) : Connectivity

        /** Target host sent TCP RST on [port]. */
        data class ConnectionRefused(
            val port: Int = 6969,
            override val userMessage: String =
                "Connection refused on port $port. Is Kosh server running",
            override val cause: Throwable? = null
        ) : Connectivity

        /** Initial TCP handshake timed out before opening a socket. */
        data class ConnectionTimeout(
            override val userMessage: String =
                "Timed out connecting to server. Please check the server IP.",
            override val cause: Throwable? = null
        ) : Connectivity
    }

    /** Active-socket I/O timeouts and mid-stream resets. */
    sealed interface Socket : Failure {

        /** Server accepted TCP connection but missed the read timeout window. */
        data class ReadTimeout(
            override val userMessage: String = "Server took too long to respond (read timeout).",
            override val cause: Throwable? = null
        ) : Socket

        /** Upload stalled while streaming bytes and exceeded write timeout. */
        data class WriteTimeout(
            override val userMessage: String = "Upload stalled and timed out during transfer.",
            override val cause: Throwable? = null
        ) : Socket

        /** TCP connection reset or broken pipe mid-transfer. */
        data class ConnectionReset(
            override val userMessage: String = "Connection was reset by the server mid-transfer.",
            override val cause: Throwable? = null
        ) : Socket
    }

    /** TLS certificate validation or TOFU fingerprint pinning failures. */
    sealed interface Security : Failure {

        /** TLS verification or certificate pin check failed with [reason]. */
        data class TlsFailed(
            val reason: String,
            override val userMessage: String = "TLS Certificate verification failed: $reason",
            override val cause: Throwable? = null
        ) : Security
    }

    /** Wire framing or JSON/Protobuf deserialization failures. */
    sealed interface Protocol : Failure {

        /** Response payload did not match expected schema. */
        data class Serialization(
            val details: String,
            override val userMessage: String = "Failed to parse server response",
            override val cause: Throwable? = null
        ) : Protocol
    }

    /** HTTP 4xx/5xx error responses returned by the server. */
    sealed interface Http : Failure {
        val code: Int
        val serverMessage: String

        /** HTTP 401 Unauthorized (invalid token or expired Hashcash PoW challenge). */
        data class Unauthorized(
            override val serverMessage: String,
            val isChallengeExpired: Boolean = false
        ) : Http {
            override val code: Int get() = 401
            override val cause: Throwable? get() = null
            override val userMessage: String
                get() = if (isChallengeExpired) {
                    "Authentication challenge expired. Please retry."
                } else {
                    "Invalid credentials or session expired."
                }
        }

        /** HTTP 409 Conflict (identity hash already registered). */
        data class Conflict(override val serverMessage: String) : Http {
            override val code: Int get() = 409
            override val cause: Throwable? get() = null
            override val userMessage: String get() = "User identity is already registered."
        }

        /** HTTP 404 Not Found for missing endpoint or CAS content hash. */
        data class NotFound(
            val resource: String = "",
            override val serverMessage: String
        ) : Http {
            override val code: Int get() = 404
            override val cause: Throwable? get() = null
            override val userMessage: String get() = "Requested asset was not found on server."
        }

        /** HTTP 413 Payload Too Large (exceeds server host ceiling). */
        data class PayloadTooLarge(
            override val serverMessage: String = "Payload exceeds maximum server limit (10GB)"
        ) : Http {
            override val code: Int get() = 413
            override val cause: Throwable? get() = null
            override val userMessage: String get() = "File is too large for server vault"
        }

        /** HTTP 429 Too Many Requests from server ingress rate governor. */
        data class RateLimited(
            val retryAfterSeconds: Int? = null,
            override val serverMessage: String = "Rate limit exceeded"
        ) : Http {
            override val code: Int get() = 429
            override val cause: Throwable? get() = null
            override val userMessage: String get() = "Too many requests. Please slow down."
        }

        /** Unclassified HTTP 4xx client error. */
        data class ClientError(
            override val code: Int,
            override val serverMessage: String
        ) : Http {
            override val cause: Throwable? get() = null
            override val userMessage: String get() = "Request error ($code): $serverMessage"
        }

        /** HTTP 5xx internal server error. */
        data class ServerError(
            override val code: Int = 500,
            override val serverMessage: String
        ) : Http {
            override val cause: Throwable? get() = null
            override val userMessage: String get() = "Server internal error ($code): $serverMessage"
        }
    }

    /** Fallback failure for unanticipated throwables. */
    data class Unknown(
        override val userMessage: String,
        override val cause: Throwable? = null
    ) : Failure

    companion object {
        /** Translates an arbitrary [Throwable] into a typed [Failure]. */
        fun fromThrowable(t: Throwable): Failure = NetworkResultMapper.fromThrowable(t)

        /** Translates an HTTP status [code] and [body] into a typed [Http] failure. */
        fun fromHttp(code: Int, body: String): Http = NetworkResultMapper.fromHttp(code, body)
    }
}
