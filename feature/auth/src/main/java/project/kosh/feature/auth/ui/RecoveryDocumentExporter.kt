package project.kosh.feature.auth.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val A4_WIDTH_POINTS = 595
private const val A4_HEIGHT_POINTS = 842
private const val MARGIN_X = 40f

/**
 * Formats the 24-word recovery mnemonic with endpoint metadata and writes UTF-8 text to
 * [outputStream].
 */
internal fun writePlainTextRecoveryFile(
    words: List<String>,
    serverHost: String,
    outputStream: OutputStream
) {
    val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    val content = buildString {
        appendLine("==================================================================")
        appendLine("                  KOSH VAULT - RECOVERY PHRASE                    ")
        appendLine("==================================================================")
        appendLine()
        appendLine("SECURITY NOTICE:")
        appendLine("This 24-word recovery phrase is the ONLY master key to unwrap your vault.")
        appendLine("The Kosh server operates under a Zero-Knowledge model and does not store")
        appendLine("your password or master recovery key. If lost, your vault cannot be")
        appendLine("recovered.")
        appendLine()
        appendLine("Server Endpoint: $serverHost")
        appendLine("Generated:       $timestamp")
        appendLine()
        appendLine("------------------------------------------------------------------")
        appendLine("RECOVERY MNEMONIC (24 WORDS)")
        appendLine("------------------------------------------------------------------")
        words.chunked(4).forEachIndexed { chunkIndex, chunk ->
            val rowText = chunk.mapIndexed { offset, word ->
                val number = chunkIndex * 4 + offset + 1
                "[%02d] %-12s".format(number, word)
            }.joinToString("  ")
            appendLine(rowText)
        }
        appendLine("------------------------------------------------------------------")
        appendLine()
        appendLine("Full Phrase:")
        appendLine(words.joinToString(" "))
        appendLine()
        appendLine("==================================================================")
    }
    outputStream.write(content.toByteArray(Charsets.UTF_8))
    outputStream.flush()
}

/**
 * Renders a printable A4 cold-storage paper wallet PDF containing the 24 recovery words.
 */
internal fun generateRecoveryPdf(
    words: List<String>,
    serverHost: String,
    outputStream: OutputStream
) {
    val document = PdfDocument()
    try {
        val pageInfo = PdfDocument.PageInfo.Builder(
            A4_WIDTH_POINTS,
            A4_HEIGHT_POINTS,
            1
        ).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas
        val paint = Paint().apply { isAntiAlias = true }

        drawHeaderBanner(canvas, paint)
        drawWarningBox(canvas, paint)
        drawMetadataHeader(canvas, paint, serverHost)
        val gridBottomY = drawWordGrid(canvas, paint, words)
        drawRecoveryInstructions(canvas, paint, gridBottomY)
        drawConfidentialFooter(canvas, paint)

        document.finishPage(page)
        document.writeTo(outputStream)
    } finally {
        document.close()
    }
}

private fun drawHeaderBanner(canvas: Canvas, paint: Paint) {
    paint.color = Color.rgb(21, 25, 34)
    canvas.drawRect(0f, 0f, A4_WIDTH_POINTS.toFloat(), 90f, paint)

    paint.color = Color.WHITE
    paint.textSize = 20f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    canvas.drawText("KOSH VAULT - COLD STORAGE PAPER WALLET", MARGIN_X, 50f, paint)

    paint.textSize = 10.5f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    paint.color = Color.rgb(199, 201, 255)
    canvas.drawText("Zero-Knowledge 24-Word Master Recovery Key Document", MARGIN_X, 72f, paint)
}

