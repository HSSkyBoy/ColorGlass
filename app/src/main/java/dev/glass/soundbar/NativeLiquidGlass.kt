package dev.glass.soundbar

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.view.View
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.min

internal enum class LiquidGlassScope {
    VOLUME,
    NOTIFICATION,
    CONTROL_CENTER,
    LOCKSCREEN,
}

/** Real-time AGSL optical renderer for SystemUI volume, notification, and control center surfaces (iOS 26 & iOS 27). */
internal object NativeLiquidGlass {
    private data class ShaderState(
        val style: LiquidGlassStyle,
        val role: LiquidGlassSurfaceRole,
        val w: Float,
        val h: Float,
        val radius: Float,
        val density: Float,
        val night: Boolean,
        val amount: Float,
        val tone: Float,
        val highlightEnabled: Boolean,
        val tintEnabled: Boolean,
        val dispersion: Float,
        val opacityScale: Float,
        val sampledTintArgb: Int = 0,
        val rimColorArgb: Int = 0,
    )

    private class Renderer(
        val node: RenderNode = RenderNode("SoundbarLiquidGlass"),
    ) {
        private var shader26: RuntimeShader? = null
        private var shader27: RuntimeShader? = null
        var failed26: Boolean = false
        var failed27: Boolean = false
        var lastState: ShaderState? = null

        fun obtainShader(style: LiquidGlassStyle): RuntimeShader? = when (style) {
            LiquidGlassStyle.IOS26 -> {
                if (failed26) null
                else shader26 ?: runCatching { RuntimeShader(LiquidGlassIos26Shader) }
                    .onFailure {
                        failed26 = true
                        ModuleDebugLog.e("GlassSoundbar", "iOS 26 shader compile failed", it)
                    }.getOrNull()?.also { shader26 = it }
            }
            LiquidGlassStyle.IOS27 -> {
                if (failed27) null
                else shader27 ?: runCatching { RuntimeShader(LiquidGlassIos27Shader) }
                    .onFailure {
                        failed27 = true
                        ModuleDebugLog.e("GlassSoundbar", "iOS 27 shader compile failed", it)
                    }.getOrNull()?.also { shader27 = it }
            }
        }

        fun markFailed(style: LiquidGlassStyle) {
            lastState = null
            when (style) {
                LiquidGlassStyle.IOS26 -> failed26 = true
                LiquidGlassStyle.IOS27 -> failed27 = true
            }
        }
    }

    private class SavedConfig(
        val proxy: Any,
        val config: Any,
        val original: NativeSurfacePreset,
        val stroke: Any?,
        val optics: Any?,
        val innerShadow: Any?,
        val hasPlatformLight: Boolean,
        val preservePlatformMix: Boolean,
        var activePreset: NativeSurfacePreset,
    )

    private class SurfaceTarget(
        var host: WeakReference<View>,
        val proxy: Any?,
        val config: Any?,
        var role: LiquidGlassSurfaceRole,
        var style: LiquidGlassStyle,
        var tone: Float,
        var highlightEnabled: Boolean,
        var tintEnabled: Boolean,
        var fixedRadius: Float?,
        val manageConfig: Boolean,
        var dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        var opacityScale: Float = 1f,
        var scope: LiquidGlassScope = LiquidGlassScope.VOLUME,
    )

    private val renderers = WeakHashMap<Drawable, Renderer>()
    private val savedConfigs = IdentityHashMap<Any, SavedConfig>()
    private val targets = WeakHashMap<Drawable, SurfaceTarget>()
    private val blurAmountMethods = IdentityHashMap<Class<*>, Method>()
    private val drawing = ThreadLocal<Boolean>()

    private fun readBlurAmount(proxy: Any): Float = runCatching {
        val method = blurAmountMethods.getOrPut(proxy.javaClass) {
            var type: Class<*>? = proxy.javaClass
            var found: Method? = null
            while (type != null && found == null) {
                found = type.declaredMethods.firstOrNull { it.name == "getBlurAmount" && it.parameterCount == 0 }
                type = type.superclass
            }
            checkNotNull(found) { "getBlurAmount missing on ${proxy.javaClass.name}" }.apply { isAccessible = true }
        }
        (method.invoke(proxy) as? Float)?.coerceIn(0f, 1f) ?: 1f
    }.getOrDefault(1f)

    fun originalPreset(config: Any): NativeSurfacePreset? = savedConfigs[config]?.original

    fun isAttached(drawable: Drawable): Boolean = targets.containsKey(drawable)

    fun isDirectBlurTarget(drawable: Drawable): Boolean = targets[drawable]?.let { it.proxy == null } == true

    fun isDrawing(): Boolean = drawing.get() == true

