package dev.glass.soundbar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.WeakHashMap
import kotlin.math.min

/**
 * Applies AGSL Liquid Glass to ColorOS 17 OplusLauncher blur surfaces
 * (LayerBlurDrawable and RenderEffectDrawable: folders, big folders, dock, search, cards).
 */
internal object NativeLauncherGlass {
    // Keep the wallpaper as a child of the glass effect. Moving this child during
    // pre-draw updates the crop without re-recording the folder and all its icons.
    private class Entry(host: View, drawable: Drawable, layer: Boolean) :
        ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener, Runnable {
        val owner = WeakReference(host)
        private val surface = WeakReference(drawable)
        private val wallpaper = if (layer) RenderNode("SoundbarWallpaper") else null
        private val location = IntArray(2)
        private var recordedBitmap: WeakReference<Bitmap>? = null
        private val recordedMatrix = Matrix()
        private var recordedAlpha = -1
        private var left = Int.MIN_VALUE
        private var top = Int.MIN_VALUE
        private var observing = false
        private var visible = false
        private var pending = false
        private var retries = 0
        var lastSettings: PanelSettings? = null
        var lastRole: LiquidGlassSurfaceRole? = null
        var lastRadius: Float? = null
        val type = field(drawable, "type") as? Int

        init {
            host.addOnAttachStateChangeListener(this)
            if (host.isAttachedToWindow) onViewAttachedToWindow(host)
        }

        override fun onViewAttachedToWindow(view: View) {
            if (wallpaper != null) view.viewTreeObserver.addOnPreDrawListener(this)
            observing = true
        }

        override fun onViewDetachedFromWindow(view: View) {
            observing = false
            if (wallpaper != null) {
                view.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                wallpaper.discardDisplayList()
                recordedBitmap = null
            }
            cancel(view)
            visible = false
        }

        fun dispose() {
            val view = owner.get() ?: return
            view.removeOnAttachStateChangeListener(this)
            onViewDetachedFromWindow(view)
        }

        override fun onPreDraw(): Boolean {
            val view = owner.get() ?: return true
            val drawable = surface.get()
            if (drawable == null) {
                dispose()
                return true
            }
            val bounds = drawable.bounds
            if (!view.isShown || bounds.isEmpty) {
                if (visible) cancel(view)
                visible = false
                return true
            }
            view.getLocationInSurface(location)
            val x = location[0] + bounds.left
            val y = location[1] + bounds.top
            val root = view.rootView
            if (x >= root.width || x + bounds.width() <= 0 || y >= root.height || y + bounds.height() <= 0) {
                if (visible) cancel(view)
                visible = false
                return true
            }
            moveCrop(x, y)
            if (!visible) {
                // The launcher can release its bitmap while the page is offscreen.
                visible = true
                cancel(view)
                retries = 0
                view.invalidate()
            }
            return true
        }

        private fun moveCrop(x: Int, y: Int) {
            val node = wallpaper ?: return
            if (left == x && top == y) return
            left = x
            top = y
            node.translationX = -x.toFloat()
            node.translationY = -y.toFloat()
        }

        fun drawWallpaper(canvas: Canvas, view: View, bounds: Rect, source: Wallpaper?, alpha: Int) {
            val node = wallpaper ?: return
            val bitmap = source?.bitmap?.get()
            if (source == null || bitmap == null || bitmap.isRecycled) {
                canvas.drawColor(0x18FFFFFF)
                return
            }
            view.getLocationInSurface(location)
            moveCrop(location[0] + bounds.left, location[1] + bounds.top)
            val root = view.rootView
            val width = root.width.coerceAtLeast(1)
            val height = root.height.coerceAtLeast(1)
            if (recordedBitmap?.get() !== bitmap || !node.hasDisplayList() ||
                recordedMatrix != source.toSurface || recordedAlpha != alpha ||
                node.width != width || node.height != height) {
                node.setPosition(0, 0, width, height)
                val recording = node.beginRecording(width, height)
                try {
                    bitmapPaint.alpha = alpha
                    recording.drawBitmap(bitmap, source.toSurface, bitmapPaint)
                } finally {
                    node.endRecording()
                }
                recordedBitmap = source.bitmap
                recordedMatrix.set(source.toSurface)
                recordedAlpha = alpha
            }
            canvas.drawRenderNode(node)
        }

        fun retry() {
            val view = owner.get() ?: return
            if (!observing || pending || retries >= 6) return
            schedule(view, 16L shl retries++)
        }

        fun ready() {
            retries = 0
            if (pending) owner.get()?.let(::cancel)
        }

        private fun schedule(view: View, delay: Long) {
            pending = true
            view.postOnAnimationDelayed(this, delay)
        }

        private fun cancel(view: View) {
            if (pending) view.removeCallbacks(this)
            pending = false
        }

        override fun run() {
            pending = false
            val view = owner.get() ?: return
            val drawable = surface.get() ?: return
            if ((wallpaper != null && !visible) || !view.isAttachedToWindow || !view.isShown) return
            drawable.invalidateSelf()
        }
    }

