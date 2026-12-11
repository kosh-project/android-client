package project.kosh.feature.auth.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import project.kosh.feature.auth.RegistrationProgressBar

/**
 * Stateless presentation view for [project.kosh.feature.auth.RecoveryBackupScreen].
 */
@Composable
internal fun RecoveryBackupScreenContent(
    words: List<String>,
    hasAcknowledged: Boolean,
    onToggleAcknowledged: () -> Unit,
    onExportTxt: () -> Unit,
    onExportPdf: () -> Unit,
    onCopyToClipboard: () -> Unit,
    onProceed: () -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
        ) {
            RegistrationProgressBar(currentStep = 2, totalSteps = 4)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Recovery phrase",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Write these words down on paper or export them to an offline storage " +
                        "drive. Never store unencrypted recovery words online.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                RecoveryWordRows(words = words)
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = words.joinToString(" "),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Master recovery phrase") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentType = ContentType.Password },
                    shape = RoundedCornerShape(12.dp),
                    minLines = 2,
                    maxLines = 3
                )
                Spacer(Modifier.height(20.dp))
                RecoveryExportOptions(
                    onExportTxt = onExportTxt,
                    onExportPdf = onExportPdf,
                    onCopyToClipboard = onCopyToClipboard
                )
                Spacer(Modifier.height(12.dp))
            }

            RecoveryAcknowledgmentBar(
                hasAcknowledged = hasAcknowledged,
                onToggleAcknowledged = onToggleAcknowledged,
                onProceed = onProceed
            )
        }
    }
}

@Composable
private fun RecoveryWordRows(words: List<String>) {
    val colCount = 3
    val rowCount = (words.size + colCount - 1) / colCount
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (rowIndex in 0 until rowCount) {
            val baseIndex = rowIndex * colCount
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (colOffset in 0 until colCount) {
                    val wordIndex = baseIndex + colOffset
                    if (wordIndex < words.size) {
                        WordGridCell(
                            index = wordIndex,
                            word = words[wordIndex],
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun RecoveryBackupScreenContentPreview() {
    MaterialTheme {
        RecoveryBackupScreenContent(
            words = listOf(
                "abandon", "ability", "able", "about", "above", "absent",
                "absorb", "abstract", "absurd", "abuse", "access", "accident",
                "account", "accuse", "achieve", "acid", "acoustic", "acquire",
                "across", "act", "action", "actor", "actress", "actual"
            ),
            hasAcknowledged = true,
            onToggleAcknowledged = {},
            onExportTxt = {},
            onExportPdf = {},
            onCopyToClipboard = {},
            onProceed = {}
        )
    }
}
