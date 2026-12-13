package io.github.NotWayOut.MIUINavBar.config

import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ConfigWriteCoordinatorTest {
    private val remote = Remote()
    private val legacy = """[{"name":"$PREFS_GROUP","content":{"$KEY_HOME_HANDLE_ANIM":true}}]"""

    private fun load(source: Remote = remote, connected: () -> Boolean = { true }) =
        ConfigLoad.load(connected) { source.prefs }

    private fun ready(source: Remote = remote, connected: () -> Boolean = { true }) =
        (load(source, connected) as ConfigLoad.Ready).prefs

    private fun rejected(action: () -> Unit) {
        assertThrows(IllegalStateException::class.java) { action() }
    }

    private fun DocumentSession.pick(prefs: SafeConfigPreferences, importing: Boolean = true): ConfigDocument {
        val request = begin(prefs, importing)
        assertSame(request, takeResult(importing))
        return request
    }

    @Test fun failedOpenOrFirstReadNeverSuppliesFallbackPreferencesAndRetryReadsAgain() {
        assertSame(ConfigLoad.Unavailable, ConfigLoad.load({ false }) { throw AssertionError("opened offline") })
        assertSame(ConfigLoad.Unavailable, ConfigLoad.load({ true }) { throw UnsupportedOperationException() })
        for (failure in listOf(UnsupportedOperationException(), RuntimeException("service died"))) {
            remote.onRead = { throw failure }
            assertSame(ConfigLoad.Unavailable, load())
        }
        assertEquals(0, remote.edits)
        remote.onRead = {}
        remote.cache[KEY_HOME_HANDLE_ANIM] = true
        assertTrue(ready().getBoolean(KEY_HOME_HANDLE_ANIM, false))
        assertEquals(3, remote.reads)
    }

    @Test fun disconnectDuringReadDropsTheResultAndCancellationPropagates() {
        var connected = true
        remote.onRead = { connected = false }
        assertSame(ConfigLoad.Unavailable, load { connected })
        assertEquals(1, remote.reads)
        assertEquals(0, remote.edits)
        assertThrows(CancellationException::class.java) {
            ConfigLoad.load({ true }) { throw CancellationException() }
        }
    }

    @Test fun staleBindingCannotSaveExportOrRestoreEvenWithAnExistingTicket() {
        var bound: Remote? = remote
        val prefs = ready { bound === remote }
        val editor = prefs.edit().putBoolean(KEY_HOME_HANDLE_ANIM, true)
        val session = DocumentSession()
        val restore = session.pick(prefs)
        bound = null
        rejected { restore.restore(legacy.byteInputStream()) }
        session.finish(restore)
        rejected { prefs.edit() }
        rejected { editor.commit() }
        rejected { prefs.backupSnapshot() }
        rejected { session.begin(prefs, importing = true) }
        rejected { session.begin(prefs, importing = false) }

        bound = remote
        val backup = session.pick(prefs, importing = false)
        val replacement = Remote(mapOf(KEY_HOME_HANDLE_ANIM to true))
        bound = replacement
        rejected { backup.export() }
        session.finish(backup)
        rejected { editor.apply() }
        assertEquals(0, remote.edits)
        val rebound = ready(replacement) { bound === replacement }
        assertEquals(true, rebound.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
        assertTrue(rebound.edit().putBoolean(KEY_HOME_HANDLE_ANIM, false).commit())
        assertEquals(1, replacement.edits)
    }

    @Test fun allReadersAndRecreatedWrappersShareOneInitialRead() {
        val prefs = ready()
        remote.onRead = { throw AssertionError("unexpected second read of remote preferences") }
        repeat(3) {
            for (key in ConfigSchema.booleanDefaults.keys) {
                assertFalse(prefs.getBoolean(key, true))
                assertFalse(readConfigBoolean(prefs, key))
            }
            for ((key, spec) in ConfigSchema.integers) assertEquals(spec.default, prefs.getInt(key, -1))
            for (state in HomeHandleState.entries) assertEquals(1f, HomeHandleSettings.from(prefs, state).scaleX, 0f)
            assertEquals(prefs.all, ready().backupSnapshot())
        }
        assertEquals(1, remote.reads)
    }

    @Test fun buildingAnAnimationFromRawPreferencesUsesOneConsistentSnapshot() {
        remote.cache["home_handle_setting_scalex_normal"] = 125
        remote.cache["home_handle_setting_offsety_normal"] = -8
        remote.onRead = { assertEquals(1, remote.reads) }
        val settings = HomeHandleSettings.from(remote.prefs, HomeHandleState.NORMAL)
        assertEquals(1.25f, settings.scaleX, 0f)
        assertEquals(-8f, settings.offsetY, 0f)
        assertEquals(1, remote.reads)
    }

    @Test fun successfulCommitPublishesOnlyAfterReceiptAcrossWrappers() {
        val writer = ready()
        val reader = ready()
        val events = mutableListOf<Pair<String?, Boolean>>()
        reader.registerOnSharedPreferenceChangeListener { _, _ -> throw RuntimeException("broken observer") }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
            assertSame(reader, source)
            events += key to reader.getBoolean(KEY_HOME_HANDLE_ANIM, false)
        }
        reader.registerOnSharedPreferenceChangeListener(listener)
        remote.receipt = {
            assertEquals(true, remote.cache[KEY_HOME_HANDLE_ANIM])
            assertFalse(reader.getBoolean(KEY_HOME_HANDLE_ANIM, false))
            assertTrue(events.isEmpty())
            rejected { reader.backupSnapshot() }
            rejected { DocumentSession().begin(reader, importing = true) }
            true
        }
        assertTrue(writer.edit().putBoolean(KEY_HOME_HANDLE_ANIM, true).commit())
        assertEquals(listOf(KEY_HOME_HANDLE_ANIM to true), events)
        assertEquals(true, reader.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
        assertFalse(reader.writeUnconfirmed)
        reader.unregisterOnSharedPreferenceChangeListener(listener)
        remote.receipt = { true }
        writer.edit().putBoolean(KEY_HOME_HANDLE_ANIM, false).apply()
        assertEquals(1, events.size)
        assertEquals(false, reader.all[KEY_HOME_HANDLE_ANIM])
        assertEquals(2, remote.attempts.size)
    }

    @Test fun falseReceiptQuarantinesOptimisticCacheUntilAcknowledgedRetry() = failedWrite(null)

    @Test fun throwingCommitQuarantinesOptimisticCacheUntilAcknowledgedRetry() =
        failedWrite(UnsupportedOperationException("RPC failed"))

    private fun failedWrite(failure: RuntimeException?) {
        val prefs = ready()
        val session = DocumentSession()
        val backup = session.pick(prefs, importing = false)
        val events = mutableListOf<Pair<String?, Boolean>>()
        prefs.registerOnSharedPreferenceChangeListener { _, key ->
            events += key to prefs.getBoolean(KEY_HOME_HANDLE_ANIM, false)
        }
        var rawNotified = false
        remote.prefs.registerOnSharedPreferenceChangeListener { _, _ -> rawNotified = true }
        remote.receipt = {
            assertTrue(rawNotified)
            assertEquals(true, remote.cache[KEY_HOME_HANDLE_ANIM])
            assertEquals(false, prefs.all[KEY_HOME_HANDLE_ANIM])
            assertTrue(events.isEmpty())
            if (failure != null) throw failure
            false
        }
        val editor = prefs.edit().putBoolean(KEY_HOME_HANDLE_ANIM, true)
        if (failure == null) assertFalse(editor.commit())
        else assertSame(failure, assertThrows(RuntimeException::class.java) { editor.commit() })
        assertEquals(listOf(null to false), events)
        assertTrue(prefs.writeUnconfirmed)
        rejected { backup.export() }
        session.finish(backup)

        val recreated = ready()
        assertTrue(recreated.writeUnconfirmed)
        assertEquals(false, recreated.all[KEY_HOME_HANDLE_ANIM])
        rejected { recreated.backupSnapshot() }
        rejected { session.begin(recreated, importing = false) }
        rejected { session.begin(recreated, importing = true) }
        rejected { recreated.edit().putBoolean(KEY_HOME_HANDLE_NO_SPACE, true).commit() }
        rejected { recreated.edit().putBoolean(KEY_HOME_HANDLE_ANIM, true).commit() }
        assertEquals(1, remote.edits)

        // Reusing the original editor must not mutate the pending patch.
        editor.putBoolean(KEY_HOME_HANDLE_NO_SPACE, true)
        remote.receipt = { false }
        assertFalse(recreated.retryPending())
        assertTrue(prefs.writeUnconfirmed)
        rejected { prefs.backupSnapshot() }
        remote.receipt = { true }
        assertTrue(recreated.retryPending())
        assertEquals(List(3) { mapOf(KEY_HOME_HANDLE_ANIM to true) }, remote.attempts)
        assertFalse(prefs.writeUnconfirmed)
        assertEquals(KEY_HOME_HANDLE_ANIM to true, events.last())
        assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true), prefs.backupSnapshot())
        rejected { prefs.retryPending() }
        assertEquals(1, remote.reads)
    }

    @Test fun lostBindingInvalidatesEvenATrueReceiptAndFreshServiceReadsItsOwnSnapshot() {
        var connected = true
        val prefs = ready { connected }
        remote.receipt = { connected = false; true }
        assertFalse(prefs.edit().putBoolean(KEY_HOME_HANDLE_ANIM, true).commit())
        assertTrue(prefs.writeUnconfirmed)
        rejected { prefs.retryPending() }
        val replacement = ready(Remote())
        assertFalse(replacement.writeUnconfirmed)
        assertEquals(false, replacement.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
        assertEquals(1, remote.edits)
    }

    @Test fun fullDocumentRoundTripWritesOnceAndPreservesDeviceOnlySettings() {
        val source = ready(Remote(mapOf(KEY_HOME_HANDLE_ANIM to true, "home_handle_setting_offsety_home" to -8)))
        val session = DocumentSession()
        val export = session.pick(source, importing = false)
        val bytes = export.export()
        session.finish(export)
        remote.cache[KEY_HIDE_LAUNCHER_ICON] = true
        remote.cache[KEY_HOME_HANDLE_NO_SPACE] = true
        remote.cache["other"] = "keep"
        val target = ready()
        val request = session.pick(target)
        request.restore(bytes.inputStream())
        rejected { request.restore(bytes.inputStream()) }
        session.finish(request)
        assertEquals(ConfigSchema.backupKeys, remote.attempts.single().keys)
        assertTrue(target.getBoolean(KEY_HOME_HANDLE_ANIM, false))
        assertEquals(-8, target.getInt("home_handle_setting_offsety_home", 0))
        assertFalse(target.getBoolean(KEY_HOME_HANDLE_NO_SPACE, true))
        assertTrue(target.getBoolean(KEY_HIDE_LAUNCHER_ICON, false))
        assertEquals("keep", target.getString("other", null))
        assertEquals(remote.cache, target.backupSnapshot())
    }

    @Test fun editFromAnotherWrapperDuringProviderReadWinsAndNextImportCanStart() {
        val prefs = ready()
        val session = DocumentSession()
        val stale = session.pick(prefs)
        duringRead(stale) {
            assertTrue(ready().edit().putBoolean(KEY_HOME_HANDLE_NO_SPACE, true).commit())
        }
        session.finish(stale)
        assertEquals(mapOf(KEY_HOME_HANDLE_NO_SPACE to true), remote.attempts.single())
        assertFalse(prefs.getBoolean(KEY_HOME_HANDLE_ANIM, true))
        val next = session.pick(prefs)
        next.restore(legacy.byteInputStream())
        session.finish(next)
        assertTrue(prefs.getBoolean(KEY_HOME_HANDLE_ANIM, false))
        assertTrue(prefs.getBoolean(KEY_HOME_HANDLE_NO_SPACE, false))
        assertEquals(2, remote.edits)
    }

    @Test fun closingActivityDuringReadRevokesOnlyOldTokenAndAllowsRecreation() {
        val old = DocumentSession()
        val stale = old.pick(ready())
        val recreated = DocumentSession()
        val prefs = ready()
        val next = duringRead(stale) {
            old.close()
            recreated.begin(prefs, importing = true)
        }
        old.finish(stale)
        stale.finish()
        assertNull(old.takeResult(importing = true))
        assertEquals(0, remote.edits)
        assertSame(next, recreated.takeResult(importing = true))
        next.restore(legacy.byteInputStream())
        recreated.finish(next)
        assertEquals(1, remote.edits)
        rejected { old.begin(prefs, importing = true) }
    }

    @Test fun ownerCanCancelWhileEditorIsBeingPreparedWithoutDirtyingTheStore() {
        val session = DocumentSession()
        val prefs = ready()
        val stale = session.pick(prefs)
        remote.onEdit = { session.close() }
        rejected { stale.restore(legacy.byteInputStream()) }
        assertEquals(1, remote.edits)
        assertTrue(remote.attempts.isEmpty())
        assertFalse(prefs.writeUnconfirmed)
        assertEquals(false, prefs.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
        val replacement = DocumentSession()
        remote.onEdit = {}
        val next = replacement.pick(prefs)
        next.restore(legacy.byteInputStream())
        replacement.finish(next)
        assertEquals(1, remote.attempts.size)
    }

    @Test fun newerEditDuringEditorPreparationWinsAtTheFinalRevisionCheck() {
        val session = DocumentSession()
        val prefs = ready()
        val stale = session.pick(prefs)
        remote.onEdit = {
            remote.onEdit = {}
            assertTrue(ready().edit().putBoolean(KEY_HOME_HANDLE_NO_SPACE, true).commit())
        }
        rejected { stale.restore(legacy.byteInputStream()) }
        session.finish(stale)
        assertEquals(mapOf(KEY_HOME_HANDLE_NO_SPACE to true), remote.attempts.single())
        assertFalse(prefs.writeUnconfirmed)
        assertEquals(false, prefs.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
    }

    @Test fun preparingAnEditorDoesNotSendAWriteOrCreateAPendingRetryOnFailure() {
        val prefs = ready()
        remote.onEdit = { throw UnsupportedOperationException() }
        assertThrows(UnsupportedOperationException::class.java) {
            prefs.edit().putBoolean(KEY_HOME_HANDLE_ANIM, true).commit()
        }
        assertFalse(prefs.writeUnconfirmed)
        assertTrue(remote.attempts.isEmpty())
        assertEquals(false, prefs.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
        remote.onEdit = {}
        assertTrue(prefs.edit().putBoolean(KEY_HOME_HANDLE_ANIM, true).commit())
    }

    @Test fun retainedPickerAcceptsOnlyOneMatchingResultAndCancellationReleasesReservation() {
        val session = DocumentSession()
        val prefs = ready()
        val pending = session.begin(prefs, importing = true)
        assertNull(DocumentSession().takeResult(importing = true))
        assertNull(session.takeResult(importing = false))
        rejected { session.begin(prefs, importing = false) }
        rejected { DocumentSession().begin(ready(), importing = true) }
        assertSame(pending, session.takeResult(importing = true))
        assertNull(session.takeResult(importing = true))
        session.finish(pending) // null URI
        val next = session.pick(ready(), importing = false)
        session.finish(pending)
        assertEquals(false, BackupCodec.decode(next.export().decodeToString())[KEY_HOME_HANDLE_ANIM])
        session.close()
        rejected { next.export() }
        assertEquals(0, remote.edits)
    }

    @Test fun invalidDocumentOrProviderCloseErrorLeavesNoEditorAndAllowsAnotherPick() {
        val session = DocumentSession()
        val prefs = ready()
        val invalid = session.pick(prefs)
        assertThrows(IllegalArgumentException::class.java) { invalid.restore("[]".byteInputStream()) }
        session.finish(invalid)
        val unreadable = session.pick(prefs)
        val input = object : ByteArrayInputStream(legacy.toByteArray()) {
            override fun close() { throw IOException("provider failed to close") }
        }
        assertThrows(IOException::class.java) { unreadable.restore(input) }
        session.finish(unreadable)
        assertEquals(0, remote.edits)
        val next = session.pick(prefs)
        next.restore(legacy.byteInputStream())
        session.finish(next)
        assertEquals(1, remote.edits)
    }

    @Test fun failedRestoreRequiresResyncBeforeNewPickerCanCommit() {
        val session = DocumentSession()
        val prefs = ready()
        val request = session.pick(prefs)
        remote.receipt = { false }
        rejected { request.restore(legacy.byteInputStream()) }
        session.finish(request)
        assertTrue(prefs.writeUnconfirmed)
        assertEquals(false, prefs.all[KEY_HOME_HANDLE_ANIM])
        rejected { session.begin(prefs, importing = true) }
        remote.receipt = { true }
        assertTrue(prefs.retryPending())
        assertEquals(true, prefs.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
        val next = session.pick(prefs)
        next.restore(legacy.replace("true", "false").byteInputStream())
        session.finish(next)
        assertEquals(false, prefs.backupSnapshot()[KEY_HOME_HANDLE_ANIM])
        assertEquals(3, remote.attempts.size)
    }

    /** Pause provider IO on the worker, then perform the competing operation on the caller. */
    private fun <T> duringRead(request: ConfigDocument, action: () -> T): T {
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val input = object : ByteArrayInputStream(legacy.toByteArray()) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reading.countDown()
                assertTrue("provider read timed out", resume.await(5, TimeUnit.SECONDS))
                return super.read(buffer, offset, length)
            }
        }
        val worker = Executors.newSingleThreadExecutor()
        try {
            val task = worker.submit { rejected { request.restore(input) } }
            assertTrue("provider read did not start", reading.await(5, TimeUnit.SECONDS))
            val result = action()
            resume.countDown()
            task.get(5, TimeUnit.SECONDS)
            return result
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }

    /** The framework mutates its cache and fires raw listeners before returning an RPC receipt. */
    private class Remote(initial: Map<String, Any> = mapOf(KEY_HOME_HANDLE_ANIM to false)) {
        val cache = initial.toMutableMap()
        val attempts = mutableListOf<Map<String, Any?>>()
        var reads = 0
        var edits = 0
        var onRead: () -> Unit = {}
        var onEdit: () -> Unit = {}
        var receipt: () -> Boolean = { true }
        private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getAll" -> { reads++; onRead(); cache }
                "edit" -> { edits++; onEdit(); editor() }
                "registerOnSharedPreferenceChangeListener" -> listeners.add(args[0] as SharedPreferences.OnSharedPreferenceChangeListener)
                "unregisterOnSharedPreferenceChangeListener" -> listeners.remove(args[0] as SharedPreferences.OnSharedPreferenceChangeListener)
                else -> throw AssertionError("Unexpected preferences call ${method.name}")
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val patch = linkedMapOf<String, Any?>()
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "putBoolean", "putInt" -> { patch[args[0] as String] = args[1]; proxy }
                    "commit" -> {
                        attempts.add(patch.toMap())
                        cache.putAll(patch.mapValues { requireNotNull(it.value) })
                        for (key in patch.keys) listeners.forEach { it.onSharedPreferenceChanged(prefs, key) }
                        receipt()
                    }
                    else -> throw AssertionError("Unexpected editor call ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }
}
