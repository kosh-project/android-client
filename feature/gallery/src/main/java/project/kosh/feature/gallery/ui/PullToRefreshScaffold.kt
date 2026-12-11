package project.kosh.feature.gallery.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Spring-based pull-to-refresh layout wrapper providing overstretch dynamics, elastic scale
 * relaxation, and a continuous Expressive wavy progress indicator.
 *
 * ### Continuity & Phase Deferral
 * - All per-pixel gesture reads (`pullToRefreshState.distanceFraction`) and animated wave metrics
 *   (`refreshAmplitude`, `refreshHeightDp`, `refreshAlpha`) are deferred to the **Layout**
 *   (`Modifier.layout`) and **Draw** (`Modifier.graphicsLayer`, `Canvas`) phases so dragging or
 *   animating never recomposes the gallery grid.
 * - During a pull gesture, the persistent [Animatable]s snap 1:1 with the finger's overstretch
 *   fraction (up to `1.5f` amplitude and `22.dp` height). Releasing past threshold transitions
 *   seamlessly into the active refresh spring (`1.5f -> 1.0f`, `22.dp -> 16.dp`) with no
 *   zero-snap flicker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullToRefreshScaffold(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    isTopBarVisible: Boolean = true,
    content: @Composable () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val currentIsRefreshing by rememberUpdatedState(isRefreshing)
    var isManualRefreshingVisual by remember { mutableStateOf(false) }
    var isDismissingAfterRefresh by remember { mutableStateOf(false) }

    val bouncySpring = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        )
    }
    val pullToRefreshState = rememberPullToRefreshSpringState(bouncySpring)

    val refreshAmplitude = remember { Animatable(0f) }
    val refreshHeightDp = remember { Animatable(0f) }
    val refreshAlpha = remember { Animatable(0f) }
    val refreshCycle = remember { PullRefreshCycleHolder() }

    val topBarClearanceState = animateDpAsState(
        targetValue = if (isTopBarVisible) {
            PullToRefreshDefaults.TopBarShownClearance
        } else {
            PullToRefreshDefaults.TopBarHiddenClearance
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "wavyBarTopClearance"
    )

    val animatedScaleRelaxation by animateFloatAsState(
        targetValue = if (isManualRefreshingVisual || isRefreshing || isDismissingAfterRefresh) {
            0f
        } else {
            1f
        },
        animationSpec = bouncySpring,
        label = "pullScaleRelaxation"
    )

    LaunchedEffect(pullToRefreshState) {
        snapshotFlow {
            resolvePullWavePhase(
                distanceFraction = pullToRefreshState.distanceFraction,
                isRefreshing = isManualRefreshingVisual || currentIsRefreshing,
                isDismissing = isDismissingAfterRefresh
            )
        }.collectLatest { phase ->
            applyPullWavePhase(
                phase = phase,
                bouncySpring = bouncySpring,
                refreshAmplitude = refreshAmplitude,
                refreshHeightDp = refreshHeightDp,
                refreshAlpha = refreshAlpha,
                consumePendingReleaseFraction = refreshCycle::consumePendingReleaseFraction
            )
        }
    }

    val executeRefresh: () -> Unit = {
        refreshCycle.activeJob?.cancel()
        refreshCycle.pendingReleaseFraction = pullToRefreshState.distanceFraction
        isDismissingAfterRefresh = false
        isManualRefreshingVisual = true

        lateinit var launchedJob: Job
        launchedJob = coroutineScope.launch {
            try {
                onRefresh()

                delay(PullToRefreshDefaults.MIN_REFRESH_DISPLAY_MS)
                while (currentIsRefreshing) {
                    delay(50L)
                }

                isDismissingAfterRefresh = true
                isManualRefreshingVisual = false
                pullToRefreshState.animateToHidden()
                delay(PullToRefreshDefaults.DISMISS_DURATION_MS.toLong())
            } finally {
                if (refreshCycle.activeJob === launchedJob) {
                    isDismissingAfterRefresh = false
                    isManualRefreshingVisual = false
                    refreshCycle.activeJob = null
                }
            }
        }
        refreshCycle.activeJob = launchedJob
    }

    val isIndicatorVisible by remember {
        derivedStateOf {
            pullToRefreshState.distanceFraction >
                PullToRefreshDefaults.PULL_VISIBILITY_THRESHOLD ||
                isManualRefreshingVisual ||
                currentIsRefreshing ||
                isDismissingAfterRefresh ||
                refreshAlpha.value > PullToRefreshDefaults.PULL_VISIBILITY_THRESHOLD
        }
    }

    PullToRefreshBox(
        isRefreshing = isManualRefreshingVisual || isRefreshing,
        onRefresh = executeRefresh,
        state = pullToRefreshState,
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        indicator = {}
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val overstretch = pullToRefreshState.distanceFraction
                        .coerceIn(0f, PullToRefreshDefaults.MAX_OVERSTRETCH_FRACTION)
                    val maxTranslation = PullToRefreshDefaults.CONTENT_OVERSTRETCH_MAX_DP.dp
                    translationY = (maxTranslation * overstretch).toPx()
                    scaleY = 1f + (
                        overstretch *
                            PullToRefreshDefaults.OVERSTRETCH_SCALE_FACTOR *
                            animatedScaleRelaxation
                        )
                    transformOrigin = TransformOrigin(0.5f, 0f)
                }
        ) {
            content()
        }

        if (isIndicatorVisible) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp)
                    .offset {
                        IntOffset(0, topBarClearanceState.value.roundToPx().coerceAtLeast(0))
                    }
                    .align(Alignment.TopCenter)
                    .graphicsLayer { alpha = refreshAlpha.value }
            ) {
                ExpressiveWavyProgressBar(
                    amplitudeProvider = { refreshAmplitude.value },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .testTag("pull_refresh_wave_bar")
                        .layout { measurable, constraints ->
                            val heightPx = refreshHeightDp.value.dp.roundToPx().coerceAtLeast(0)
                            val placeable = measurable.measure(
                                constraints.copy(minHeight = heightPx, maxHeight = heightPx)
                            )
                            layout(placeable.width, placeable.height) {
                                placeable.placeRelative(0, 0)
                            }
                        },
                    color = MaterialTheme.colorScheme.primary,
                    wavelength = 28.dp,
                    waveSpeed = 16.dp
                )
            }
        }
    }
}

private class PullRefreshCycleHolder {
    var pendingReleaseFraction: Float = 0f
    var activeJob: Job? = null

    fun consumePendingReleaseFraction(): Float {
        val captured = pendingReleaseFraction
        pendingReleaseFraction = 0f
        return captured
    }
}

@Preview(name = "PullToRefresh Idle Preview", showBackground = true)
@Composable
private fun PullToRefreshScaffoldIdlePreview() {
    GalleryPreviewTheme {
        PullToRefreshScaffold(isRefreshing = false, onRefresh = {}) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Pull down to refresh gallery",
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }
    }
}
