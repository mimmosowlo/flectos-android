package com.flectos.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeReplyPolicyTest {

    @Test
    fun `decideLock waits inside touch slop`() {
        val slop = 16f
        assertEquals(SwipeReplyPolicy.DragLock.UNDECIDED, SwipeReplyPolicy.decideLock(0f, 0f, slop))
        assertEquals(SwipeReplyPolicy.DragLock.UNDECIDED, SwipeReplyPolicy.decideLock(16f, -12f, slop))
    }

    @Test
    fun `decideLock accepts only right swipe clearly dominating vertical motion`() {
        val slop = 16f
        assertEquals(
            SwipeReplyPolicy.DragLock.HORIZONTAL_REPLY,
            SwipeReplyPolicy.decideLock(40f, 10f, slop),
        )
        assertEquals(
            SwipeReplyPolicy.DragLock.REJECTED,
            SwipeReplyPolicy.decideLock(-40f, 0f, slop),
        )
        assertEquals(
            SwipeReplyPolicy.DragLock.REJECTED,
            SwipeReplyPolicy.decideLock(2f, 40f, slop),
        )
        assertEquals(
            SwipeReplyPolicy.DragLock.REJECTED,
            SwipeReplyPolicy.decideLock(30f, 28f, slop),
        )
    }

    @Test
    fun `computeVisualOffset tracks slop-adjusted drag and resists overshoot`() {
        val slop = 10f
        val threshold = 100f
        assertEquals(0f, SwipeReplyPolicy.computeVisualOffset(5f, slop, threshold), 0.001f)
        assertEquals(40f, SwipeReplyPolicy.computeVisualOffset(50f, slop, threshold), 0.001f)
        assertEquals(100f, SwipeReplyPolicy.computeVisualOffset(110f, slop, threshold), 0.001f)
        val slightOvershoot = SwipeReplyPolicy.computeVisualOffset(150f, slop, threshold)
        assertTrue(slightOvershoot > 100f && slightOvershoot < 125f)
        assertEquals(125f, SwipeReplyPolicy.computeVisualOffset(1000f, slop, threshold), 0.001f)
    }

    @Test
    fun `threshold uses hysteresis so swipe can be cancelled before release`() {
        val threshold = 100f
        assertFalse(SwipeReplyPolicy.isPastTriggerThreshold(99f, threshold, currentlyArmed = false))
        assertTrue(SwipeReplyPolicy.isPastTriggerThreshold(100f, threshold, currentlyArmed = false))
        assertTrue(SwipeReplyPolicy.isPastTriggerThreshold(90f, threshold, currentlyArmed = true))
        assertFalse(SwipeReplyPolicy.isPastTriggerThreshold(84f, threshold, currentlyArmed = true))
    }

    @Test
    fun `sequential swipe A then B then cancel then A preserves clean state transitions`() {
        val slop = 8f
        val threshold = 80f
        var replyTarget: String? = null

        fun simulateSwipe(id: String, dxValues: List<Float>, dy: Float = 0f, cancelled: Boolean = false) {
            var lock = SwipeReplyPolicy.DragLock.UNDECIDED
            var armed = false
            for (dx in dxValues) {
                if (lock == SwipeReplyPolicy.DragLock.UNDECIDED) {
                    lock = SwipeReplyPolicy.decideLock(dx, dy, slop)
                    if (lock == SwipeReplyPolicy.DragLock.REJECTED) break
                }
                if (lock == SwipeReplyPolicy.DragLock.HORIZONTAL_REPLY) {
                    val visual = SwipeReplyPolicy.computeVisualOffset(dx, slop, threshold)
                    armed = SwipeReplyPolicy.isPastTriggerThreshold(visual, threshold, armed)
                }
            }
            if (lock == SwipeReplyPolicy.DragLock.HORIZONTAL_REPLY && !cancelled && armed) {
                replyTarget = id
            }
        }

        simulateSwipe("A", listOf(4f, 20f, 60f, 100f))
        assertEquals("A", replyTarget)

        simulateSwipe("B", listOf(6f, 25f, 70f, 105f))
        assertEquals("B", replyTarget)

        // Cancelled swipe back below hysteresis must leave target unchanged.
        simulateSwipe("A", listOf(20f, 100f, 50f), cancelled = false)
        assertEquals("B", replyTarget)

        // Cancelled mid-gesture must also leave target unchanged.
        simulateSwipe("A", listOf(20f, 100f), cancelled = true)
        assertEquals("B", replyTarget)

        // Banner dismiss + fresh swipe on A.
        replyTarget = null
        simulateSwipe("A", listOf(15f, 65f, 110f))
        assertEquals("A", replyTarget)
    }
}
