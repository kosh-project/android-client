package project.kosh.feature.gallery.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying pull-to-refresh overstretch mechanics, spring dynamics,
 * continuous wave amplitude scaling, gesture-to-refresh continuity, and indicator clearance.
 */
class GalleryPullToRefreshTest {

    companion object {
        private const val INDICATOR_MAX_DISTANCE_DP = 80f
        private const val CONTENT_OVERSTRETCH_MAX_DP =
            PullToRefreshDefaults.CONTENT_OVERSTRETCH_MAX_DP
        private const val MAX_OVERSTRETCH_CEILING = PullToRefreshDefaults.MAX_OVERSTRETCH_FRACTION
        private const val SCALE_FACTOR = PullToRefreshDefaults.OVERSTRETCH_SCALE_FACTOR
    }

    private fun calculateIndicatorBottom(distanceFraction: Float): Float =
        distanceFraction.coerceAtLeast(0f) * INDICATOR_MAX_DISTANCE_DP

    private fun calculateContentTranslationY(distanceFraction: Float): Float =
        distanceFraction.coerceIn(0f, MAX_OVERSTRETCH_CEILING) * CONTENT_OVERSTRETCH_MAX_DP

    private fun calculateOverstretchScaleY(
        distanceFraction: Float,
        isSyncing: Boolean,
        isDismissingAfterRefresh: Boolean = false
    ): Float {
        val clampedProgress = distanceFraction.coerceIn(0f, MAX_OVERSTRETCH_CEILING)
        val relaxation = if (isSyncing || isDismissingAfterRefresh) 0f else 1f
        return 1f + (clampedProgress * SCALE_FACTOR * relaxation)
    }

    private fun calculateWaveTargets(
        pullFraction: Float,
        isRefreshing: Boolean,
        isDismissing: Boolean
    ): PullWaveTargets {
        val phase = resolvePullWavePhase(
            distanceFraction = pullFraction,
            isRefreshing = isRefreshing,
            isDismissing = isDismissing
        )
        return computePullWaveTargets(phase)
    }

    private fun calculateWavyBarTopClearanceDp(isTopBarVisible: Boolean): Float =
        if (isTopBarVisible) {
            PullToRefreshDefaults.TopBarShownClearance.value
        } else {
            PullToRefreshDefaults.TopBarHiddenClearance.value
        }

    private fun calculateWaveCapInsets(
        widthPx: Float,
        strokeWidthPx: Float
    ): Pair<Float, Float> {
        val capRadius = strokeWidthPx / 2f
        val startX = capRadius + 1f
        val endX = (widthPx - capRadius - 1f).coerceAtLeast(startX)
        return startX to endX
    }

    private fun calculateHermiteEnvelope(distance: Float, taperDistance: Float): Float {
        if (taperDistance <= 0f) return 1f
        val s = (distance / taperDistance).coerceIn(0f, 1f)
        return s * s * (3f - 2f * s)
    }

    @Test
    fun idleState_hasZeroDisplacementAndUnitScale() {
        assertEquals(0f, calculateIndicatorBottom(0f), 0.001f)
        assertEquals(0f, calculateContentTranslationY(0f), 0.001f)
        assertEquals(1f, calculateOverstretchScaleY(0f, isSyncing = false), 0.001f)
    }

    @Test
    fun duringPull_contentTranslationAlwaysExceedsIndicatorBottom() {
        val pullSteps = listOf(0.1f, 0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f)
        for (fraction in pullSteps) {
            val indicatorBottom = calculateIndicatorBottom(fraction)
            val contentY = calculateContentTranslationY(fraction)
            assertTrue(
                "Content top ($contentY dp) must exceed indicator bottom ($indicatorBottom dp)",
                contentY > indicatorBottom
            )
        }
    }

    @Test
    fun refreshingRestingState_providesCleanMarginAboveLayout() {
        val indicatorBottom = calculateIndicatorBottom(1.0f)
        val contentY = calculateContentTranslationY(1.0f)
        assertEquals(80f, indicatorBottom, 0.001f)
        assertEquals(96f, contentY, 0.001f)
        assertEquals(16f, contentY - indicatorBottom, 0.001f)
    }

    @Test
    fun pullOvershoot_isClampedAtCeiling() {
        val contentY = calculateContentTranslationY(2.5f)
        assertEquals(1.5f * CONTENT_OVERSTRETCH_MAX_DP, contentY, 0.001f)
        assertEquals(144f, contentY, 0.001f)
    }

    @Test
    fun elasticScale_stretchesDuringPullAndRelaxesWhenSyncingOrDismissing() {
        assertEquals(1.06f, calculateOverstretchScaleY(1.0f, isSyncing = false), 0.001f)
        assertEquals(1.09f, calculateOverstretchScaleY(1.5f, isSyncing = false), 0.001f)
        assertEquals(1.0f, calculateOverstretchScaleY(1.0f, isSyncing = true), 0.001f)
        assertEquals(
            1.0f,
            calculateOverstretchScaleY(0.8f, isSyncing = false, isDismissingAfterRefresh = true),
            0.001f
        )
    }

    @Test
    fun indicatorAlpha_fadesInDuringPull_holdsDuringRefresh_fadesOutOnCollapse() {
        assertEquals(
            0f,
            calculateWaveTargets(0f, isRefreshing = false, isDismissing = false).alpha,
            0.001f
        )
        assertEquals(
            0.5f,
            calculateWaveTargets(0.2f, isRefreshing = false, isDismissing = false).alpha,
            0.001f
        )
        assertEquals(
            1.0f,
            calculateWaveTargets(1.0f, isRefreshing = false, isDismissing = false).alpha,
            0.001f
        )
        assertEquals(
            1.0f,
            calculateWaveTargets(1.0f, isRefreshing = true, isDismissing = false).alpha,
            0.001f
        )
        assertEquals(
            0f,
            calculateWaveTargets(1.0f, isRefreshing = false, isDismissing = true).alpha,
            0.001f
        )
    }

