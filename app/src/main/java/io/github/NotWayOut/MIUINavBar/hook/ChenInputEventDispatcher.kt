package io.github.NotWayOut.MIUINavBar.hook

import android.content.Context
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.InputEvent
import io.github.NotWayOut.MIUINavBar.MainHook
import java.lang.reflect.Proxy

/**
 * 输入事件监听器。
 *
 * 原实现基于 YukiHookAPI 的 toClass()，此处改为原生反射：
 * - Android U 及以上：通过 InputManagerGlobal.monitorGestureInput 注册 InputEventReceiver
 * - Android T：通过 MIUI 的 MiuiGestureMonitor 注册 Fod 触摸监听
 */
object ChenInputEventDispatcher {

    // The monitor has one primary handle owner. Old ROM proxies must never look up a
    // replacement listener and forward their events to it.
    private class Registration(val listener: (InputEvent) -> Unit) {
        val resources = InputMonitorResources { Log.w(MainHook.TAG, "Input monitor cleanup failed", it) }
    }
    @Volatile private var active: Registration? = null

    private val isAboveU = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    fun registerInputEventListener(context: Context, classLoader: ClassLoader, listener: (InputEvent) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Input monitor requires main looper" }
        val displayId = context.display.displayId
        check(HookPolicy.supportsDisplay(displayId)) { "Only the primary display is supported" }
        if (active?.listener === listener) return
        check(active == null) { "Input monitor already owned" }
        val registration = Registration(listener)
        val resources = registration.resources
        active = registration
        try {
            if (isAboveU) {
                // Android U 直接注册监听器，因为 fod 监听器丢弃了部分接口
                val inputEventReceiverCls =
                    Class.forName(
                        "com.android.systemui.shared.system.InputChannelCompat\$InputEventReceiver",
                        false,
                        classLoader
                    )
                val inputEventListenerCls =
                    Class.forName(
                        "com.android.systemui.shared.system.InputChannelCompat\$InputEventListener",
                        false,
                        classLoader
                    )
                val inputManagerGlobalCls =
                    Class.forName("android.hardware.input.InputManagerGlobal", false, classLoader)
                val inputManager = inputManagerGlobalCls.getMethod("getInstance").invoke(null)
                val monitor = requireNotNull(inputManager.javaClass
                    .getMethod("monitorGestureInput", String::class.java, Int::class.java)
                    .invoke(inputManager, "Chen-HomeHandle-Touch", displayId))
                resources.monitor = monitor
                val inputChannel = requireNotNull(monitor.javaClass.getMethod("getInputChannel").invoke(monitor))
                val looper = context.mainLooper
                val choreographer = Choreographer.getInstance()
                val chenListener = Proxy.newProxyInstance(
                    classLoader,
                    arrayOf(inputEventListenerCls)
                ) { proxy, method, args ->
                    dispatchProxy(registration, proxy, method, args)
                }

                resources.receiver = createReceiver(
                    inputEventReceiverCls,
                    inputChannel,
                    looper,
                    choreographer,
                    chenListener,
                )
                Log.i(MainHook.TAG, "[ChenInputEventDispatcher] init done on Android U+")
                return
            }

            // Android T 使用 fod 触摸监听
            val miuiGestureListenerClass =
                Class.forName("com.android.keyguard.fod.MiuiGestureListener", false, classLoader)
            val miuiGestureMonitorClass =
                Class.forName("com.android.keyguard.fod.MiuiGestureMonitor", false, classLoader)
            val chenListener = Proxy.newProxyInstance(
                classLoader,
                arrayOf(miuiGestureListenerClass)
            ) { proxy, method, args ->
                dispatchProxy(registration, proxy, method, args)
            }
            val miuiGestureMonitorInstance = miuiGestureMonitorClass.getMethod("getInstance", Context::class.java)
                .invoke(null, context)
            resources.legacyMonitor = miuiGestureMonitorInstance
            resources.legacyListener = chenListener
            resources.legacyListenerClass = miuiGestureListenerClass
            Log.i(MainHook.TAG, "[ChenInputEventDispatcher] init on Android T (Legacy Fod Listener)")
            miuiGestureMonitorInstance.javaClass
                .getMethod("registerPointerEventListener", miuiGestureListenerClass)
                .invoke(miuiGestureMonitorInstance, chenListener)
        } catch (error: Throwable) {
            if (active === registration) active = null
            throw error
        } finally {
            // A synchronous ROM callback can retire this attempt while a receiver is
            // still being constructed. Only dispose resources belonging to this attempt.
            if (active !== registration) resources.dispose()
        }
    }