    fun attachDirectBlur(
        host: View,
        drawable: Drawable,
        role: LiquidGlassSurfaceRole,
        style: LiquidGlassStyle,
        tone: Float,
        highlightEnabled: Boolean = true,
        tintEnabled: Boolean = true,
        dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        opacityScale: Float = 1f,
        scope: LiquidGlassScope = LiquidGlassScope.LOCKSCREEN,
    ): Boolean {
        val existing = targets[drawable]
        if (existing != null) {
            existing.host = WeakReference(host)
            existing.role = role
            existing.style = style
            existing.tone = tone
            existing.highlightEnabled = highlightEnabled
            existing.tintEnabled = tintEnabled
            existing.dispersion = dispersion
            existing.opacityScale = opacityScale
            existing.scope = scope
        } else {
            targets[drawable] = SurfaceTarget(
                host = WeakReference(host),
                proxy = null,
                config = null,
                role = role,
                style = style,
                tone = tone,
                highlightEnabled = highlightEnabled,
                tintEnabled = tintEnabled,
                fixedRadius = null,
                manageConfig = false,
                dispersion = dispersion,
                opacityScale = opacityScale,
                scope = scope,
            )
        }
        renderers[drawable]?.lastState = null
        return true
    }

    fun attach(
        host: View,
        drawable: Drawable,
        role: LiquidGlassSurfaceRole,
        style: LiquidGlassStyle,
        tone: Float,
        highlightEnabled: Boolean,
        tintEnabled: Boolean = true,
        fixedRadius: Float? = null,
        manageConfig: Boolean = true,
        dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        opacityScale: Float = 1f,
        scope: LiquidGlassScope = LiquidGlassScope.VOLUME,
    ): Boolean {
        if (drawable.javaClass.simpleName != "AutoBlurDrawable") return false
        val proxy = runCatching { Reflect.call(drawable, "getViewBlurProxy") }.getOrNull() ?: return false
        return attachWithProxy(
            host = host,
            drawable = drawable,
            proxy = proxy,
            role = role,
            style = style,
            tone = tone,
            highlightEnabled = highlightEnabled,
            tintEnabled = tintEnabled,
            fixedRadius = fixedRadius,
            manageConfig = manageConfig,
            dispersion = dispersion,
            opacityScale = opacityScale,
            scope = scope,
        )
    }

    fun attachWithProxy(
        host: View,
        drawable: Drawable,
        proxy: Any,
        role: LiquidGlassSurfaceRole,
        style: LiquidGlassStyle,
        tone: Float,
        highlightEnabled: Boolean,
        tintEnabled: Boolean = true,
        fixedRadius: Float? = null,
        manageConfig: Boolean = true,
        dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        opacityScale: Float = 1f,
        scope: LiquidGlassScope = LiquidGlassScope.VOLUME,
    ): Boolean {
        return runCatching {
            val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull() ?: return@runCatching false
            if (manageConfig) {
                val targetBlur = when (scope) {
                    LiquidGlassScope.NOTIFICATION -> 20
                    LiquidGlassScope.CONTROL_CENTER ->
                        if (role == LiquidGlassSurfaceRole.PANEL) 20 else 16
                    LiquidGlassScope.LOCKSCREEN -> 16
                    LiquidGlassScope.VOLUME -> LiquidGlassParams.blurRadius(role, style)
                }
                // Preserve live platformMixConfig for Control Center & Notifications so:
                // 1) MixColorTileDrawable / MixColorPluginDrawable do not skip super.draw()
                // 2) Live active/inactive overlay colors can be sampled into uTint on every frame.
                val preservePlatformMix = scope != LiquidGlassScope.VOLUME
                val clearMix = if (preservePlatformMix) {
                    null
                } else {
                    clearMixConfig(proxy.javaClass.classLoader)
                }
                val saved = savedConfigs.getOrPut(config) {
                    val onePlus15 = DeviceProfile.current == DeviceProfile.ONEPLUS_15
                    val stroke = if (onePlus15) runCatching { Reflect.call(config, "getGradientStrokeLineParam") }.getOrNull() else null
                    val optics = if (onePlus15) runCatching { Reflect.call(config, "getOpticsParams") }.getOrNull() else null
                    val innerShadow = if (onePlus15) runCatching { Reflect.call(config, "getInnerShadowParams") }.getOrNull() else null
                    val original = NativeSurfacePreset.capture(config)
                    SavedConfig(
                        proxy = proxy,
                        config = config,
                        original = original,
                        stroke = stroke,
                        optics = optics,
                        innerShadow = innerShadow,
                        hasPlatformLight = onePlus15,
                        preservePlatformMix = preservePlatformMix,
                        activePreset = original.liquidGlass(clearMix, targetBlur),
                    )
                }
                saved.activePreset = saved.original.liquidGlass(clearMix, targetBlur)
                if (applyLiquidConfig(saved)) {
                    Reflect.call(proxy, "applyBlurConfig")
                }
                clearProxyPlatformShader(proxy)
            }
            val existing = targets[drawable]
            if (existing != null) {
                existing.host = WeakReference(host)
                existing.role = role
                existing.style = style
                existing.tone = tone
                existing.highlightEnabled = highlightEnabled
                existing.tintEnabled = tintEnabled
                existing.fixedRadius = fixedRadius
                existing.dispersion = dispersion
                existing.opacityScale = opacityScale
                existing.scope = scope
            } else {
                targets[drawable] = SurfaceTarget(
                    host = WeakReference(host),
                    proxy = proxy,
                    config = config,
                    role = role,
                    style = style,
                    tone = tone,
                    highlightEnabled = highlightEnabled,
                    tintEnabled = tintEnabled,
                    fixedRadius = fixedRadius,
                    manageConfig = manageConfig,
                    dispersion = dispersion,
                    opacityScale = opacityScale,
                    scope = scope,
                )
            }
            renderers[drawable]?.lastState = null
            true
        }.onFailure { error ->
            ModuleDebugLog.e("GlassSoundbar", "LiquidGlass attach failed role=$role scope=$scope", error)
        }.getOrDefault(false)
    }

