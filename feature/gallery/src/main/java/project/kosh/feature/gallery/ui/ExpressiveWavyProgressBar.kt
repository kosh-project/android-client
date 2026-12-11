package project.kosh.feature.gallery.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.sin

/**
 * Continuous wavy progress indicator drawn directly on [Canvas] with anchored rounded ends.
 *
 * Eliminates viewport clipping artifacts by anchoring both terminal ends to the center baseline
 * with [StrokeCap.Round], while applying a smooth Hermite envelope taper near the boundaries.
 */
@Composable
fun ExpressiveWavyProgressBar(
    amplitude: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = Color.Transparent,
    strokeWidth: Dp = 4.dp,
    wavelength: Dp = 28.dp,
    waveSpeed: Dp = 16.dp,
    baseAvailableHeight: Dp = 12.dp
) {
    ExpressiveWavyProgressBar(
        amplitudeProvider = { amplitude },
        modifier = modifier,
        color = color,
        trackColor = trackColor,
        strokeWidth = strokeWidth,
        wavelength = wavelength,
        waveSpeed = waveSpeed,
        baseAvailableHeight = baseAvailableHeight
    )
}

/**
 * Phase-deferred variant of [ExpressiveWavyProgressBar] whose [amplitudeProvider] is read strictly
 * inside the [Canvas] Draw phase so gesture-driven amplitude changes never recompose parents.
 */
@Composable
fun ExpressiveWavyProgressBar(
    amplitudeProvider: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = Color.Transparent,
    strokeWidth: Dp = 4.dp,
    wavelength: Dp = 28.dp,
    waveSpeed: Dp = 16.dp,
    baseAvailableHeight: Dp = 12.dp
) {
    val density = LocalDensity.current
    val strokeWidthPx = with(density) { strokeWidth.toPx() }
    val wavelengthPx = with(density) { wavelength.toPx() }
    val baseAvailableHeightPx = with(density) { baseAvailableHeight.toPx() }
    val stepPx = with(density) { 2.dp.toPx() }.coerceAtLeast(1f)
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr

    val cycleDurationMs = remember(wavelength, waveSpeed) {
        if (waveSpeed > 0.dp && wavelength > 0.dp) {
            ((wavelength / waveSpeed) * 1000).toInt().coerceAtLeast(100)
        } else {
            1750
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "ExpressiveWaveTransition")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = cycleDurationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ExpressiveWavePhase"
    )

    val wavePath = remember { Path() }
    val strokeStyle = remember(strokeWidthPx) {
        Stroke(width = strokeWidthPx, cap = StrokeCap.Round)
    }

    Canvas(modifier = modifier.clipToBounds()) {
        val width = size.width
        val height = size.height
        val centerY = height / 2f
        if (width <= 0f || height <= 0f) return@Canvas

        val capRadius = strokeWidthPx / 2f
        val startX = capRadius + 1f
        val endX = (width - capRadius - 1f).coerceAtLeast(startX)
        val usableWidth = endX - startX
        if (usableWidth <= 0f) return@Canvas

        val amplitude = amplitudeProvider()
        val maxAvailableHeightPx = (height - strokeWidthPx).coerceAtLeast(0f)

        if (amplitude <= 0.001f || height <= strokeWidthPx || wavelengthPx <= 0f) {
            drawTrackIfVisible(trackColor, startX, endX, centerY, strokeWidthPx)
            drawLine(
                color = color,
                start = Offset(startX, centerY),
                end = Offset(endX, centerY),
                strokeWidth = strokeWidthPx,
                cap = StrokeCap.Round
            )
            return@Canvas
        }

        val maxDisplacementPx = maxAvailableHeightPx / 2f
        val targetDisplacementPx = (baseAvailableHeightPx / 2f) * amplitude
        val peakDisplacementPx = targetDisplacementPx.coerceAtMost(maxDisplacementPx)
        val waveShift = if (isLtr) wavePhase * wavelengthPx else -(wavePhase * wavelengthPx)
        val angularFreq = (2.0 * Math.PI / wavelengthPx).toFloat()
        val phaseRad = (2.0 * Math.PI * (waveShift / wavelengthPx)).toFloat()
        val taperDistance = (wavelengthPx / 2f).coerceAtMost(usableWidth / 2f)

        wavePath.rewind()
        wavePath.moveTo(startX, centerY)

        var currentX = startX
        while (currentX < endX) {
            val envelope = hermiteEnvelope(
                distanceFromStart = currentX - startX,
                distanceFromEnd = endX - currentX,
                taperDistance = taperDistance
            )
            val offsetY = peakDisplacementPx *
                envelope *
                sin(angularFreq * (currentX - startX) - phaseRad)
            wavePath.lineTo(currentX, centerY - offsetY)
            currentX += stepPx
        }
        wavePath.lineTo(endX, centerY)

        drawTrackIfVisible(trackColor, startX, endX, centerY, strokeWidthPx)
        drawPath(path = wavePath, color = color, style = strokeStyle)
    }
}

private fun DrawScope.drawTrackIfVisible(
    trackColor: Color,
    startX: Float,
    endX: Float,
    centerY: Float,
    strokeWidthPx: Float
) {
    if (trackColor == Color.Transparent || trackColor.alpha <= 0.01f) return
    drawLine(
        color = trackColor,
        start = Offset(startX, centerY),
        end = Offset(endX, centerY),
        strokeWidth = strokeWidthPx,
        cap = StrokeCap.Round
    )
}

private fun hermiteEnvelope(
    distanceFromStart: Float,
    distanceFromEnd: Float,
    taperDistance: Float
): Float = when {
    taperDistance <= 0f -> 1f
    distanceFromStart < taperDistance -> smoothStep(distanceFromStart / taperDistance)
    distanceFromEnd < taperDistance -> smoothStep(distanceFromEnd / taperDistance)
    else -> 1f
}

private fun smoothStep(t: Float): Float = (t * t * (3f - 2f * t)).coerceIn(0f, 1f)

@Preview(name = "Expressive Wavy Progress Bar States Preview", showBackground = true)
@Composable
private fun ExpressiveWavyProgressBarPreview() {
    GalleryPreviewTheme {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Flat Hairline (Amplitude 0.0)",
                style = MaterialTheme.typography.labelSmall
            )
            ExpressiveWavyProgressBar(
                amplitude = 0.0f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
            )
            Text(
                text = "Nominal Wave (Amplitude 1.0)",
                style = MaterialTheme.typography.labelSmall
            )
            ExpressiveWavyProgressBar(
                amplitude = 1.0f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
            )
            Text(
                text = "Overstretched Wave (Amplitude 1.5)",
                style = MaterialTheme.typography.labelSmall
            )
            ExpressiveWavyProgressBar(
                amplitude = 1.5f,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
            )
        }
    }
}
