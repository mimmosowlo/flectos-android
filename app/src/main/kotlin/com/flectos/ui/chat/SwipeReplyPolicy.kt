package com.flectos.ui.chat

import kotlin.math.abs

/**
 * Pure directional-lock, offset, and threshold logic for swipe-to-reply gestures.
 * Kept free of Compose/Android types so every invariant is unit-testable on the JVM.
 */
internal object SwipeReplyPolicy {
    const val DIRECTIONAL_BIAS = 1.25f
    const val MAX_OVERSHOOT_FACTOR = 1.25f
    const val DISARM_HYSTERESIS_FACTOR = 0.85f
    const val OVERSHOOT_RESISTANCE = 0.35f

    enum class DragLock {
        UNDECIDED,
        HORIZONTAL_REPLY,
        REJECTED,
    }

    fun decideLock(totalDx: Float, totalDy: Float, touchSlop: Float): DragLock {
        val safeSlop = touchSlop.coerceAtLeast(0f)
        if (abs(totalDx) <= safeSlop && abs(totalDy) <= safeSlop) {
            return DragLock.UNDECIDED
        }
        return if (totalDx > safeSlop && totalDx > abs(totalDy) * DIRECTIONAL_BIAS) {
            DragLock.HORIZONTAL_REPLY
        } else {
            DragLock.REJECTED
        }
    }

    fun computeVisualOffset(totalDx: Float, touchSlop: Float, thresholdPx: Float): Float {
        if (thresholdPx <= 0f) return 0f
        val safeSlop = touchSlop.coerceAtLeast(0f)
        val raw = (totalDx - safeSlop).coerceAtLeast(0f)
        val maxOffset = thresholdPx * MAX_OVERSHOOT_FACTOR
        if (raw <= thresholdPx) return raw
        val resisted = thresholdPx + (raw - thresholdPx) * OVERSHOOT_RESISTANCE
        return resisted.coerceAtMost(maxOffset)
    }

    fun isPastTriggerThreshold(
        offsetPx: Float,
        thresholdPx: Float,
        currentlyArmed: Boolean,
    ): Boolean {
        if (thresholdPx <= 0f) return false
        return if (currentlyArmed) {
            offsetPx >= thresholdPx * DISARM_HYSTERESIS_FACTOR
        } else {
            offsetPx >= thresholdPx
        }
    }
}
