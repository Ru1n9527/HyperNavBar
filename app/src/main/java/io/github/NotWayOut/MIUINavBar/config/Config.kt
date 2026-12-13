package io.github.NotWayOut.MIUINavBar.config

import android.content.SharedPreferences
import io.github.NotWayOut.MIUINavBar.BuildConfig

/** 配置变更广播：设置页写入配置后通知 SystemUI 立即重新读取 */
const val ACTION_CONFIG_CHANGED = BuildConfig.APPLICATION_ID + ".action.CONFIG_CHANGED"

/** 小白条一组动画参数 */
data class HomeHandleSettings(
    val transDegree: Int,
    val scaleX: Float,
    val scaleY: Float,
    val offsetX: Float,
    val offsetY: Float,
    val alphaAnimDuration: Long,
    val scaleAnimDuration: Long,
    val xyAnimDuration: Long,
) {
    companion object {
        fun from(prefs: SharedPreferences, state: HomeHandleState): HomeHandleSettings =
            fromNormalized(ConfigSchema.normalize(prefs.all), state)

        internal fun fromNormalized(values: Map<String, Any>, state: HomeHandleState): HomeHandleSettings {
            val s = state.suffix
            fun value(part: String) = values["home_handle_setting_${part}_$s"] as Int
            return HomeHandleSettings(
                transDegree = value("transdegree"),
                scaleX = value("scalex") / 100f,
                scaleY = value("scaley") / 100f,
                offsetX = value("offsetx").toFloat(),
                offsetY = value("offsety").toFloat(),
                alphaAnimDuration = value("duration_alpha").toLong(),
                scaleAnimDuration = value("duration_scale").toLong(),
                xyAnimDuration = value("duration_xy").toLong(),
            )
        }
    }
}

/** Only a successfully loaded framework group can supply preferences to the settings UI. */
internal sealed interface ConfigLoad {
    data object Loading : ConfigLoad
    data object Unavailable : ConfigLoad
    class Ready(val prefs: SafeConfigPreferences) : ConfigLoad

    companion object {
        fun load(connected: () -> Boolean, open: () -> SharedPreferences): ConfigLoad {
            if (!connected()) return Unavailable
            return try {
                val prefs = SafeConfigPreferences(open(), connected)
                if (connected()) Ready(prefs) else Unavailable
            } catch (cancel: java.util.concurrent.CancellationException) {
                throw cancel
            } catch (_: RuntimeException) {
                // Includes XposedService.ServiceException, unsupported groups and a failed first read.
                Unavailable
            }
        }
    }
}

/** Color callbacks only need the master switch. Do not copy the entire store on each read. */
fun readConfigBoolean(prefs: SharedPreferences, key: String): Boolean {
    val default = ConfigSchema.booleanDefaults.getValue(key)
    return try {
        prefs.getBoolean(key, default)
    } catch (_: ClassCastException) {
        // SharedPreferences throws for a malformed stored type. Keep the schema default.
        default
    }
}
