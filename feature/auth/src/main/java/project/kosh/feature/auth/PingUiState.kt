package project.kosh.feature.auth

/**
 * Discrete UI states representing a server `/health` latency and reachability probe.
 */
sealed interface PingUiState {
    data object Idle : PingUiState
    data object Pinging : PingUiState
    data class Success(val latencyMs: Long, val statusCode: Int, val isTls: Boolean) : PingUiState
    data class Error(val message: String, val isTls: Boolean) : PingUiState
}
