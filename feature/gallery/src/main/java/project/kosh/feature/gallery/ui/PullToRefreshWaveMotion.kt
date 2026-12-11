package project.kosh.feature.gallery.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Pure state, kinematics constants, and animation helpers for [PullToRefreshScaffold].
 *
 * Isolating the pull-to-refresh phase state machine and wave geometry formulas here keeps
 * Compose layout code concise and lets unit tests verify continuity directly against production
 * calculations without duplicating formulas.
 */
internal object PullToRefreshDefaults {
    const val MAX_OVERSTRETCH_FRACTION = 1.5f
    const val PULL_VISIBILITY_THRESHOLD = 0.01f
    const val NOMINAL_AMPLITUDE = 1.0f
    const val NOMINAL_HEIGHT_DP = 16f
    const val MIN_PULL_HEIGHT_DP = 4f
    const val PULL_HEIGHT_SPAN_DP = 12f
    const val PULL_ALPHA_MULTIPLIER = 2.5f
    const val CONTENT_OVERSTRETCH_MAX_DP = 96f
    const val OVERSTRETCH_SCALE_FACTOR = 0.06f
    const val MIN_REFRESH_DISPLAY_MS = 600L
    const val DISMISS_DURATION_MS = 250
    const val ALPHA_TWEEN_MS = 150
    const val IDLE_SETTLE_MS = 120
    val TopBarShownClearance: Dp = 52.dp
    val TopBarHiddenClearance: Dp = 4.dp
}

/** Target wave metrics resolved for a given [PullWavePhase]. */
internal data class PullWaveTargets(
    val amplitude: Float,
    val heightDp: Float,
    val alpha: Float
)

/** Discrete phase of the pull-to-refresh wavy indicator lifecycle. */
internal sealed interface PullWavePhase {
    data object Idle : PullWavePhase
    data class Pulling(val fraction: Float) : PullWavePhase
    data object Refreshing : PullWavePhase
    data object Dismissing : PullWavePhase
}

internal fun resolvePullWavePhase(
    distanceFraction: Float,
    isRefreshing: Boolean,
    isDismissing: Boolean
): PullWavePhase = when {
    isDismissing -> PullWavePhase.Dismissing
    isRefreshing -> PullWavePhase.Refreshing
    distanceFraction > PullToRefreshDefaults.PULL_VISIBILITY_THRESHOLD ->
        PullWavePhase.Pulling(distanceFraction)
    else -> PullWavePhase.Idle
}

internal fun computePullWaveTargets(phase: PullWavePhase): PullWaveTargets = when (phase) {
    PullWavePhase.Idle, PullWavePhase.Dismissing -> PullWaveTargets(
        amplitude = 0f,
        heightDp = 0f,
        alpha = 0f
    )
    PullWavePhase.Refreshing -> PullWaveTargets(
        amplitude = PullToRefreshDefaults.NOMINAL_AMPLITUDE,
        heightDp = PullToRefreshDefaults.NOMINAL_HEIGHT_DP,
        alpha = 1f
    )
    is PullWavePhase.Pulling -> {
        val clamped = phase.fraction.coerceIn(0f, PullToRefreshDefaults.MAX_OVERSTRETCH_FRACTION)
        PullWaveTargets(
            amplitude = clamped,
            heightDp = PullToRefreshDefaults.MIN_PULL_HEIGHT_DP +
                (clamped * PullToRefreshDefaults.PULL_HEIGHT_SPAN_DP),
            alpha = (clamped * PullToRefreshDefaults.PULL_ALPHA_MULTIPLIER).coerceIn(0f, 1f)
        )
    }
}

internal suspend fun applyPullWavePhase(
    phase: PullWavePhase,
    bouncySpring: AnimationSpec<Float>,
    refreshAmplitude: Animatable<Float, *>,
    refreshHeightDp: Animatable<Float, *>,
    refreshAlpha: Animatable<Float, *>,
    consumePendingReleaseFraction: () -> Float = { 0f }
) {
    val targets = computePullWaveTargets(phase)
    when (phase) {
        is PullWavePhase.Pulling -> {
            refreshAmplitude.snapTo(targets.amplitude)
            refreshHeightDp.snapTo(targets.heightDp)
            refreshAlpha.snapTo(targets.alpha)
        }

        PullWavePhase.Refreshing -> {
            val releaseFraction = consumePendingReleaseFraction()
            if (releaseFraction > PullToRefreshDefaults.PULL_VISIBILITY_THRESHOLD) {
                val releaseTargets = computePullWaveTargets(PullWavePhase.Pulling(releaseFraction))
                if (refreshAmplitude.value < releaseTargets.amplitude) {
                    refreshAmplitude.snapTo(releaseTargets.amplitude)
                }
                if (refreshHeightDp.value < releaseTargets.heightDp) {
                    refreshHeightDp.snapTo(releaseTargets.heightDp)
                }
                if (refreshAlpha.value < releaseTargets.alpha) {
                    refreshAlpha.snapTo(releaseTargets.alpha)
                }
            }
            coroutineScope {
                launch { refreshAmplitude.animateTo(targets.amplitude, bouncySpring) }
                launch { refreshHeightDp.animateTo(targets.heightDp, bouncySpring) }
                launch {
                    refreshAlpha.animateTo(
                        targets.alpha,
                        tween(durationMillis = PullToRefreshDefaults.ALPHA_TWEEN_MS)
                    )
                }
            }
        }

        PullWavePhase.Dismissing -> coroutineScope {
            val dismissTween = tween<Float>(
                durationMillis = PullToRefreshDefaults.DISMISS_DURATION_MS,
                easing = FastOutSlowInEasing
            )
            launch { refreshAmplitude.animateTo(targets.amplitude, dismissTween) }
            launch { refreshHeightDp.animateTo(targets.heightDp, dismissTween) }
            launch {
                refreshAlpha.animateTo(
                    targets.alpha,
                    tween(durationMillis = PullToRefreshDefaults.ALPHA_TWEEN_MS)
                )
            }
        }

        PullWavePhase.Idle -> coroutineScope {
            val idleTween = tween<Float>(
                durationMillis = PullToRefreshDefaults.IDLE_SETTLE_MS,
                easing = FastOutSlowInEasing
            )
            launch { refreshAmplitude.animateTo(0f, idleTween) }
            launch { refreshHeightDp.animateTo(0f, idleTween) }
            launch { refreshAlpha.animateTo(0f, idleTween) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberPullToRefreshSpringState(
    bouncySpring: AnimationSpec<Float>
): PullToRefreshState {
    val anim = remember { Animatable(0f, Float.VectorConverter) }
    val hiddenSpring = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        )
    }
    return remember(anim, bouncySpring, hiddenSpring) {
        object : PullToRefreshState {
            override val distanceFraction: Float get() = anim.value
            override val isAnimating: Boolean get() = anim.isRunning
            override suspend fun animateToThreshold() {
                anim.animateTo(1f, bouncySpring)
            }
            override suspend fun animateToHidden() {
                // Critically damped spring prevents negative overshoot rebound into Pulling.
                anim.animateTo(0f, hiddenSpring)
            }
            override suspend fun snapTo(targetValue: Float) {
                anim.snapTo(targetValue)
            }
        }
    }
}
