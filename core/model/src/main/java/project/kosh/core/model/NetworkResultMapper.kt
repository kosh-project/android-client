package project.kosh.core.model

import kotlinx.serialization.SerializationException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Translates low-level JVM/Android network exceptions and HTTP responses into typed
 * [NetworkResult.Failure] models.
 */
internal object NetworkResultMapper {

    fun fromThrowable(throwable: Throwable): NetworkResult.Failure {
        val message = throwable.message?.lowercase().orEmpty()
        return when (throwable) {
            is UnknownHostException -> NetworkResult.Connectivity.HostUnreachable(
                host = throwable.message ?: "unknown host",
                cause = throwable
            )

            is NoRouteToHostException -> NetworkResult.Connectivity.NetworkUnavailable(
                userMessage = "No route to host",
                cause = throwable
            )

            is ConnectException -> mapConnectException(throwable, message)
            is SocketTimeoutException -> mapSocketTimeout(throwable, message)
            is SSLException -> NetworkResult.Security.TlsFailed(
                reason = throwable.localizedMessage ?: "SSL Error",
                cause = throwable
            )

            is SocketException -> mapSocketException(throwable, message)
            is SerializationException -> NetworkResult.Protocol.Serialization(
                details = throwable.localizedMessage ?: "JSON Error",
                cause = throwable
            )

            else -> NetworkResult.Unknown(
                userMessage = throwable.localizedMessage ?: "Unknown failure",
                cause = throwable
            )
        }
    }

    fun fromHttp(code: Int, body: String): NetworkResult.Http {
        val trimmedBody = body.trim()
        return when (code) {
            401 -> NetworkResult.Http.Unauthorized(
                serverMessage = trimmedBody,
                isChallengeExpired = trimmedBody.contains("expired", ignoreCase = true)
            )

            404 -> NetworkResult.Http.NotFound(serverMessage = trimmedBody)
            409 -> NetworkResult.Http.Conflict(serverMessage = trimmedBody)
            413 -> NetworkResult.Http.PayloadTooLarge(serverMessage = trimmedBody)
            429 -> NetworkResult.Http.RateLimited(serverMessage = trimmedBody)
            in 400..499 -> NetworkResult.Http.ClientError(code, trimmedBody)
            else -> NetworkResult.Http.ServerError(code, trimmedBody)
        }
    }

    private fun mapConnectException(
        error: ConnectException,
        lowerMessage: String
    ): NetworkResult.Connectivity = if (lowerMessage.contains("refused")) {
        NetworkResult.Connectivity.ConnectionRefused(cause = error)
    } else {
        NetworkResult.Connectivity.NetworkUnavailable("Network Unreachable", error)
    }

    private fun mapSocketTimeout(
        error: SocketTimeoutException,
        lowerMessage: String
    ): NetworkResult.Failure = when {
        lowerMessage.contains("connect") ->
            NetworkResult.Connectivity.ConnectionTimeout(cause = error)
        lowerMessage.contains("write") -> NetworkResult.Socket.WriteTimeout(cause = error)
        else -> NetworkResult.Socket.ReadTimeout(cause = error)
    }

    private fun mapSocketException(
        error: SocketException,
        lowerMessage: String
    ): NetworkResult.Failure {
        val isReset = lowerMessage.contains("reset") || lowerMessage.contains("broken pipe")
        return if (isReset) {
            NetworkResult.Socket.ConnectionReset(cause = error)
        } else {
            NetworkResult.Connectivity.NetworkUnavailable(
                userMessage = error.localizedMessage ?: "Socket Error",
                cause = error
            )
        }
    }
}