    fun attachSlider(slider: View, settings: PanelSettings) {
        val tone = settings.sliderToneFor(slider.context)
        val tintEnabled = settings.sliderTintEnabled()
        val opacityScale = settings.sliderTintAlphaScale()
        findAutoBlurDrawable(slider)?.let { track ->
            attach(
                host = slider,
                drawable = track,
                role = LiquidGlassSurfaceRole.SLIDER_TRACK,
                style = settings.glassStyle,
                tone = tone,
                highlightEnabled = true,
                tintEnabled = tintEnabled,
                dispersion = settings.dispersion,
                opacityScale = opacityScale,
            )
        }
        if (DeviceProfile.current == DeviceProfile.ONEPLUS_15) {
            (Reflect.field(slider, "mProgressBlurDrawable") as? Drawable)?.let { progress ->
                attach(
                    host = slider,
                    drawable = progress,
                    role = LiquidGlassSurfaceRole.SLIDER_PROGRESS,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = tintEnabled,
                    dispersion = settings.dispersion,
                    opacityScale = opacityScale,
                )
            }
        }
    }

    fun attachButton(button: View, settings: PanelSettings) {
        val drawable = findAutoBlurDrawable(button) ?: return
        attach(
            host = button,
            drawable = drawable,
            role = LiquidGlassSurfaceRole.BUTTON,
            style = settings.glassStyle,
            tone = settings.sliderToneFor(button.context),
            highlightEnabled = true,
            tintEnabled = settings.sliderTintEnabled(),
            dispersion = settings.dispersion,
            opacityScale = settings.sliderTintAlphaScale(),
        )
    }

    fun attachCollapsedSurfaces(native: Any, settings: PanelSettings) {
        if (!settings.enabled || !settings.liquidGlassMaterial) {
            restoreAll()
            return
        }
        runCatching {
            val interactor = Reflect.field(native, "volumeInteractor")
            val adapter = Reflect.field(native, "volumeListAdapter")
            val rows = (listOfNotNull(interactor?.let { Reflect.call(it, "getActiveRow") }) +
                ((adapter?.let { Reflect.call(it, "getSideShowList") } as? List<*>) ?: emptyList<Any?>()))
                .filterNotNull()
                .distinct()
            rows.forEach { row ->
                (Reflect.call(row, "getSlider") as? View)?.let { attachSlider(it, settings) }
            }
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Collapsed slider LiquidGlass attach failed", it) }
        runCatching {
            (Reflect.field(native, "mMoreRowStreamLl") as? View)?.let { attachButton(it, settings) }
            (Reflect.field(native, "mAppVolumeAdjustFl") as? View)?.let { attachButton(it, settings) }
            NativeActions.actionFrames(native).forEach { attachButton(it, settings) }
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Collapsed stock button LiquidGlass attach failed", it) }
    }

    fun restoreAfterNativeRefresh(config: Any): Boolean {
        val saved = savedConfigs[config] ?: return false
        val stillManaged = targets.values.any { it.manageConfig && it.config === config }
        if (!stillManaged) return false
        return runCatching {
            val changed = applyLiquidConfig(saved)
            if (changed) {
                Reflect.call(saved.proxy, "applyBlurConfig")
            }
            clearProxyPlatformShader(saved.proxy)
            true
        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "LiquidGlass refresh restore failed", it) }
            .getOrDefault(false)
    }

    private fun resolveCallbackView(drawable: Drawable): View? {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 6) {
            cb = cb.callback
            hops++
        }
        return cb as? View
    }

