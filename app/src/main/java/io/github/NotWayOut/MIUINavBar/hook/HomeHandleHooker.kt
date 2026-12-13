package io.github.NotWayOut.MIUINavBar.hook

import android.animation.ValueAnimator
import io.github.NotWayOut.MIUINavBar.animation.BlurRadiusPolicy
import io.github.NotWayOut.MIUINavBar.animation.HandleAnimationPolicy
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.NotWayOut.MIUINavBar.BuildConfig
import io.github.NotWayOut.MIUINavBar.MainHook
import io.github.NotWayOut.MIUINavBar.config.ACTION_CONFIG_CHANGED
import io.github.NotWayOut.MIUINavBar.config.ConfigSchema
import io.github.NotWayOut.MIUINavBar.config.HomeHandleSettings
import io.github.NotWayOut.MIUINavBar.config.HomeHandleState
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_BLUR_EFFECT
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_DISABLE_MOVE_EVENT
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_FORCE_ALPHA_AT_HOME
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_NO_SPACE
import io.github.NotWayOut.MIUINavBar.gesture.HorizontalHandleDrag
import io.github.NotWayOut.MIUINavBar.hook.MiBlurCompatUtils.isSupportMiBlur
import io.github.NotWayOut.MIUINavBar.hook.MiBlurCompatUtils.setMiBackgroundBlurModeCompat
import io.github.NotWayOut.MIUINavBar.hook.MiBlurCompatUtils.setMiBackgroundBlurRadius
import io.github.NotWayOut.MIUINavBar.hook.MiBlurCompatUtils.setMiViewBlurMode
import io.github.NotWayOut.MIUINavBar.hook.MiBlurCompatUtils.setPassWindowBlurEnabledCompat
import android.content.pm.PackageManager
import java.lang.reflect.Field

/**
 * 小白条（手势线）动画 Hook。
 *
 * 迁移自 MIUI-Extra-YukiAPI 的 HomeHandleAnimatorHooker，使用 libxposed API 102 原生写法：
 * hook(executable).install { chain -> ... }，不再使用 YukiHookAPI 与 XposedHelpers。
 *
 * 跟手位移参考 Art-Chen 的普通模式，不改变导航栏窗口高度或触摸区域。
 */
