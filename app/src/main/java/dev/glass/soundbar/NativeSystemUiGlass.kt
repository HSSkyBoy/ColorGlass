package dev.glass.soundbar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Extends NativeLiquidGlass (iOS 26 / iOS 27 AGSL shader) to ColorOS 17
 * SystemUI Control Center (QS tiles, sliders, media cards, detail sheets),
 * System Notifications (shade, lockscreen, heads-up cards), and the
 * full-screen shade/Control Center backdrop overlay & blur (ScrimView).
 */
internal object NativeSystemUiGlass {
    private enum class AutoBlurKind {
        NONE,
        CONTROL_CENTER,
        NOTIFICATION_CONTROL,
        LOCKSCREEN_CAPSULE,
        SCRIM_BACKDROP,
    }

    private class AutoBlurEntry(
        val kind: AutoBlurKind,
        val host: WeakReference<View>?,
        val proxy: Any?,
        val config: Any?,
        val role: LiquidGlassSurfaceRole,
        var lastSettings: PanelSettings? = null,
        var lastScrimBlur: Int = -1,
    )

    private class NotificationEntry(
        val host: WeakReference<View>,
        val proxy: Any,
        var lastSettings: PanelSettings? = null,
        var lastScrimBlur: Int = -1,
    )

    private class ScrimState(
        var original: NativeSurfacePreset,
        var lastTone: Float = 0f,
        var lastOpacity: Float = PanelSettings.DEFAULT_TINT_OPACITY,
        var lastBlurScale: Float = PanelSettings.DEFAULT_TINT_OPACITY,
        var modified: Boolean = false,
    )

    private class CapsuleEarState(
        val host: WeakReference<View>,
        val proxy: Any,
        val config: Any,
        val stroke: Any?,
        val optics: Any?,
        val innerShadow: Any?,
        var stripped: Boolean = false,
    )

    private class AffordanceBlurEntry(
        val host: WeakReference<View>?,
        var lastSettings: PanelSettings? = null,
    )

    private val autoBlurCache = WeakHashMap<Drawable, AutoBlurEntry>()
    private val notificationMap = WeakHashMap<Drawable, NotificationEntry>()
    private val platformControlCache = WeakHashMap<Drawable, AutoBlurEntry>()
    private val lockscreenCapsuleCache = WeakHashMap<Drawable, AutoBlurEntry>()
    private val capsuleEarMap = WeakHashMap<Drawable, CapsuleEarState>()
    private val affordanceBlurCache = WeakHashMap<Drawable, AffordanceBlurEntry>()
    @Volatile private var appContextRef: WeakReference<Context>? = null
    // BlurConfig is a mutable data class: always key by identity.
    private val scrimStates = IdentityHashMap<Any, ScrimState>()
    private val drawingNotification = ThreadLocal<Boolean>()

    private val scrimBackdropNode = RenderNode("SoundbarScrimBackdrop").apply {
        // Force a real offscreen GPU texture so replaying scrimBackdropNode inside each
        // tile/notification RenderNode samples exact rasterized pixels instead of re-running
        // BlurDrawable in a shifted coordinate space.
        setUseCompositingLayer(true, null)
    }
    private var scrimBehindViewRef: WeakReference<View>? = null
    @Volatile private var scrimBaseDrawableRef: WeakReference<Any>? = null
    private var lastScrimDrawableRef: WeakReference<Drawable>? = null
    private val scrimSurfaceLoc = IntArray(2)
    @Volatile private var scrimSurfaceRect: Rect? = null
    private val hostToGlobal = Matrix()
    private val globalToHost = Matrix()
    private val scrimToGlobal = Matrix()
    private val scrimToBounds = Matrix()
    private val trackerMatrix = Matrix()
    private val trackerValues = FloatArray(9)
    @Volatile private var scrimBackdropReady = false
    @Volatile private var scrimBlurAmount = 0f