    fun draw(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        var target = targets[drawable]
        if (target == null) {
            val callbackView = resolveCallbackView(drawable)
            if (callbackView != null && callbackView.javaClass.name == "com.oplus.systemui.volume.OplusVolumeSeekBar") {
                val settings = PanelSettings.read(callbackView.context)
                if (settings.enabled && settings.liquidGlassMaterial) {
                    attachSlider(callbackView, settings)
                    target = targets[drawable]
                }
            }
        }
        target ?: return false
        val host = target.host.get() ?: return false
        val bounds = drawable.bounds
        if (!canvas.isHardwareAccelerated || bounds.width() <= 1 || bounds.height() <= 1) {
            return false
        }
        val targetProxy = target.proxy
        val targetConfig = target.config
        if (target.manageConfig && targetConfig != null && targetProxy != null) {
            savedConfigs[targetConfig]?.let { saved ->
                if (applyLiquidConfig(saved)) {
                    runCatching { Reflect.call(targetProxy, "applyBlurConfig") }
                }
            }
        }
        if (targetProxy != null) {
            clearProxyPlatformShader(targetProxy)
        }
        val rawAmount = if (targetProxy != null) readBlurAmount(targetProxy) else host.alpha.coerceIn(0f, 1f)
        if (rawAmount <= 0.001f && target.role == LiquidGlassSurfaceRole.PANEL && target.scope == LiquidGlassScope.VOLUME) return true
        val amount = if (rawAmount <= 0.001f) 1f else rawAmount
        val renderer = renderers.getOrPut(drawable) { Renderer() }
        val shader = renderer.obtainShader(target.style) ?: return false

        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
        val radius = resolveRadius(target, host, drawable, w, h, density)
        val sampledTintArgb = when {
            targetConfig != null && target.scope != LiquidGlassScope.VOLUME ->
                sampleNativeOverlayArgb(targetConfig)
            target.scope == LiquidGlassScope.LOCKSCREEN -> when {
                host.isActivated -> 0xF5FFFFFF.toInt()
                host.isPressed -> 0xD9FFFFFF.toInt()
                else -> 0x24FFFFFF
            }
            else -> 0
        }
        val rimColorArgb = if (target.scope != LiquidGlassScope.VOLUME && target.scope != LiquidGlassScope.LOCKSCREEN) {
            NativeSystemUiGlass.resolveMediaRimColor(host)
        } else 0
        return runCatching {
            val night = host.resources.configuration.isNightModeActive
            val node = renderer.node
            node.setPosition(bounds.left, bounds.top, bounds.right, bounds.bottom)
            val rec = node.beginRecording(bounds.width(), bounds.height())
            val previousDrawing = drawing.get()
            drawing.set(true)
            try {
                val usedScrim = target.scope != LiquidGlassScope.VOLUME &&
                    target.scope != LiquidGlassScope.LOCKSCREEN &&
                    NativeSystemUiGlass.drawCapturedScrimBackdrop(rec, host, bounds)
                if (!usedScrim) {
                    if (bounds.left != 0 || bounds.top != 0) {
                        rec.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
                    }
                    drawOriginal(rec)
                }
            } finally {
                drawing.set(previousDrawing)
                node.endRecording()
            }
            val state = ShaderState(
                style = target.style,
                role = target.role,
                w = w,
                h = h,
                radius = radius,
                density = density,
                night = night,
                amount = amount,
                tone = target.tone,
                highlightEnabled = target.highlightEnabled,
                tintEnabled = target.tintEnabled,
                dispersion = target.dispersion,
                opacityScale = target.opacityScale,
                sampledTintArgb = sampledTintArgb,
                rimColorArgb = rimColorArgb,
            )
            if (renderer.lastState != state) {
                when (target.style) {
                    LiquidGlassStyle.IOS26 -> bindIos26Shader(
                        shader = shader,
                        w = w,
                        h = h,
                        radius = radius,
                        density = density,
                        night = night,
                        amount = amount,
                        target = target,
                        sampledTintArgb = sampledTintArgb,
                        rimColorArgb = rimColorArgb,
                    )
                    LiquidGlassStyle.IOS27 -> bindIos27Shader(
                        shader = shader,
                        w = w,
                        h = h,
                        radius = radius,
                        density = density,
                        night = night,
                        amount = amount,
                        target = target,
                        sampledTintArgb = sampledTintArgb,
                        rimColorArgb = rimColorArgb,
                    )
                }
                node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
                renderer.lastState = state
            }
            canvas.drawRenderNode(node)
            true
        }.onFailure { error ->
            renderer.markFailed(target.style)
            ModuleDebugLog.e("GlassSoundbar", "LiquidGlass shader draw failed role=${target.role} style=${target.style}; falling back", error)
        }.getOrDefault(false)
    }

