package project.kosh.feature.auth.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import project.kosh.core.crypto.Bip39Sas
import project.kosh.core.network.CertificateProbeResult

/**
 * Expandable manual TOFU verification body showing the 12 BIP-39 SAS words and copyable
 * SHA-256 certificate fingerprint.
 */
@Composable
internal fun ManualVerificationBody(
    probeResult: CertificateProbeResult,
    onConfirm: () -> Unit
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
    ) {
        if (!probeResult.isTls || probeResult.sasWords.isEmpty()) {
            UnencryptedConnectionNotice()
            return
        }

        Text(
            text = "Verification words",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Match these 12 words against your server CLI pairing screen (press 'p').",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        SasWordsGrid(probeResult.sasWords)
        Spacer(Modifier.height(16.dp))
        FingerprintCopyCard(
            fingerprintHex = probeResult.fingerprintHex,
            onClick = {
                copyToClipboardWithToast(
                    context = context,
                    label = "fingerprint",
                    text = probeResult.fingerprintHex,
                    toastMessage = "Fingerprint copied"
                )
            }
        )
        Spacer(Modifier.height(16.dp))
        FilledTonalButton(
            onClick = onConfirm,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Confirm fingerprint and continue",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun UnencryptedConnectionNotice() {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Unencrypted connection",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "This server does not have TLS enabled. Plaintext HTTP cannot verify " +
                    "certificate fingerprints.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun SasWordsGrid(sasWords: List<String>) {
    Bip39Sas.formatRows(sasWords).forEachIndexed { rowIndex, rowWords ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            rowWords.forEachIndexed { columnIndex, word ->
                val wordNumber = rowIndex * 4 + columnIndex + 1
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "%02d".format(wordNumber),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp
                        )
                        Text(
                            text = word,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FingerprintCopyCard(fingerprintHex: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "SHA-256 fingerprint",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = fingerprintHex.chunked(8).joinToString(" "),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ManualVerificationBodyPreview() {
    MaterialTheme {
        ManualVerificationBody(
            probeResult = CertificateProbeResult(
                host = "kosh-nas.local",
                port = 23342,
                isTls = true,
                fingerprintBytes = ByteArray(32),
                fingerprintHex = "9f86d081884c7d659a2feaa0c55ad015" +
                    "a3bf4f1b2b0b822cd15d6c15b0f00a08",
                sasWords = listOf(
                    "abandon", "ability", "able", "about",
                    "above", "absent", "absorb", "abstract",
                    "absurd", "abuse", "access", "accident"
                ),
                subject = "CN=kosh-nas.local",
                issuer = "CN=kosh-nas.local"
            ),
            onConfirm = {}
        )
    }
}
