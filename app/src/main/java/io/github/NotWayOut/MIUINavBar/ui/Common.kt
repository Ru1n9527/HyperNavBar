package io.github.NotWayOut.MIUINavBar.ui

import android.content.Context
import android.widget.Toast
import io.github.NotWayOut.MIUINavBar.utils.userFacingError
import io.github.NotWayOut.MIUINavBar.config.ConfigLoad
import io.github.NotWayOut.MIUINavBar.config.SafeConfigPreferences
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.NotWayOut.MIUINavBar.App
import io.github.NotWayOut.MIUINavBar.R
import io.github.NotWayOut.MIUINavBar.config.ACTION_CONFIG_CHANGED
import io.github.NotWayOut.MIUINavBar.config.PREFS_GROUP
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import kotlin.math.roundToInt

private val LocalSettingsPrefs = staticCompositionLocalOf<SafeConfigPreferences?> { null }
private val LocalRetryWrite = staticCompositionLocalOf<() -> Unit> { {} }

/** Resolve on IO. Never pass a local file or a previous binding to the settings controls. */
@Composable
fun ProvideSettingsPreferences(onReady: (SafeConfigPreferences) -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val service = App.serviceState.value
    var retry by remember { mutableIntStateOf(0) }
    var load by remember(service, retry) { mutableStateOf<ConfigLoad>(ConfigLoad.Loading) }
    LaunchedEffect(service, retry) {
        load = if (service == null) ConfigLoad.Unavailable else withContext(Dispatchers.IO) {
            ConfigLoad.load({ App.mService === service }) { service.getRemotePreferences(PREFS_GROUP) }
        }
    }
    val prefs = (load as? ConfigLoad.Ready)?.prefs
    if (prefs == null) {
        SettingsScaffold(title = stringResource(R.string.app_name)) {
            item(key = "framework") { FrameworkStatusCard() }
            item(key = "load") {
                val loading = load === ConfigLoad.Loading
                val message = when {
                    loading -> R.string.settings_config_loading
                    service == null -> R.string.settings_connection_required
                    else -> R.string.settings_config_load_failed
                }
                ConfigNotice(message, if (loading) null else ({ retry++ }))
            }
        }
        return
    }
    DisposableEffect(prefs) {
        val main = Handler(Looper.getMainLooper())
        val refresh = Runnable { PrefsState.notifyChanged() }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            // A full restore can change 29 keys on a worker thread. Coalesce on main.
            main.removeCallbacks(refresh)
            main.post(refresh)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        PrefsState.notifyChanged() // also cover commits between composition and registration
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            main.removeCallbacks(refresh)
        }
    }
    LaunchedEffect(prefs) { onReady(prefs) }
    val retryWrite: () -> Unit = {
        if (saveSettings(context) { prefs.retryPending() }) {
            notifySystemUiConfigChanged(context)
            onReady(prefs)
        }
    }
    CompositionLocalProvider(LocalSettingsPrefs provides prefs, LocalRetryWrite provides retryWrite, content = content)
}

@Composable
private fun ConfigNotice(message: Int, retry: (() -> Unit)?) {
    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
        Text(stringResource(message))
        if (retry != null) TextButton(text = stringResource(R.string.settings_retry), onClick = retry)
    }
}

@Composable
fun rememberSharedPreferences(): SafeConfigPreferences = checkNotNull(LocalSettingsPrefs.current)

@Composable
internal fun settingsWritable(): Boolean {
    val prefs = rememberSharedPreferences()
    return remember(prefs, PrefsState.version.intValue) { prefs.connected && !prefs.writeUnconfirmed }
}

/** 配置状态：版本号在配置变化时自增，供依赖配置的界面刷新 */
object PrefsState {
    val version = mutableIntStateOf(0)

    /** 配置发生变化（如恢复备份）后调用，通知界面刷新 */
    fun notifyChanged() {
        version.intValue += 1
    }
}

/** 通知 SystemUI 配置已变更，触发小白条配置热刷新（仅在写入配置时调用） */
fun notifySystemUiConfigChanged(context: Context) {
    runCatching {
        context.sendBroadcast(
            Intent(ACTION_CONFIG_CHANGED).setPackage("com.android.systemui")
        )
    }.onFailure { android.util.Log.w("HyperNavBar", "Unable to notify SystemUI of configuration change", it) }
}

/** 绑定布尔配置的开关行，变更即时写入 SharedPreferences */
@Composable
fun SwitchRow(
    key: String,
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    defaultValue: Boolean = false,
    inverted: Boolean = false,
    onCheckedChange: ((Boolean) -> Unit)? = null,
) {
    val prefs = rememberSharedPreferences()
    val context = LocalContext.current
    val version = PrefsState.version.intValue
    val checked = remember(prefs, key, version, inverted) {
        prefs.getBoolean(key, defaultValue) xor inverted
    }
    SwitchPreference(
        title = title,
        summary = summary,
        checked = checked,
        onCheckedChange = {
            if (saveSettings(context) { prefs.edit().putBoolean(key, it xor inverted).commit() }) {
                notifySystemUiConfigChanged(context)
                onCheckedChange?.invoke(it)
            }
        },
        enabled = enabled && settingsWritable(),
    )
}