    private fun bindIos26Shader(
        shader: RuntimeShader,
        w: Float,
        h: Float,
        radius: Float,
        density: Float,
        night: Boolean,
        amount: Float,
        target: SurfaceTarget,
        sampledTintArgb: Int = 0,
        rimColorArgb: Int = 0,
    ) {
        val spec = LiquidGlassParams.profile(target.role, LiquidGlassStyle.IOS26)
        val tint = if (target.scope != LiquidGlassScope.VOLUME) {
            systemUiGlassTint(sampledTintArgb, target.scope, target.role, target.opacityScale)
        } else {
            LiquidGlassParams.tintRgba(night, target.tone, target.role, LiquidGlassStyle.IOS26, target.tintEnabled, target.opacityScale)
        }
        shader.setFloatUniform("uSize", w, h)
        shader.setFloatUniform("uRadius", radius.coerceAtLeast(0f))
        shader.setFloatUniform(
            "uRefractionHeight",
            LiquidGlassParams.refractionHeightPx(w, h, density, target.role, LiquidGlassStyle.IOS26),
        )
        shader.setFloatUniform(
            "uRefractionAmount",
            LiquidGlassParams.refractionAmountPx(amount, density, target.role, LiquidGlassStyle.IOS26),
        )
        shader.setFloatUniform("uDepthEffect", spec.depthEffect)
        shader.setFloatUniform("uChromaticAberration", LiquidGlassParams.chromaticAberration(target.role, target.dispersion) * amount)
        shader.setFloatUniform("uTint", tint[0], tint[1], tint[2], tint[3])
        shader.setFloatUniform("uHighlight", if (target.highlightEnabled) 1f else 0f)
        shader.setFloatUniform("uAmount", amount)
        shader.setFloatUniform("uDark", if (night) 1f else 0f)
        shader.setFloatUniform("uPixelScale", density)
        shader.setFloatUniform("uSaturation", if (night) spec.saturationDark else spec.saturationLight)
        val widthBoost = if (rimColorArgb != 0) 1.8f else 1f
        shader.setFloatUniform("uRimWidth", spec.rimWidthDp * widthBoost)
        shader.setFloatUniform("uRimStrength", if (night) spec.rimDark else spec.rimLight)
        shader.setFloatUniform("uRimExponent", spec.rimExponent)
        shader.setFloatUniform("uHairline", if (night) spec.hairlineDark else spec.hairlineLight)
        shader.setFloatUniform("uBevelStrength", if (night) spec.bevelDark else spec.bevelLight)
        bindRimColorUniform(shader, rimColorArgb)
    }

    private fun bindIos27Shader(
        shader: RuntimeShader,
        w: Float,
        h: Float,
        radius: Float,
        density: Float,
        night: Boolean,
        amount: Float,
        target: SurfaceTarget,
        sampledTintArgb: Int = 0,
        rimColorArgb: Int = 0,
    ) {
        val spec = LiquidGlassParams.ios27Spec(target.role, night, target.tone, target.tintEnabled, target.opacityScale)
        val turns = LiquidGlassParams.menuRimTurns(w, h, radius)
        val shine = if (rimColorArgb != 0) maxOf(spec.menuRimShine, 0.34f) else spec.menuRimShine
        val brightness = spec.brightness
        shader.setFloatUniform("uSize", w, h)
        shader.setFloatUniform("uRadius", radius.coerceAtLeast(0f))
        shader.setFloatUniform("uDensity", density)
        shader.setFloatUniform("uRefractionPx", spec.refractionDp * density)
        shader.setFloatUniform("uBevelPx", spec.bevelDp * density)
        shader.setFloatUniform("uSaturation", spec.saturation)
        shader.setFloatUniform("uBrightness", brightness)
        if (target.scope != LiquidGlassScope.VOLUME) {
            val tint = systemUiGlassTint(sampledTintArgb, target.scope, target.role, target.opacityScale)
            shader.setFloatUniform("uTint", tint[0], tint[1], tint[2], tint[3])
            shader.setFloatUniform("uContrast", 0f)
        } else {
            shader.setFloatUniform("uTint", spec.tintR, spec.tintG, spec.tintB, spec.tintAlpha)
            shader.setFloatUniform("uContrast", spec.contrast)
        }
        shader.setFloatUniform("uRim", spec.rim, spec.rimWidthDp, spec.rimTail, spec.rimFocus)
        shader.setFloatUniform("uRimAdded", spec.rimAdded)
        shader.setFloatUniform("uHairline", spec.hairline, spec.hairlineSide)
        shader.setFloatUniform("uMenuRim", spec.menuRimSide, spec.menuRimCorner, spec.menuRimFlat, spec.menuRimShine)
        shader.setFloatUniform("uShineTurns0", turns[0], turns[1], turns[2], turns[3])
        shader.setFloatUniform("uShineTurns1", turns[4], turns[5], turns[6], turns[7])
        shader.setFloatUniform("uShineLit0", shine, shine * 0.68f, shine * 0.48f, shine * 0.38f)
        shader.setFloatUniform("uShineLit1", shine * 0.17f, shine * 0.07f, shine * 0.03f, 0f)
        shader.setFloatUniform("uHighlight", if (target.highlightEnabled) 1f else 0f)
        shader.setFloatUniform("uAmount", amount)
        shader.setFloatUniform("uDispersion", LiquidGlassParams.chromaticAberration(target.role, target.dispersion))
        bindRimColorUniform(shader, rimColorArgb)
    }

