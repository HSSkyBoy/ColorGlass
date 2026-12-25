package dev.glass.soundbar

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

internal object LauncherIcon {
    private fun component(context: Context) = ComponentName(context, "${context.packageName}.Launcher")

    fun isVisible(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(component(context)) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    fun setVisible(context: Context, visible: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            component(context),
            if (visible) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }
}

enum class LiquidGlassConfigTarget(val key: String) {
    HOOK("hook"),
    APP("app");

    companion object {
        fun fromKey(key: String?): LiquidGlassConfigTarget =
            entries.firstOrNull { it.key == key } ?: HOOK
    }
}

internal object AppAppearance {
    private const val PREF_NAME = "appearance"
    private const val GLASS_PREF_NAME = "app_liquid_glass"
    private const val KEY_LIQUID_GLASS = "liquid_glass"
    private const val KEY_APP_MATERIAL = "app_material"
    private val glassListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addGlassListener(listener: () -> Unit) {
        glassListeners.addIfAbsent(listener)
    }

    fun removeGlassListener(listener: () -> Unit) {
        glassListeners.remove(listener)
    }

    fun material(context: Context): MaterialStyle {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_APP_MATERIAL, null)
        if (saved != null) return MaterialStyle.fromKey(saved)
        return if (prefs.getBoolean(KEY_LIQUID_GLASS, true)) {
            MaterialStyle.IOS_27
        } else {
            MaterialStyle.COLOR_OS_17
        }
    }

    fun glassStyle(context: Context): LiquidGlassStyle =
        if (material(context) == MaterialStyle.IOS_26) LiquidGlassStyle.IOS26 else LiquidGlassStyle.IOS27

    fun setMaterial(context: Context, style: MaterialStyle) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_APP_MATERIAL, style.key)
            .putBoolean(KEY_LIQUID_GLASS, style != MaterialStyle.COLOR_OS_17)
            .apply()
        glassListeners.forEach { runCatching { it() } }
    }

    fun liquidGlass(context: Context): Boolean = material(context) != MaterialStyle.COLOR_OS_17

    fun setLiquidGlass(context: Context, enabled: Boolean) {
        setMaterial(
            context,
            if (enabled) MaterialStyle.IOS_27 else MaterialStyle.COLOR_OS_17,
        )
    }

    fun glassSettings(context: Context): PanelSettings {
        val all = context.getSharedPreferences(GLASS_PREF_NAME, Context.MODE_PRIVATE).all
        val base = if (all["configured"] == true) PanelSettings.fromValues(all) else PanelSettings()
        return base.copy(glassStyle = glassStyle(context))
    }

    fun saveGlassSettings(context: Context, settings: PanelSettings) {
        PanelSettings.write(
            context.getSharedPreferences(GLASS_PREF_NAME, Context.MODE_PRIVATE),
            settings.copy(glassStyle = glassStyle(context)),
        )
        glassListeners.forEach { runCatching { it() } }
    }

    fun readLiquidGlassTarget(context: Context, target: LiquidGlassConfigTarget): PanelSettings =
        when (target) {
            LiquidGlassConfigTarget.HOOK -> PanelSettings.local(context)
            LiquidGlassConfigTarget.APP -> glassSettings(context)
        }

    fun saveLiquidGlassTarget(context: Context, target: LiquidGlassConfigTarget, settings: PanelSettings) {
        when (target) {
            LiquidGlassConfigTarget.HOOK -> PanelSettings.save(context, settings)
            LiquidGlassConfigTarget.APP -> saveGlassSettings(context, settings)
        }
    }
}

internal enum class HookLogLevel(val title: String, val priority: Int) {
    OFF("关闭", Int.MAX_VALUE),
    INFO("普通", Log.INFO),
    DEBUG("调试", Log.DEBUG),
    VERBOSE("详细", Log.VERBOSE);

    companion object {
        fun fromPriority(priority: Int) = entries.firstOrNull { it.priority == priority } ?: INFO
    }
}
