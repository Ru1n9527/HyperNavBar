package io.github.NotWayOut.MIUINavBar.activity

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import io.github.NotWayOut.MIUINavBar.R
import io.github.NotWayOut.MIUINavBar.config.KEY_HIDE_LAUNCHER_ICON
import io.github.NotWayOut.MIUINavBar.config.DocumentSession
import io.github.NotWayOut.MIUINavBar.config.SafeConfigPreferences
import io.github.NotWayOut.MIUINavBar.ui.notifySystemUiConfigChanged
import io.github.NotWayOut.MIUINavBar.ui.SettingsActions
import io.github.NotWayOut.MIUINavBar.ui.SettingsApp
import io.github.NotWayOut.MIUINavBar.utils.BackupUtils
import io.github.NotWayOut.MIUINavBar.utils.userFacingError
import java.io.IOException
import java.util.concurrent.Executors

/** Retain the picker and worker across rotation. Never retain the Activity or its callbacks. */
class SettingsDocuments : ViewModel() {
    private val session = DocumentSession()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var closed = false

    fun launch(context: Context, prefs: SafeConfigPreferences, importing: Boolean, open: () -> Unit) {
        val result = runCatching { session.begin(prefs, importing) }
        val request = result.getOrElse {
            Toast.makeText(context, context.userFacingError(it), Toast.LENGTH_LONG).show()
            return
        }
        try {
            open()
        } catch (error: RuntimeException) {
            session.finish(request)
            Toast.makeText(context, context.userFacingError(error), Toast.LENGTH_LONG).show()
        }
    }

    fun result(app: Context, uri: Uri?, importing: Boolean) {
        val request = session.takeResult(importing) ?: return // duplicate or lost owner after process death
        if (uri == null) return session.finish(request)
        io.execute {
            val result = runCatching {
                if (importing) BackupUtils.handleReadDocument(app, request, uri)
                else BackupUtils.handleCreateDocument(app, request, uri)
            }
            main.post {
                session.finish(request)
                if (result.isSuccess && importing) notifySystemUiConfigChanged(app)
                if (closed) return@post
                val message = if (result.isSuccess) {
                    app.getString(if (importing) R.string.restore_success else R.string.backup_success)
                } else {
                    val prefix = app.getString(if (importing) R.string.restore_failed else R.string.backup_failed)
                    app.getString(R.string.error_with_detail, prefix, app.userFacingError(result.exceptionOrNull()))
                }
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCleared() {
        closed = true
        session.close() // revoke a pending read, but let an already submitted RPC finish
        io.shutdown()
    }
}

class SettingsActivity : ComponentActivity() {
    private val documents by viewModels<SettingsDocuments>()
    private var readyPrefs: SafeConfigPreferences? = null
    private val launcherComponent get() = ComponentName(this, "$packageName.launcher")

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> documents.result(applicationContext, uri, importing = false) }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> documents.result(applicationContext, uri, importing = true) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            SettingsApp(
                actions = SettingsActions(
                    onCreateBackupDocument = { prefs, fileName ->
                        documents.launch(this, prefs, importing = false) { createDocumentLauncher.launch(fileName) }
                    },
                    onPickDocument = { prefs ->
                        documents.launch(this, prefs, importing = true) {
                            openDocumentLauncher.launch(arrayOf("application/json"))
                        }
                    },
                    onConfigReady = { prefs ->
                        readyPrefs = prefs
                        syncLauncherIcon()
                    },
                    onHideIconChange = { hidden -> setLauncherIconHidden(hidden) },
                    onRestartSystemUi = { restartSystemUi() },
                )
            )
        }
    }

    override fun onResume() {
        super.onResume()
        syncLauncherIcon()
    }

    private fun syncLauncherIcon() {
        val prefs = readyPrefs ?: return
        if (!prefs.connected || prefs.writeUnconfirmed) return
        val hidden = prefs.getBoolean(KEY_HIDE_LAUNCHER_ICON, false)
        val enabled = packageManager.getComponentEnabledSetting(launcherComponent)
        val isEnabled = enabled == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        if ((enabled == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && hidden) ||
            (enabled != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && isEnabled == hidden)
        ) {
            setLauncherIconHidden(hidden)
        }
    }

    private fun setLauncherIconHidden(hidden: Boolean) {
        val newState = if (hidden) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        packageManager.setComponentEnabledSetting(
            launcherComponent,
            newState,
            PackageManager.DONT_KILL_APP
        )
    }

    private fun restartSystemUi() {
        Thread {
            runCatching {
                val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "killall com.android.systemui"))
                process.waitFor()
                if (process.exitValue() != 0) throw IOException("exit code ${process.exitValue()}")
            }.onFailure {
                runOnUiThread {
                    Toast.makeText(this, R.string.restart_failed, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}