private fun drawWarningBox(canvas: Canvas, paint: Paint) {
    val warningRect = RectF(MARGIN_X, 115f, A4_WIDTH_POINTS - MARGIN_X, 185f)
    paint.color = Color.rgb(254, 243, 199)
    paint.style = Paint.Style.FILL
    canvas.drawRoundRect(warningRect, 8f, 8f, paint)

    paint.color = Color.rgb(180, 83, 9)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.5f
    canvas.drawRoundRect(warningRect, 8f, 8f, paint)

    paint.style = Paint.Style.FILL
    paint.color = Color.rgb(146, 64, 14)
    paint.textSize = 11f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    canvas.drawText("CRITICAL SECURITY INSTRUCTIONS", 55f, 137f, paint)

    paint.textSize = 9.5f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    paint.color = Color.rgb(120, 53, 15)
    canvas.drawText(
        "Store this document in an offline, physically secure location (such as a fireproof safe).",
        55f,
        155f,
        paint
    )
    canvas.drawText(
        "These 24 words represent your Master Vault Key. The Kosh server has no access to them.",
        55f,
        171f,
        paint
    )
}

private fun drawMetadataHeader(canvas: Canvas, paint: Paint, serverHost: String) {
    val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    paint.color = Color.rgb(100, 116, 139)
    paint.textSize = 10f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    canvas.drawText("Server Endpoint: $serverHost", MARGIN_X, 215f, paint)
    canvas.drawText("Generated: $timestamp", MARGIN_X, 230f, paint)

    paint.color = Color.rgb(226, 232, 240)
    paint.strokeWidth = 1f
    canvas.drawLine(MARGIN_X, 245f, A4_WIDTH_POINTS - MARGIN_X, 245f, paint)
}

private fun drawWordGrid(canvas: Canvas, paint: Paint, words: List<String>): Float {
    val gridStartY = 270f
    val cellWidth = (A4_WIDTH_POINTS - MARGIN_X * 2f) / 4f
    val cellHeight = 44f

    for (index in words.indices) {
        val row = index / 4
        val column = index % 4
        val x = MARGIN_X + column * cellWidth
        val y = gridStartY + row * cellHeight
        val cellRect = RectF(x + 2f, y + 2f, x + cellWidth - 2f, y + cellHeight - 2f)

        paint.color = if (row % 2 == 0) Color.rgb(248, 250, 252) else Color.rgb(241, 245, 249)
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(cellRect, 6f, 6f, paint)

        paint.color = Color.rgb(226, 232, 240)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        canvas.drawRoundRect(cellRect, 6f, 6f, paint)

        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(79, 70, 229)
        paint.textSize = 10f
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        canvas.drawText("%02d.".format(index + 1), x + 10f, y + 27f, paint)

        paint.color = Color.rgb(15, 23, 42)
        paint.textSize = 12f
        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        canvas.drawText(words[index], x + 34f, y + 27f, paint)
    }

    val totalRows = (words.size + 3) / 4
    return gridStartY + totalRows * cellHeight
}

private fun drawRecoveryInstructions(canvas: Canvas, paint: Paint, gridBottomY: Float) {
    val instructionsY = gridBottomY + 35f
    paint.style = Paint.Style.FILL
    paint.color = Color.rgb(15, 23, 42)
    paint.textSize = 12f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    canvas.drawText("Recovery Instructions", MARGIN_X, instructionsY, paint)

    paint.color = Color.rgb(71, 85, 105)
    paint.textSize = 10f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)

    val instructions = listOf(
        "1. Never enter these words on unverified devices, untrusted sites, or unexpected prompts.",
        "2. Do not upload photos of this sheet to cloud services or photo backup apps.",
        "3. To restore access, select 'Recover with passphrase' during Kosh sign-in.",
        "4. Enter all 24 words in the exact numbered order shown above, space-separated."
    )
    var currentY = instructionsY + 20f
    for (line in instructions) {
        canvas.drawText(line, MARGIN_X, currentY, paint)
        currentY += 18f
    }
}

private fun drawConfidentialFooter(canvas: Canvas, paint: Paint) {
    paint.color = Color.rgb(148, 163, 184)
    paint.textSize = 8.5f
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
    canvas.drawText(
        "Kosh Zero-Knowledge Cloud Storage - Highly Confidential Cold Storage Key",
        MARGIN_X,
        A4_HEIGHT_POINTS - 35f,
        paint
    )
}
