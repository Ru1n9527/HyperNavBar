package io.github.NotWayOut.MIUINavBar.animation

import io.github.NotWayOut.MIUINavBar.animation.BlurRadiusPolicy.Frame
import org.junit.Assert.*
import org.junit.Test

class BlurRadiusPolicyTest {
    @Test fun exactTargetsIncludingSingleUnitAndNonMultiplesOfTen() {
        val policy = BlurRadiusPolicy()
        val writes = mutableListOf<Int>()
        val targets = listOf(0, 1, 9, 10, 15, 29, 35, 39, 50, 99, 100, 1, 0)
        for (degree in targets) {
            val transition = requireNotNull(policy.start(degree) { writes += it })
            assertEquals(Frame.SKIPPED, policy.frame(transition, 0f) { writes += it })
            policy.frame(transition, 1f) { writes += it }
            assertEquals(degree, writes.last())
            assertEquals(Frame.SKIPPED, policy.frame(transition, 1f) { writes += it })
        }
        assertEquals(targets, writes)
    }

    @Test fun intermediateFramesUseNearestIntegerAndSkipRepeatedRadii() {
        val policy = BlurRadiusPolicy()
        val writes = mutableListOf<Int>()
        val up = requireNotNull(policy.start(15) { writes += it })
        for (step in 0..100) policy.frame(up, step / 100f) { writes += it }
        assertEquals((0..15).toList(), writes)
        val down = requireNotNull(policy.start(0) { writes += it })
        assertEquals(Frame.APPLIED, policy.frame(down, 0.5f) { writes += it })
        assertEquals(8, writes.last())
        assertEquals(Frame.SKIPPED, policy.frame(down, 0.49f) { writes += it })
        assertEquals(8, BlurRadiusPolicy.atFraction(0, 15, 0.5f))
        assertEquals(1, BlurRadiusPolicy.atFraction(0, 1, 0.5f))
    }

    @Test fun cancelAndRedirectRetainOnlySuccessfullyDrawnFrames() {
        val policy = BlurRadiusPolicy()
        val writes = mutableListOf<Int>()
        val first = requireNotNull(policy.start(99) { writes += it })
        policy.frame(first, 0.5f) { writes += it }
        policy.cancel()
        assertEquals(Frame.SKIPPED, policy.frame(first, 1f) { writes += it })
        val second = requireNotNull(policy.start(10) { writes += it })
        assertEquals(50, second.from)
        policy.frame(second, 0.5f) { writes += it }
        val third = requireNotNull(policy.start(39) { writes += it })
        assertEquals(30, third.from)
        assertEquals(Frame.SKIPPED, policy.frame(second, 1f) { writes += it })
        policy.frame(third, 1f) { writes += it }
        assertEquals(listOf(0, 50, 30, 39), writes)
        policy.reset()
        assertFalse(policy.active)
        assertEquals(Frame.SKIPPED, policy.frame(third, 0f) { writes += it })
        assertEquals(0, requireNotNull(policy.start(35) { writes += it }).from)
        assertEquals(0, writes.last())
    }

    @Test fun setupOrWriteFailureDropsMaterialAndInvalidatesRemainingFrames() {
        val policy = BlurRadiusPolicy()
        assertNull(policy.start(29) { error("setup failed") })
        assertFalse(policy.active)
        val transition = requireNotNull(policy.start(29) {})
        assertEquals(Frame.APPLIED, policy.frame(transition, 0.25f) {})
        var attempts = 0
        val fail: (Int) -> Unit = { attempts++; error("write failed") }
        assertEquals(Frame.FAILED, policy.frame(transition, 0.5f, fail))
        assertFalse(policy.active)
        assertEquals(Frame.SKIPPED, policy.frame(transition, 1f, fail))
        assertEquals(1, attempts)
        assertEquals(0.71f, BlurRadiusPolicy.alpha(transition.to), 0.00001f)
        val retry = requireNotNull(policy.start(9) {})
        assertEquals(0, retry.from)
        assertTrue(policy.active)
        assertEquals(Frame.APPLIED, policy.frame(retry, 1f) {})
    }

    @Test fun invalidInputsAreBoundedBeforeSubtractionAndInterpolation() {
        assertEquals(1f, BlurRadiusPolicy.alpha(Int.MIN_VALUE), 0f)
        assertEquals(0f, BlurRadiusPolicy.alpha(Int.MAX_VALUE), 0f)
        assertEquals(0, BlurRadiusPolicy.target(Int.MIN_VALUE))
        assertEquals(100, BlurRadiusPolicy.target(Int.MAX_VALUE))
        assertEquals(50, BlurRadiusPolicy.atFraction(Int.MIN_VALUE, Int.MAX_VALUE, 0.5f))
        assertEquals(100, BlurRadiusPolicy.atFraction(101, -1, -0.1f))
        assertEquals(0, BlurRadiusPolicy.atFraction(101, -1, 1.1f))
        for (fraction in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            assertEquals(35, BlurRadiusPolicy.atFraction(35, 39, fraction))
        }
    }
}
