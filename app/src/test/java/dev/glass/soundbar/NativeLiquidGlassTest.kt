package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class NativeLiquidGlassTest {
    @Test fun refractionParametersDifferBetweenIos26AndIos27() {
        val h27 = LiquidGlassParams.refractionHeightPx(
            width = 400f,
            height = 700f,
            density = 3f,
            role = LiquidGlassSurfaceRole.PANEL,
            style = LiquidGlassStyle.IOS27,
        )
        val h26 = LiquidGlassParams.refractionHeightPx(
            width = 400f,
            height = 700f,
            density = 3f,
            role = LiquidGlassSurfaceRole.PANEL,
            style = LiquidGlassStyle.IOS26,
        )
        assertEquals(60f, h27, 0.01f)
        assertEquals(78f, h26, 0.01f)

        val clampedNarrow = LiquidGlassParams.refractionHeightPx(
            width = 100f,
            height = 500f,
            density = 3f,
            role = LiquidGlassSurfaceRole.PANEL,
            style = LiquidGlassStyle.IOS26,
        )
        assertEquals(30f, clampedNarrow, 0.01f)

        assertEquals(0f, LiquidGlassParams.refractionAmountPx(amount = 0f, density = 3f), 0.01f)
        val a27 = LiquidGlassParams.refractionAmountPx(1f, 3f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS27)
        val a26 = LiquidGlassParams.refractionAmountPx(1f, 3f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS26)
        assertEquals(180f, a27, 0.01f)
        assertEquals(-90f, a26, 0.01f)
    }

    @Test fun ios27SpecsMatchUpstreamAlertRegularPillAndProgressCharacteristics() {
        val lightPanel = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.PANEL, night = false)
        val darkPanel = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.PANEL, night = true)
        val lightButton = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.BUTTON, night = false)
        val darkButton = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.BUTTON, night = true)
        val lightSlider = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.SLIDER_TRACK, night = false)
        val darkProgress = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.SLIDER_PROGRESS, night = true)

        assertTrue(lightButton.blurRadius < lightPanel.blurRadius)
        assertEquals(28, lightPanel.blurRadius)
        assertEquals(28, darkPanel.blurRadius)
        assertEquals(1.0f, darkPanel.brightness, 0.001f)
        assertTrue(darkPanel.tintR < 0.15f && darkPanel.tintAlpha <= 0.35f)
        assertTrue(lightPanel.tintAlpha <= 0.30f)
        assertEquals(0f, lightPanel.dispersion, 0.001f)
        assertEquals(0f, lightButton.dispersion, 0.001f)
        assertTrue(lightPanel.menuRimShine > 0f && darkPanel.menuRimShine > 0f)
        assertEquals(0f, lightPanel.rim, 0.001f)
        assertTrue(lightButton.rim > 0f && darkButton.hairlineSide > 0f)
        assertTrue(lightSlider.rim > 0f && lightSlider.hairline > 0f)
        assertTrue(darkProgress.tintR >= 0.95f && darkProgress.tintAlpha >= 0.80f)
        assertEquals(60f, lightButton.refractionDp, 0.01f)
        assertEquals(20f, lightButton.bevelDp, 0.01f)
        assertTrue(darkPanel.contrast < 0f && lightButton.contrast > 0f)

        val reversedDarkPanel = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.PANEL, night = true, tone = 1f)
        val reversedLightPanel = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.PANEL, night = false, tone = -1f)
        assertEquals(0f, reversedDarkPanel.contrast, 0.0001f)
        assertEquals(0f, reversedLightPanel.contrast, 0.0001f)
    }

    @Test fun menuRimTurnsFormMonotonicArcStopsFromTopToSide() {
        val turns = LiquidGlassParams.menuRimTurns(width = 800f, height = 700f, radius = 120f)
        assertEquals(8, turns.size)
        assertEquals(0f, turns[0], 0.0001f)
        assertEquals((PI * 0.5).toFloat(), turns[7], 0.0001f)
        for (i in 1 until turns.size) {
            assertTrue("Turn $i must be >= turn ${i - 1}", turns[i] >= turns[i - 1])
        }
    }

    @Test fun tintTracksThemeRoleStyleAndToneRange() {
        val lightNeutral27 = LiquidGlassParams.tintRgba(night = false, tone = 0f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS27)
        val lightNeutral26 = LiquidGlassParams.tintRgba(night = false, tone = 0f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS26)
        val lightDarker27 = LiquidGlassParams.tintRgba(night = false, tone = -1f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS27)
        val darkNeutral27 = LiquidGlassParams.tintRgba(night = true, tone = 0f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS27)
        val darkLighter27 = LiquidGlassParams.tintRgba(night = true, tone = 1f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS27)
        assertEquals(4, lightNeutral27.size)
        assertTrue(lightNeutral27[3] > lightNeutral26[3])
        assertTrue(lightDarker27[0] < lightNeutral27[0])
        assertTrue(darkLighter27[0] > darkNeutral27[0])

        val lightProgress = LiquidGlassParams.tintRgba(night = false, tone = -1f, LiquidGlassSurfaceRole.SLIDER_PROGRESS, LiquidGlassStyle.IOS27)
        val darkProgress = LiquidGlassParams.tintRgba(night = true, tone = 0f, LiquidGlassSurfaceRole.SLIDER_PROGRESS, LiquidGlassStyle.IOS26)
        assertTrue(lightProgress[0] >= 0.95f && lightProgress[3] >= 0.75f)
        assertTrue(darkProgress[0] >= 0.95f && darkProgress[3] >= 0.75f)
    }

    @Test fun disablingBaseTintClearsNonProgressTintWhileKeepingProgressLegible() {
        listOf(
            LiquidGlassSurfaceRole.PANEL,
            LiquidGlassSurfaceRole.BUTTON,
            LiquidGlassSurfaceRole.SLIDER_TRACK,
        ).forEach { role ->
            val clear27 = LiquidGlassParams.ios27Spec(role, night = true, tone = -0.5f, tintEnabled = false)
            assertEquals(0f, clear27.tintAlpha, 0.0001f)
            assertEquals(0f, clear27.contrast, 0.0001f)
            assertEquals(1f, clear27.brightness, 0.0001f)

            val rgba26 = LiquidGlassParams.tintRgba(night = false, tone = 0.5f, role = role, style = LiquidGlassStyle.IOS26, tintEnabled = false)
            assertEquals(0f, rgba26[3], 0.0001f)
            val rgba27 = LiquidGlassParams.tintRgba(night = true, tone = -0.5f, role = role, style = LiquidGlassStyle.IOS27, tintEnabled = false)
            assertEquals(0f, rgba27[3], 0.0001f)
        }
        val progress27 = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.SLIDER_PROGRESS, night = true, tintEnabled = false)
        assertTrue(progress27.tintAlpha >= 0.80f)
        val progress26 = LiquidGlassParams.tintRgba(night = false, tone = 0f, LiquidGlassSurfaceRole.SLIDER_PROGRESS, LiquidGlassStyle.IOS26, tintEnabled = false)
        assertTrue(progress26[3] >= 0.75f)
    }

    @Suppress("unused")
    private class FakeBlurRenderer(var shaderEnabled: Boolean) {
        var clearedBlendParams: ArrayList<Any>? = null

        fun getEnableShader(): Boolean = shaderEnabled
        fun setShaderBlendParams(params: ArrayList<Any>) {
            clearedBlendParams = params
        }
        fun setEnableBlurShader(enabled: Boolean) {
            shaderEnabled = enabled
        }
    }

    @Suppress("unused")
    private class FakePlatformDrawable(val blurDrawable: FakeBlurRenderer)

    @Test fun clearPlatformShaderDisablesStaleColorOsBlendShader() {
        val activeRenderer = FakeBlurRenderer(shaderEnabled = true)
        assertTrue(NativeLiquidGlass.clearPlatformShader(FakePlatformDrawable(activeRenderer)))
        assertEquals(false, activeRenderer.shaderEnabled)
        assertTrue(activeRenderer.clearedBlendParams?.isEmpty() == true)

        val untintedNativeRenderer = FakeBlurRenderer(shaderEnabled = true)
        assertTrue(NativeLiquidGlass.clearPlatformBlendParamsOnly(FakePlatformDrawable(untintedNativeRenderer)))
        assertEquals(true, untintedNativeRenderer.shaderEnabled)
        assertTrue(untintedNativeRenderer.clearedBlendParams?.isEmpty() == true)

        val inactiveRenderer = FakeBlurRenderer(shaderEnabled = false)
        assertEquals(false, NativeLiquidGlass.clearPlatformShader(FakePlatformDrawable(inactiveRenderer)))
        assertEquals(false, NativeLiquidGlass.clearPlatformBlendParamsOnly(FakePlatformDrawable(inactiveRenderer)))
        assertEquals(null, inactiveRenderer.clearedBlendParams)
    }

    @Test fun bothShadersDeclareExpectedAgslUniforms() {
        listOf(
            "uniform shader content;",
            "uniform float2 uSize;",
            "uniform float uRadius;",
            "uniform float uRefractionHeight;",
            "uniform float uRefractionAmount;",
            "uniform float uChromaticAberration;",
            "uniform float4 uTint;",
            "uniform float uHighlight;",
            "uniform float uAmount;",
        ).forEach { declaration ->
            assertTrue("Missing iOS 26 AGSL uniform: $declaration", LiquidGlassIos26Shader.contains(declaration))
        }

        listOf(
            "uniform shader content;",
            "uniform float2 uSize;",
            "uniform float uRadius;",
            "uniform float uDensity;",
            "uniform float uRefractionPx;",
            "uniform float uBevelPx;",
            "uniform float uSaturation;",
            "uniform float uBrightness;",
            "uniform float4 uTint;",
            "uniform float uContrast;",
            "uniform float4 uRim;",
            "uniform float uRimAdded;",
            "uniform float2 uHairline;",
            "uniform float4 uMenuRim;",
            "uniform float4 uShineTurns0;",
            "uniform float4 uShineTurns1;",
            "uniform float4 uShineLit0;",
            "uniform float4 uShineLit1;",
            "uniform float uHighlight;",
            "uniform float uAmount;",
        ).forEach { declaration ->
            assertTrue("Missing iOS 27 AGSL uniform: $declaration", LiquidGlassIos27Shader.contains(declaration))
        }
        assertTrue(LiquidGlassIos27Shader.contains("mix(1.0, uBrightness, uAmount)"))
        assertTrue(LiquidGlassIos27Shader.contains("mix(1.0, uSaturation, uAmount)"))
        assertTrue(LiquidGlassIos27Shader.contains("float outAlpha = clamp(alpha * shape, 0.0, 1.0);"))
        assertTrue(!LiquidGlassIos27Shader.contains("coverageGlass = alpha * (1.0 - cover) + cover;"))
    }

    @Test fun ios26ChromaticAberrationStaysSubtleAcrossRoles() {
        LiquidGlassSurfaceRole.entries.forEach { role ->
            val dispersion = LiquidGlassParams.profile(role, LiquidGlassStyle.IOS26).chromaticAberration
            assertTrue(
                "iOS 26 chromaticAberration for $role was $dispersion (expected 0.05..0.30)",
                dispersion in 0.05f..0.30f,
            )
            assertEquals(0f, LiquidGlassParams.chromaticAberration(role, 0f), 0.0001f)
        }
        assertEquals(0.25f, LiquidGlassParams.chromaticAberration(LiquidGlassSurfaceRole.PANEL, 0.25f), 0.0001f)
        assertEquals(0.25f, LiquidGlassParams.chromaticAberration(LiquidGlassSurfaceRole.BUTTON, 0.25f), 0.0001f)
        assertEquals(0.22f, LiquidGlassParams.chromaticAberration(LiquidGlassSurfaceRole.SLIDER_TRACK, 0.25f), 0.0001f)
        assertEquals(0.12f, LiquidGlassParams.chromaticAberration(LiquidGlassSurfaceRole.SLIDER_PROGRESS, 0.25f), 0.0001f)
        assertEquals(1.0f, LiquidGlassParams.chromaticAberration(LiquidGlassSurfaceRole.PANEL, 1.5f), 0.0001f)
    }

    @Test fun tintOpacityScaleAdjustsAlphaAcrossStylesAndNativeColor() {
        val base26 = LiquidGlassParams.tintRgba(false, 0f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS26, opacityScale = 1f)
        val clear26 = LiquidGlassParams.tintRgba(false, 0f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS26, opacityScale = 0f)
        val double26 = LiquidGlassParams.tintRgba(false, 0f, LiquidGlassSurfaceRole.PANEL, LiquidGlassStyle.IOS26, opacityScale = 2f)
        assertEquals(0f, clear26[3], 0.0001f)
        assertEquals(base26[3] * 2f, double26[3], 0.0001f)

        val base27 = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.PANEL, night = true, opacityScale = 1f)
        val clear27 = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.PANEL, night = true, opacityScale = 0f)
        val half27 = LiquidGlassParams.ios27Spec(LiquidGlassSurfaceRole.PANEL, night = true, opacityScale = 0.5f)
        assertEquals(0f, clear27.tintAlpha, 0.0001f)
        assertEquals(0f, clear27.contrast, 0.0001f)
        assertEquals(base27.tintAlpha * 0.5f, half27.tintAlpha, 0.0001f)

        val nativeHalf = NativePanelTone.adjustColor(0x80FFFFFF.toInt(), 0f, opacityScale = 0.5f)
        assertEquals(64, nativeHalf ushr 24)
        val nativeClear = NativePanelTone.adjustColor(0x80FFFFFF.toInt(), 0f, opacityScale = 0f)
        assertEquals(0, nativeClear ushr 24)
    }

    @Test fun unifiedSystemUiCornerRadiusKeepsVisualCurvatureConsistentAcrossModuleSizes() {
        val density = 3f
        val expected = LiquidGlassParams.UNIFIED_SYSTEM_UI_RADIUS_DP * density
        // 2x1 tile, 2x2 media card, secondary QS dialog, short notification, tall Fluid Cloud card
        assertEquals(expected, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.BUTTON, 480f, 204f, density)!!, 0.01f)
        assertEquals(expected, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.PANEL, 480f, 450f, density)!!, 0.01f)
        assertEquals(expected, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.PANEL, 1080f, 1260f, density)!!, 0.01f)
        assertEquals(expected, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.PANEL, 1140f, 228f, density)!!, 0.01f)
        assertEquals(expected, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.PANEL, 1140f, 480f, density)!!, 0.01f)

        // 1x1 circular icon tile & small round header button stay circular
        assertEquals(102f, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.BUTTON, 204f, 204f, density)!!, 0.01f)
        assertEquals(66f, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.BUTTON, 132f, 132f, density)!!, 0.01f)

        // Short pill button clamps safely to half its short edge
        assertEquals(66f, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.BUTTON, 288f, 132f, density)!!, 0.01f)

        // Sliders defer to native slider corner radius to stay aligned with inner progress fill
        assertEquals(null, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.SLIDER_TRACK, 204f, 450f, density))
        assertEquals(null, LiquidGlassParams.unifiedSystemUiCornerRadius(LiquidGlassSurfaceRole.SLIDER_PROGRESS, 204f, 450f, density))
    }

    @Test fun controlCenterActiveWhiteButtonGetsClearTintWhileInactiveAndPanelsStayTranslucent() {
        // Exact ColorOS 17 QS active composite (#73E6E6E6 over #40CCCCCC -> ~0x96E0E0E0)
        val activeWhite = 0x96E0E0E0.toInt()
        val inactiveGlass = 0x33FFFFFF
        val inactiveDark = 0x7A666666

        val onButton = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = activeWhite,
            scope = LiquidGlassScope.CONTROL_CENTER,
            role = LiquidGlassSurfaceRole.BUTTON,
            opacityScale = 1f,
        )
        val offButton = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = inactiveGlass,
            scope = LiquidGlassScope.CONTROL_CENTER,
            role = LiquidGlassSurfaceRole.BUTTON,
            opacityScale = 1f,
        )
        val offDarkButton = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = inactiveDark,
            scope = LiquidGlassScope.CONTROL_CENTER,
            role = LiquidGlassSurfaceRole.BUTTON,
            opacityScale = 1f,
        )
        val sliderFill = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = activeWhite,
            scope = LiquidGlassScope.CONTROL_CENTER,
            role = LiquidGlassSurfaceRole.SLIDER_TRACK,
            opacityScale = 1f,
        )
        val sliderTrack = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = inactiveDark,
            scope = LiquidGlassScope.CONTROL_CENTER,
            role = LiquidGlassSurfaceRole.SLIDER_TRACK,
            opacityScale = 1f,
        )
        val panelWhite = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = activeWhite,
            scope = LiquidGlassScope.CONTROL_CENTER,
            role = LiquidGlassSurfaceRole.PANEL,
            opacityScale = 1f,
        )
        val notifWhite = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = activeWhite,
            scope = LiquidGlassScope.NOTIFICATION,
            role = LiquidGlassSurfaceRole.PANEL,
            opacityScale = 1f,
        )

        assertTrue("Active Control Center button should turn solid crisp white (was rgb=${onButton[0]}, a=${onButton[3]})", onButton[0] >= 0.97f && onButton[3] >= 0.95f)
        assertTrue("Active Control Center slider fill should turn solid crisp white (was rgb=${sliderFill[0]}, a=${sliderFill[3]})", sliderFill[0] >= 0.97f && sliderFill[3] >= 0.95f)
        assertTrue("Inactive Control Center slider track should stay translucent (was ${sliderTrack[3]})", sliderTrack[3] <= 0.24f)
        assertTrue("Inactive light button should stay translucent (was ${offButton[3]})", offButton[3] <= 0.12f)
        assertTrue("Inactive dark button should stay translucent (was ${offDarkButton[3]})", offDarkButton[3] <= 0.24f)
        assertTrue("Control Center panels should stay lightly tinted (was ${panelWhite[3]})", panelWhite[3] <= 0.24f)
        assertTrue("Notifications should stay lightly tinted (was ${notifWhite[3]})", notifWhite[3] <= 0.24f)

        val lockIdle = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = 0x24FFFFFF,
            scope = LiquidGlassScope.LOCKSCREEN,
            role = LiquidGlassSurfaceRole.BUTTON,
            opacityScale = 1f,
        )
        val lockPressed = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = 0xD9FFFFFF.toInt(),
            scope = LiquidGlassScope.LOCKSCREEN,
            role = LiquidGlassSurfaceRole.BUTTON,
            opacityScale = 1f,
        )
        assertTrue("Idle lockscreen key should stay translucent (was ${lockIdle[3]})", lockIdle[3] <= 0.12f)
        assertTrue("Pressed lockscreen key should brighten cleanly (was rgb=${lockPressed[0]}, a=${lockPressed[3]})", lockPressed[0] >= 0.96f && lockPressed[3] >= 0.72f)
    }
}
