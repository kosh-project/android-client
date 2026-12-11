package project.kosh.feature.auth.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import project.kosh.core.auth.PairingState
import project.kosh.core.model.ActivePairingSession

internal data class PairingExpiryVisualState(
    val isExpired: Boolean,
    val blurRadius: Dp,
    val overlayAlpha: Float
)

/**
 * Tracks TTL countdown and animated expiry blur/overlay transitions for an active pairing mailbox.
 */
@Composable
internal fun rememberPairingExpiryVisualState(
    activePairingSession: ActivePairingSession?,
    pairingState: PairingState?
): PairingExpiryVisualState {
    var isSessionExpired by remember(activePairingSession) { mutableStateOf(false) }

    LaunchedEffect(pairingState) {
        val error = pairingState as? PairingState.Error ?: return@LaunchedEffect
        val lower = error.message.lowercase()
        if (lower.contains("expire") ||
            lower.contains("timed out") ||
            lower.contains("404") ||
            lower.contains("401")
        ) {
            isSessionExpired = true
        }
    }

    LaunchedEffect(activePairingSession) {
        val session = activePairingSession ?: run {
            isSessionExpired = false
            return@LaunchedEffect
        }
        while (true) {
            val elapsedSec = (System.currentTimeMillis() - session.createdAtEpochMs) / 1000
            if (elapsedSec >= session.expiresInSeconds) {
                isSessionExpired = true
                break
            }
            delay(1_000L)
        }
    }

    val blurRadius by animateDpAsState(
        targetValue = if (isSessionExpired) 16.dp else 0.dp,
        animationSpec = tween(durationMillis = 600),
        label = "mailboxBlur"
    )
    val overlayAlpha by animateFloatAsState(
        targetValue = if (isSessionExpired) 1f else 0f,
        animationSpec = tween(durationMillis = 600),
        label = "expiredOverlayAlpha"
    )

    return PairingExpiryVisualState(
        isExpired = isSessionExpired,
        blurRadius = blurRadius,
        overlayAlpha = overlayAlpha
    )
}

@Preview(showBackground = true)
@Composable
private fun PairingExpiryVisualStatePreview() {
    val visualState = rememberPairingExpiryVisualState(
        activePairingSession = null,
        pairingState = PairingState.AwaitingFulfillment
    )
    MaterialTheme {
        Text(
            text = "Expired=${visualState.isExpired}, blur=${visualState.blurRadius}",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