/** 拖动结束时保存，点按标题可直接输入原范围内的整数。 */
@Composable
fun SliderRow(
    key: String,
    title: String,
    defaultValue: Int,
    min: Int,
    max: Int,
    unit: String,
    onPreviewChange: (Int) -> Unit = {},
) {
    val prefs = rememberSharedPreferences()
    val context = LocalContext.current
    val version = PrefsState.version.intValue
    var value by remember(prefs, key, version) {
        mutableIntStateOf(prefs.getInt(key, defaultValue).coerceIn(min, max))
    }
    var inputValue by remember(key) { mutableStateOf<Int?>(null) }
    var showInput by remember(key) { mutableStateOf(false) }
    fun save(newValue: Int) {
        if (saveSettings(context) { prefs.edit().putInt(key, newValue).commit() }) {
            value = newValue
            notifySystemUiConfigChanged(context)
        } else {
            value = prefs.getInt(key, defaultValue).coerceIn(min, max)
            onPreviewChange(value)
        }
    }

    SliderPreference(
        title = title,
        enabled = settingsWritable(),
        valueText = stringResource(R.string.settings_slider_value, value, unit),
        value = value.toFloat(),
        valueRange = min.toFloat()..max.toFloat(),
        onValueChange = { value = it.roundToInt(); onPreviewChange(value) },
        onValueChangeFinished = { save(value) },
        onClick = {
            inputValue = value
            showInput = true
        },
    )
    inputValue?.let { initialValue ->
        InputDialog(
            show = showInput,
            title = title,
            initialValue = initialValue,
            bounds = min..max,
            unit = unit,
            onDismiss = { showInput = false },
            onDismissFinished = { inputValue = null },
            onConfirm = {
                showInput = false
                save(it)
            },
        )
    }
}

/** 箭头跳转行 */
@Composable
fun ArrowRow(
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    ArrowPreference(
        title = title,
        summary = summary,
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
private fun InputDialog(
    show: Boolean,
    title: String,
    initialValue: Int,
    bounds: IntRange,
    unit: String,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val textState = rememberTextFieldState(initialText = initialValue.toString())
    val validValue = textState.text.toString().trim().toIntOrNull()?.takeIf { it in bounds }
    val confirm: () -> Unit = { if (show) validValue?.let(onConfirm) }

    WindowDialog(
        show = show,
        title = title,
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_slider_range, bounds.first, bounds.last, unit),
                modifier = Modifier.fillMaxWidth(),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
            )
            TextField(
                state = textState,
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.settings_slider_input),
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Done,
                    keyboardType = if (bounds.first < 0) KeyboardType.Text else KeyboardType.Number,
                ),
                onKeyboardAction = { confirm() },
            )
            DialogButtons(
                confirmLabel = stringResource(R.string.ok),
                confirmEnabled = show && validValue != null,
                onDismiss = onDismiss,
                onConfirm = confirm,
            )
        }
    }
}

@Composable
fun ConfirmDialog(
    show: Boolean,
    title: String,
    summary: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    WindowDialog(show = show, title = title, summary = summary, onDismissRequest = onDismiss) {
        DialogButtons(
            confirmLabel = stringResource(R.string.confirm),
            onDismiss = onDismiss,
            onConfirm = onConfirm,
        )
    }
}

@Composable
private fun DialogButtons(
    confirmLabel: String,
    confirmEnabled: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(
            text = stringResource(R.string.cancel),
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            text = confirmLabel,
            onClick = onConfirm,
            modifier = Modifier.weight(1f),
            enabled = confirmEnabled,
            colors = ButtonDefaults.textButtonColorsPrimary(),
        )
    }
}

/** 与 module.prop 的 minApiVersion 保持一致。 */
private const val REQUIRED_API = XposedService.API_102

/** 框架名称未知时的回退值 */
private const val DEFAULT_FRAMEWORK_NAME = "LSPosed"

private enum class FrameworkStatus { Ok, Unsupported, Inactive, NoRoot }

private data class StatusColors(val background: Color, val accent: Color)

