package io.github.NotWayOut.MIUINavBar.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.NotWayOut.MIUINavBar.R
import io.github.NotWayOut.MIUINavBar.config.ConfigSchema
import io.github.NotWayOut.MIUINavBar.config.HomeHandleSettings
import io.github.NotWayOut.MIUINavBar.config.HomeHandleState
import io.github.NotWayOut.MIUINavBar.config.KEY_HIDE_LAUNCHER_ICON
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_ANIM
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_BLUR_EFFECT
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_DISABLE_MOVE_EVENT
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_NO_SPACE
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_FORCE_ALPHA_AT_HOME
import io.github.NotWayOut.MIUINavBar.utils.BackupUtils
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton

/** The day-to-day gesture settings; backup and restart live in a separate page. */
@Composable
fun HomeHandleScreen(onNavigateToCustomAnim: () -> Unit, onNavigateToTools: () -> Unit) {
    val prefs = rememberSharedPreferences()
    val version = PrefsState.version.intValue
    val masterEnabled = remember(prefs, version) { prefs.getBoolean(KEY_HOME_HANDLE_ANIM, false) }
    val followsFinger = remember(prefs, version) { !prefs.getBoolean(KEY_HOME_HANDLE_DISABLE_MOVE_EVENT, false) }
    val profiles = remember(prefs, version) {
        val values = ConfigSchema.normalize(prefs.all)
        HomePreviewProfiles(
            normal = HomeHandleSettings.fromNormalized(values, HomeHandleState.NORMAL),
            pressed = HomeHandleSettings.fromNormalized(values, HomeHandleState.PRESSED),
            home = HomeHandleSettings.fromNormalized(values, HomeHandleState.HOME),
        )
    }
    val blurRequested = remember(prefs, version) { prefs.getBoolean(KEY_HOME_HANDLE_BLUR_EFFECT, false) }
    val forceAlphaAtHome = remember(prefs, version) { prefs.getBoolean(KEY_HOME_HANDLE_FORCE_ALPHA_AT_HOME, false) }
    val preview = remember(profiles) { HomePreviewMotion(profiles) }

    SettingsScaffold(
        title = stringResource(R.string.app_name),
        actions = {
            IconButton(onClick = {
                preview.stop() // Cancel before AnimatedContent keeps the outgoing page alive.
                onNavigateToTools()
            }) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_settings_tools),
                    contentDescription = stringResource(R.string.settings_module_tools),
                )
            }
        },
    ) {
        item(key = "framework") { FrameworkStatusCard() }
        item(key = "preview") {
            GesturePreview(preview, enabled = masterEnabled, followsFinger = followsFinger,
                blurRequested = blurRequested, forceAlphaAtHome = forceAlphaAtHome)
        }
        item(key = "motion") {
            SettingsGroup(stringResource(R.string.settings_motion)) {
                SwitchRow(
                    key = KEY_HOME_HANDLE_ANIM,
                    title = stringResource(R.string.chen_home_handle_anim_title),
                )
                SettingsDivider()
                SwitchRow(
                    key = KEY_HOME_HANDLE_DISABLE_MOVE_EVENT,
                    title = stringResource(R.string.settings_follow_title),
                    summary = stringResource(R.string.settings_follow_summary),
                    enabled = masterEnabled,
                    inverted = true,
                )
                SettingsDivider()
                ArrowRow(
                    title = stringResource(R.string.home_handle_anim_custom_title),
                    summary = stringResource(R.string.settings_profiles_summary),
                    enabled = masterEnabled,
                    onClick = {
                        preview.stop()
                        onNavigateToCustomAnim()
                    },
                )
            }
        }
        item(key = "appearance") {
            SettingsGroup(stringResource(R.string.settings_appearance)) {
                SwitchRow(
                    key = KEY_HOME_HANDLE_NO_SPACE,
                    title = stringResource(R.string.chen_home_handle_no_space_title),
                    summary = stringResource(R.string.chen_home_handle_no_space_summary),
                    enabled = masterEnabled,
                )
                SettingsDivider()
                SwitchRow(
                    key = KEY_HOME_HANDLE_BLUR_EFFECT,
                    title = stringResource(R.string.chen_home_handle_blur_effect_title),
                    summary = stringResource(R.string.chen_home_handle_blur_effect_summary),
                    enabled = masterEnabled,
                )
            }
        }
    }
}

@Composable
fun ModuleToolsScreen(actions: SettingsActions, onBack: () -> Unit, onAbout: () -> Unit) {
    val prefs = rememberSharedPreferences()
    val writable = settingsWritable()
    var showRestartDialog by remember { mutableStateOf(false) }

    SettingsScaffold(title = stringResource(R.string.settings_module_tools), onBack = onBack) {
        item(key = "runtime") {
            SettingsGroup(stringResource(R.string.settings_runtime)) {
                SwitchRow(
                    key = KEY_HIDE_LAUNCHER_ICON,
                    title = stringResource(R.string.hide_launcher_icon),
                    onCheckedChange = actions.onHideIconChange,
                )
                SettingsDivider()
                ArrowRow(
                    title = stringResource(R.string.restart_systemui),
                    summary = stringResource(R.string.need_restart_systemui),
                    onClick = { showRestartDialog = true },
                )
            }
        }
        item(key = "backup") {
            SettingsGroup(stringResource(R.string.settings_config)) {
                ArrowRow(
                    title = stringResource(R.string.backup),
                    enabled = writable,
                    onClick = { actions.onCreateBackupDocument(prefs, BackupUtils.backupFileName()) },
                )
                SettingsDivider()
                ArrowRow(title = stringResource(R.string.restore), enabled = writable, onClick = { actions.onPickDocument(prefs) })
            }
        }
        item(key = "about") {
            SettingsGroup(stringResource(R.string.app_name)) {
                ArrowRow(title = stringResource(R.string.about_title), onClick = onAbout)
            }
        }
    }
    ConfirmDialog(
        show = showRestartDialog,
        title = stringResource(R.string.restart_systemui),
        summary = stringResource(R.string.restart_systemui_confirm),
        onDismiss = { showRestartDialog = false },
        onConfirm = {
            showRestartDialog = false
            actions.onRestartSystemUi()
        },
    )
}
