package io.github.NotWayOut.MIUINavBar.hook

import android.content.SharedPreferences
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_ANIM
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class HandleConfigRefreshTest {
    private class MainQueue {
        var now = 0L
        var isMain = false
        val dispatched = ArrayDeque<() -> Unit>()
        val scheduled = mutableListOf<Pair<Long, Runnable>>()
        var acceptPost = true
        var posts = 0
        fun dispatch(block: () -> Unit) { if (isMain) block() else dispatched.addLast(block) }
        fun runMain(block: () -> Unit) {
            val previous = isMain
            isMain = true
            try { block() } finally { isMain = previous }
        }
        fun drainMain() = runMain { while (dispatched.isNotEmpty()) dispatched.removeFirst()() }
        fun post(task: Runnable, delay: Long): Boolean {
            check(isMain)
            posts++
            if (acceptPost) scheduled += (now + delay) to task
            return acceptPost
        }
        fun advanceTo(time: Long) {
            now = time
            runMain {
                while (true) {
                    val next = scheduled.minByOrNull { it.first } ?: break
                    if (next.first > now) break
                    scheduled.remove(next)
                    next.second.run()
                }
            }
        }
    }

    /** A real SharedPreferences interface proxy, with NO write/editor methods available. */
    private class ReadOnlyPrefs(val main: MainQueue) {
        val values = mutableMapOf<String, Any>(KEY_HOME_HANDLE_ANIM to true)
        var reads = 0
        var fullReads = 0
        var registrations = 0
        var failRegistration = false
        var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        val prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getAll" -> { check(main.isMain) { "store read off main" }; reads++; fullReads++; HashMap(values) }
                "getBoolean" -> {
                    check(main.isMain) { "store read off main" }
                    reads++
                    val key = args!![0] as String
                    assertEquals(KEY_HOME_HANDLE_ANIM, key)
                    (values[key] ?: args[1]) as Boolean
                }
                "registerOnSharedPreferenceChangeListener" -> {
                    registrations++
                    if (failRegistration) throw IllegalStateException("listener unavailable")
                    listener = args!![0] as SharedPreferences.OnSharedPreferenceChangeListener
                    null
                }
                else -> error("Read-only store: unexpected ${method.name}")
            }
        } as SharedPreferences
        fun notify(key: String?) = listener!!.onSharedPreferenceChanged(prefs, key)
    }

    private class Handle {
        var dark = 1
        var light = 2
        var paintedDark = 1
        var paintedLight = 2
        var paintedIntensity = 0f
        var onSet: (Float) -> Unit = {}
        fun setDarkIntensity(value: Float) {
            onSet(value)
            paintedDark = dark
            paintedLight = light
            paintedIntensity = value
        }
    }

    private class Fixture {
        val main = MainQueue()
        val store = ReadOnlyPrefs(main)
        val errors = mutableListOf<Throwable>()
        val enabledReads = mutableListOf<Boolean>()
        var dirty = 0
        var refreshes = 0
        var handleReady = true
        var dragging = false
        var systemHidden = false
        var current: Handle? = null
        val colors = HandleColorState<Handle>(
            readColors = { it.dark to it.light },
            writeColors = { view, dark, light -> view.dark = dark; view.light = light },
            repaint = { view, intensity -> view.setDarkIntensity(intensity) },
            onFailure = errors::add,
            elapsedMillis = { main.now },
        )
        val updates = HandleConfigRefresh(
            prefs = store.prefs,
            onMain = main::dispatch,
            postDelayed = main::post,
            markDirty = { check(main.isMain); dirty++ },
            onEnabled = { check(main.isMain); enabledReads += it; colors.setEnabled(it) },
            refresh = {
                check(main.isMain)
                refreshes++
                if (handleReady && !dragging && !systemHidden) current?.let { colors.apply(it, true) { 3 to 4 } }
            },
            onRegistrationFailure = errors::add,
        )
        fun seedHandle(intensity: Float = 0.4f): Handle = Handle().also { view ->
            main.runMain {
                colors.setEnabled(true)
                colors.onIntensity(view, intensity, main::dispatch) { colors.apply(view) { 3 to 4 } }
            }
            view.onSet = { value ->
                val onMainThread = main.isMain
                // The same entry capture/dispatch helper is wired to the real hook and store.
                colors.onIntensity(view, value, main::dispatch) {
                    updates.reconcileEnabled()
                    colors.apply(view, repaintNow = !onMainThread) { 3 to 4 }
                }
            }
            current = view
        }
        fun assertRestored(view: Handle, intensity: Float = 0.4f) {
            assertFalse(colors.isTinted(view))
            assertEquals(1, view.dark)
            assertEquals(2, view.light)
            assertEquals(1, view.paintedDark)
            assertEquals(2, view.paintedLight)
            assertEquals(intensity, view.paintedIntensity, 0f)
        }
    }

    @Test fun realMasterKeyListenerDispatchesAndReadsTheLatestStoreOnlyOnMain() {
        val f = Fixture()
        val view = f.seedHandle()
        assertTrue(f.updates.register())
        assertEquals(1, f.store.registrations)
        f.store.values[KEY_HOME_HANDLE_ANIM] = false
        f.store.notify(KEY_HOME_HANDLE_ANIM) // Remote/binder callback, NOT on main.
        assertEquals(0, f.store.reads)
        assertEquals(0, f.dirty)
        f.store.values[KEY_HOME_HANDLE_ANIM] = true // Supersedes the notification before main dispatch.
        f.main.drainMain()
        assertEquals(listOf(true), f.enabledReads)
        assertTrue(f.colors.isTinted(view))
        assertEquals(1, f.dirty)
        assertEquals(1, f.main.posts)
        assertEquals(0, f.refreshes)
    }

    @Test fun nullClearNotificationRestoresAllViewsBeforeAnyDelayedAnimation() {
        val f = Fixture()
        val old = f.seedHandle(0.2f)
        val current = f.seedHandle(0.8f)
        f.handleReady = false
        f.dragging = true
        f.systemHidden = true
        assertTrue(f.updates.register())
        f.store.values.clear()
        f.store.notify(null)
        f.main.drainMain()
        f.assertRestored(old, 0.2f)
        f.assertRestored(current, 0.8f)
        assertEquals(0, f.refreshes)
        f.main.advanceTo(50L)
        assertEquals(1, f.refreshes)
        f.assertRestored(old, 0.2f)
        f.assertRestored(current, 0.8f)
    }

    @Test fun colorRestoreIsIndependentOfEachAnimationReadinessGate() {
        repeat(3) { gate ->
            val f = Fixture()
            val view = f.seedHandle()
            when (gate) { 0 -> f.handleReady = false; 1 -> f.dragging = true; 2 -> f.systemHidden = true }
            f.updates.register()
            f.store.values[KEY_HOME_HANDLE_ANIM] = false
            f.store.notify(KEY_HOME_HANDLE_ANIM)
            f.main.drainMain()
            f.assertRestored(view)
        }
    }

    @Test fun burstInvalidationsKeepTheFirstFiftyMillisecondDeadline() {
        val f = Fixture()
        f.updates.register()
        repeat(100) { f.store.notify("home_handle_setting_transdegree_normal") }
        f.main.drainMain()
        assertEquals(1, f.main.posts)
        assertEquals(50L, f.main.scheduled.single().first)
        f.main.advanceTo(49L)
        repeat(100) { f.store.notify(null) }
        f.main.drainMain()
        assertEquals(1, f.main.posts)
        assertEquals(50L, f.main.scheduled.single().first)
        f.main.advanceTo(50L)
        assertEquals(1, f.refreshes)
        assertTrue(f.main.scheduled.isEmpty())
    }

    @Test fun theNextBurstGetsANewDeadlineAfterThePreviousTaskRuns() {
        val f = Fixture()
        f.updates.invalidate()
        f.main.drainMain()
        f.main.advanceTo(50L)
        f.updates.invalidate()
        f.main.drainMain()
        assertEquals(100L, f.main.scheduled.single().first)
        f.main.advanceTo(100L)
        assertEquals(2, f.refreshes)
    }

    @Test fun delayedRefreshRereadsLatestStoreInsteadOfCapturingTheInvalidationValue() {
        val f = Fixture()
        val view = f.seedHandle()
        f.store.values[KEY_HOME_HANDLE_ANIM] = false
        f.updates.invalidate()
        f.main.drainMain()
        f.assertRestored(view)
        f.store.values[KEY_HOME_HANDLE_ANIM] = true // No second callback before the existing task.
        f.main.advanceTo(50L)
        assertEquals(listOf(false, true), f.enabledReads)
        assertTrue(f.colors.isTinted(view))
        assertEquals(3, view.paintedDark)
        assertEquals(4, view.paintedLight)
    }

    @Test fun invalidationAndBlurRequestCoalesceButOnlyConfigMarksSettingsDirty() {
        val f = Fixture()
        val view = f.seedHandle()
        f.store.values[KEY_HOME_HANDLE_ANIM] = false
        f.updates.request() // The production blur receiver uses this path, with no config values.
        f.main.drainMain()
        assertEquals(0, f.dirty)
        f.assertRestored(view)
        f.updates.invalidate() // Same path as the config receiver and actual preference listener.
        f.main.drainMain()
        assertEquals(1, f.dirty)
        assertEquals(1, f.main.posts)
        f.main.advanceTo(50L)
        f.assertRestored(view)
    }

    @Test fun registrationFailureIsReportedAndBroadcastFallbackStillWorks() {
        val f = Fixture()
        val view = f.seedHandle()
        f.store.failRegistration = true
        assertFalse(f.updates.register())
        assertEquals(1, f.errors.size)
        assertNull(f.store.listener)
        f.store.values[KEY_HOME_HANDLE_ANIM] = false
        f.updates.invalidate()
        f.main.drainMain()
        f.assertRestored(view)
    }

    @Test fun failedSchedulingDoesNotLeaveTheCoalescerPermanentlyPending() {
        val f = Fixture()
        f.main.acceptPost = false
        f.updates.invalidate()
        f.main.drainMain()
        assertTrue(f.main.scheduled.isEmpty())
        f.main.acceptPost = true
        f.updates.invalidate()
        f.main.drainMain()
        assertEquals(2, f.main.posts)
        assertEquals(1, f.main.scheduled.size)
        f.main.advanceTo(50L)
        assertEquals(1, f.refreshes)
    }

    @Test fun latestMasterReadAlsoGatesSettersWithNoListenerOrBroadcast() {
        val f = Fixture()
        val old = f.seedHandle(0.3f)
        val current = f.seedHandle(0.6f)
        f.store.values[KEY_HOME_HANDLE_ANIM] = false
        f.main.runMain { current.setDarkIntensity(0.9f) }
        f.assertRestored(old, 0.3f)
        f.assertRestored(current, 0.9f)
        f.main.runMain { current.setDarkIntensity(0.7f) }
        f.assertRestored(current, 0.7f)
    }

    @Test fun colorReconciliationReadsOnlyTheMasterWithoutCopyingEverySetting() {
        val f = Fixture()
        val view = f.seedHandle(0.4f)
        f.main.runMain {
            repeat(10) { assertTrue(f.updates.reconcileEnabled()) }
            f.store.values[KEY_HOME_HANDLE_ANIM] = "true"
            assertFalse(f.updates.reconcileEnabled())
            f.assertRestored(view)
        }
        assertEquals(11, f.store.reads)
        assertEquals(0, f.store.fullReads)
    }

    @Test fun malformedMasterValueFailsClosedEvenWhenAnUnrelatedKeyChanges() {
        val f = Fixture()
        val view = f.seedHandle()
        f.updates.register()
        f.store.values[KEY_HOME_HANDLE_ANIM] = "true"
        f.store.notify("unrelated_key")
        f.main.drainMain()
        f.assertRestored(view)
        assertEquals(listOf(false), f.enabledReads)
    }

    @Test fun staleSetterIsRejectedBeforeStoreRefreshAndMasterDisableRestoresLatestIntensity() {
        val f = Fixture()
        val view = f.seedHandle(0.4f)
        view.setDarkIntensity(0.1f) // Hook entry captures while this fake binder thread queues.
        assertEquals(1, f.main.dispatched.size)
        f.main.runMain { view.setDarkIntensity(0.9f) }
        val reads = f.store.reads
        f.main.drainMain()
        assertEquals(reads, f.store.reads) // The rejected callback cannot even reconcile config.
        assertEquals(0.9f, view.paintedIntensity, 0f)
        f.store.values[KEY_HOME_HANDLE_ANIM] = false
        f.updates.invalidate()
        f.main.drainMain()
        f.assertRestored(view, 0.9f)
        f.main.advanceTo(50L)
        f.assertRestored(view, 0.9f)
    }
}