class HomeHandleHooker(
    private val module: XposedModule,
    private val classLoader: ClassLoader,
    private val prefs: SharedPreferences,
) {

    private companion object {
        const val NAVIGATION_BAR_INFLATER_VIEW = "com.android.systemui.navigationbar.NavigationBarInflaterView"
        const val NAVIGATION_BAR = "com.android.systemui.navigationbar.NavigationBar"
        const val NAVIGATION_HANDLE = "com.android.systemui.navigationbar.gestural.NavigationHandle"
        const val MIUI_ACTIVITY_UTIL = "com.miui.systemui.util.MiuiActivityUtil"
        const val MIUI_TOP_ACTIVITY_OBSERVER = "com.miui.systemui.functions.MiuiTopActivityObserver"
        const val BAR_TRANSITIONS = "com.android.systemui.statusbar.phone.BarTransitions"
        const val PHONE_STATUS_BAR_TRANSITIONS = "com.android.systemui.statusbar.phone.PhoneStatusBarTransitions"
    }

    private val isAboveU = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    private val launcherState = LauncherState<ComponentName>()

    @Volatile private var settingsDirty = true

    private var prefsHasFileChanged: java.lang.reflect.Method? = null
    private var prefsReloadMethod: java.lang.reflect.Method? = null
    private var prefsReflectResolved = false
    private var lastPrefsCheckElapsed = 0L

    private var mContext: Context? = null
    private val mHandler = Handler(Looper.getMainLooper())
    private val inputHandler = Handler(Looper.getMainLooper())
    private val inputLifecycle = HandleInputLifecycle<View, InputEvent>(
        bind = ::bindHandle,
        clear = ::clearHandle,
        register = { handle, listener ->
            ChenInputEventDispatcher.registerInputEventListener(handle.context, classLoader, listener)
            module.log(Log.INFO, MainHook.TAG, "Home handle input monitor registered")
        },
        unregister = ChenInputEventDispatcher::unregisterInputEventListener,
        onInput = ::onInputEvent,
        onFailure = { module.log(Log.ERROR, MainHook.TAG, "Home handle binding or input monitor failed", it) },
    )
    private var receiverRegistered = false
    private var userPresentReceiverRegistered = false
    private val handleWorkToken = Any()
    private var loggedInputError = false
    private var lastInputErrorElapsed = 0L
    // getDisplayId is a hidden InputEvent API; resolve it once, not through the SDK stub.
    private val inputDisplayMethod = runCatching { InputEvent::class.java.getMethod("getDisplayId") }.getOrNull()

    private val mHomeHandle: View? get() = inputLifecycle.handle
    private val generation: Long get() = inputLifecycle.generation

    private var mHomeHandleId = -1
    private val navigationBarHeights = IntArray(4)
    private val realDisplaySize = Point()
    private var origBarHeight = 0
    private val handleReady: Boolean get() = mHomeHandle != null
    private var movementDisabled = false
    private var baseTranslationX = 0f
    private val drag = HorizontalHandleDrag()
    private var debugDragDirections = 0
    private var useMiBlur = false
    private val handleIntensityCache = HandleIntensityCache()
    private val handleColorState = HandleColorState<View>(
        readColors = { view -> view.getIntFieldCompat("mDarkColor") to view.getIntFieldCompat("mLightColor") },
        writeColors = { view, dark, light ->
            view.setIntFieldCompat("mDarkColor", dark)
            view.setIntFieldCompat("mLightColor", light)
        },
        repaint = { view, intensity ->
            // Optional ROM cache: a miss must not skip the actual setter/repaint.
            handleIntensityCache.invalidate(view)
            findMethodCompat(view.javaClass, "setDarkIntensity", java.lang.Float.TYPE).invoke(view, intensity)
            view.invalidate()
        },
        onFailure = { error -> module.log(Log.WARN, MainHook.TAG, "Home handle color update/restore failed; will retry", error) },
        elapsedMillis = SystemClock::elapsedRealtime,
    )
    private val configUpdates = HandleConfigRefresh(
        prefs = prefs,
        onMain = ::onMain,
        postDelayed = { task, delay -> mHandler.postDelayed({ safely { task.run() } }, delay) },
        markDirty = { settingsDirty = true },
        onEnabled = handleColorState::setEnabled,
        refresh = { animateStateWhenIdle(if (mIsInHome) HomeHandleState.HOME else HomeHandleState.NORMAL) },
        onRegistrationFailure = { error ->
            module.log(Log.WARN, MainHook.TAG, "Failed to register remote preferences listener; config broadcast remains available", error)
        },
    )
    private var orientation = 0
    private var forceAlphaAtHome = false
    private var noSpace = false

    private val topActivityUpdates = TopActivityUpdates<Any, ComponentName>(
        launcherState = launcherState,
        onMain = ::onMain,
        readTop = { observer -> runCatching { observer?.getObjectFieldCompat("mTopActivity") as? ComponentName }.getOrNull() },
        topPackage = { it.packageName },
        readSmallWindow = { observer ->
            runCatching { observer?.getObjectFieldCompat("mInSmallWindow") as? Boolean == true }.getOrDefault(false)
        },
        resolveHome = { observer -> resolveLauncherPackage(observerContext(observer)) },
        onChanged = ::onTopActivityChanged,
    )

    private val mIsInHome: Boolean get() = launcherState.isInHome

    private lateinit var normalSettings: HomeHandleSettings
    private lateinit var pressedSettings: HomeHandleSettings
    private lateinit var onHomeSettings: HomeHandleSettings

    private lateinit var zoomXAnimator: ValueAnimator
    private lateinit var zoomYAnimator: ValueAnimator
    private lateinit var xAnimator: ValueAnimator
    private lateinit var yAnimator: ValueAnimator
    private lateinit var alphaAnimator: ValueAnimator

    private val blurRadius = BlurRadiusPolicy()
    private val effectiveBlur: Boolean get() = blurRadius.active
    private var originalTranslationX = 0f
    private var originalTranslationY = 0f
    private val launcherBlurActive: Boolean get() = launcherState.blurActive
    private var writingVisuals = false
    private val visuals = HandleVisualState()
    private val installedHooks = mutableListOf<XposedInterface.HookHandle>()

    private fun XposedInterface.HookBuilder.install(hooker: XposedInterface.Hooker) {
        installedHooks += intercept(hooker)
    }

    private fun installFeature(name: String, block: () -> Unit): Boolean {
        val start = installedHooks.size
        return try {
            block()
            true
        } catch (error: Throwable) {
            installedHooks.subList(start, installedHooks.size).toList().asReversed().forEach {
                runCatching { it.unhook() }.onFailure { failure ->
                    module.log(Log.ERROR, MainHook.TAG, "Failed to roll back $name hook", failure)
                }
            }
            installedHooks.subList(start, installedHooks.size).clear()
            module.log(Log.ERROR, MainHook.TAG, "Disabled hook feature: $name", error)
            false
        }
    }

    private fun safely(block: () -> Unit) {
        try { block() } catch (error: Throwable) {
            module.log(Log.WARN, MainHook.TAG, "Home handle callback failed", error)
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == mHandler.looper) safely(block)
        else mHandler.post { safely(block) }
    }

    private fun writeVisuals(block: () -> Unit) {
        val previous = writingVisuals
        writingVisuals = true
        try { block() } finally { writingVisuals = previous }
    }

    private fun cancelOpacity() {
        blurRadius.cancel()
        if (!this::alphaAnimator.isInitialized) return
        alphaAnimator.removeAllListeners()
        alphaAnimator.removeAllUpdateListeners()
        alphaAnimator.cancel()
    }

    private fun cancelAnimations() {
        cancelOpacity()
        if (this::zoomXAnimator.isInitialized) zoomXAnimator.cancel()
        if (this::zoomYAnimator.isInitialized) zoomYAnimator.cancel()
        if (this::xAnimator.isInitialized) xAnimator.cancel()
        if (this::yAnimator.isInitialized) yAnimator.cancel()
        drag.reset()
    }

    private fun clearHandle(old: View) {
        // The lifecycle has already revoked the registration and invalidated its generation.
        // Keep process-level top-activity/config notifications and the input copy recyclers.
        mHandler.removeCallbacksAndMessages(handleWorkToken)
        cancelAnimations()
        if (effectiveBlur) clearBlur(old)
        blurRadius.reset()
        baseTranslationX = 0f
        // A detached inflater can reattach with the same View. Recover just the system
        // factors so a module-owned zero does not get latched as a system hide on rebind.
        safely {
            writeVisuals {
                old.alpha = visuals.setModule(0, 1f)
                old.scaleX = visuals.setModule(1, 1f)
                old.scaleY = visuals.setModule(2, 1f)
                old.translationX = originalTranslationX
                old.translationY = originalTranslationY
            }
        }
        visuals.reset(1f, 1f, 1f)
    }

    fun hook() {
        MiBlurCompatUtils.classLoader = classLoader
        // Core is transactional; optional ROM integrations fail independently.
        if (!installFeature("navigation core") {
                hookSystemVisibility()
                hookNavigationBarInflaterView()
                hookNavigationBar()
            }) error("Navigation core hooks were rolled back")
        configUpdates.register()
        installFeature("top activity") { hookTopActivityChanged() }
        installFeature("handle colors") { hookNavigationHandle() }
        installFeature("bar transitions") { hookBarTransitions() }
    }

    private fun hookSystemVisibility() {
        listOf("setAlpha", "setScaleX", "setScaleY").forEachIndexed { index, name ->
            module.hook(View::class.java.getDeclaredMethod(name, java.lang.Float.TYPE)).install { chain ->
                val handle = mHomeHandle
                if (handle == null || chain.thisObject !== handle || writingVisuals) return@install chain.proceed()
                val epoch = generation
                val wasHidden = visuals.hidden
                // Compose every external animation frame with the module's independent value.
                // A system fade ending at 1 must not overwrite a configured alpha of 0 or 0.4.
                val value = visuals.setSystem(index, chain.getArg(0) as Float)
                val result = chain.proceed(arrayOf(value))
                if (epoch != generation) return@install result
                if (visuals.hidden) {
                    safely { cancelAnimations() }
                } else if (wasHidden) {
                    onMain {
                        if (epoch == generation) {
                            animateStateWhenIdle(if (mIsInHome) HomeHandleState.HOME else HomeHandleState.NORMAL)
                        }
                    }
                }
                result
            }
        }
    }

    private fun setModuleVisual(axis: Int, value: Float) = writeVisuals {
        val handle = mHomeHandle ?: return@writeVisuals
        val combined = visuals.setModule(axis, value)
        when (axis) {
            0 -> handle.alpha = combined
            1 -> handle.scaleX = combined
            2 -> handle.scaleY = combined
        }
    }

    private fun positionInterpolator() = PathInterpolator(
        HandleAnimationPolicy.POSITION_X1, HandleAnimationPolicy.POSITION_Y1,
        HandleAnimationPolicy.POSITION_X2, HandleAnimationPolicy.POSITION_Y2,
    )

    private fun isPrimaryDisplay(context: Context): Boolean = runCatching {
        HookPolicy.supportsDisplay(context.display.displayId)
    }.getOrDefault(false)

    private fun isPrimaryNavigationBar(bar: Any): Boolean = runCatching {
        isPrimaryDisplay(bar.getObjectFieldCompat("mContext") as Context)
    }.getOrDefault(false)

    /* ---------------------------------- 配置读取 ---------------------------------- */

    private fun updateSettings(force: Boolean = false) {
        refreshPrefsIfChanged()
        if (force || settingsDirty) {
            val values = ConfigSchema.normalize(prefs.all)
            normalSettings = HomeHandleSettings.fromNormalized(values, HomeHandleState.NORMAL)
            pressedSettings = HomeHandleSettings.fromNormalized(values, HomeHandleState.PRESSED)
            onHomeSettings = HomeHandleSettings.fromNormalized(values, HomeHandleState.HOME)

            useMiBlur = values.getValue(KEY_HOME_HANDLE_BLUR_EFFECT) as Boolean
            forceAlphaAtHome = values.getValue(KEY_HOME_HANDLE_FORCE_ALPHA_AT_HOME) as Boolean
            noSpace = values.getValue(KEY_HOME_HANDLE_NO_SPACE) as Boolean
            movementDisabled = values.getValue(KEY_HOME_HANDLE_DISABLE_MOVE_EVENT) as Boolean
            settingsDirty = false
        }
    }

    /**
     * 热更新配置的兜底路径。
     *
     * 正常情况下配置变更由设置页广播（[ACTION_CONFIG_CHANGED]）触发，几乎零开销；
     * 这里仅以低频（2 秒）检查文件变化，兼容广播未能送达的框架，避免每次触摸都做文件 stat。
     */
    private fun refreshPrefsIfChanged() {
        if (settingsDirty) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastPrefsCheckElapsed < 2000L) return
        lastPrefsCheckElapsed = now

        if (!prefsReflectResolved) {
            prefsReflectResolved = true
            prefsHasFileChanged = runCatching {
                prefs.javaClass.getMethod("hasFileChanged")
            }.getOrNull()
            prefsReloadMethod = runCatching {
                prefs.javaClass.getMethod("reload")
            }.getOrNull()
        }

        val hasFileChanged = prefsHasFileChanged ?: return
        val changed = runCatching {
            hasFileChanged.invoke(prefs) as? Boolean
        }.getOrNull() ?: return

        if (changed) {
            safely { prefsReloadMethod?.invoke(prefs) }
            settingsDirty = true
        }
    }

    /* ----------------------------------- 动画 ----------------------------------- */

    private fun positionAnimator(epoch: Long, applyValue: (View, Float) -> Unit) = ValueAnimator().apply {
        interpolator = positionInterpolator()
        addUpdateListener { animator ->
            val view = mHomeHandle
            if (view != null && epoch == generation) safely { applyValue(view, animator.animatedValue as Float) }
        }
    }

    private fun animateZoomTo(scaleX: Float, scaleY: Float, duration: Long) {
        val handle = mHomeHandle ?: return
        handle.pivotX = (handle.width / 2).toFloat()
        if (zoomXAnimator.isRunning) zoomXAnimator.cancel()
        if (zoomYAnimator.isRunning) zoomYAnimator.cancel()

        zoomXAnimator.setFloatValues(visuals.moduleValue(1), scaleX)
        zoomYAnimator.setFloatValues(visuals.moduleValue(2), scaleY)
        zoomXAnimator.duration = HandleAnimationPolicy.duration(duration)
        zoomYAnimator.duration = HandleAnimationPolicy.duration(duration)

        zoomXAnimator.start()
        zoomYAnimator.start()
    }

    private fun animateHomeHandleX(duration: Long, offset: Float) {
        val handle = mHomeHandle ?: return
        xAnimator.cancel()
        // After release, offsetX is zero but the View is still at the last drawn position.
        baseTranslationX = handle.translationX - drag.offsetX
        xAnimator.duration = HandleAnimationPolicy.duration(duration)
        xAnimator.setFloatValues(baseTranslationX, offset)
        xAnimator.start()
    }

    private fun animateHomeHandleY(duration: Long, offset: Float) {
        val handle = mHomeHandle ?: return
        yAnimator.cancel()
        yAnimator.duration = HandleAnimationPolicy.duration(duration)
        yAnimator.setFloatValues(handle.translationY, offset)

        yAnimator.start()
    }

    private fun animateHomeHandleXYToNormal(type: HomeHandleState) {
        val setting = when (type) {
            HomeHandleState.NORMAL -> normalSettings
            HomeHandleState.HOME -> onHomeSettings
            HomeHandleState.PRESSED -> pressedSettings
        }
        animateHomeHandleX(setting.xyAnimDuration, setting.offsetX)
        animateHomeHandleY(setting.xyAnimDuration, setting.offsetY)
    }

    private fun opacityHomeHandle(type: HomeHandleState) {
        if (!handleReady) return
        updateSettings()
        val setting = when (type) {
            HomeHandleState.HOME -> onHomeSettings
            HomeHandleState.NORMAL -> normalSettings
            HomeHandleState.PRESSED -> pressedSettings
        }
        val handle = mHomeHandle ?: return
        val duration = HandleAnimationPolicy.duration(setting.alphaAnimDuration)
        if (!this::alphaAnimator.isInitialized) alphaAnimator = ValueAnimator().apply {
            interpolator = android.animation.TimeInterpolator(HandleAnimationPolicy::alphaFraction)
        }
        cancelOpacity()
        val degree = BlurRadiusPolicy.target(setting.transDegree)
        val targetAlpha = BlurRadiusPolicy.alpha(degree)
        val supported = useMiBlur && runCatching { handle.isSupportMiBlur() }.getOrDefault(false)
        val requested = HookPolicy.useBlur(useMiBlur, supported,
            orientation, forceAlphaAtHome && type == HomeHandleState.HOME, launcherBlurActive)
        val transition = if (requested) blurRadius.start(degree) { radius ->
            handle.setMiBackgroundBlurModeCompat(1)
            handle.setMiBackgroundBlurRadius(radius)
            handle.setMiViewBlurMode(2)
            handle.setPassWindowBlurEnabledCompat(true)
        } else null
        if (transition != null) {
            setModuleVisual(0, 1f)
        } else if (requested || effectiveBlur) {
            // Clean up partial initialization and material changes during an animation.
            blurRadius.reset()
            clearBlur(handle)
        }
        refreshHandleColors()
        val epoch = generation
        if (transition == null) {
            alphaAnimator.setFloatValues(visuals.moduleValue(0), targetAlpha)
            alphaAnimator.addUpdateListener { animator ->
                if (epoch == generation && handle === mHomeHandle) {
                    safely { setModuleVisual(0, animator.animatedValue as Float) }
                }
            }
        } else {
            // animatedFraction already contains the animator's easing, applied once.
            val writeRadius: (Int) -> Unit = { handle.setMiBackgroundBlurRadius(it) }
            alphaAnimator.setFloatValues(0f, 1f)
            alphaAnimator.addUpdateListener { animator ->
                if (epoch != generation || handle !== mHomeHandle) return@addUpdateListener
                if (blurRadius.frame(transition, animator.animatedFraction, writeRadius) == BlurRadiusPolicy.Frame.FAILED) {
                    safely {
                        clearBlur(handle)
                        setModuleVisual(0, targetAlpha)
                        refreshHandleColors()
                    }
                }
            }
        }
        alphaAnimator.duration = duration
        alphaAnimator.start()
        animateZoomTo(setting.scaleX, setting.scaleY, setting.scaleAnimDuration)
    }

    private fun clearBlur(handle: View) {
        safely { handle.setMiBackgroundBlurRadius(0) }
        safely { handle.setMiBackgroundBlurModeCompat(0) }
        safely { handle.setMiViewBlurMode(0) }
        safely { handle.setPassWindowBlurEnabledCompat(false) }
    }

    /** Main-thread reconciliation only; no extra global hooks for RenderNode animations. */
    private fun reconcileSystemHidden() {
        if (!handleReady) return
        val handle = mHomeHandle ?: return
        val actual = floatArrayOf(handle.alpha, handle.scaleX, handle.scaleY)
        actual.forEachIndexed { axis, value ->
            if (visuals.reconcile(axis, value)) setModuleVisual(axis, visuals.moduleValue(axis))
        }
    }

    private fun animateStateWhenIdle(state: HomeHandleState) {
        // Color restoration is independent of handle generation, dragging and system hiding.
        // This is not a full hot hook restart: initial enabling/no-space still requires restart.
        configUpdates.reconcileEnabled()
        // The launcher may change while a quick-switch gesture is still in progress.
        if (!handleReady) return
        reconcileSystemHidden()
        if (drag.isActive || visuals.hidden) return
        opacityHomeHandle(state)
        animateHomeHandleXYToNormal(state)
    }

    /* ---------------------------------- 输入事件 ---------------------------------- */

    private fun onInputEvent(inputEvent: InputEvent, epoch: Long) {
        if (inputEvent !is MotionEvent || !inputEvent.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return
        when (inputEvent.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> Unit
            else -> return
        }
        // InputChannelCompat already delivers on the main looper. Only copy legacy off-thread events.
        if (Looper.myLooper() == mHandler.looper) {
            handleMotionEventSafely(inputEvent)
        } else {
            // Keep the registration epoch even if teardown raced the event copy. Let the
            // queued work run its finally block to recycle the copy after a generation change.
            val copy = MotionEvent.obtainNoHistory(inputEvent)
            if (!inputHandler.post {
                    try {
                        if (epoch == generation) handleMotionEventSafely(copy)
                    } finally {
                        copy.recycle()
                    }
                }) copy.recycle()
        }
    }

    private fun handleMotionEventSafely(event: MotionEvent) {
        try {
            handleMotionEvent(event)
        } catch (error: Exception) {
            drag.reset()
            // Rate-limit instead of a one-shot latch: new failure kinds stay visible.
            val now = SystemClock.elapsedRealtime()
            if (!loggedInputError || now - lastInputErrorElapsed >= 30_000L) {
                loggedInputError = true
                lastInputErrorElapsed = now
                module.log(Log.WARN, MainHook.TAG, "Home handle gesture update failed", error)
            }
        }
    }

    private fun parentsVisible(handle: View): Boolean {
        var parent = handle.parent
        while (parent is View) {
            if (parent.alpha <= 0f || parent.scaleX <= 0f || parent.scaleY <= 0f) return false
            parent = parent.parent
        }
        return true
    }

    private fun handleMotionEvent(event: MotionEvent) {
        if (!handleReady) return
        val handle = mHomeHandle ?: return
        val eventDisplay = inputDisplayMethod?.invoke(event) as? Int
        if (!HookPolicy.supportsDisplay(eventDisplay) || handle.display?.displayId != eventDisplay) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishPress()
                reconcileSystemHidden()
                if (!HookPolicy.canPress(handle.isAttachedToWindow, handle.isShown,
                        handle.windowVisibility == View.VISIBLE, visuals.hidden, parentsVisible(handle))) return
                val display = handle.display ?: return
                @Suppress("DEPRECATION")
                display.getRealSize(realDisplaySize)
                val navHeight = navigationBarHeights.getOrNull(display.rotation)?.takeIf { it > 0 }
                    ?: origBarHeight.takeIf { it > 0 } ?: return
                val legacyHeight = if (!isAboveU) getScreenHeight(handle.context) else null
                val top = if (legacyHeight != null && realDisplaySize.y - legacyHeight in 2..(navHeight * 2)) {
                    legacyHeight
                } else {
                    realDisplaySize.y - navHeight
                }
                val x = event.rawX
                val y = event.rawY
                if (x < 0f || x >= realDisplaySize.x || y < top || y >= realDisplaySize.y) return

                updateSettings()
                val limitPx = minOf(realDisplaySize.x * 0.2f, 96f * handle.resources.displayMetrics.density)
                drag.start(event.getPointerId(0), event.downTime, x, limitPx)
                if (drag.isActive) {
                    opacityHomeHandle(HomeHandleState.PRESSED)
                    animateHomeHandleXYToNormal(HomeHandleState.PRESSED)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val pointer = drag.activePointer(event.downTime)
                if (pointer < 0 || movementDisabled) return
                val index = event.findPointerIndex(pointer)
                if (index < 0 || !handle.isAttachedToWindow || !handle.isShown) {
                    finishPress()
                    return
                }
                val offset = drag.move(pointer, event.downTime, event.getRawX(index)) ?: return
                handle.translationX = baseTranslationX + offset
                if (BuildConfig.DEBUG && offset != 0f) {
                    val direction = if (offset < 0f) 1 else 2
                    if (debugDragDirections and direction == 0) {
                        debugDragDirections = debugDragDirections or direction
                        // No input coordinates or app details are logged.
                        module.log(Log.DEBUG, MainHook.TAG, "Horizontal follow applied: ${if (direction == 1) "left" else "right"}")
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drag.belongsTo(event.downTime)) finishPress()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (drag.activePointer(event.downTime) == event.getPointerId(event.actionIndex)) finishPress()
            }
        }
    }

    private fun finishPress() {
        if (!drag.isActive) return
        drag.reset()
        if (handleReady && mHomeHandle?.isAttachedToWindow == true) {
            animateStateWhenIdle(if (mIsInHome) HomeHandleState.HOME else HomeHandleState.NORMAL)
        }
    }

    private fun resolveLauncherPackage(context: Context?): String? {
        val ctx = context ?: mContext ?: return null
        return runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            ctx.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        }.getOrNull()
    }

    private fun observerContext(observer: Any?): Context? =
        runCatching { observer?.getObjectFieldCompat("mContext") as? Context }.getOrNull() ?: mContext

    private fun onTopActivityChanged(observer: Any?) {
        animateStateWhenIdle(if (mIsInHome) HomeHandleState.HOME else HomeHandleState.NORMAL)
        // Never turn an unknown/Resolver/SystemUI HOME result into an untargeted broadcast.
        val launcher = launcherState.launcherPackage ?: return
        observerContext(observer)?.sendBroadcast(Intent("chen.action.top_activity.switched").apply {
            `package` = launcher
            putExtra("isEnteredHome", mIsInHome)
        })
    }

    private fun onUserPresent() = topActivityUpdates.onUserPresent()

    /* ----------------------------------- Hook ----------------------------------- */

    private fun hookNavigationBarInflaterView() {
        val clazz = Class.forName(NAVIGATION_BAR_INFLATER_VIEW, false, classLoader)

        if (!isAboveU) {
            module.hook(
                clazz.getDeclaredMethod(
                    "createView",
                    String::class.java,
                    ViewGroup::class.java,
                    android.view.LayoutInflater::class.java
                )
            ).install { chain ->
                val result = chain.proceed()
                val str = chain.getArg(0) as String
                if ("home_handle" == extractButton(str) && result is View && isPrimaryDisplay(result.context)) {
                    mHomeHandleId = result.id
                }
                result
            }
        }

        module.hook(clazz.getDeclaredConstructor(Context::class.java, android.util.AttributeSet::class.java))
            .install { chain ->
                val result = chain.proceed()
                val inflater = chain.thisObject as? View ?: return@install result
                onMain { observeInflater(inflater) }
                result
            }

        module.hook(clazz.getDeclaredMethod("inflateLayout", String::class.java)).install { chain ->
            val result = chain.proceed()
            val inflater = chain.thisObject as? View ?: return@install result
            onMain { observeInflater(inflater) }
            result
        }

        // Some builds only update mNavBarMode, without inflating a new layout.
        NavigationModeCallback.resolve(clazz)?.let { callback ->
            installFeature("navigation mode callback") {
                module.hook(callback.method).install { chain ->
                    val result = chain.proceed()
                    val receiver = chain.thisObject
                    onMain { (callback.inflater(receiver) as? View)?.let(::observeInflater) }
                    result
                }
            }
        }
    }

    private val inflaterAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = onMain { observeInflater(view) }
        override fun onViewDetachedFromWindow(view: View) = onMain { inputLifecycle.detach(view) }
    }

    @SuppressLint("DiscouragedApi")
    private fun observeInflater(inflater: View) {
        val context = inflater.context
        val display = runCatching { inflater.display?.displayId ?: context.display.displayId }.getOrNull()
        if (!inputLifecycle.observe(inflater, display) { view ->
                view.addOnAttachStateChangeListener(inflaterAttachment)
                val processContext = context.applicationContext ?: context
                mContext = processContext
                registerReceivers(processContext)
            }) return
        // The constructor may call inflateLayout before the hook returns, or the new
        // layout may still be unattached. Only an attached primary inflater takes over.
        if (!inflater.isAttachedToWindow) return
        val mode = runCatching { inflater.getIntFieldCompat("mNavBarMode") }
            .onFailure { module.log(Log.WARN, MainHook.TAG, "Navigation mode lookup failed", it) }.getOrNull()
        inputLifecycle.update(inflater, mode) {
            val horizontal = inflater.getObjectFieldCompat("mHorizontal") as FrameLayout
            if (isAboveU && mHomeHandleId <= 0) {
                val ctx = horizontal.context
                mHomeHandleId = ctx.resources.getIdentifier("home_handle", "id", ctx.packageName)
            }
            if (mHomeHandleId <= 0) return@update null
            horizontal.findViewById<View>(mHomeHandleId)?.takeIf { isPrimaryDisplay(it.context) }
        }
    }

    private fun bindHandle(handle: View) {
        visuals.reset(handle.alpha, handle.scaleX, handle.scaleY)
        originalTranslationX = handle.translationX
        originalTranslationY = handle.translationY
        baseTranslationX = originalTranslationX
        val epoch = generation
        zoomXAnimator = positionAnimator(epoch) { _, value -> setModuleVisual(1, value) }
        zoomYAnimator = positionAnimator(epoch) { _, value -> setModuleVisual(2, value) }
        xAnimator = positionAnimator(epoch) { view, value ->
            baseTranslationX = value
            view.translationX = value + drag.offsetX
        }
        yAnimator = positionAnimator(epoch) { view, value -> view.translationY = value }
        safely { updateSettings(true) }
        mHandler.postAtTime({
            safely {
                if (epoch == generation && mHomeHandle === handle) {
                    animateStateWhenIdle(if (mIsInHome) HomeHandleState.HOME else HomeHandleState.NORMAL)
                }
            }
        }, handleWorkToken, SystemClock.uptimeMillis())
    }

    private fun barInflater(bar: Any): View? = runCatching {
        bar.getObjectFieldCompat("mView")?.getObjectFieldCompat("mNavigationInflaterView") as? View
    }.getOrNull()

    private fun hookNavigationBar() {
        val clazz = Class.forName(NAVIGATION_BAR, false, classLoader)

        module.hook(clazz.getDeclaredMethod("getBarLayoutParamsForRotation", java.lang.Integer.TYPE))
            .install { chain ->
                val result = chain.proceed() as WindowManager.LayoutParams
                val orientationFor = chain.getArg(0) as Int

                if (!isPrimaryNavigationBar(chain.thisObject)) return@install result
                // This callback can belong to a previous bar. Only the owning inflater
                // controls the active handle. Always leave non-gestural dimensions alone.
                if (runCatching { chain.thisObject.getIntFieldCompat("mNavBarMode") }.getOrNull() != 2) return@install result
                if (!inputLifecycle.acceptsBar(barInflater(chain.thisObject), generation)) return@install result

                if (orientationFor in navigationBarHeights.indices && result.height > 0) {
                    navigationBarHeights[orientationFor] = result.height
                    if (orientationFor == 0) origBarHeight = result.height
                }

                safely {
                    updateSettings()
                    if (!noSpace || orientationFor != 0) return@safely
                    lateinit var inset: Insets
                    lateinit var insets: Array<Insets>
                    lateinit var insetsProviderArr: Array<*>
                    lateinit var insetsProviderOverride: Any
                    if (!isAboveU) {
                        @Suppress("UNCHECKED_CAST")
                        insets = getFieldValue(result, "providedInternalInsets") as Array<Insets>
                        inset = insets[1]
                    } else {
                        // U 以上
                        insetsProviderArr = getFieldValue(result, "providedInsets") as Array<*>
                        insetsProviderOverride = insetsProviderArr[0]!!
                        inset = findMethodCompat(insetsProviderOverride.javaClass, "getInsetsSize")
                            .invoke(insetsProviderOverride) as Insets
                    }

                    updateSettings()
                    if (noSpace && orientationFor == 0) {
                        inset = if (isAboveU) {
                            Insets.of(inset.left, 0, inset.right, 0)
                        } else {
                            Insets.of(inset.left, result.height, inset.right, 0)
                        }
                    }

                    // 应用 Inset
                    if (!isAboveU) {
                        insets[1] = inset
                        setFieldValue(result, "providedInternalInsets", insets)
                    } else {
                        findMethodCompat(insetsProviderOverride.javaClass, "setInsetsSize", Insets::class.java)
                            .invoke(insetsProviderOverride, inset)
                        setFieldValue(result, "providedInsets", insetsProviderArr)
                    }
                }
                result
            }

        module.hook(clazz.getDeclaredMethod("repositionNavigationBar", java.lang.Integer.TYPE))
            .install { chain ->
                val newOrientation = chain.getArg(0) as Int
                val result = chain.proceed()
                val bar = chain.thisObject
                if (!isPrimaryNavigationBar(bar)) return@install result
                val epoch = generation
                onMain {
                    if (!inputLifecycle.acceptsBar(barInflater(bar), epoch)) return@onMain
                    if (newOrientation != orientation) {
                        orientation = newOrientation
                        finishPress()
                        animateStateWhenIdle(if (mIsInHome) HomeHandleState.HOME else HomeHandleState.NORMAL)
                    }
                }
                result
            }
    }

    private fun hookTopActivityChanged() {
        val clazz = Class.forName(if (isAboveU) MIUI_TOP_ACTIVITY_OBSERVER else MIUI_ACTIVITY_UTIL, false, classLoader)
        val activityChangedNotify = TopActivityUpdates.notificationMethod(clazz, isAboveU)

        // U+ updateTopActivity (including constructor initialization), stack and freeform
        // events converge on notifyListeners(). Do not also hook the moved-to-front wrapper.
        module.hook(activityChangedNotify).install { chain ->
            val result = chain.proceed()
            topActivityUpdates.onNotification(chain.thisObject)
            result
        }
    }

    private fun hookNavigationHandle() {
        val clazz = Class.forName(NAVIGATION_HANDLE, false, classLoader)
        module.hook(clazz.getDeclaredMethod("setDarkIntensity", java.lang.Float.TYPE))
            .install { chain ->
                val view = chain.thisObject as View
                if (isPrimaryDisplay(view.context)) {
                    val intensity = chain.getArg(0) as Float
                    val onMainThread = Looper.myLooper() == mHandler.looper
                    // Capture an external sequence before dispatch; internal setter re-entry
                    // consumes none, and an older queued callback cannot repaint a newer value.
                    handleColorState.onIntensity(view, intensity, ::onMain) {
                        configUpdates.reconcileEnabled()
                        if (handleReady && view === mHomeHandle) {
                            if (applyHandleColors(view, repaintNow = !onMainThread) && onMainThread) {
                                // The following proceed() must repaint even at unchanged intensity.
                                handleIntensityCache.invalidate(view)
                            }
                        }
                    }
                }
                chain.proceed()
            }
    }

    // Both entry points reconcile the master switch first. HandleColorState also checks it.
    private fun applyHandleColors(view: View, repaintNow: Boolean = false): Boolean {
        return handleColorState.apply(view, repaintNow) { colors ->
            fun tint(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
            tint(colors.dark, if (effectiveBlur) 0x55 else 0xee) to
                tint(colors.light, if (effectiveBlur) 0x77 else 0xdd)
        }
    }

    private fun refreshHandleColors() {
        // Disabled restoration must not be hidden behind handleReady or animation/drag gates.
        if (!configUpdates.reconcileEnabled() || !handleReady) return
        mHomeHandle?.let { applyHandleColors(it, repaintNow = true) }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag") // Explicit flags on 33+; legacy overload on 31/32.
    private fun registerReceivers(context: Context) {
        if (!userPresentReceiverRegistered) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_USER_PRESENT) onMain { onUserPresent() }
                }
            }
            safely {
                val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
                HandleReceiverPolicy.register(Build.VERSION.SDK_INT, HandleReceiverPolicy.Channel.USER_PRESENT,
                    legacy = { context.registerReceiver(receiver, filter) },
                    flagged = { flags -> context.registerReceiver(receiver, filter, flags) })
                userPresentReceiverRegistered = true
            }
        }
        if (receiverRegistered) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                onMain {
                    when (intent?.action) {
                        ACTION_CONFIG_CHANGED -> {
                            // Ignore all extras: this only invalidates the authoritative framework store.
                            configUpdates.invalidate()
                        }
                        "chen.action.home.blur.state.switched" -> {
                            // Unauthenticated legacy visual hint; export flags do NOT prevent spoofing.
                            launcherState.setBlurHint(intent.getBooleanExtra("active", false))
                            requestConfigRefresh()
                        }
                    }
                }
            }
        }
        val filter = IntentFilter(ACTION_CONFIG_CHANGED).apply {
            addAction("chen.action.home.blur.state.switched")
        }
        safely {
            // Settings/launcher have different UIDs from SystemUI. Package targeting is not
            // authorization. Config carries no trusted values; blur's active extra is only a hint.
            HandleReceiverPolicy.register(Build.VERSION.SDK_INT, HandleReceiverPolicy.Channel.CONFIG_AND_BLUR,
                legacy = { context.registerReceiver(receiver, filter) },
                flagged = { flags -> context.registerReceiver(receiver, filter, flags) })
            receiverRegistered = true
        }
    }

    private fun requestConfigRefresh() = configUpdates.request()

    private fun hookBarTransitions() {
        updateSettings(true)
        if (!noSpace) return

        val statusBarCls = Class.forName(PHONE_STATUS_BAR_TRANSITIONS, false, classLoader)
        val barTransitionsCls = Class.forName(BAR_TRANSITIONS, false, classLoader)
        val applyModeBackground = barTransitionsCls.declaredMethods.first {
            it.name == "applyModeBackground" && it.parameterCount == 2
        }

        module.hook(applyModeBackground).install { chain ->
            // 忽略状态栏过渡
            val view = runCatching { chain.thisObject.getObjectFieldCompat("mView") as? View }.getOrNull()
            if (statusBarCls.isInstance(chain.thisObject) || view == null || !isPrimaryDisplay(view.context)) {
                return@install chain.proceed()
            }

            // NavigationBarView.reorient() may run before its child inflater attaches.
            val navMode = runCatching { view.getIntFieldCompat("mNavBarMode") }.getOrNull()
            if (inputLifecycle.replaceBackground(navMode, orientation, chain.getArg(0) as Int)) {
                chain.proceed(arrayOf(0, chain.getArg(1)))
            } else {
                chain.proceed()
            }
        }
    }

    /* ---------------------------------- 反射辅助 ---------------------------------- */

    private fun findFieldCompat(clazz: Class<*>, name: String): Field {
        var c: Class<*>? = clazz
        while (c != null) {
            try {
                return c.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        throw NoSuchFieldException("${clazz.name}#$name")
    }

    private fun findMethodCompat(clazz: Class<*>, name: String, vararg parameterTypes: Class<*>): java.lang.reflect.Method {
        var c: Class<*>? = clazz
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                c = c.superclass
            }
        }
        throw NoSuchMethodException("${clazz.name}#$name")
    }

    private fun getFieldValue(obj: Any, name: String): Any? =
        findFieldCompat(obj.javaClass, name).get(obj)

    private fun setFieldValue(obj: Any, name: String, value: Any?) {
        findFieldCompat(obj.javaClass, name).set(obj, value)
    }

    private fun Any.getObjectFieldCompat(name: String): Any? = getFieldValue(this, name)

    private fun Any.getIntFieldCompat(name: String): Int =
        findFieldCompat(javaClass, name).getInt(this)

    private fun Any.setIntFieldCompat(name: String, value: Int) {
        findFieldCompat(javaClass, name).setInt(this, value)
    }

    /* ---------------------------------- 屏幕信息 ---------------------------------- */

    private fun getScreenHeight(context: Context): Int {
        return context.resources?.displayMetrics?.heightPixels ?: 0
    }

    private fun extractButton(str: String): String {
        return if (!str.contains("[")) str else str.substring(0, str.indexOf("["))
    }
}