    /**
     * 构造 InputChannelCompat.InputEventReceiver。
     *
     * Android 15（V）起该构造器首位新增了 name 参数，部分 ROM 还会回移或调整参数，
     * 因此按实际构造器签名匹配参数，避免写死 SDK 判断导致参数数量不匹配而崩溃。
     */
    private fun createReceiver(
        cls: Class<*>,
        inputChannel: Any,
        looper: Looper,
        choreographer: Choreographer,
        listener: Any,
    ): Any {
        val constructor = cls.declaredConstructors.firstOrNull { candidate ->
            candidate.parameterTypes.any { it.isInstance(listener) } &&
                candidate.parameterTypes.all { type ->
                    type == String::class.java ||
                        type.name == "android.view.InputChannel" ||
                        type == Looper::class.java ||
                        type == Choreographer::class.java ||
                        type.isInstance(listener)
                }
        } ?: throw NoSuchMethodException("${cls.name} <init>")

        val args = constructor.parameterTypes.map { type ->
            when {
                type == String::class.java -> "ChenHomeHandleTouchHandler"
                type.name == "android.view.InputChannel" -> inputChannel
                type == Looper::class.java -> looper
                type == Choreographer::class.java -> choreographer
                type.isInstance(listener) -> listener
                else -> throw IllegalArgumentException("Unsupported parameter: $type")
            }
        }.toTypedArray()

        return constructor.apply { isAccessible = true }.newInstance(*args)
    }

    private fun dispatchProxy(
        owner: Registration, proxy: Any, method: java.lang.reflect.Method, args: Array<out Any?>?,
    ): Any? {
        return when {
            method.name == "equals" && method.parameterCount == 1 -> proxy === args?.getOrNull(0)
            method.name == "hashCode" && method.parameterCount == 0 -> System.identityHashCode(proxy)
            method.name == "toString" && method.parameterCount == 0 -> "ChenHomeHandleInputListener"
            (method.name == "onInputEvent" || method.name == "onPointerEvent") &&
                method.parameterCount == 1 && args?.getOrNull(0) is InputEvent -> {
                if (active === owner) {
                    runCatching { owner.listener(args[0] as InputEvent) }.onFailure {
                        Log.w(MainHook.TAG, "Input listener failed", it)
                    }
                }
                HookPolicy.defaultReturn(method.returnType)
            }
            else -> HookPolicy.defaultReturn(method.returnType)
        }
    }

    fun unregisterInputEventListener(listener: (InputEvent) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Input monitor requires main looper" }
        val registration = active ?: return
        if (registration.listener !== listener) return
        active = null
        registration.resources.dispose()
    }
}

/** Clear references before calling the ROM. One failure must not block the other cleanup paths. */
internal class InputMonitorResources(private val onFailure: (Throwable) -> Unit) {
    var receiver: Any? = null
    var monitor: Any? = null
    var legacyMonitor: Any? = null
    var legacyListener: Any? = null
    var legacyListenerClass: Class<*>? = null

    fun dispose() {
        val oldReceiver = receiver
        val oldMonitor = monitor
        val legacy = legacyMonitor
        val listener = legacyListener
        val listenerClass = legacyListenerClass
        receiver = null
        monitor = null
        legacyMonitor = null
        legacyListener = null
        legacyListenerClass = null
        if (oldReceiver != null) runCatching {
            val method = runCatching { oldReceiver.javaClass.getMethod("dispose") }.getOrNull()
            if (method != null) method.invoke(oldReceiver)
            else {
                val inner = oldReceiver.javaClass.getDeclaredField("mReceiver")
                    .apply { isAccessible = true }.get(oldReceiver)
                inner?.javaClass?.getMethod("dispose")?.invoke(inner)
            }
        }.onFailure(onFailure)
        if (oldMonitor != null) runCatching {
            oldMonitor.javaClass.getMethod("dispose").invoke(oldMonitor)
        }.onFailure(onFailure)
        if (legacy != null && listener != null && listenerClass != null) runCatching {
            legacy.javaClass.getMethod("unregisterPointerEventListener", listenerClass).invoke(legacy, listener)
        }.onFailure(onFailure)
    }
}