    private fun bindRimColorUniform(shader: RuntimeShader, rimColorArgb: Int) {
        if (rimColorArgb == 0) {
            shader.setFloatUniform("uRimColor", 1f, 1f, 1f, 0f)
            return
        }
        val r = (((rimColorArgb ushr 16) and 0xFF) / 255f * 1.15f).coerceIn(0f, 1f)
        val g = (((rimColorArgb ushr 8) and 0xFF) / 255f * 1.15f).coerceIn(0f, 1f)
        val b = ((rimColorArgb and 0xFF) / 255f * 1.15f).coerceIn(0f, 1f)
        shader.setFloatUniform("uRimColor", r, g, b, 0.88f)
    }

    fun detachView(view: View) {
        val toRemove = targets.entries.filter { it.value.host.get() === view }.map { it.key }
        toRemove.forEach(::detachDrawable)
    }

    fun detachDrawable(drawable: Drawable) {
        renderers.remove(drawable)?.node?.discardDisplayList()
        val removed = targets.remove(drawable) ?: return
        if (removed.manageConfig && removed.config != null) {
            val stillInUse = targets.values.any { it.manageConfig && it.config === removed.config }
            if (!stillInUse) {
                savedConfigs.remove(removed.config)?.let(::restoreSavedConfig)
            }
        }
    }

    fun discardDisplayLists() {
        renderers.values.forEach {
            it.lastState = null
            it.node.discardDisplayList()
        }
    }

    fun restoreAll() = restoreScope(LiquidGlassScope.VOLUME)

    fun restoreScope(scope: LiquidGlassScope) {
        val toRemove = targets.entries.filter { it.value.scope == scope }.map { it.key }
        toRemove.forEach(::detachDrawable)
    }

    fun beforePlatformDraw(actual: Any): Boolean {
        if (drawing.get() != true) return false
        clearPlatformShader(actual)
        return true
    }

    internal fun clearProxyPlatformShader(proxy: Any) {
        if (DeviceProfile.current != DeviceProfile.ONEPLUS_15) return
        runCatching { Reflect.call(proxy, "getCachePlatformStaticBlurDrawable") }
            .getOrNull()
            ?.let(::clearPlatformShader)
    }

    /**
     * PlatformBlurDrawable.applyBlurConfig skips resetting BlurDrawable.enableShader
     * when switched to BlurMixConfig.None, leaving prior slider/progress dark mix
     * shaders active on DrawableShader. Clear both blend params and shader flag.
     */
    internal fun clearPlatformShader(actual: Any): Boolean = runCatching {
        val renderer = Reflect.call(actual, "getBlurDrawable") ?: return@runCatching false
        runCatching { Reflect.call(renderer, "setGradientStrokeLineParams", null) }
        runCatching { Reflect.call(renderer, "setInnerShadowParams", null) }
        if (Reflect.call(renderer, "getEnableShader") != true) return@runCatching false
        runCatching { Reflect.call(renderer, "setShaderBlendParams", ArrayList<Any>()) }
        Reflect.call(renderer, "setEnableBlurShader", false)
        true
    }.onFailure { error ->
        ModuleDebugLog.w("GlassSoundbar", "Failed to clear platform shader blend", error)
    }.getOrDefault(false)

    internal fun clearProxyBlendParamsOnly(proxy: Any) {
        if (DeviceProfile.current != DeviceProfile.ONEPLUS_15) return
        runCatching { Reflect.call(proxy, "getCachePlatformStaticBlurDrawable") }
            .getOrNull()
            ?.let(::clearPlatformBlendParamsOnly)
    }

    /** Clears only the shader tint array while preserving enableBlurShader so native edge light stays active. */
    internal fun clearPlatformBlendParamsOnly(actual: Any): Boolean = runCatching {
        val renderer = Reflect.call(actual, "getBlurDrawable") ?: return@runCatching false
        if (Reflect.call(renderer, "getEnableShader") != true) return@runCatching false
        Reflect.call(renderer, "setShaderBlendParams", ArrayList<Any>())
        true
    }.onFailure { error ->
        ModuleDebugLog.w("GlassSoundbar", "Failed to clear platform blend params", error)
    }.getOrDefault(false)

