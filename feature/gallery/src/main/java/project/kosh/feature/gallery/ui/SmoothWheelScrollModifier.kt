package project.kosh.feature.gallery.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Intercepts mouse wheel scroll events and applies frame-aligned kinetic interpolation to
 * [gridState] without allocating per-composition `composed` factories.
 *
 * Scales raw wheel delta-Y by 64f to match touch fling inertia, then drains 35% of the remaining
 * delta per frame via [withFrameNanos] until it settles below 0.5f.
 */
fun Modifier.smoothWheelScroll(gridState: LazyGridState): Modifier =
    this then SmoothWheelScrollElement(gridState)

private data class SmoothWheelScrollElement(
    private val gridState: LazyGridState
) : ModifierNodeElement<SmoothWheelScrollNode>() {

    override fun create(): SmoothWheelScrollNode = SmoothWheelScrollNode(gridState)

    override fun update(node: SmoothWheelScrollNode) {
        node.gridState = gridState
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "smoothWheelScroll"
        properties["gridState"] = gridState
    }
}

private class SmoothWheelScrollNode(
    var gridState: LazyGridState
) : DelegatingNode() {

    private var targetScrollDelta = 0f
    private var scrollJob: Job? = null

    init {
        delegate(
            SuspendingPointerInputModifierNode {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Scroll) {
                            val deltaY = event.changes.fold(0f) { acc, change ->
                                acc + change.scrollDelta.y
                            } * WHEEL_DELTA_MULTIPLIER

                            if (deltaY != 0f) {
                                enqueueWheelDelta(deltaY)
                            }
                        }
                    }
                }
                return@SuspendingPointerInputModifierNode
            }
        )
    }

    private fun enqueueWheelDelta(deltaY: Float) {
        targetScrollDelta += deltaY
        if (scrollJob?.isActive == true) return

        scrollJob = coroutineScope.launch {
            while (abs(targetScrollDelta) > MIN_ACTIVE_DELTA) {
                val step = targetScrollDelta * FRAME_CONSUMPTION_RATIO
                targetScrollDelta -= step
                val consumed = gridState.dispatchRawDelta(step)
                if (abs(consumed) < MIN_CONSUMED_DELTA) {
                    targetScrollDelta = 0f
                    break
                }
                withFrameNanos { }
            }
            targetScrollDelta = 0f
        }
    }

    override fun onDetach() {
        scrollJob?.cancel()
        scrollJob = null
        targetScrollDelta = 0f
    }

    private companion object {
        const val WHEEL_DELTA_MULTIPLIER = 64f
        const val FRAME_CONSUMPTION_RATIO = 0.35f
        const val MIN_ACTIVE_DELTA = 0.5f
        const val MIN_CONSUMED_DELTA = 0.1f
    }
}
