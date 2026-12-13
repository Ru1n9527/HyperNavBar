package io.github.NotWayOut.MIUINavBar.config

import android.content.SharedPreferences
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** One acknowledgement boundary per actual framework cache, shared across Activity instances. */
internal class ConfigWriteCoordinator private constructor(initial: Map<String, *>) {
    companion object {
        // A service holds its RemotePreferences strongly. Keep its failure state even if all UI
        // wrappers go away, but never keep the service alive or rely on delegate.equals/hashCode.
        private val stores = mutableListOf<Pair<WeakReference<SharedPreferences>, ConfigWriteCoordinator>>()

        @Synchronized fun forStore(prefs: SharedPreferences): ConfigWriteCoordinator {
            stores.removeAll { it.first.get() == null }
            stores.firstOrNull { it.first.get() === prefs }?.let { return it.second }
            return ConfigWriteCoordinator(prefs.all).also { stores += WeakReference(prefs) to it }
        }
    }

    private var confirmed: Map<String, Any?> = initial.mapValues { (_, value) -> if (value is Set<*>) value.toSet() else value }
    private var revision = 0L
    private var committing = false
    private var pending: ConfigChange? = null
    private var document: Any? = null
    private val observers = WeakHashMap<SafeConfigPreferences, Unit>()

    @Synchronized fun observe(prefs: SafeConfigPreferences, enabled: Boolean) {
        if (enabled) observers[prefs] = Unit else observers.remove(prefs)
    }

    @Synchronized fun value(key: String?): Any? = confirmed[key]
    @Synchronized fun snapshot(): Map<String, *> = confirmed.mapValues { (_, value) ->
        if (value is Set<*>) value.toSet() else value
    }
    @Synchronized fun unconfirmed(): Boolean = pending != null
    @Synchronized fun retryChange(): ConfigChange = checkNotNull(pending) { "没有待重试的配置" }

    @Synchronized fun checkAvailable() {
        check(!committing && pending == null) { "配置存储未确认写入成功，请重试" }
    }

    @Synchronized fun backup(token: Any? = null): Map<String, *> {
        if (token != null) check(document === token) { "文件操作已取消，请重新选择" }
        checkAvailable()
        return snapshot()
    }

    @Synchronized fun reserve(token: Any): Long {
        checkAvailable()
        check(document == null) { "已有文件操作正在进行" }
        document = token
        return revision
    }

    @Synchronized fun finish(token: Any) {
        if (document === token) document = null
    }

    // RemotePreferences only mutates its cache at commit(). Let a newer edit or a closed
    // Activity revoke a restore even while the worker is preparing the editor.
    fun commit(
        prefs: SafeConfigPreferences,
        change: ConfigChange,
        request: ConfigDocument? = null,
        retry: Boolean = false,
        prepare: () -> SharedPreferences.Editor,
    ): Boolean {
        fun validate() {
            prefs.checkConnected()
            check(!committing && (if (retry) pending === change else pending == null)) {
                "配置存储未确认写入成功，请重试"
            }
            if (request != null) {
                check(document === request.token && revision == request.revision && request.importing) {
                    "配置在恢复期间已更改，请重新选择备份"
                }
            }
        }
        synchronized(this) { validate() }
        val editor = prepare()
        // Last cancellable point. Never hold the lock across Binder or listener callbacks.
        synchronized(this) {
            validate()
            if (request != null) document = null
            committing = true
            revision++
        }
        var saved = false
        try {
            saved = editor.commit() && prefs.connected
            return saved
        } finally {
            val recipients = synchronized(this) {
                committing = false
                if (saved) {
                    confirmed = change.merge(confirmed)
                    pending = null
                } else {
                    pending = change
                }
                observers.keys.toList()
            }
            // The raw listener fires *before* the RPC. Only notify wrapper listeners here.
            // On failure a null key invalidates the UI without publishing an optimistic value.
            recipients.forEach { it.notifyResult(if (saved) change else null) }
        }
    }
}

/** Null entries remove keys. An explicit retry sends only the original, immutable patch. */
internal data class ConfigChange(val clear: Boolean, val entries: Map<String, Any?>) {
    fun merge(before: Map<String, Any?>): Map<String, Any?> {
        val result = if (clear) mutableMapOf() else before.toMutableMap()
        for ((key, value) in entries) if (value == null) result.remove(key) else result[key] = value
        return result
    }

    fun write(editor: SharedPreferences.Editor) {
        if (clear) editor.clear()
        for ((key, value) in entries) {
            when (value) {
                null -> editor.remove(key)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Float -> editor.putFloat(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.map { it as String }.toMutableSet())
                else -> error("Unsupported preference type")
            }
        }
    }
}
