package project.kosh.feature.auth

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import project.kosh.feature.auth.ui.RecoveryBackupScreenContent
import project.kosh.feature.auth.ui.RecoveryClipboardAlertDialog
import project.kosh.feature.auth.ui.copyToClipboardWithToast
import project.kosh.feature.auth.ui.generateRecoveryPdf
import project.kosh.feature.auth.ui.writePlainTextRecoveryFile
import java.io.IOException
import java.io.OutputStream

/**
 * Dedicated 24-Word Recovery Phrase route presented immediately after account registration,
 * delegating stateless rendering to [RecoveryBackupScreenContent].
 */
@Composable
fun RecoveryBackupScreen(
    words: List<String>,
    serverHost: String,
    onProceed: () -> Unit
) {
    val context = LocalContext.current
    var hasAcknowledged by remember { mutableStateOf(false) }
    var showClipboardAlert by remember { mutableStateOf(false) }

    val txtExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        exportRecoveryDocument(
            context = context,
            uri = uri,
            successMessage = "Recovery phrase saved to text file",
            errorPrefix = "Export error"
        ) { stream -> writePlainTextRecoveryFile(words, serverHost, stream) }
    }

    val pdfExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        exportRecoveryDocument(
            context = context,
            uri = uri,
            successMessage = "Printable recovery PDF generated",
            errorPrefix = "PDF generation error"
        ) { stream -> generateRecoveryPdf(words, serverHost, stream) }
    }

    RecoveryBackupScreenContent(
        words = words,
        hasAcknowledged = hasAcknowledged,
        onToggleAcknowledged = { hasAcknowledged = !hasAcknowledged },
        onExportTxt = { txtExportLauncher.launch("kosh-recovery-phrase.txt") },
        onExportPdf = { pdfExportLauncher.launch("kosh-paper-wallet.pdf") },
        onCopyToClipboard = { showClipboardAlert = true },
        onProceed = onProceed
    )

    if (showClipboardAlert) {
        RecoveryClipboardAlertDialog(
            onConfirmCopy = {
                copyToClipboardWithToast(
                    context = context,
                    label = "Recovery phrase",
                    text = words.joinToString(" "),
                    toastMessage = "Recovery phrase copied to clipboard"
                )
                showClipboardAlert = false
            },
            onDismiss = { showClipboardAlert = false }
        )
    }
}

private fun exportRecoveryDocument(
    context: Context,
    uri: Uri?,
    successMessage: String,
    errorPrefix: String,
    writer: (OutputStream) -> Unit
) {
    if (uri == null) return
    try {
        val outputStream = context.contentResolver.openOutputStream(uri)
            ?: throw IOException("Unable to open destination file")
        outputStream.use(writer)
        Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(context, "$errorPrefix: ${e.message}", Toast.LENGTH_SHORT).show()
    }
}

@Preview(showBackground = true)
@Composable
private fun RecoveryBackupScreenPreview() {
    MaterialTheme {
        RecoveryBackupScreenContent(
            words = listOf(
                "abandon", "ability", "able", "about", "above", "absent",
                "absorb", "abstract", "absurd", "abuse", "access", "accident",
                "account", "accuse", "achieve", "acid", "acoustic", "acquire",
                "across", "act", "action", "actor", "actress", "actual"
            ),
            hasAcknowledged = false,
            onToggleAcknowledged = {},
            onExportTxt = {},
            onExportPdf = {},
            onCopyToClipboard = {},
            onProceed = {}
        )
    }
}
