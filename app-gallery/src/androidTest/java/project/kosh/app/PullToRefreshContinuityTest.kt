package project.kosh.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import project.kosh.feature.gallery.ui.PullToRefreshScaffold

@RunWith(AndroidJUnit4::class)
class PullToRefreshContinuityTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun overstretchPullReleaseAndDismiss_transitionsContinuouslyWithoutSnapBack() {
        var isRefreshing by mutableStateOf(false)
        var refreshCalls = 0

        composeRule.setContent {
            PullToRefreshScaffold(
                isRefreshing = isRefreshing,
                onRefresh = {
                    refreshCalls++
                    isRefreshing = true
                }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .testTag("pull_content")
                )
            }
        }

        val density = composeRule.density
        val minNominalPx = with(density) { 12.dp.toPx() }
        val overstretchMinPx = with(density) { 17.dp.toPx() }

        composeRule.mainClock.autoAdvance = false

        // Drag far enough downward to exceed 1.0x threshold and enter overstretch.
        composeRule.onNodeWithTag("pull_content").performTouchInput {
            down(Offset(centerX, 100f))
            moveBy(Offset(0f, 1200f))
        }
        repeat(6) {
            composeRule.mainClock.advanceTimeByFrame()
        }

        val pullHeightPx = readWaveBarHeightPx()
        assertTrue(
            "Expected overstretch wave bar height > 17dp ($overstretchMinPx px), " +
                "got $pullHeightPx px",
            pullHeightPx > overstretchMinPx
        )

        // Release finger -> enters Refreshing phase.
        composeRule.onNodeWithTag("pull_content").performTouchInput { up() }
        repeat(20) {
            composeRule.mainClock.advanceTimeByFrame()
            val h = readWaveBarHeightPx()
            assertTrue(
                "Wave bar height dipped below 12dp during release/refresh transition: $h px",
                h >= minNominalPx
            )
        }
        assertTrue("Expected onRefresh to trigger on release", refreshCalls == 1)

        // Hold refresh past 600ms minimum display, then complete refresh.
        repeat(45) { composeRule.mainClock.advanceTimeByFrame() }
        isRefreshing = false
        composeRule.mainClock.advanceTimeByFrame()

        // Sample every frame during dismissal: height must decrease monotonically (allow 1px
        // rounding jitter) and NEVER snap back up after shrinking.
        var minSeenDuringDismiss = Float.MAX_VALUE
        var maxReboundPx = 0f
        repeat(30) {
            composeRule.mainClock.advanceTimeByFrame()
            val h = readWaveBarHeightPx()
            if (h < minSeenDuringDismiss) {
                minSeenDuringDismiss = h
            } else if (h > minSeenDuringDismiss) {
                maxReboundPx = maxOf(maxReboundPx, h - minSeenDuringDismiss)
            }
        }

        val maxAllowedJitterPx = with(density) { 2.dp.toPx() }
        assertTrue(
            "Dismissal snapped back upward by $maxReboundPx px (min=$minSeenDuringDismiss)",
            maxReboundPx <= maxAllowedJitterPx
        )
    }

    @Test
    fun repullDuringDismiss_preservesActiveRefreshingStateWithoutClobber() {
        var isRefreshing by mutableStateOf(false)
        var refreshCalls = 0

        composeRule.setContent {
            PullToRefreshScaffold(
                isRefreshing = isRefreshing,
                onRefresh = {
                    refreshCalls++
                    isRefreshing = true
                }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .testTag("pull_content")
                )
            }
        }

        composeRule.mainClock.autoAdvance = false

        // Trigger first refresh and complete external flag after minimum display window.
        composeRule.onNodeWithTag("pull_content").performTouchInput {
            down(Offset(centerX, 100f))
            moveBy(Offset(0f, 1200f))
        }
        repeat(6) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.onNodeWithTag("pull_content").performTouchInput { up() }

        repeat(45) { composeRule.mainClock.advanceTimeByFrame() }
        isRefreshing = false
        // Advance past animateToHidden() so state.isAnimating is false while executeRefresh
        // is still inside its DISMISS_DURATION_MS window.
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }

        // Re-pull immediately while dismissal is still in progress.
        composeRule.onNodeWithTag("pull_content").performTouchInput {
            down(Offset(centerX, 100f))
            moveBy(Offset(0f, 1200f))
        }
        repeat(6) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.onNodeWithTag("pull_content").performTouchInput { up() }
        repeat(15) { composeRule.mainClock.advanceTimeByFrame() }

        val minNominalPx = with(composeRule.density) { 12.dp.toPx() }
        val activeHeightPx = readWaveBarHeightPx()
        assertTrue("Expected second refresh trigger, got $refreshCalls", refreshCalls == 2)
        assertTrue(
            "Second refresh wave height clobbered by prior dismiss: $activeHeightPx px",
            activeHeightPx >= minNominalPx
        )
    }

    private fun readWaveBarHeightPx(): Float {
        val nodes = composeRule.onAllNodesWithTag("pull_refresh_wave_bar")
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
        if (nodes.isEmpty()) return 0f
        return nodes.first().boundsInRoot.height
    }
}
