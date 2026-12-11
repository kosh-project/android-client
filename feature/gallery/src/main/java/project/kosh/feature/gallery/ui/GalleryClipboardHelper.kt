package project.kosh.feature.gallery.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast

/**
 * Copies [text] to the system clipboard and displays a short confirmation [toastMessage].
 */
internal fun copyToClipboardWithToast(
    context: Context,
    label: String,
    text: String,
    toastMessage: String
) {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}
