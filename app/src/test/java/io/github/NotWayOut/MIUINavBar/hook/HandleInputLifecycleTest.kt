package io.github.NotWayOut.MIUINavBar.hook

import org.junit.Assert.*
import org.junit.Test

class HandleInputLifecycleTest {
    private class Fixture {
        val inflater = Any()
        val handle = Any()
        val observed = mutableListOf<Any>()
        val bound = mutableListOf<Any>()
        val cleared = mutableListOf<Any>()
        val registrations = mutableListOf<(Int) -> Unit>()
        val removals = mutableListOf<(Int) -> Unit>()
        val events = mutableListOf<Pair<Int, Long>>()
        val failures = mutableListOf<Throwable>()
        var duringRegister: (() -> Unit)? = null
        var failStart = false
        var failStop = false
        val lifecycle = HandleInputLifecycle<Any, Int>(
            bind = { bound += it },
            clear = { cleared += it },
            register = { _, listener ->
                registrations += listener
                listener(-1) // a synchronous callback during registration cannot leak through
                duringRegister?.invoke()
                if (failStart) error("registration failed")
            },
            unregister = { listener ->
                removals += listener
                listener(-2) // likewise, a last event during dispose must be ignored
                if (failStop) error("cleanup failed")
            },
            onInput = { event, epoch -> events += event to epoch },
            onFailure = { failures += it },
        )

        fun observe(view: Any = inflater, display: Int? = 0): Boolean =
            lifecycle.observe(view, display) { observed += it }

        fun attach(view: Any = inflater, next: Any? = handle, mode: Int? = 2) {
            if (observe(view)) lifecycle.update(view, mode) { next }
        }
    }

    @Test fun constructorAndInflateInEitherOrderInstallOnlyOneObserverAndOneRegistration() {
        for (inflateFirst in listOf(false, true)) {
            val f = Fixture()
            if (inflateFirst) f.attach() else f.observe()
            if (inflateFirst) f.observe() else f.attach()
            repeat(5) { f.attach() }
            assertEquals(listOf(f.inflater), f.observed)
            assertEquals(listOf(f.handle), f.bound)
            assertEquals(1, f.registrations.size)
            assertTrue(f.removals.isEmpty())
            assertTrue(f.events.isEmpty())
        }
    }

    @Test fun gesturesButtonsGesturesOnSameInflaterReleaseAndRecreateExactlyOnce() {
        val f = Fixture()
        f.attach(mode = 0)
        assertTrue(f.registrations.isEmpty())
        repeat(6) { index ->
            f.attach()
            f.attach()
            val callback = f.registrations[index]
            val epoch = f.lifecycle.generation
            callback(index)
            assertEquals(index to epoch, f.events.last())
            f.attach(mode = 0)
            f.attach(mode = 0)
            assertNull(f.lifecycle.handle)
            assertNotEquals(epoch, f.lifecycle.generation)
            assertSame(callback, f.removals[index])
            callback(100)
        }
        f.attach()
        f.registrations.dropLast(1).forEach { it(200) }
        assertEquals((0..5).toList(), f.events.map { it.first })
        assertEquals(7, f.registrations.size)
        assertEquals(6, f.removals.size)
        assertEquals(List(6) { f.handle }, f.cleared)
        assertSame(f.handle, f.lifecycle.handle)
    }

    @Test fun newerLayoutRejectsLateOldDetachAndInflationIncludingThreeButtons() {
        val f = Fixture()
        f.attach()
        val freshInflater = Any()
        val freshHandle = Any()
        f.observe(freshInflater) // an unattached replacement cannot take over yet
        assertSame(f.handle, f.lifecycle.handle)
        f.attach(freshInflater, freshHandle)
        f.lifecycle.detach(f.inflater)
        f.attach(mode = 0)
        f.attach()
        f.registrations.first()(1)
        f.registrations.last()(2)
        assertEquals(listOf(2), f.events.map { it.first })
        assertEquals(listOf(f.handle), f.cleared)
        assertEquals(2, f.registrations.size)
        assertEquals(1, f.removals.size)
        assertSame(freshHandle, f.lifecycle.handle)
        f.attach(freshInflater, mode = 0)
        f.attach()
        assertNull(f.lifecycle.handle)
    }

    @Test fun sameInflaterReplacingItsHandleDiscardsOldInputEpochAndCanReattach() {
        val f = Fixture()
        f.attach()
        f.registrations.single()(1)
        val queuedEpoch = f.events.single().second
        val replacement = Any()
        f.attach(next = replacement)
        assertNotEquals(queuedEpoch, f.lifecycle.generation)
        f.registrations.first()(2)
        f.lifecycle.detach(f.inflater)
        f.lifecycle.detach(f.inflater)
        assertNull(f.lifecycle.handle)
        f.attach(next = replacement)
        f.registrations[1](3)
        f.registrations.last()(4)
        assertEquals(listOf(1, 4), f.events.map { it.first })
        assertEquals(listOf(f.handle, replacement), f.cleared)
        assertEquals(3, f.registrations.size)
        assertEquals(2, f.removals.size)
    }

