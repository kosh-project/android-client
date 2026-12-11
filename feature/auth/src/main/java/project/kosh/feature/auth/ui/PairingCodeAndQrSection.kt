package project.kosh.feature.auth.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import project.kosh.core.auth.PairingState
import project.kosh.feature.auth.QrCodeGenerator

/**
 * Displays the copyable 8-character mailbox code, generated QR bitmap, live pairing status,
 * and animated expiration blur overlay when the ephemeral mailbox TTL elapses.
 */
@Composable
internal fun PairingCodeAndQrDisplay(
    mailboxId: String,
    qrJson: String,
    pairingState: PairingState?,
    isSessionExpired: Boolean,
    blurRadius: Dp,
    expiredOverlayAlpha: Float,
    onRecreateMailbox: () -> Unit
) {
    val context = LocalContext.current

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .blur(blurRadius),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PairingMailboxCodeCard(
                mailboxId = mailboxId,
                enabled = !isSessionExpired,
                onCopy = {
                    copyToClipboardWithToast(
                        context = context,
                        label = "Pairing code",
                        text = mailboxId,
                        toastMessage = "Pairing code copied"
                    )
                }
            )
            Spacer(Modifier.height(16.dp))
            PairingQrSurface(qrJson = qrJson)
            Spacer(Modifier.height(12.dp))
            PairingStatusRow(pairingState = pairingState)
        }

        if (expiredOverlayAlpha > 0f) {
            PairingExpiredOverlay(
                expiredOverlayAlpha = expiredOverlayAlpha,
                onRecreateMailbox = onRecreateMailbox
            )
        }
    }
}

@Composable
private fun PairingMailboxCodeCard(
    mailboxId: String,
    enabled: Boolean,
    onCopy: () -> Unit
) {
    val formattedCode = if (mailboxId.length == 8) {
        "${mailboxId.take(4).uppercase()} - ${mailboxId.drop(4).uppercase()}"
    } else {
        mailboxId.uppercase()
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onCopy)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Pairing code",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = formattedCode,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 2.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun PairingQrSurface(qrJson: String) {
    val qrBitmap = remember(qrJson) {
        try {
            QrCodeGenerator.generate(qrJson, 512)
        } catch (_: Exception) {
            null
        }
    }
    if (qrBitmap == null) return

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        shadowElevation = 1.dp,
        modifier = Modifier.size(200.dp)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(12.dp)) {
            Image(
                bitmap = qrBitmap,
                contentDescription = "Pairing QR Code",
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun PairingStatusRow(pairingState: PairingState?) {
    val statusMessage = when (pairingState) {
        is PairingState.AwaitingJoin -> "Waiting for peer device to scan..."
        is PairingState.AwaitingFulfillment -> "Waiting for authorized device to scan..."
        is PairingState.Success -> "Device authorized. Unlocking vault..."
        else -> "Waiting for authorization..."
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PairingExpiredOverlay(
    expiredOverlayAlpha: Float,
    onRecreateMailbox: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f * expiredOverlayAlpha),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .graphicsLayer { alpha = expiredOverlayAlpha }
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.HourglassBottom,
                        contentDescription = "Expired",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Pairing session expired",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "The QR code has expired for security.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onRecreateMailbox,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.height(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("Create new mailbox", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun PairingCodeAndQrDisplayPreview() {
    MaterialTheme {
        PairingCodeAndQrDisplay(
            mailboxId = "ABCD2345",
            qrJson = """{"mailbox_id":"ABCD2345","mode":"receiver"}""",
            pairingState = PairingState.AwaitingFulfillment,
            isSessionExpired = false,
            blurRadius = 0.dp,
            expiredOverlayAlpha = 0f,
            onRecreateMailbox = {}
        )
    }
}
