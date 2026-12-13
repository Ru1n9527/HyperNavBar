package io.github.NotWayOut.MIUINavBar.animation

import kotlin.math.roundToInt

/** Radius values stay in actual MIUI units, including the last successfully applied frame. */
internal class BlurRadiusPolicy {
    companion object {
        fun target(transDegree: Int): Int = transDegree.coerceIn(0, 100)
        fun alpha(transDegree: Int): Float = 1f - target(transDegree) / 100f

        fun atFraction(from: Int, to: Int, fraction: Float): Int {
            val start = target(from)
            val progress = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
            return (start + (target(to) - start) * progress).roundToInt()
        }
    }

    class Transition internal constructor(val from: Int, val to: Int)
    enum class Frame { SKIPPED, APPLIED, FAILED }

    private var running: Transition? = null
    private var current = 0
    var active = false
        private set

    /** Reuse the current material on a redirect, including its already-applied radius. */
    fun start(degree: Int, enable: (Int) -> Unit): Transition? {
        cancel()
        if (!active && runCatching { enable(current) }.isFailure) return null
        active = true
        return Transition(current, target(degree)).also { running = it }
    }

    fun frame(transition: Transition, fraction: Float, write: (Int) -> Unit): Frame {
        if (transition !== running) return Frame.SKIPPED
        val radius = atFraction(transition.from, transition.to, fraction)
        if (radius == current) return Frame.SKIPPED
        if (runCatching { write(radius) }.isFailure) {
            reset()
            return Frame.FAILED
        }
        current = radius
        return Frame.APPLIED
    }

    /** Cancelling a running animator keeps its last radius for the next target. */
    fun cancel() { running = null }

    fun reset() {
        cancel()
        current = 0
        active = false
    }
}