    @Test fun failuresRemainRetryableWithoutRebindingTheViewOrRevivingAnOldProxy() {
        val f = Fixture()
        f.failStart = true
        f.attach()
        assertSame(f.handle, f.lifecycle.handle)
        assertSame(f.registrations.first(), f.removals.single())
        f.failStart = false
        f.attach()
        f.attach()
        assertEquals(1, f.bound.size)
        f.registrations.first()(1)
        f.registrations.last()(2)
        f.failStop = true
        f.attach(mode = 0)
        assertNull(f.lifecycle.handle)
        f.attach()
        f.registrations[1](3)
        f.registrations.last()(4)
        assertEquals(listOf(2, 4), f.events.map { it.first })
        assertEquals(2, f.failures.size)
        assertEquals(3, f.registrations.size)
        assertEquals(2, f.removals.size)
    }

    @Test fun synchronousReconciliationCannotDoubleRegisterOrResurrectAnAttempt() {
        val f = Fixture()
        f.duringRegister = {
            f.duringRegister = null
            f.attach()
            f.attach(mode = 0)
            f.attach()
        }
        f.attach()
        f.attach()
        assertEquals(2, f.registrations.size)
        f.registrations.first()(1)
        f.registrations.last()(2)
        assertEquals(listOf(2), f.events.map { it.first })
        assertTrue(f.removals.all { it === f.registrations.first() })
        assertSame(f.handle, f.lifecycle.handle)
    }

    @Test fun missingOrUnreadableHandleAndUnknownModeClearOldOwnership() {
        val f = Fixture()
        f.attach()
        f.attach(next = null)
        assertNull(f.lifecycle.handle)
        f.attach()
        f.lifecycle.update(f.inflater, 2) { error("layout not ready") }
        assertNull(f.lifecycle.handle)
        assertEquals(1, f.failures.size)
        for (mode in listOf(null, 0, 1, 3)) {
            f.attach()
            f.lifecycle.update(f.inflater, mode) { error("unexpected lookup") }
            assertNull(f.lifecycle.handle)
        }
        assertEquals(1, f.failures.size)
        assertEquals(f.registrations, f.removals)
    }

    private class DirectInflater {
        fun onNavigationModeChanged(mode: Int) = mode
    }
    private class HyperInflater {
        val mListener = Listener(this)
        class Listener(inflater: HyperInflater) {
            val mSelf = java.lang.ref.WeakReference(inflater)
            fun onNavigationModeChanged(mode: Int) = mode
        }
    }

    @Test fun modeCallbacksResolveDirectAndWeakListenerOwnersWithoutRetainingViews() {
        val direct = DirectInflater()
        val first = requireNotNull(NavigationModeCallback.resolve(direct.javaClass))
        assertSame(direct.javaClass, first.method.declaringClass)
        assertSame(direct, first.inflater(direct))
        val hyper = HyperInflater()
        val second = requireNotNull(NavigationModeCallback.resolve(hyper.javaClass))
        assertSame(hyper.mListener.javaClass, second.method.declaringClass)
        assertSame(hyper, second.inflater(hyper.mListener))
        hyper.mListener.mSelf.clear()
        assertNull(second.inflater(hyper.mListener))
        assertNull(NavigationModeCallback.resolve(Any::class.java))
    }

    @Test fun lateBarRotationCannotInterruptANewerLayoutOrGesture() {
        val f = Fixture()
        f.attach()
        val epoch = f.lifecycle.generation
        assertTrue(f.lifecycle.acceptsBar(f.inflater, epoch))
        val current = Any()
        f.attach(current, Any())
        val nextEpoch = f.lifecycle.generation
        assertFalse(f.lifecycle.acceptsBar(f.inflater, nextEpoch))
        assertFalse(f.lifecycle.acceptsBar(current, epoch))
        assertFalse(f.lifecycle.acceptsBar(null, epoch))
        assertTrue(f.lifecycle.acceptsBar(current, nextEpoch))
        f.attach(current, Any())
        assertFalse(f.lifecycle.acceptsBar(current, nextEpoch))
    }

    @Test fun gesturalBackgroundCanBeAppliedBeforeChildAttachButNeverInButtonMode() {
        val f = Fixture()
        f.observe()
        for (mode in 0..5) {
            assertEquals(mode in 1..4, f.lifecycle.replaceBackground(2, 0, mode))
            assertFalse(f.lifecycle.replaceBackground(0, 0, mode))
            assertFalse(f.lifecycle.replaceBackground(2, 1, mode))
        }
        assertFalse(f.lifecycle.replaceBackground(null, 0, 2))
        f.attach()
        assertTrue(f.lifecycle.replaceBackground(null, 0, 2))
        assertFalse(f.lifecycle.replaceBackground(0, 0, 2))
        f.attach(mode = 0)
        assertFalse(f.lifecycle.replaceBackground(null, 0, 2))
    }

    @Test fun virtualOrUnknownDisplaysNeverAcquireOrReleasePrimaryOwnership() {
        val f = Fixture()
        f.attach()
        for (display in listOf(null, -1, 1, 42)) {
            val secondary = Any()
            assertFalse(f.observe(secondary, display))
            f.lifecycle.update(secondary, 2) { Any() }
            f.lifecycle.update(secondary, 0) { null }
            f.lifecycle.detach(secondary)
        }
        assertEquals(listOf(f.inflater), f.observed)
        assertSame(f.handle, f.lifecycle.handle)
        assertEquals(1, f.registrations.size)
        assertTrue(f.removals.isEmpty())
    }
}
