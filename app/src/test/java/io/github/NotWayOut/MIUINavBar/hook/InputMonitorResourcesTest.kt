package io.github.NotWayOut.MIUINavBar.hook

import org.junit.Assert.*
import org.junit.Test

class InputMonitorResourcesTest {
    class Resource(private val onDispose: () -> Unit) {
        fun dispose() = onDispose()
    }
    class Wrapper(@Suppress("unused") private val mReceiver: Resource)
    interface PointerListener
    class LegacyMonitor {
        val removed = mutableListOf<PointerListener>()
        fun unregisterPointerEventListener(listener: PointerListener) { removed += listener }
    }

    @Test fun disposeReleasesMonitorEvenAfterReceiverFailsAndClearsBothReferencesFirst() {
        val failures = mutableListOf<Throwable>()
        val calls = mutableListOf<String>()
        val resources = InputMonitorResources { failures += it }
        resources.receiver = Resource {
            if (resources.receiver == null && resources.monitor == null) calls += "receiver"
            error("dispose failed")
        }
        resources.monitor = Resource { calls += "monitor" }
        repeat(2) { resources.dispose() }
        assertEquals(listOf("receiver", "monitor"), calls)
        assertEquals(1, failures.size)
        assertNull(resources.monitor)
        assertNull(resources.receiver)
    }

    @Test fun partialInitializationAndWrappedReceiverBothCleanUp() {
        val resources = InputMonitorResources { throw it }
        val calls = mutableListOf<String>()
        resources.monitor = Resource { calls += "partial" }
        resources.dispose()
        resources.monitor = Resource { calls += "monitor" }
        resources.receiver = Wrapper(Resource { calls += "inner" })
        resources.dispose()
        assertEquals(listOf("partial", "inner", "monitor"), calls)
    }

    @Test fun legacyCleanupUsesExactProxyAndClearsTheStoredMonitorAndType() {
        val resources = InputMonitorResources { throw it }
        val monitor = LegacyMonitor()
        val proxy = object : PointerListener {}
        resources.legacyMonitor = monitor
        resources.legacyListenerClass = PointerListener::class.java
        resources.legacyListener = proxy
        repeat(2) { resources.dispose() }
        assertSame(proxy, monitor.removed.single())
        assertNull(resources.legacyMonitor)
        assertNull(resources.legacyListener)
        assertNull(resources.legacyListenerClass)
    }
}
