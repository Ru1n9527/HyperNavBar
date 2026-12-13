package io.github.NotWayOut.MIUINavBar.hook

import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** HyperOS 2 delegates to an inner listener with a weak back-reference. Other ROMs
 * declare the callback directly on the inflater. A missing optional callback leaves
 * inflateLayout and the attach listener in charge. */
internal class NavigationModeCallback private constructor(
    val method: Method,
    val inflater: (Any) -> Any?,
) {
    companion object {
        fun resolve(type: Class<*>): NavigationModeCallback? {
            fun callback(owner: Class<*>) = owner.getDeclaredMethod("onNavigationModeChanged", Integer.TYPE)
            runCatching { callback(type) }.getOrNull()?.let { return NavigationModeCallback(it) { view -> view } }
            return runCatching {
                val listener = type.getDeclaredField("mListener").type
                val self = listener.getDeclaredField("mSelf").apply { isAccessible = true }
                NavigationModeCallback(callback(listener)) { receiver -> (self.get(receiver) as? WeakReference<*>)?.get() }
            }.getOrNull()
        }
    }
}

/** One main-thread binding. Only the legacy input callback may arrive on another thread. */
internal class HandleInputLifecycle<V : Any, E>(
    private val bind: (V) -> Unit,
    private val clear: (V) -> Unit,
    private val register: (V, (E) -> Unit) -> Unit,
    private val unregister: ((E) -> Unit) -> Unit,
    private val onInput: (E, Long) -> Unit,
    private val onFailure: (Throwable) -> Unit,
) {
    // A ROM may retain a proxy even after unregistering it. Give each attempt its own
    // callback and sever its only reference to the hook before disposing the monitor.
    private class Callback<E> : (E) -> Unit {
        @Volatile var target: ((E) -> Unit)? = null
        override fun invoke(event: E) { target?.invoke(event) }
    }

    private val inflaters = WeakHashMap<V, Long>()
    private var nextId = 0L
    private var owner = 0L
    private var callback: Callback<E>? = null
    @Volatile var generation = 0L
        private set
    var handle: V? = null
        private set

    /** Construction and inflateLayout may be nested in either order. Observe each view once. */
    fun observe(inflater: V, displayId: Int?, onFirst: (V) -> Unit): Boolean {
        if (!HookPolicy.supportsDisplay(displayId)) return false
        if (!inflaters.containsKey(inflater)) {
            inflaters[inflater] = ++nextId
            onFirst(inflater)
        }
        return true
    }

    /** An obsolete bar may still receive rotation callbacks after a new layout takes over. */
    fun acceptsBar(inflater: V?, epoch: Long): Boolean =
        generation == epoch && (inflater == null || (inflaters[inflater] ?: Long.MAX_VALUE) >= owner)

    /** The bar can apply its background before its child inflater is attached. */
    fun replaceBackground(navMode: Int?, rotation: Int, background: Int): Boolean =
        (navMode?.let { it == 2 } ?: (handle != null)) && rotation == 0 && background in 1..4

    /** Never reuse a stale child left in a three-button hierarchy, even during a mode switch. */
    fun update(inflater: V, mode: Int?, findHandle: () -> V?) {
        val id = inflaters[inflater] ?: return
        if (id < owner) return
        val next = if (mode == 2) runCatching(findHandle).onFailure(onFailure).getOrNull() else null
        if (id != owner || handle !== next) {
            owner = id
            release()
            handle = next
            if (next != null) bind(next)
        }
        if (next == null || handle !== next || owner != id || callback != null) return
        val epoch = generation
        val attempt = Callback<E>()
        // A synchronous ROM callback may reconcile or retire the layout during register().
        callback = attempt
        try {
            register(next, attempt)
            if (callback === attempt) {
                attempt.target = { event -> if (epoch == generation) onInput(event, epoch) }
            } else {
                unregister(attempt)
            }
        } catch (error: Throwable) {
            if (callback === attempt) callback = null
            // The monitor or the legacy listener can already exist after a partial failure.
            runCatching { unregister(attempt) }.onFailure(onFailure)
            onFailure(error)
        }
    }

    fun detach(inflater: V) {
        if (inflaters[inflater] == owner) release()
    }

    private fun release() {
        val old = handle ?: return
        generation++
        handle = null
        callback?.let { oldCallback ->
            callback = null
            oldCallback.target = null
            runCatching { unregister(oldCallback) }.onFailure(onFailure)
        }
        clear(old)
    }
}