/** Framework connection status; a connected app does not by itself prove SystemUI was restarted. */
@Composable
fun FrameworkStatusCard() {
    val service = App.serviceState.value
    val frameworkName = remember(service) {
        runCatching { service?.frameworkName }.getOrNull() ?: DEFAULT_FRAMEWORK_NAME
    }
    val apiVersion = remember(service) { runCatching { service?.apiVersion }.getOrNull() }
    var rootGranted by remember(service) { mutableStateOf<Boolean?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }

    // 仅在模块已激活且框架版本满足要求时检测 Root，避免无谓的授权弹窗
    LaunchedEffect(service, apiVersion, refreshTick) {
        if (service != null && apiVersion != null && apiVersion >= REQUIRED_API) {
            rootGranted = withContext(Dispatchers.IO) { checkRoot() }
        }
    }

    val status = when {
        service == null -> FrameworkStatus.Inactive
        apiVersion == null || apiVersion < REQUIRED_API -> FrameworkStatus.Unsupported
        rootGranted == false -> FrameworkStatus.NoRoot
        else -> FrameworkStatus.Ok
    }
    val colors = statusColors(status)
    val title = stringResource(
        when (status) {
            FrameworkStatus.Ok -> R.string.framework_ok
            FrameworkStatus.Unsupported -> R.string.framework_unsupported
            FrameworkStatus.Inactive -> R.string.framework_inactive
            FrameworkStatus.NoRoot -> R.string.framework_no_root
        },
    )
    val summary = when (status) {
        FrameworkStatus.Ok -> stringResource(
            R.string.framework_ok_tips, frameworkName, apiVersion ?: REQUIRED_API,
        )
        FrameworkStatus.Unsupported -> stringResource(R.string.framework_unsupported_tips, REQUIRED_API)
        FrameworkStatus.Inactive -> stringResource(R.string.framework_inactive_tips)
        FrameworkStatus.NoRoot -> stringResource(R.string.framework_no_root_tips)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = colors.background),
        onClick = { refreshTick++ },
        showIndication = true,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(36.dp).background(colors.accent.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(
                        when (status) {
                            FrameworkStatus.Ok -> R.drawable.ic_check_circle_outline
                            FrameworkStatus.NoRoot -> R.drawable.ic_status_lock
                            else -> R.drawable.ic_error_outline
                        },
                    ),
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(title, style = MiuixTheme.textStyles.body2, color = colors.accent)
                Text(summary, style = MiuixTheme.textStyles.footnote1)
            }
        }
    }
}

/** 通过 su 检测 Root 权限（在 IO 线程执行） */
private fun checkRoot(): Boolean = runCatching {
    val process = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    process.waitFor()
    process.exitValue() == 0 && output.contains("uid=0")
}.getOrDefault(false)

@Composable
private fun statusColors(status: FrameworkStatus): StatusColors {
    val isDark = isSystemInDarkTheme()
    return when (status) {
        FrameworkStatus.Ok -> StatusColors(
            background = if (isDark) Color(0xFF1A3825) else Color(0xFFDFFAE4),
            accent = if (isDark) Color(0xFF6DDA98) else Color(0xFF176D39),
        )

        FrameworkStatus.NoRoot -> StatusColors(
            background = if (isDark) Color(0xFF3A2F14) else Color(0xFFFFF6DE),
            accent = if (isDark) Color(0xFFFFC45D) else Color(0xFF895800),
        )

        else -> StatusColors(
            background = if (isDark) Color(0xFF381A1A) else Color(0xFFFAEEEE),
            accent = if (isDark) Color(0xFFFF8B8A) else Color(0xFFAF2727),
        )
    }
}

@Composable
fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SmallTitle(text = title)
        Card(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun SettingsDivider() {
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
}

/** Compact miuix app bar, with a readable maximum content width on tablets. */
@Composable
fun SettingsScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    actions: @Composable RowScope.() -> Unit = {},
    headerContent: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val direction = LocalLayoutDirection.current
    val prefs = LocalSettingsPrefs.current
    val pending = remember(prefs, PrefsState.version.intValue) { prefs?.writeUnconfirmed == true }
    val background = MiuixTheme.colorScheme.background
    Scaffold(
        containerColor = background,
        topBar = {
            SmallTopAppBar(
                title = title,
                color = background,
                actions = actions,
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.ic_settings_back),
                                contentDescription = stringResource(R.string.settings_back),
                            )
                        }
                    }
                },
                bottomContent = headerContent,
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().consumeWindowInsets(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(
                    start = padding.calculateStartPadding(direction) + 16.dp,
                    end = padding.calculateEndPadding(direction) + 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = {
                    if (pending) {
                        item(key = "write_unconfirmed") {
                            ConfigNotice(R.string.settings_write_pending, LocalRetryWrite.current)
                        }
                    }
                    content()
                },
            )
        }
    }
}

/** Never report an offline or failed remote write as saved. */
private fun saveSettings(context: Context, write: () -> Boolean): Boolean = runCatching {
    check(App.mService != null) { context.getString(R.string.settings_connection_required) }
    check(write()) { "配置存储未确认写入成功，请重试" }
}.onFailure {
    Toast.makeText(context, context.userFacingError(it), Toast.LENGTH_LONG).show()
}.isSuccess
