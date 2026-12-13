package io.github.NotWayOut.MIUINavBar.config

import android.content.SharedPreferences
import java.util.concurrent.CopyOnWriteArraySet

/** All module-side consumers see only the last acknowledged framework snapshot. */
class SafeConfigPreferences(
    private val delegate: SharedPreferences,
    private val canWrite: () -> Boolean = { true },
) : SharedPreferences {
    internal val store = ConfigWriteCoordinator.forStore(delegate)
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()
    val connected: Boolean get() = canWrite()
    val writeUnconfirmed: Boolean get() = store.unconfirmed()

    internal fun checkConnected() {
        check(connected) { "框架连接已变化，设置未保存；请重试" }
    }

    fun backupSnapshot(): Map<String, *> {
        checkConnected()
        return store.backup()
    }

    internal fun commit(change: ConfigChange, request: ConfigDocument? = null, retry: Boolean = false): Boolean =
        store.commit(this, change, request, retry) {
            delegate.edit().also(change::write)
        }

    fun retryPending(): Boolean = commit(store.retryChange(), retry = true)

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) {
            listeners.add(listener)
            store.observe(this, true)
        }
    }

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        listeners.remove(listener)
        if (listeners.isEmpty()) store.observe(this, false)
    }

    internal fun notifyResult(change: ConfigChange?) {
        for (listener in listeners) {
            try {
                if (change == null || change.clear) listener.onSharedPreferenceChanged(this, null)
                change?.entries?.keys?.forEach { listener.onSharedPreferenceChanged(this, it) }
            } catch (_: RuntimeException) {
                // One observer cannot change the outcome of an acknowledged framework commit.
            }
        }
    }

    override fun getAll(): Map<String, *> = store.snapshot()
    override fun contains(key: String?): Boolean = store.value(key) != null
    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        if (key != null && key in ConfigSchema.booleanDefaults) ConfigSchema.booleanValue(key, store.value(key))
        else store.value(key) as? Boolean ?: defValue

    override fun getInt(key: String?, defValue: Int): Int =
        if (key != null && key in ConfigSchema.integers) ConfigSchema.intValue(key, store.value(key))
        else store.value(key) as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = store.value(key) as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = store.value(key) as? Float ?: defValue
    override fun getString(key: String?, defValue: String?): String? = store.value(key) as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (store.value(key) as? Set<String>)?.toMutableSet() ?: defValues

    override fun edit(): SharedPreferences.Editor {
        check(connected) { "框架未连接，设置未保存；请连接框架后重试" }
        return object : SharedPreferences.Editor {
            private val entries = linkedMapOf<String, Any?>()
            private var clear = false
            private fun put(key: String?, value: Any?): SharedPreferences.Editor = apply {
                entries[requireNotNull(key)] = value
            }
            override fun putBoolean(key: String?, value: Boolean) = put(key, value)
            override fun putInt(key: String?, value: Int) = put(key, value)
            override fun putLong(key: String?, value: Long) = put(key, value)
            override fun putFloat(key: String?, value: Float) = put(key, value)
            override fun putString(key: String?, value: String?) = put(key, value)
            override fun putStringSet(key: String?, value: MutableSet<String>?) = put(key, value?.toSet())
            override fun remove(key: String?) = put(key, null)
            override fun clear(): SharedPreferences.Editor = apply { clear = true; entries.clear() }
            override fun commit(): Boolean = this@SafeConfigPreferences.commit(ConfigChange(clear, entries.toMap()))
            override fun apply() {
                // RemotePreferences.apply() has no receipt. Do not silently accept a failed save.
                check(commit()) { "配置存储未确认写入成功，请重试" }
            }
        }
    }
}
