package dev.glass.soundbar

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import dev.liquidglass.ios27.LocalIos27ListTypography

/**
 * Secondary host Activity for per-style (iOS 26 / iOS 27) Liquid Glass presets
 * and full optical parameter customization.
 */
class LiquidGlassCustomActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.isForceDarkAllowed = false
        setContent {
            val dark = isSystemInDarkTheme()
            SettingsAppearanceHost(this) {
                CompositionLocalProvider(LocalIos27ListTypography provides SettingsListTypography) {
                    SettingsPageTheme(dark) {
                        ConfigureSoundbarSystemBars(this, dark)
                        LiquidGlassCustomPage(dark = dark, onBack = { finish() })
                    }
                }
            }
        }
    }

    companion object {
        fun createIntent(context: Context): Intent = Intent(context, LiquidGlassCustomActivity::class.java)
    }
}
