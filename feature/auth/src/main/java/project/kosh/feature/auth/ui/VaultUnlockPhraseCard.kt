package project.kosh.feature.auth.ui

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import project.kosh.feature.auth.AuthUiState

/**
 * Manual 8-character Crockford pairing code entry card.
 */
@Composable
internal fun ManualPairingCodeCard(
    manualPairingCode: String,
    onCodeChange: (String) -> Unit,
    onCancel: () -> Unit,
    onJoin: () -> Unit
) {
    Spacer(Modifier.height(16.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Enter 8-character pairing code",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = manualPairingCode,
            onValueChange = { if (it.length <= 10) onCodeChange(it.uppercase()) },
            label = { Text("Pairing code") },
            placeholder = { Text("e.g. ABCD-EFGH") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onCancel) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onJoin,
                enabled = manualPairingCode.replace("-", "").trim().length == 8,
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Join")
            }
        }
    }
}

/**
 * Fallback 24-word recovery phrase unlock card used after passkey sign-in on a new device.
 */
@Composable
internal fun VaultUnlockPhraseCard(
    unlockRequiredState: AuthUiState.VaultUnlockRequired,
    unlockPassphrase: String,
    unlockVisible: Boolean,
    onPassphraseChange: (String) -> Unit,
    onToggleVisibility: () -> Unit,
    onUnlock: () -> Unit
) {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(modifier = Modifier.fillMaxWidth(0.6f))
    Spacer(Modifier.height(16.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Enter 24-word recovery phrase",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (unlockRequiredState.errorMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = unlockRequiredState.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = unlockPassphrase,
            onValueChange = onPassphraseChange,
            label = { Text("Recovery phrase") },
            placeholder = { Text("24 words separated by spaces") },
            isError = unlockRequiredState.errorMessage != null,
            enabled = !unlockRequiredState.isUnlocking,
            leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
            trailingIcon = {
                TextButton(
                    onClick = onToggleVisibility,
                    enabled = !unlockRequiredState.isUnlocking
                ) {
                    Text(if (unlockVisible) "Hide" else "Show")
                }
            },
            visualTransformation = if (unlockVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            minLines = 2,
            maxLines = 4,
            singleLine = false,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentType = ContentType.Password },
            shape = RoundedCornerShape(12.dp)
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onUnlock,
            enabled = unlockPassphrase.isNotBlank() && !unlockRequiredState.isUnlocking,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            if (unlockRequiredState.isUnlocking) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text("Unlocking...")
            } else {
                Text("Unlock vault")
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun VaultUnlockPhraseCardPreview() {
    MaterialTheme {
        Column(modifier = Modifier.padding(16.dp)) {
            ManualPairingCodeCard(
                manualPairingCode = "ABCD-2345",
                onCodeChange = {},
                onCancel = {},
                onJoin = {}
            )
            VaultUnlockPhraseCard(
                unlockRequiredState = AuthUiState.VaultUnlockRequired(
                    token = "tok",
                    wrappedVaultKey = "00"
                ),
                unlockPassphrase = "abandon ability able about",
                unlockVisible = false,
                onPassphraseChange = {},
                onToggleVisibility = {},
                onUnlock = {}
            )
        }
    }
}
