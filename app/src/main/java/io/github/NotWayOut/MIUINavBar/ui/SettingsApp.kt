package io.github.NotWayOut.MIUINavBar.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import io.github.NotWayOut.MIUINavBar.config.SafeConfigPreferences
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

data class SettingsActions(
    val onCreateBackupDocument: (SafeConfigPreferences, String) -> Unit,
    val onPickDocument: (SafeConfigPreferences) -> Unit,
    val onConfigReady: (SafeConfigPreferences) -> Unit,
    val onHideIconChange: (Boolean) -> Unit,
    val onRestartSystemUi: () -> Unit,
)

private enum class SettingsScreen { Main, CustomAnim, Tools, About }

@Composable
fun SettingsApp(actions: SettingsActions) {
    val isDark = isSystemInDarkTheme()
    val controller = remember { ThemeController(colorSchemeMode = ColorSchemeMode.System) }
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val insetsController = WindowCompat.getInsetsController(window, view)
        insetsController.isAppearanceLightStatusBars = !isDark
        insetsController.isAppearanceLightNavigationBars = !isDark
    }

    MiuixTheme(controller = controller) { ProvideSettingsPreferences(actions.onConfigReady) { AppContent(actions) } }
}

@Composable
private fun AppContent(actions: SettingsActions) {
    var screen by rememberSaveable { mutableStateOf(SettingsScreen.Main) }
    val screenState = rememberSaveableStateHolder()
    // miuix WindowDialog uses its own window, so Android handles dialog Back before page Back.
    BackHandler(enabled = screen != SettingsScreen.Main) {
        screen = if (screen == SettingsScreen.About) SettingsScreen.Tools else SettingsScreen.Main
    }

    AnimatedContent(
        modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background),
        targetState = screen,
        transitionSpec = {
            if (targetState.ordinal > initialState.ordinal) {
                (slideInHorizontally { it / 3 } + fadeIn()) togetherWith
                    (slideOutHorizontally { -it / 4 } + fadeOut())
            } else {
                (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith
                    (slideOutHorizontally { it / 4 } + fadeOut())
            }
        },
        label = "settings-page-transition",
    ) { current ->
        val blockTouches = if (current == screen) Modifier else Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        }
        Box(modifier = Modifier.fillMaxSize().then(blockTouches)) {
            screenState.SaveableStateProvider(current.name) {
                when (current) {
                    SettingsScreen.Main -> HomeHandleScreen(
                        onNavigateToCustomAnim = { screen = SettingsScreen.CustomAnim },
                        onNavigateToTools = { screen = SettingsScreen.Tools },
                    )
                    SettingsScreen.CustomAnim -> CustomAnimScreen(onBack = { screen = SettingsScreen.Main })
                    SettingsScreen.Tools -> ModuleToolsScreen(
                        actions = actions,
                        onBack = { screen = SettingsScreen.Main },
                        onAbout = { screen = SettingsScreen.About },
                    )
                    SettingsScreen.About -> AboutScreen(onBack = { screen = SettingsScreen.Tools })
                }
            }
        }
    }
}