    private fun resolveRadius(
        target: SurfaceTarget,
        host: View,
        drawable: Drawable,
        width: Float,
        height: Float,
        density: Float,
    ): Float {
        target.fixedRadius?.takeIf { it > 0f }?.let { return it.coerceAtMost(min(width, height) * 0.5f) }
        val capsule = min(width, height) * 0.5f
        if (target.scope == LiquidGlassScope.LOCKSCREEN) {
            return capsule
        }
        val targetConfig = target.config
        if (target.scope != LiquidGlassScope.VOLUME) {
            if (NativeSystemUiGlass.isSecondaryDialogHost(host) && targetConfig != null) {
                val animated = runCatching {
                    (Reflect.call(targetConfig, "getCornerRadius") as? Float)?.takeIf { it > 0f }
                }.getOrNull() ?: readConfigCornerRadius(targetConfig, drawable)
                if (animated != null && animated > 0f) {
                    return animated.coerceAtMost(capsule)
                }
            } else {
                LiquidGlassParams.unifiedSystemUiCornerRadius(target.role, width, height, density)
                    ?.let { return it }
            }
        }
        val configRadius = targetConfig?.let { readConfigCornerRadius(it, drawable) }
        val dynamic = when (target.role) {
            LiquidGlassSurfaceRole.SLIDER_TRACK ->
                runCatching { Reflect.call(host, "getCurBackgroundRadius") as? Float }.getOrNull() ?: configRadius
            LiquidGlassSurfaceRole.SLIDER_PROGRESS ->
                runCatching { Reflect.field(host, "mCurProgressRadius") as? Float }.getOrNull() ?: configRadius
            LiquidGlassSurfaceRole.BUTTON -> configRadius
            LiquidGlassSurfaceRole.PANEL ->
                if (target.scope == LiquidGlassScope.VOLUME) capsule else configRadius
        }
        dynamic?.takeIf { it > 0f }?.let { return it.coerceAtMost(capsule) }
        return capsule
    }

    private fun readConfigCornerRadius(config: Any, drawable: Drawable): Float? {
        runCatching {
            val provider = Reflect.call(config, "getPathProvider") ?: return@runCatching null
            (Reflect.call(provider, "getCornerRadius", drawable) as? Float)?.takeIf { it > 0f }
        }.getOrNull()?.let { return it }
        runCatching { (Reflect.call(config, "getCornerRadius") as? Float)?.takeIf { it > 0f } }
            .getOrNull()?.let { return it }
        runCatching {
            val cornerParam = Reflect.call(config, "getGradientStrokeCornerParam") ?: return@runCatching null
            (Reflect.call(cornerParam, "getRadius") as? Float)?.takeIf { it > 0f }
        }.getOrNull()?.let { return it }
        runCatching {
            (Reflect.call(config, "getCornerRadiusFloatArray") as? FloatArray)?.firstOrNull { it > 0f }
        }.getOrNull()?.let { return it }
        runCatching { (Reflect.call(config, "getLeftTopCornerRadius") as? Float)?.takeIf { it > 0f } }
            .getOrNull()?.let { return it }
        return null
    }

    private fun sampleNativeOverlayArgb(config: Any): Int {
        val mix = runCatching { Reflect.call(config, "getPlatformMixConfig") }.getOrNull()
        if (mix != null) {
            val sampled = extractMixArgb(mix)
            if ((sampled ushr 24) > 0) return sampled
        }
        return savedConfigs[config]?.original?.color ?: 0
    }

    internal fun extractMixArgb(mix: Any): Int = runCatching {
        val fg = runCatching { Reflect.call(mix, "getForegroundShaderParam") }.getOrNull()?.let(::extractShaderParamArgb) ?: 0
        if ((fg ushr 24) > 0) return@runCatching fg
        val bg = runCatching { Reflect.call(mix, "getBackgroundShaderParam") }.getOrNull()?.let(::extractShaderParamArgb)
            ?: runCatching { Reflect.call(mix, "getMixColor") }.getOrNull()?.let(::extractShaderParamArgb)
            ?: 0
        if ((bg ushr 24) > 0) bg
        else (runCatching { Reflect.call(mix, "getPlaceHolderColor") as? Int }.getOrNull() ?: 0)
    }.getOrDefault(0)

    private fun extractShaderParamArgb(param: Any): Int {
        val top = runCatching { Reflect.call(param, "getTopLayerColor") as? Int }.getOrNull() ?: 0
        val bottom = runCatching { Reflect.call(param, "getBottomLayerColor") as? Int }.getOrNull() ?: 0
        return compositeOver(top, bottom)
    }

    private fun compositeOver(src: Int, dst: Int): Int {
        val sa = ((src ushr 24) and 0xFF) / 255f
        val da = ((dst ushr 24) and 0xFF) / 255f
        if (sa <= 0.001f) return dst
        if (da <= 0.001f) return src
        val outA = sa + da * (1f - sa)
        if (outA <= 0.001f) return 0
        fun mixCh(shift: Int): Int {
            val sc = ((src ushr shift) and 0xFF) / 255f
            val dc = ((dst ushr shift) and 0xFF) / 255f
            val oc = (sc * sa + dc * da * (1f - sa)) / outA
            return (oc * 255f).toInt().coerceIn(0, 255) shl shift
        }
        return ((outA * 255f).toInt().coerceIn(0, 255) shl 24) or mixCh(16) or mixCh(8) or mixCh(0)
    }