    private class MotionTracker(
        val hostRef: WeakReference<View>,
        val drawableRef: WeakReference<Drawable>,
        var vto: ViewTreeObserver,
        var lastTx: Float = Float.NaN,
        var lastTy: Float = Float.NaN,
        var lastSx: Float = Float.NaN,
        var lastSy: Float = Float.NaN,
    ) : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (!scrimBackdropReady || scrimBlurAmount <= 0.001f) return true
            val host = hostRef.get() ?: return true
            val drawable = drawableRef.get() ?: return true
            if (!host.isAttachedToWindow || !host.isShown || !NativeLiquidGlass.isAttached(drawable)) return true
            trackerMatrix.reset()
            host.transformMatrixToGlobal(trackerMatrix)
            trackerMatrix.getValues(trackerValues)
            val tx = trackerValues[Matrix.MTRANS_X]
            val ty = trackerValues[Matrix.MTRANS_Y]
            val sx = trackerValues[Matrix.MSCALE_X]
            val sy = trackerValues[Matrix.MSCALE_Y]
            if (tx != lastTx || ty != lastTy || sx != lastSx || sy != lastSy) {
                lastTx = tx
                lastTy = ty
                lastSx = sx
                lastSy = sy
                drawable.invalidateSelf()
                host.invalidate()
            }
            return true
        }
    }

    private val motionTrackers = WeakHashMap<Drawable, MotionTracker>()

    private fun ensureMotionTracker(host: View, drawable: Drawable) {
        val existing = motionTrackers[drawable]
        if (existing != null && existing.hostRef.get() === host && existing.vto.isAlive) return
        removeMotionTracker(drawable)
        val vto = host.viewTreeObserver
        if (!vto.isAlive) return
        val tracker = MotionTracker(WeakReference(host), WeakReference(drawable), vto)
        vto.addOnPreDrawListener(tracker)
        motionTrackers[drawable] = tracker
    }

    private fun removeMotionTracker(drawable: Drawable) {
        motionTrackers.remove(drawable)?.let { tracker ->
            runCatching {
                if (tracker.vto.isAlive) tracker.vto.removeOnPreDrawListener(tracker)
            }
        }
    }

    @Volatile
    var currentScrimBlurRadius: Int = 0
        private set

    @Volatile
    private var mediaCoverColorArgb: Int = 0

    private fun resolveContext(context: Context?): Context? {
        if (context != null) return context
        scrimBehindViewRef?.get()?.context?.let { return it }
        appContextRef?.get()?.let { return it }
        return runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            (activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context)?.also {
                appContextRef = WeakReference(it)
            }
        }.getOrNull()
    }

    fun shouldHideControlCenterStroke(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return false
        val settings = PanelSettings.read(ctx)
        return settings.enabled && settings.controlCenterLiquidGlass
    }

    fun shouldHideNotificationStroke(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return false
        val settings = PanelSettings.read(ctx)
        return settings.enabled && (settings.notificationLiquidGlass || settings.lockscreenLiquidGlass)
    }

    fun onMediaCoverColor(color: Int) {
        mediaCoverColorArgb = if ((color ushr 24) > 0) color else 0
    }

    fun onMediaCoverCleared() {
        mediaCoverColorArgb = 0
    }

    fun resolveMediaRimColor(host: View): Int {
        var cur: Any? = host
        var depth = 0
        var isMedia = false
        while (cur is View && depth < 7) {
            val name = cur.javaClass.name
            if (name.contains("MediaPanel", ignoreCase = true) ||
                name.contains("MediaViewHolder", ignoreCase = true) ||
                name.contains("MediaCarousel", ignoreCase = true) ||
                name.contains("MediaDetail", ignoreCase = true) ||
                name.startsWith("com.oplus.systemui.qs.media.") ||
                name.startsWith("com.oplus.systemui.media.controls.") ||
                name.startsWith("com.android.systemui.media.") ||
                name.startsWith("com.oplus.media.")) {
                isMedia = true
                // Read OplusQsBaseMediaPanelView.primaryColor80 directly so the 2x2 top-left
                // Control Center player always gets its album-art color even before/without
                // applyShadowAndOutlineLight firing.
                val directColor = runCatching {
                    val isDefault = Reflect.field(cur, "defaultCover") as? Boolean ?: false
                    if (isDefault) 0 else (Reflect.field(cur, "primaryColor80") as? Int ?: 0)
                }.getOrDefault(0)
                if (directColor != 0 && (directColor and 0x00FFFFFF) != 0) {
                    return directColor or 0xFF000000.toInt()
                }
            }
            cur = cur.parent
            depth++
        }
        return if (isMedia) mediaCoverColorArgb else 0
    }

    private val excludedHostMarkers = arrayOf(
        "com.oplus.systemui.volume.",
        "GlobalActions",
        "Shutdown",
        "GradientBlurImageView",
    )

    private val controlCenterPrefixes = arrayOf(
        "com.oplus.systemui.qs.",
        "com.android.systemui.qs.",
        "com.oplus.systemui.plugins.qs.",
        "com.oplus.systemui.media.",
        "com.oplus.systemui.common.dialog.",
    )

    private val notificationControlPrefixes = arrayOf(
        "com.oplus.systemui.notification.clearall.",
        "com.oplus.systemui.separate.",
        "com.oplus.systemui.statusbar.notification.OplusCloseAll",
        "com.oplus.systemui.notification.row.oplusgroup.",
        "com.oplus.systemui.media.controls.",
        "com.android.systemui.media.",
        "com.oplus.media.",
    )

    private val controlCenterDrawableMarkers = arrayOf(
        "MixColorTileDrawable",
        "MixColorPluginDrawable",
        "MixColorQsStaticBackground",
    )

    /**
     * Called right after ScrimControllerExImp.updateBehindMixConfig() writes the
     * stock full-screen backdrop platformMixConfig & blurRadius.
     */
    fun onScrimBehindUpdated(controller: Any) {
        val scrimController = runCatching { Reflect.call(controller, "getScrimController") }.getOrNull() ?: return
        val scrimBehind = runCatching { Reflect.call(scrimController, "getScrimBehind") as? View }.getOrNull() ?: return
        scrimBehindViewRef = WeakReference(scrimBehind)
        val ext = runCatching { Reflect.call(scrimBehind, "getExt") }.getOrNull() ?: return
        val proxy = runCatching { Reflect.call(ext, "getViewBlurProxy") }.getOrNull() ?: return
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull() ?: return
        val stock = runCatching { NativeSurfacePreset.capture(config) }.getOrNull() ?: return
        val state = scrimStates.getOrPut(config) { ScrimState(stock) }
        state.original = stock
        state.modified = false
        applyScrimOverlay(scrimBehind, proxy, config, scrimBehind.context, force = true)
    }

    /**
     * Called on every ScrimViewExImp.setBlurAmount(float, String) when pulling down
     * Control Center or Notification Shade — guarantees live updates without restart.
     */
    fun onScrimBlurAmount(scrimExt: Any, amount: Float) {
        val scrimView = runCatching { Reflect.call(scrimExt, "getScrimView") as? View }.getOrNull() ?: return
        val tracked = scrimBehindViewRef?.get()
        if (tracked == null) {
            scrimBehindViewRef = WeakReference(scrimView)
        }
        if (scrimBehindViewRef?.get() === scrimView) {
            scrimBlurAmount = amount
            if (amount <= 0.001f) {
                scrimBackdropReady = false
                return
            }
        } else if (amount <= 0.001f) {
            return
        }
        val proxy = runCatching { Reflect.call(scrimExt, "getViewBlurProxy") }.getOrNull() ?: return
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull() ?: return
        applyScrimOverlay(scrimView, proxy, config, scrimView.context, force = false)
    }

    /**
     * Records scrimBehind's already-blurred & tinted full-screen backdrop into a
     * RenderNode so Control Center tiles and Notification cards can refract it directly.
     */
    fun onScrimDraw(view: View, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        val tracked = scrimBehindViewRef?.get()
        if (tracked !== view) return false
        if (!canvas.isHardwareAccelerated || view.width <= 0 || view.height <= 0 ||
            view.visibility != View.VISIBLE || view.alpha <= 0.01f || scrimBlurAmount <= 0.001f) {
            scrimBackdropReady = false
            return false
        }
        val scrimDrawable = runCatching { Reflect.field(view, "mDrawable") as? Drawable }.getOrNull()
        val drawableAlpha = scrimDrawable?.alpha ?: 0
        if (drawableAlpha <= 0) {
            scrimBackdropReady = false
            return false
        }
        view.getLocationInSurface(scrimSurfaceLoc)
        val surfLeft = scrimSurfaceLoc[0]
        val surfTop = scrimSurfaceLoc[1]
        val surfRight = surfLeft + view.width
        val surfBottom = surfTop + view.height
        val prevSurf = scrimSurfaceRect
        if (prevSurf == null ||
            prevSurf.left != surfLeft || prevSurf.top != surfTop ||
            prevSurf.right != surfRight || prevSurf.bottom != surfBottom
        ) {
            scrimSurfaceRect = Rect(surfLeft, surfTop, surfRight, surfBottom)
        }
        if (scrimDrawable != null && (lastScrimDrawableRef?.get() !== scrimDrawable || scrimBaseDrawableRef?.get() == null)) {
            resolveScrimBaseDrawable(view, scrimDrawable)?.let { baseDrawable ->
                scrimBaseDrawableRef = WeakReference(baseDrawable)
                lastScrimDrawableRef = WeakReference(scrimDrawable)
            }
        }
        scrimBackdropNode.setPosition(0, 0, view.width, view.height)
        val rec = scrimBackdropNode.beginRecording(view.width, view.height)
        try {
            drawOriginal(rec)
        } finally {
            scrimBackdropNode.endRecording()
        }
        scrimBackdropReady = scrimBackdropNode.hasDisplayList()
        return false
    }

    /**
     * Prevents replaying [scrimBackdropNode] inside scaled/transformed Liquid Glass views
     * (such as Control Center secondary dialogs animating from 0.45x -> 1.0x) from overwriting
     * ScrimView's BaseDrawable.curPosition with the glass view's transformed rect.
     *
     * BaseDrawable computes bitmapMatrix.postScale(boundsW / curPosW, boundsH / curPosH), so
     * a 2.22x curPosition from an inverse-scaled dialog shrinks the full-screen background to
     * 0.45x with MIRRORED_REPEAT tiling and snaps it back when the animation ends.
     */
    fun sanitizeScrimBlurPosition(baseDrawable: Any, rect: Rect) {
        if (baseDrawable !== scrimBaseDrawableRef?.get()) return
        // Allow positionLost (empty / LOST_POSITION_RECT) to pass through cleanly so
        // ContinuousBlurDrawable unregisters when the shade closes.
        if (rect.width() <= 0 || rect.height() <= 0) return
        val expected = scrimSurfaceRect ?: return
        if (expected.width() <= 0 || expected.height() <= 0) return
        if (rect.left != expected.left || rect.top != expected.top ||
            rect.right != expected.right || rect.bottom != expected.bottom
        ) {
            rect.set(expected)
        }
    }

    private fun resolveScrimBaseDrawable(scrimView: View, scrimDrawable: Drawable): Any? {
        unwrapPostEffectBaseDrawable(scrimDrawable)?.let { return it }
        val ext = runCatching { Reflect.call(scrimView, "getExt") }.getOrNull() ?: return null
        val proxy = runCatching { Reflect.call(ext, "getViewBlurProxy") }.getOrNull() ?: return null
        val platform = runCatching { Reflect.call(proxy, "getPlatformBlurDrawable") }.getOrNull()
            ?: runCatching { Reflect.field(proxy, "mPlatformBlurDrawable") }.getOrNull()
            ?: runCatching { Reflect.field(proxy, "platformBlurDrawable") }.getOrNull()
        return platform?.let(::unwrapPostEffectBaseDrawable)
    }

    private fun unwrapPostEffectBaseDrawable(candidate: Any?, depth: Int = 0): Any? {
        if (candidate == null || depth > 4) return null
        var cls: Class<*>? = candidate.javaClass
        while (cls != null) {
            if (cls.name == "com.oplus.posteffect.drawable.BaseDrawable") return candidate
            cls = cls.superclass
        }
        for (getter in arrayOf("getBlurDrawable", "getPlatformBlurDrawable")) {
            runCatching { Reflect.call(candidate, getter) }.getOrNull()
                ?.let { unwrapPostEffectBaseDrawable(it, depth + 1) }
                ?.let { return it }
        }
        for (field in arrayOf("blurDrawable", "platformBlurDrawable", "currentDrawable")) {
            runCatching { Reflect.field(candidate, field) }.getOrNull()
                ?.let { unwrapPostEffectBaseDrawable(it, depth + 1) }
                ?.let { return it }
        }
        return null
    }

    /**
     * Draws the captured blurred ScrimView backdrop aligned to [host]'s [bounds]
     * using exact global transform matrices so swipes, scrolls, and scale animations
     * stay pixel-locked to the stationary backdrop behind the glass.
     */
    fun drawCapturedScrimBackdrop(canvas: Canvas, host: View, bounds: Rect): Boolean {
        if (!scrimBackdropReady || !scrimBackdropNode.hasDisplayList()) return false
        val scrimView = scrimBehindViewRef?.get() ?: return false
        if (scrimView.windowToken == null || scrimView.windowToken !== host.windowToken) return false
        if (scrimView.visibility != View.VISIBLE || scrimBlurAmount <= 0.001f) return false
        hostToGlobal.reset()
        host.transformMatrixToGlobal(hostToGlobal)
        if (!hostToGlobal.invert(globalToHost)) return false
        scrimToGlobal.reset()
        scrimView.transformMatrixToGlobal(scrimToGlobal)
        scrimToBounds.set(scrimToGlobal)
        scrimToBounds.postConcat(globalToHost)
        scrimToBounds.postTranslate(-bounds.left.toFloat(), -bounds.top.toFloat())
        canvas.save()
        canvas.concat(scrimToBounds)
        canvas.drawRenderNode(scrimBackdropNode)
        canvas.restore()
        return true
    }

    fun prepareAutoBlur(drawable: Drawable) {
        val entry = autoBlurCache.getOrPut(drawable) { classifyAutoBlur(drawable) }
        when (entry.kind) {
            AutoBlurKind.NONE, AutoBlurKind.LOCKSCREEN_CAPSULE -> return
            AutoBlurKind.SCRIM_BACKDROP -> {
                val host = entry.host?.get() ?: return
                val proxy = entry.proxy ?: return
                val config = entry.config ?: return
                applyScrimOverlay(host, proxy, config, host.context, force = false)
                return
            }
            AutoBlurKind.CONTROL_CENTER -> {
                val host = entry.host?.get() ?: return
                val proxy = entry.proxy ?: return
                val settings = PanelSettings.read(host.context)
                if (settings.enabled && settings.controlCenterLiquidGlass) {
                    val scrimBlur = currentScrimBlurRadius
                    if (entry.lastSettings == settings && entry.lastScrimBlur == scrimBlur &&
                        NativeLiquidGlass.isAttached(drawable)) return
                    val night = settings.isNight(host.context)
                    val useSliderParams = entry.role == LiquidGlassSurfaceRole.SLIDER_TRACK ||
                        entry.role == LiquidGlassSurfaceRole.BUTTON
                    val tone = if (useSliderParams) {
                        if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
                    } else {
                        if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
                    }
                    if (NativeLiquidGlass.attachWithProxy(
                            host = host,
                            drawable = drawable,
                            proxy = proxy,
                            role = entry.role,
                            style = settings.glassStyle,
                            tone = tone,
                            highlightEnabled = true,
                            tintEnabled = true,
                            manageConfig = true,
                            dispersion = settings.dispersion,
                            opacityScale = 1f,
                            scope = LiquidGlassScope.CONTROL_CENTER,
                        )) {
                        entry.lastSettings = settings
                        entry.lastScrimBlur = scrimBlur
                        ensureMotionTracker(host, drawable)
                    }
                } else if (entry.lastSettings != null) {
                    entry.lastSettings = null
                    entry.lastScrimBlur = -1
                    removeMotionTracker(drawable)
                    NativeLiquidGlass.detachDrawable(drawable)
                }
            }
            AutoBlurKind.NOTIFICATION_CONTROL -> {
                val host = entry.host?.get() ?: return
                val proxy = entry.proxy ?: return
                attachNotificationControl(host, drawable, proxy, entry)
            }
        }
    }

    private fun attachNotificationControl(
        host: View,
        drawable: Drawable,
        proxy: Any,
        entry: AutoBlurEntry,
    ) {
        val settings = PanelSettings.read(host.context)
        val enabledForEntry = settings.enabled && (
            settings.notificationLiquidGlass ||
                (entry.role == LiquidGlassSurfaceRole.PANEL &&
                    (settings.controlCenterLiquidGlass ||
                        (settings.lockscreenLiquidGlass && isCompactMediaHost(host))))
            )
        if (enabledForEntry) {
            val scrimBlur = currentScrimBlurRadius
            if (entry.lastSettings == settings && entry.lastScrimBlur == scrimBlur &&
                NativeLiquidGlass.isAttached(drawable)) return
            val night = settings.isNight(host.context)
            val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
            if (NativeLiquidGlass.attachWithProxy(
                    host = host,
                    drawable = drawable,
                    proxy = proxy,
                    role = entry.role,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = true,
                    manageConfig = true,
                    dispersion = settings.dispersion,
                    opacityScale = 1f,
                    scope = LiquidGlassScope.NOTIFICATION,
                )) {
                entry.lastSettings = settings
                entry.lastScrimBlur = scrimBlur
                ensureMotionTracker(host, drawable)
            }
        } else if (entry.lastSettings != null) {
            entry.lastSettings = null
            entry.lastScrimBlur = -1
            removeMotionTracker(drawable)
            NativeLiquidGlass.detachDrawable(drawable)
        }
    }

    fun registerPlatformBlur(proxy: Any, drawable: Drawable) {
        if (drawable.javaClass.simpleName != "PlatformBlurDrawable") return
        val host = runCatching { Reflect.call(proxy, "getView") as? View }.getOrNull() ?: return
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull()
        if (host.javaClass.name.contains("CapsuleEarView") && config != null) {
            val state = capsuleEarMap.getOrPut(drawable) {
                CapsuleEarState(
                    host = WeakReference(host),
                    proxy = proxy,
                    config = config,
                    stroke = runCatching { Reflect.call(config, "getGradientStrokeLineParam") }.getOrNull(),
                    optics = runCatching { Reflect.call(config, "getOpticsParams") }.getOrNull(),
                    innerShadow = runCatching { Reflect.call(config, "getInnerShadowParams") }.getOrNull(),
                )
            }
            syncCapsuleEarHighlight(state, drawable)
            return
        }
        if (notificationMap.containsKey(drawable) || platformControlCache.containsKey(drawable)) return
        val isFullScreen = config != null &&
            runCatching { Reflect.field(config, "isFullScreen") as? Boolean }.getOrNull() == true
        if (isFullScreen) {
            if (host === scrimBehindViewRef?.get()) {
                unwrapPostEffectBaseDrawable(drawable)?.let { baseDrawable ->
                    scrimBaseDrawableRef = WeakReference(baseDrawable)
                }
            }
            return
        }
        if (isCustomRowHost(host) || matchesNotificationControl(host)) {
            val role = if (isCustomRowHost(host) || isCompactMediaHost(host)) {
                LiquidGlassSurfaceRole.PANEL
            } else {
                LiquidGlassSurfaceRole.BUTTON
            }
            platformControlCache[drawable] = AutoBlurEntry(
                AutoBlurKind.NOTIFICATION_CONTROL,
                WeakReference(host),
                proxy,
                config,
                role,
            )
        }
    }

    private fun syncCapsuleEarHighlight(state: CapsuleEarState, drawable: Drawable) {
        val host = state.host.get() ?: return
        val settings = PanelSettings.read(host.context)
        val shouldStrip = settings.enabled && (settings.notificationLiquidGlass || settings.lockscreenLiquidGlass)
        if (shouldStrip) {
            runCatching {
                var changed = false
                if (Reflect.call(state.config, "getGradientStrokeLineParam") != null) {
                    Reflect.call(state.config, "setGradientStrokeLineParam", null)
                    changed = true
                }
                if (Reflect.call(state.config, "getOpticsParams") != null) {
                    Reflect.call(state.config, "setOpticsParams", null)
                    changed = true
                }
                if (Reflect.call(state.config, "getInnerShadowParams") != null) {
                    Reflect.call(state.config, "setInnerShadowParams", null)
                    changed = true
                }
                if (changed) Reflect.call(state.proxy, "applyBlurConfig")
                val renderer = Reflect.call(drawable, "getBlurDrawable")
                if (renderer != null) {
                    runCatching { Reflect.call(renderer, "setGradientStrokeLineParams", null) }
                    runCatching { Reflect.call(renderer, "setInnerShadowParams", null) }
                }
                state.stripped = true
            }
        } else if (state.stripped) {
            runCatching {
                Reflect.call(state.config, "setGradientStrokeLineParam", state.stroke)
                Reflect.call(state.config, "setOpticsParams", state.optics)
                Reflect.call(state.config, "setInnerShadowParams", state.innerShadow)
                Reflect.call(state.proxy, "applyBlurConfig")
                state.stripped = false
            }
        }
    }

    private fun applyScrimOverlay(scrimView: View?, proxy: Any, config: Any, context: Context, force: Boolean) {
        val settings = PanelSettings.read(context)
        val state = scrimStates.getOrPut(config) {
            val captured = runCatching { NativeSurfacePreset.capture(config) }.getOrNull() ?: return
            ScrimState(captured)
        }
        val activeTone = if (settings.enabled) settings.shadeOverlayTone.coerceIn(-1f, 1f) else 0f
        val activeOpacity = if (settings.enabled) settings.shadeOverlayOpacity.coerceIn(0f, 1f) else PanelSettings.DEFAULT_TINT_OPACITY
        val activeBlurScale = if (settings.enabled) settings.shadeBlurScale.coerceIn(0f, 1f) else PanelSettings.DEFAULT_TINT_OPACITY
        if (!force &&
            abs(state.lastTone - activeTone) <= 0.001f &&
            abs(state.lastOpacity - activeOpacity) <= 0.001f &&
            abs(state.lastBlurScale - activeBlurScale) <= 0.001f) {
            return
        }
        state.lastTone = activeTone
        state.lastOpacity = activeOpacity
        state.lastBlurScale = activeBlurScale

        val isDefaultOverlay = abs(activeTone) <= 0.001f && abs(activeOpacity - PanelSettings.DEFAULT_TINT_OPACITY) <= 0.001f
        val isDefaultBlur = abs(activeBlurScale - PanelSettings.DEFAULT_TINT_OPACITY) <= 0.001f
        if (isDefaultOverlay && isDefaultBlur) {
            if (state.modified) {
                runCatching {
                    state.original.applyTo(config)
                    Reflect.call(proxy, "applyBlurConfig")
                    scrimView?.invalidate()
                }
                state.modified = false
            }
            currentScrimBlurRadius = state.original.radius
            return
        }

        val opacityScale = (activeOpacity / PanelSettings.DEFAULT_TINT_OPACITY).coerceIn(0f, 2f)
        val blurFactor = (activeBlurScale / PanelSettings.DEFAULT_TINT_OPACITY).coerceIn(0f, 2f)
        val toneAmount = activeTone * 0.55f
        runCatching {
            val targetRadius = (state.original.radius * blurFactor).roundToInt().coerceIn(0, 300)
            val targetMotionRadius = state.original.motionRadius?.let { (it * blurFactor).roundToInt().coerceIn(0, 300) }
            Reflect.call(config, "setBlurRadius", targetRadius)
            if (targetMotionRadius != null) {
                Reflect.call(config, "setMotionBlurRadius", targetMotionRadius)
            }
            currentScrimBlurRadius = targetRadius

            if (opacityScale <= 0.001f) {
                val none = NativeLiquidGlass.clearMixConfig(proxy.javaClass.classLoader)
                if (none != null) Reflect.call(config, "setPlatformMixConfig", none)
                Reflect.call(config, "setMotionBlurMixConfig", null)
                Reflect.call(config, "setBlurColor", 0)
                Reflect.call(proxy, "applyBlurConfig")
                NativeLiquidGlass.clearProxyPlatformShader(proxy)
            } else {
                val adjustedPlatform = if (isDefaultOverlay) {
                    state.original.platformMix
                } else {
                    NativePanelTone.adjustMix(state.original.platformMix, toneAmount, copy = true, opacityScale = opacityScale)
                }
                val adjustedMotion = if (isDefaultOverlay) {
                    state.original.motionMix
                } else {
                    NativePanelTone.adjustMix(state.original.motionMix, toneAmount, copy = true, opacityScale = opacityScale)
                }
                val adjustedColor = if (isDefaultOverlay) {
                    state.original.color
                } else {
                    NativePanelTone.adjustColor(state.original.color, toneAmount, opacityScale)
                }
                val liveMirrorScale = runCatching {
                    val curMix = Reflect.call(config, "getPlatformMixConfig")
                    curMix?.let { Reflect.call(it, "getMirrorScale") as? Float }
                }.getOrNull()
                if (liveMirrorScale != null && adjustedPlatform != null) {
                    runCatching { Reflect.call(adjustedPlatform, "setMirrorScale", liveMirrorScale) }
                }
                Reflect.call(config, "setPlatformMixConfig", adjustedPlatform)
                Reflect.call(config, "setMotionBlurMixConfig", adjustedMotion)
                Reflect.call(config, "setBlurColor", adjustedColor)
                Reflect.call(proxy, "applyBlurConfig")
            }
            scrimView?.invalidate()
            state.modified = true
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Scrim backdrop overlay/blur update failed", it) }
    }

    fun prepareNotification(ext: Any, fallbackDrawable: Drawable?) {
        val bgView = runCatching { Reflect.call(ext, "getBgView") as? View }.getOrNull() ?: return
        val proxy = runCatching { Reflect.call(ext, "getViewBlurProxy") }.getOrNull() ?: return
        val actual = runCatching { Reflect.call(proxy, "getBlurDrawable", fallbackDrawable) as? Drawable }
            .getOrNull() ?: return
        if (actual.javaClass.simpleName != "PlatformBlurDrawable") return

        val entry = notificationMap.getOrPut(actual) {
            NotificationEntry(WeakReference(bgView), proxy)
        }

        val settings = PanelSettings.read(bgView.context)
        if (settings.enabled && settings.notificationLiquidGlass) {
            val scrimBlur = currentScrimBlurRadius
            if (entry.lastSettings == settings && entry.lastScrimBlur == scrimBlur &&
                NativeLiquidGlass.isAttached(actual)) return
            val night = settings.isNight(bgView.context)
            val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
            if (NativeLiquidGlass.attachWithProxy(
                    host = bgView,
                    drawable = actual,
                    proxy = proxy,
                    role = LiquidGlassSurfaceRole.PANEL,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = true,
                    manageConfig = true,
                    dispersion = settings.dispersion,
                    opacityScale = 1f,
                    scope = LiquidGlassScope.NOTIFICATION,
                )) {
                entry.lastSettings = settings
                entry.lastScrimBlur = scrimBlur
                ensureMotionTracker(bgView, actual)
            }
        } else if (entry.lastSettings != null) {
            entry.lastSettings = null
            entry.lastScrimBlur = -1
            removeMotionTracker(actual)
            NativeLiquidGlass.detachDrawable(actual)
        }
    }

    fun drawNotificationPlatform(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        if (drawingNotification.get() == true || NativeLiquidGlass.isDrawing()) return false
        val notifEntry = notificationMap[drawable]
        if (notifEntry != null) {
            if (notifEntry.lastSettings == null || !NativeLiquidGlass.isAttached(drawable)) return false
            drawingNotification.set(true)
            return try {
                NativeLiquidGlass.clearPlatformShader(drawable)
                NativeLiquidGlass.draw(drawable, canvas, drawOriginal)
            } finally {
                drawingNotification.set(false)
            }
        }
        capsuleEarMap[drawable]?.let { earState ->
            syncCapsuleEarHighlight(earState, drawable)
            return false
        }
        val controlEntry = platformControlCache[drawable] ?: lockscreenCapsuleCache[drawable] ?: return false
        val host = controlEntry.host?.get() ?: return false
        val proxy = controlEntry.proxy ?: return false
        if (controlEntry.kind == AutoBlurKind.LOCKSCREEN_CAPSULE) {
            attachLockscreenCapsule(host, drawable, proxy, controlEntry)
        } else {
            attachNotificationControl(host, drawable, proxy, controlEntry)
        }
        if (controlEntry.lastSettings == null || !NativeLiquidGlass.isAttached(drawable)) return false
        drawingNotification.set(true)
        return try {
            NativeLiquidGlass.clearPlatformShader(drawable)
            NativeLiquidGlass.draw(drawable, canvas, drawOriginal)
        } finally {
            drawingNotification.set(false)
        }
    }

    fun prepareLockscreenCapsule(helper: Any, host: View) {
        val smoothProxy = runCatching { Reflect.field(helper, "smoothSharedViewBlurProxy") }.getOrNull()
        val mainProxy = runCatching { Reflect.field(helper, "viewBlurProxy") }.getOrNull()
        var proxy: Any? = smoothProxy
        var drawable = smoothProxy?.let {
            runCatching { Reflect.call(it, "getBlurDrawable", null) as? Drawable }.getOrNull()
        }
        if (drawable == null && mainProxy != null) {
            proxy = mainProxy
            drawable = runCatching { Reflect.call(mainProxy, "getBlurDrawable", null) as? Drawable }.getOrNull()
        }
        if (drawable == null || proxy == null) return
        if (drawable.javaClass.simpleName == "PlatformBlurDrawable") {
            val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull()
            val entry = lockscreenCapsuleCache.getOrPut(drawable) {
                AutoBlurEntry(
                    AutoBlurKind.LOCKSCREEN_CAPSULE,
                    WeakReference(host),
                    proxy,
                    config,
                    LiquidGlassSurfaceRole.PANEL,
                )
            }
            attachLockscreenCapsule(host, drawable, proxy, entry)
        } else {
            val settings = PanelSettings.read(host.context)
            if (settings.enabled && settings.lockscreenLiquidGlass) {
                stripDirectBlurNativeEffects(drawable, host)
                val night = settings.isNight(host.context)
                val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
                NativeLiquidGlass.attachDirectBlur(
                    host = host,
                    drawable = drawable,
                    role = LiquidGlassSurfaceRole.PANEL,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = true,
                    dispersion = settings.dispersion,
                    opacityScale = 1f,
                    scope = LiquidGlassScope.LOCKSCREEN,
                )
            } else if (NativeLiquidGlass.isDirectBlurTarget(drawable)) {
                NativeLiquidGlass.detachDrawable(drawable)
            }
        }
    }

    private fun attachLockscreenCapsule(host: View, drawable: Drawable, proxy: Any, entry: AutoBlurEntry) {
        val settings = PanelSettings.read(host.context)
        if (settings.enabled && settings.lockscreenLiquidGlass) {
            if (entry.lastSettings == settings && NativeLiquidGlass.isAttached(drawable)) return
            val night = settings.isNight(host.context)
            val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
            if (NativeLiquidGlass.attachWithProxy(
                    host = host,
                    drawable = drawable,
                    proxy = proxy,
                    role = LiquidGlassSurfaceRole.PANEL,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = true,
                    manageConfig = true,
                    dispersion = settings.dispersion,
                    opacityScale = 1f,
                    scope = LiquidGlassScope.LOCKSCREEN,
                )) {
                entry.lastSettings = settings
            }
        } else if (entry.lastSettings != null) {
            entry.lastSettings = null
            NativeLiquidGlass.detachDrawable(drawable)
        }
    }

    fun syncPasswordDialKey(holder: Any, blurDrawable: Drawable) {
        val host = runCatching { Reflect.field(holder, "host") as? View }.getOrNull() ?: return
        val settings = PanelSettings.read(host.context)
        if (settings.enabled && settings.lockscreenLiquidGlass) {
            stripDirectBlurNativeEffects(blurDrawable, host)
            val night = settings.isNight(host.context)
            val tone = if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
            NativeLiquidGlass.attachDirectBlur(
                host = host,
                drawable = blurDrawable,
                role = LiquidGlassSurfaceRole.BUTTON,
                style = settings.glassStyle,
                tone = tone,
                highlightEnabled = true,
                tintEnabled = true,
                dispersion = settings.dispersion,
                opacityScale = 1f,
                scope = LiquidGlassScope.LOCKSCREEN,
            )
        } else if (NativeLiquidGlass.isDirectBlurTarget(blurDrawable)) {
            NativeLiquidGlass.detachDrawable(blurDrawable)
        }
    }

    fun drawDirectBlur(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        if (NativeLiquidGlass.isDrawing()) return false
        if (!NativeLiquidGlass.isDirectBlurTarget(drawable)) {
            val entry = affordanceBlurCache.getOrPut(drawable) { classifyAffordanceBlur(drawable) }
            val host = entry.host?.get() ?: return false
            val settings = PanelSettings.read(host.context)
            if (settings.enabled && settings.lockscreenLiquidGlass) {
                if (entry.lastSettings != settings || !NativeLiquidGlass.isDirectBlurTarget(drawable)) {
                    stripDirectBlurNativeEffects(drawable, host)
                    val night = settings.isNight(host.context)
                    val tone = if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
                    NativeLiquidGlass.attachDirectBlur(
                        host = host,
                        drawable = drawable,
                        role = LiquidGlassSurfaceRole.BUTTON,
                        style = settings.glassStyle,
                        tone = tone,
                        highlightEnabled = true,
                        tintEnabled = true,
                        dispersion = settings.dispersion,
                        opacityScale = 1f,
                        scope = LiquidGlassScope.LOCKSCREEN,
                    )
                    entry.lastSettings = settings
                }
            } else {
                entry.lastSettings = null
                return false
            }
        } else {
            val entry = affordanceBlurCache[drawable]
            if (entry != null) {
                val host = entry.host?.get()
                if (host != null) {
                    val settings = PanelSettings.read(host.context)
                    if (!settings.enabled || !settings.lockscreenLiquidGlass) {
                        entry.lastSettings = null
                        NativeLiquidGlass.detachDrawable(drawable)
                        return false
                    } else if (entry.lastSettings != settings) {
                        stripDirectBlurNativeEffects(drawable, host)
                        val night = settings.isNight(host.context)
                        val tone = if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
                        NativeLiquidGlass.attachDirectBlur(
                            host = host,
                            drawable = drawable,
                            role = LiquidGlassSurfaceRole.BUTTON,
                            style = settings.glassStyle,
                            tone = tone,
                            highlightEnabled = true,
                            tintEnabled = true,
                            dispersion = settings.dispersion,
                            opacityScale = 1f,
                            scope = LiquidGlassScope.LOCKSCREEN,
                        )
                        entry.lastSettings = settings
                    }
                }
            }
        }
        return NativeLiquidGlass.draw(drawable, canvas, drawOriginal)
    }

    private fun classifyAffordanceBlur(drawable: Drawable): AffordanceBlurEntry {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 4) {
            cb = cb.callback
            hops++
        }
        val host = cb as? View
        val isAffordance = host != null && (
            host.javaClass.name == "com.oplus.keyguard.ui.base.widget.OplusLaunchableImageView" ||
                host.javaClass.name == "com.oplus.systemui.keyguard.view.OplusLaunchableImageView"
            )
        return AffordanceBlurEntry(if (isAffordance) WeakReference(host) else null)
    }

    private fun stripDirectBlurNativeEffects(blurDrawable: Drawable, host: View) {
        runCatching { Reflect.call(blurDrawable, "setGradientStrokeLineParams", null) }
        runCatching { Reflect.call(blurDrawable, "setOpticsParams", null) }
        runCatching { Reflect.call(blurDrawable, "setInnerShadowParams", null) }
        runCatching { Reflect.call(blurDrawable, "setShaderBlendParams", ArrayList<Any>()) }
        runCatching {
            val blurParams = Reflect.call(blurDrawable, "getBlurParams")
            if (blurParams != null) {
                val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
                val targetRadius = (10f * density).roundToInt().coerceIn(8, 28)
                Reflect.call(blurParams, "setBlurRadius", targetRadius)
                Reflect.call(blurDrawable, "setBlurParams", blurParams)
            }
        }
    }

    private fun matchesNotificationControl(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 6) {
            val name = cur.javaClass.name
            if (name.contains("Scrim") || excludedHostMarkers.any { name.contains(it) }) return false
            if (notificationControlPrefixes.any { name.startsWith(it) } ||
                name.contains("ClearAll", ignoreCase = true) ||
                name.contains("SimpleHeader", ignoreCase = true) ||
                name.contains("MediaCarousel", ignoreCase = true)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isCustomRowHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 4) {
            val name = cur.javaClass.name
            if (name.contains("OplusCustomRow") ||
                name.startsWith("com.oplus.systemui.statusbar.notification.customcard.")) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isCompactMediaHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 6) {
            val name = cur.javaClass.name
            if (name.contains("MediaCarousel", ignoreCase = true) ||
                name.startsWith("com.oplus.systemui.media.controls.") ||
                name.startsWith("com.android.systemui.media.") ||
                name.startsWith("com.oplus.media.")) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun classifyAutoBlur(drawable: Drawable): AutoBlurEntry {
        val proxy = runCatching { Reflect.call(drawable, "getViewBlurProxy") }.getOrNull()
            ?: return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull()
        val host = runCatching { Reflect.call(proxy, "getView") as? View }.getOrNull()
            ?: return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        val isFullScreen = config != null &&
            runCatching { Reflect.field(config, "isFullScreen") as? Boolean }.getOrNull() == true
        if (isFullScreen) {
            if (host.javaClass.name.contains("Scrim")) {
                return AutoBlurEntry(AutoBlurKind.SCRIM_BACKDROP, WeakReference(host), proxy, config, LiquidGlassSurfaceRole.PANEL)
            }
            return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        }

        var matchedControlCenter = hasControlCenterCallback(drawable)
        var matchedNotifControl = false
        var current: Any? = host
        var depth = 0
        while (current is View && depth < 7) {
            val name = current.javaClass.name
            if (name.contains("Scrim") || excludedHostMarkers.any { name.contains(it) }) {
                return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
            }
            // Skip the inner circular icon switch inside 2x1 highlight tiles (WLAN / Bluetooth),
            // while keeping Liquid Glass on the outer 2x1 pill background itself.
            if (name.endsWith(".OplusQSIconView")) {
                return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
            }
            if (depth >= 1 && name.contains("HighlightTile", ignoreCase = true)) {
                val outerBg = runCatching { Reflect.call(current, "getBackgroundView") as? View }.getOrNull()
                if (outerBg != null && outerBg !== host) {
                    return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
                }
            }
            if (!matchedNotifControl && (notificationControlPrefixes.any { name.startsWith(it) } ||
                    name.contains("ClearAll", ignoreCase = true) ||
                    name.contains("SimpleHeader", ignoreCase = true))) {
                matchedNotifControl = true
            }
            if (!matchedControlCenter && controlCenterPrefixes.any { name.startsWith(it) }) {
                matchedControlCenter = true
            }
            current = current.parent
            depth++
        }
        if (matchedNotifControl) {
            val role = if (isCompactMediaHost(host)) LiquidGlassSurfaceRole.PANEL else LiquidGlassSurfaceRole.BUTTON
            return AutoBlurEntry(AutoBlurKind.NOTIFICATION_CONTROL, WeakReference(host), proxy, config, role)
        }
        if (!matchedControlCenter) {
            return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        }

        val hostName = host.javaClass.name
        val isPanelHost = isMediaOrDialogHost(host)
        val role = when {
            hostName.contains("SeekBar", ignoreCase = true) ||
                hostName.contains("Slider", ignoreCase = true) -> LiquidGlassSurfaceRole.SLIDER_TRACK
            isPanelHost -> LiquidGlassSurfaceRole.PANEL
            hasControlCenterCallback(drawable) ||
                hostName.contains("Tile", ignoreCase = true) ||
                hostName.contains("Button", ignoreCase = true) -> LiquidGlassSurfaceRole.BUTTON
            else -> LiquidGlassSurfaceRole.PANEL
        }
        return AutoBlurEntry(AutoBlurKind.CONTROL_CENTER, WeakReference(host), proxy, config, role)
    }

    internal fun isSecondaryDialogHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 8) {
            val name = cur.javaClass.name
            if (name.contains("ViewDialog") ||
                name.contains("QSDetail") ||
                name.contains("QsDetail") ||
                name.contains("DetailDialog") ||
                name.contains("SystemUiDialog") ||
                name.startsWith("com.oplus.systemui.viewdialog.") ||
                name.startsWith("com.oplus.systemui.common.dialog.")
            ) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isMediaOrDialogHost(host: View): Boolean {
        if (isSecondaryDialogHost(host)) return true
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 8) {
            val name = cur.javaClass.name
            if (name.contains("MediaPanel", ignoreCase = true) ||
                name.contains("MediaViewHolder", ignoreCase = true) ||
                name.contains("MediaCarousel", ignoreCase = true) ||
                name.contains("MediaDetail", ignoreCase = true) ||
                name.startsWith("com.oplus.systemui.qs.media.")
            ) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun hasControlCenterCallback(drawable: Drawable): Boolean {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 5) {
            val name = cb.javaClass.simpleName
            if (controlCenterDrawableMarkers.any { name.contains(it) }) return true
            cb = cb.callback
            hops++
        }
        return false
    }
}
