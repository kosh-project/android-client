package project.kosh.feature.auth.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import project.kosh.core.crypto.Bip39Sas

/**
 * 24-word BIP-39 account recovery view with real-time word-count and dictionary validation.
 */
@Composable
internal fun AuthRecoveryContent(
    recoveryPassphrase: String,
    isSubmitting: Boolean,
    onPassphraseChange: (String) -> Unit,
    onRecoverClick: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                ),
                modifier = Modifier.size(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Recover account",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                text = "Recover account",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Enter your 24-word recovery phrase to restore access.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))

            OutlinedTextField(
                value = recoveryPassphrase,
                onValueChange = onPassphraseChange,
                label = { Text("Recovery phrase") },
                placeholder = { Text("Enter 24 words separated by spaces") },
                leadingIcon = {
                    Icon(Icons.Default.Lock, contentDescription = "Recovery phrase")
                },
                trailingIcon = {
                    if (recoveryPassphrase.isNotEmpty()) {
                        IconButton(onClick = { onPassphraseChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear phrase")
                        }
                    }
                },
                minLines = 3,
                maxLines = 5,
                singleLine = false,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (recoveryPassphrase.isNotBlank()) onRecoverClick()
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentType = ContentType.Password },
                shape = RoundedCornerShape(14.dp),
                supportingText = {
                    RecoveryPhraseSupportText(recoveryPassphrase)
                }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
        ) {
            Button(
                onClick = onRecoverClick,
                enabled = !isSubmitting && recoveryPassphrase.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContentColor =
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Recover account", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun RecoveryPhraseSupportText(recoveryPassphrase: String) {
    if (recoveryPassphrase.trim().isEmpty()) return

    val words = Bip39Sas.extractWords(recoveryPassphrase)
    val wordCount = words.size
    when {
        wordCount in 1..23 && wordCount != 12 -> {
            Text(
                text = "Entered $wordCount of 24 words",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        wordCount == 24 || wordCount == 12 -> {
            val invalidWords = words.filter { !Bip39Sas.isValidWord(it) }
            if (invalidWords.isEmpty()) {
                Text(
                    text = "All $wordCount words recognized",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Text(
                    text = "Unrecognized word: ${invalidWords.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        else -> {
            Text(
                text = "Entered $wordCount words (standard phrase is 24 words)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AuthRecoveryContentPreview() {
    MaterialTheme {
        AuthRecoveryContent(
            recoveryPassphrase = "abandon ability able about above absent absorb abstract",
            isSubmitting = false,
            onPassphraseChange = {},
            onRecoverClick = {}
        )
    }
}