    internal fun systemUiGlassTint(
        sampledTintArgb: Int,
        scope: LiquidGlassScope,
        role: LiquidGlassSurfaceRole,
        opacityScale: Float,
    ): FloatArray {
        // Because the glass directly refracts the already-blurred & tinted ScrimView backdrop,
        // keep inactive tiles and panels lightly tinted, while smoothly boosting bright white
        // active Control Center buttons so ON vs OFF state reads clearly.
        if (sampledTintArgb == 0) return floatArrayOf(0f, 0f, 0f, 0f)
        val rawAlpha = ((sampledTintArgb ushr 24) and 0xFF) / 255f
        val r = ((sampledTintArgb ushr 16) and 0xFF) / 255f
        val g = ((sampledTintArgb ushr 8) and 0xFF) / 255f
        val b = (sampledTintArgb and 0xFF) / 255f
        val scale = opacityScale.coerceIn(0f, 2f)
        val baseAlpha = (rawAlpha * 0.34f * scale).coerceIn(0f, 0.24f)
        val a: Float
        var outR = r
        var outG = g
        var outB = b
        if (scope == LiquidGlassScope.LOCKSCREEN) {
            val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val brightFactor = ((luma - 0.70f) / 0.20f).coerceIn(0f, 1f)
            val stateFactor = ((rawAlpha - 0.50f) / 0.45f).coerceIn(0f, 1f)
            val stateStrength = brightFactor * stateFactor
            a = baseAlpha + (0.95f - baseAlpha) * stateStrength
            if (stateStrength > 0.001f) {
                outR = r + (0.98f - r) * stateStrength
                outG = g + (0.98f - g) * stateStrength
                outB = b + (0.99f - b) * stateStrength
            }
        } else if (scope == LiquidGlassScope.CONTROL_CENTER &&
            (role == LiquidGlassSurfaceRole.BUTTON ||
                role == LiquidGlassSurfaceRole.SLIDER_TRACK ||
                role == LiquidGlassSurfaceRole.SLIDER_PROGRESS)
        ) {
            val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
            // ColorOS QS active tiles use #73E6E6E6 / #7DE6E6E6 over #40CCCCCC (luma ~0.88,
            // combined alpha ~0.59-0.62) with additive/screen blend, whereas inactive tiles stay
            // at luma <= 0.48. Turn active buttons solid crisp white like iOS Control Center.
            val brightFactor = ((luma - 0.62f) / 0.24f).coerceIn(0f, 1f)
            val alphaFactor = ((rawAlpha - 0.25f) / 0.25f).coerceIn(0f, 1f)
            val activeStrength = brightFactor * alphaFactor
            val activeAlpha = 0.96f
            a = baseAlpha + (activeAlpha - baseAlpha) * activeStrength
            if (activeStrength > 0.001f) {
                outR = r + (0.98f - r) * activeStrength
                outG = g + (0.98f - g) * activeStrength
                outB = b + (0.99f - b) * activeStrength
            }
        } else {
            a = baseAlpha
        }
        if (a <= 0.001f) return floatArrayOf(0f, 0f, 0f, 0f)
        return floatArrayOf(outR, outG, outB, a)
    }

    private fun applyLiquidConfig(saved: SavedConfig): Boolean {
        var changed = saved.activePreset.applyTo(saved.config, preservePlatformMix = saved.preservePlatformMix)
        if (saved.hasPlatformLight) {
            if (runCatching { Reflect.call(saved.config, "getGradientStrokeLineParam") }.getOrNull() != null) {
                runCatching { Reflect.call(saved.config, "setGradientStrokeLineParam", null) }
                changed = true
            }
            if (runCatching { Reflect.call(saved.config, "getOpticsParams") }.getOrNull() != null) {
                runCatching { Reflect.call(saved.config, "setOpticsParams", null) }
                changed = true
            }
            if (runCatching { Reflect.call(saved.config, "getInnerShadowParams") }.getOrNull() != null) {
                runCatching { Reflect.call(saved.config, "setInnerShadowParams", null) }
                changed = true
            }
        }
        return changed
    }

    private fun restoreSavedConfig(saved: SavedConfig) {
        runCatching {
            saved.original.applyTo(saved.config)
            if (saved.hasPlatformLight) {
                Reflect.call(saved.config, "setGradientStrokeLineParam", saved.stroke)
                Reflect.call(saved.config, "setOpticsParams", saved.optics)
                Reflect.call(saved.config, "setInnerShadowParams", saved.innerShadow)
            }
            Reflect.call(saved.proxy, "applyBlurConfig")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "LiquidGlass config restore failed", it) }
    }

    private fun findAutoBlurDrawable(view: View): Drawable? {
        val bg = view.background ?: return null
        if (bg.javaClass.simpleName == "AutoBlurDrawable") return bg
        return runCatching {
            val type = Class.forName(
                "com.oplus.systemui.volume.utils.material.OplusVolumeBlurDrawableFinder",
                false,
                view.javaClass.classLoader,
            )
            val finder = type.getField("INSTANCE").get(null)!!
            Reflect.call(finder, "findAutoBlurDrawable", bg) as? Drawable
        }.getOrNull()
    }

    internal fun clearMixConfig(loader: ClassLoader?): Any? = runCatching {
        Class.forName("com.oplusos.systemui.common.blurability.BlurMixConfig\$None", false, loader)
            .getField("INSTANCE")
            .get(null)
    }.getOrNull()
}
