package io.github.NotWayOut.MIUINavBar.hook

import android.content.Context
import android.view.View
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function

/** One fixed signature per call site. Cache both success and lookup failure by actual ROM class. */
internal class BlurMethod(private val name: String, private vararg val parameters: Class<*>) {
    private val methods = ConcurrentHashMap<Class<*>, Result<Method>>()
    private val resolve = Function<Class<*>, Result<Method>> { type -> runCatching { find(type) } }

    fun get(type: Class<*>): Method = methods.computeIfAbsent(type, resolve).getOrThrow()

    private fun find(type: Class<*>): Method {
        var owner: Class<*>? = type
        while (owner != null) {
            try {
                return owner.getDeclaredMethod(name, *parameters).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                owner = owner.superclass
            }
        }
        throw NoSuchMethodException("${type.name}#$name")
    }
}

/** MIUI 框架动态添加到 View 的高级材质接口。只缓存反射查找，开启状态仍实时读取。 */
object MiBlurCompatUtils {
    @Volatile private var miBlurCompatClass: Class<*>? = null
    var classLoader: ClassLoader? = null
        @Synchronized set(value) {
            if (field === value) return
            field = value
            miBlurCompatClass = runCatching {
                Class.forName("com.miui.systemui.util.MiBlurCompat", false, value)
            }.getOrNull()
        }

    private val passWindow = BlurMethod("setPassWindowBlurEnabledCompat", View::class.java, java.lang.Boolean.TYPE)
    private val getPassWindow = BlurMethod("getPassWindowBlurEnabled")
    private val backgroundMode = BlurMethod("setMiBackgroundBlurMode", java.lang.Integer.TYPE)
    private val getBackgroundMode = BlurMethod("getMiBackgroundBlurMode")
    private val backgroundRadius = BlurMethod("setMiBackgroundBlurRadius", java.lang.Integer.TYPE)
    private val viewMode = BlurMethod("setMiViewBlurMode", java.lang.Integer.TYPE)
    private val backgroundOpened = BlurMethod("getBackgroundBlurOpened", Context::class.java)

    fun View.setPassWindowBlurEnabledCompat(enable: Boolean) {
        miBlurCompatClass?.let { passWindow.get(it).invoke(null, this, enable) }
    }

    fun View.getPassWindowBlurEnabled(): Boolean = getPassWindow.get(javaClass).invoke(this) as Boolean

    fun View.setMiBackgroundBlurModeCompat(mode: Int) {
        backgroundMode.get(javaClass).invoke(this, mode)
    }

    fun View.getMiBackgroundBlurModeCompat(): Int = getBackgroundMode.get(javaClass).invoke(this) as Int

    fun View.setMiBackgroundBlurRadius(radius: Int) {
        backgroundRadius.get(javaClass).invoke(this, radius)
    }

    fun View.setMiViewBlurMode(mode: Int) {
        viewMode.get(javaClass).invoke(this, mode)
    }

    fun View.isSupportMiBlur(): Boolean =
        miBlurCompatClass?.let { backgroundOpened.get(it).invoke(null, context) as? Boolean } ?: false
}
