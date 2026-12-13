package io.github.NotWayOut.MIUINavBar.config

import java.io.InputStream

/** A picker result belongs to one store, one revision and one retained settings screen. */
internal class ConfigDocument(private val prefs: SafeConfigPreferences, val importing: Boolean) {
    val token = Any()
    val revision: Long

    init {
        prefs.checkConnected()
        revision = prefs.store.reserve(token)
    }

    fun export(): ByteArray {
        check(!importing)
        prefs.checkConnected()
        return BackupCodec.encode(prefs.store.backup(token)).toByteArray(Charsets.UTF_8)
    }

    fun restore(input: InputStream) {
        // Close (and surface any provider error) before creating an editor. No lock during IO.
        val text = input.use(BackupCodec::readBounded)
        val values = BackupCodec.decode(text)
        check(prefs.commit(ConfigChange(false, values), request = this)) { "配置存储未确认写入成功，请重试" }
    }

    fun finish() = prefs.store.finish(token)
}

/** Main-thread ownership survives configuration changes in the Activity's ViewModel. */
internal class DocumentSession {
    private var active: ConfigDocument? = null
    private var picked = false
    private var closed = false

    fun begin(prefs: SafeConfigPreferences, importing: Boolean): ConfigDocument {
        check(!closed && active == null) { "已有文件操作正在进行" }
        return ConfigDocument(prefs, importing).also {
            active = it
            picked = false
        }
    }

    fun takeResult(importing: Boolean): ConfigDocument? {
        val request = active ?: return null
        if (picked || request.importing != importing) return null
        picked = true
        return request
    }

    fun finish(request: ConfigDocument) {
        if (active !== request) return
        active = null
        request.finish()
    }

    fun close() {
        closed = true
        active?.let(::finish)
    }
}