    @Test
    fun waveAmplitude_scalesLinearlyFromFlatToMaxDuringPull() {
        val expected = listOf(
            0f to 0f,
            0.25f to 0.25f,
            0.5f to 0.5f,
            0.75f to 0.75f,
            1.0f to 1.0f,
            1.25f to 1.25f,
            1.5f to 1.5f,
            2.5f to 1.5f
        )
        for ((pull, amp) in expected) {
            assertEquals(
                amp,
                calculateWaveTargets(pull, isRefreshing = false, isDismissing = false).amplitude,
                0.001f
            )
        }
    }

    @Test
    fun waveAmplitude_holdsAtMaxDuringRefresh_flattensOnDismissal() {
        assertEquals(
            1.0f,
            calculateWaveTargets(0f, isRefreshing = true, isDismissing = false).amplitude,
            0.001f
        )
        assertEquals(
            0f,
            calculateWaveTargets(1.0f, isRefreshing = true, isDismissing = true).amplitude,
            0.001f
        )
    }

    @Test
    fun barHeight_bloomsProportionallyWithPull_andShrinksToZeroOnDismissal() {
        assertEquals(
            0f,
            calculateWaveTargets(0f, isRefreshing = false, isDismissing = false).heightDp,
            0.001f
        )
        assertEquals(
            4f,
            calculateWaveTargets(0.015f, isRefreshing = false, isDismissing = false).heightDp,
            0.2f
        )
        assertEquals(
            10f,
            calculateWaveTargets(0.5f, isRefreshing = false, isDismissing = false).heightDp,
            0.001f
        )
        assertEquals(
            16f,
            calculateWaveTargets(1.0f, isRefreshing = false, isDismissing = false).heightDp,
            0.001f
        )
        assertEquals(
            19f,
            calculateWaveTargets(1.25f, isRefreshing = false, isDismissing = false).heightDp,
            0.001f
        )
        assertEquals(
            22f,
            calculateWaveTargets(1.5f, isRefreshing = false, isDismissing = false).heightDp,
            0.001f
        )
        assertEquals(
            22f,
            calculateWaveTargets(2.5f, isRefreshing = false, isDismissing = false).heightDp,
            0.001f
        )
        assertEquals(
            16f,
            calculateWaveTargets(0f, isRefreshing = true, isDismissing = false).heightDp,
            0.001f
        )
        assertEquals(
            0f,
            calculateWaveTargets(1.0f, isRefreshing = true, isDismissing = true).heightDp,
            0.001f
        )
    }

    @Test
    fun overstretchReleaseToRefresh_preservesContinuousTransitionTargets() {
        val pulling = calculateWaveTargets(1.5f, isRefreshing = false, isDismissing = false)
        assertEquals(1.5f, pulling.amplitude, 0.001f)
        assertEquals(22f, pulling.heightDp, 0.001f)
        assertEquals(1.0f, pulling.alpha, 0.001f)

        val refreshing = calculateWaveTargets(1.5f, isRefreshing = true, isDismissing = false)
        assertEquals(1.0f, refreshing.amplitude, 0.001f)
        assertEquals(16f, refreshing.heightDp, 0.001f)
        assertEquals(1.0f, refreshing.alpha, 0.001f)

        // Release never resets opacity below 1.0 while transitioning from overstretch to refresh.
        assertEquals(pulling.alpha, refreshing.alpha, 0.001f)
        assertTrue(refreshing.amplitude > 0f && refreshing.amplitude < pulling.amplitude)
        assertTrue(refreshing.heightDp > 0f && refreshing.heightDp < pulling.heightDp)
    }

    @Test
    fun wavyProgressBarClearance_avoidsOverlapWithTopIslandBar() {
        val clearanceWithIsland = calculateWavyBarTopClearanceDp(isTopBarVisible = true)
        assertTrue(
            "Wavy bar top clearance ($clearanceWithIsland dp) must exceed island bottom (48 dp)",
            clearanceWithIsland >= 52f
        )
        val clearanceScrolled = calculateWavyBarTopClearanceDp(isTopBarVisible = false)
        assertEquals(4f, clearanceScrolled, 0.001f)
    }

    @Test
    fun waveCapInsets_guaranteeFullSemicircularCapsWithoutViewportClipping() {
        val widthPx = 800f
        val strokeWidthPx = 12f
        val capRadius = strokeWidthPx / 2f
        val (startX, endX) = calculateWaveCapInsets(widthPx, strokeWidthPx)

        assertTrue("Left cap boundary must not be clipped", startX - capRadius >= 0f)
        assertTrue("Right cap boundary must not be clipped", endX + capRadius <= widthPx)
    }

    @Test
    fun hermiteEnvelope_anchorsEndpointsToCenterline_andReachesFullUnitWaveInBody() {
        val taperDistance = 40f
        assertEquals(0f, calculateHermiteEnvelope(0f, taperDistance), 0.001f)
        assertEquals(0.5f, calculateHermiteEnvelope(20f, taperDistance), 0.001f)
        assertEquals(1.0f, calculateHermiteEnvelope(40f, taperDistance), 0.001f)
        assertEquals(1.0f, calculateHermiteEnvelope(100f, taperDistance), 0.001f)
    }
}