    private val entries = WeakHashMap<Drawable, Entry>()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fields = HashMap<Class<*>, MutableMap<String, Field?>>()

    // Wallpaper fields live several superclasses up. Resolve each name once, including
    // absent names, so repeated draws don't throw inside the ROM's position lock.
    private fun field(target: Any, name: String): Any? {
        val cache = fields.getOrPut(target.javaClass) { HashMap() }
        if (!cache.containsKey(name)) {
            var type: Class<*>? = target.javaClass
            var found: Field? = null
            while (type != null && found == null) {
                found = type.declaredFields.firstOrNull { it.name == name }
                type = type.superclass
            }
            cache[name] = found?.apply { isAccessible = true }
        }
        return cache[name]?.get(target)
    }

    fun drawLayerBlur(drawable: Drawable, canvas: Canvas): Boolean {
        if (NativeLiquidGlass.isDrawing() || !canvas.isHardwareAccelerated) return false
        val bounds = drawable.bounds
        if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
        val host = resolveHostView(drawable) ?: return false
        val context = host.context ?: resolveWeakContext(drawable) ?: return false
        val settings = PanelSettings.read(context)
        if (!settings.enabled || !settings.launcherLiquidGlass) {
            detachIfTracked(drawable)
            return false
        }
        val entry = track(host, drawable, layer = true)
        val blurAlpha = runCatching { Reflect.call(drawable, "getBlurAlpha") as? Float }.getOrNull() ?: 1f
        if (blurAlpha <= 0.01f || drawable.alpha <= 2) return false
        val blurDrawable = field(drawable, "mBlurDrawable") as? Drawable ?: return false

        val frame = readWallpaper(blurDrawable)
        if (frame == null) entry.retry() else entry.ready()
        val source = frame ?: lastWallpaper?.takeIf {
            it.rotation == host.display?.rotation && it.bitmap.get()?.isRecycled == false
        }
        if (frame != null) {
            frame.rotation = host.display?.rotation
            lastWallpaper = frame
        }

        attachOrUpdate(host, drawable, settings, bounds.width(), bounds.height())

        // Keep the position listener on the real canvas. Only the registration pixel is
        // recorded, covered by glass. Never draw the launcher's default or tinted layers.
        val saved = canvas.save()
        try {
            val x = bounds.centerX()
            val y = bounds.centerY()
            canvas.clipRect(x, y, x + 1, y + 1)
            blurDrawable.draw(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
        return NativeLiquidGlass.draw(drawable, canvas) { targetCanvas ->
            targetCanvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            entry.drawWallpaper(targetCanvas, host, bounds, source, (drawable.alpha * blurAlpha).toInt().coerceIn(0, 255))
        }
    }

    fun drawRenderEffectBlur(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        if (NativeLiquidGlass.isDrawing() || !canvas.isHardwareAccelerated) return false
        val bounds = drawable.bounds
        if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
        val host = field(drawable, "view") as? View
            ?: resolveHostView(drawable)
            ?: return false
        val context = host.context ?: resolveWeakContext(drawable) ?: return false
        val settings = PanelSettings.read(context)
        if (!settings.enabled || !settings.launcherLiquidGlass) {
            detachIfTracked(drawable)
            return false
        }
        val entry = track(host, drawable, layer = false)
        val blurAlpha = runCatching { Reflect.call(drawable, "getMBlurAlpha") as? Float }.getOrNull() ?: 1f
        if (blurAlpha <= 0.01f || drawable.alpha <= 2) return false

        // recycle() clears the backdrop effect but can leave a valid-looking display list.
        // Only the original draw() rebinds that effect and resets mIsRecycled.
        val blurNode = field(drawable, "mBlurNode") as? RenderNode
        if (field(drawable, "mIsRecycled") == true || blurNode?.hasDisplayList() == false) {
            entry.retry()
            return false
        }
        entry.ready()
        attachOrUpdate(host, drawable, settings, bounds.width(), bounds.height())
        return NativeLiquidGlass.draw(drawable, canvas) { targetCanvas ->
            if (blurNode != null) {
                targetCanvas.drawRenderNode(blurNode)
            } else {
                drawOriginal(targetCanvas)
            }
        }
    }

    private fun track(host: View, drawable: Drawable, layer: Boolean): Entry {
        val current = entries[drawable]
        if (current?.owner?.get() === host) return current
        current?.dispose()
        return Entry(host, drawable, layer).also { entries[drawable] = it }
    }

    private fun attachOrUpdate(
        host: View,
        drawable: Drawable,
        settings: PanelSettings,
        width: Int,
        height: Int,
    ) {
        val entry = entries.getValue(drawable)
        val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
        val shortDp = min(width, height) / density
        val role = LiquidGlassParams.launcherRole(entry.type, shortDp)
        val nativeRadius = if (entry.type == LiquidGlassParams.FOLDER_1X1) {
            smallFolderRadius(drawable)
        } else null
        if (entry.lastSettings == settings && entry.lastRole == role && entry.lastRadius == nativeRadius &&
            NativeLiquidGlass.isDirectBlurTarget(drawable)
        ) {
            return
        }
        val opacityScale = settings.glassOpacityScale()
        NativeLiquidGlass.attachDirectBlur(
            host = host,
            drawable = drawable,
            role = role,
            style = settings.glassStyle,
            tone = settings.shadeOverlayTone,
            highlightEnabled = true,
            tintEnabled = settings.shadeGlassWhiteVeil,
            fixedRadius = nativeRadius,
            radiusDp = if (entry.type == LiquidGlassParams.FOLDER_1X1) 0 else settings.glassCornerRadiusDp,
            dispersion = settings.dispersion,
            opacityScale = opacityScale,
            opticalParams = settings.effectiveOpticalParams(settings.glassStyle),
            scope = LiquidGlassScope.LAUNCHER,
        )
        entry.lastSettings = settings
        entry.lastRole = role
        entry.lastRadius = nativeRadius
    }

    private fun smallFolderRadius(drawable: Drawable): Float? {
        // LayerBlurDrawable stores a float. RenderEffectDrawable wraps it in DirtyValue;
        // peek() leaves the launcher's pending update untouched.
        val stored = field(drawable, "mRadius") ?: return null
        val value = stored as? Number ?: runCatching { Reflect.call(stored, "peek") as? Number }.getOrNull()
        return value?.toFloat()?.takeIf { it.isFinite() && it > 0f }
    }

    private class Wallpaper(val bitmap: WeakReference<Bitmap>, val toSurface: Matrix) {
        var rotation: Int? = null
    }

    private var lastWallpaper: Wallpaper? = null

    private fun readWallpaper(blurDrawable: Drawable): Wallpaper? = runCatching {
        // 17.6.4 uses v/G/l/e. 17.5.5 uses q/B/k/d. Read the bitmap, transform and
        // previous surface position under the same lock as the position callback.
        val current = field(blurDrawable, "l") is Matrix
        val lock = field(blurDrawable, if (current) "v" else "q") ?: return null
        synchronized(lock) {
            val holder = field(blurDrawable, if (current) "G" else "B") ?: return null
            val image = field(holder, "a") ?: return null
            if (field(image, "b") == true) return null
            val bitmap = field(image, "a") as? Bitmap ?: return null
            if (bitmap.isRecycled) return null
            val matrix = field(blurDrawable, if (current) "l" else "k") as? Matrix ?: return null
            val position = field(blurDrawable, if (current) "e" else "d") as? Rect ?: return null
            if (position.isEmpty) return null
            val bounds = blurDrawable.bounds
            if (bounds.isEmpty) return null
            val surface = Matrix(matrix)
            surface.postScale(position.width().toFloat() / bounds.width(), position.height().toFloat() / bounds.height())
            surface.postTranslate(position.left.toFloat(), position.top.toFloat())
            Wallpaper(WeakReference(bitmap), surface)
        }
    }.getOrNull()

    private fun detachIfTracked(drawable: Drawable) {
        val entry = entries.remove(drawable)
        entry?.dispose()
        if (entry != null || NativeLiquidGlass.isDirectBlurTarget(drawable)) {
            NativeLiquidGlass.detachDrawable(drawable)
        }
    }

    private fun resolveHostView(drawable: Drawable): View? {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 4) {
            cb = cb.callback
            hops++
        }
        return cb as? View
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolveWeakContext(drawable: Drawable): Context? =
        runCatching { (Reflect.field(drawable, "mWeakLauncher") as? WeakReference<Context>)?.get() }.getOrNull()
}
