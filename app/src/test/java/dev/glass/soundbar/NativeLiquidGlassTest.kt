package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class NativeLiquidGlassTest {
    @Test fun earlyTintRangeKeepsTwentyPercentOrExplicitBlur() {
        val defaults = GlassOpticalParams.DEFAULT
        for (params in listOf(defaults, defaults.copy(customBlur = true, blurScale = 1.75f))) {
            val expectedScale = if (params.customBlur) 1.75f else 0.2f
            val expectedDp = LiquidGlassParams.previewBlurDp(expectedScale)
            for (level in listOf(0f, 0.2f, 0.5f, 0.7f)) {
                val state = InAppGlassOpticalState(params = params, tintLevel = level)
                assertEquals(expectedDp, state.buttonStyle().blurRadius.value, 0.0001f)
                assertEquals(expectedScale, state.menuOpticalParams(dark = true).blurScale, 0.0001f)
                val tier = LiquidGlassParams.ios27TintProfile(level, night = true, LiquidGlassSurfaceRole.BUTTON)
                assertEquals(tier.veilAlpha, state.surfaceColor(dark = true).alpha, 0.003f)
            }
        }
    }

    @Test fun eitherManualControlLocksOuterSliderUntilBothAreReset() {
        val blur = GlassOpticalParams(customBlur = true, blurScale = 0f)
        assertTrue(blur.overridesOuterTintSlider)
        assertEquals(0f, blur.previewBlurDp, 0.0001f)
        val both = blur.copy(customTint = true, tintAlphaScale = 0.62f)
        assertTrue(both.overridesOuterTintSlider)
        assertTrue(both.resetBlur().overridesOuterTintSlider)
        assertEquals(0.62f, both.resolvedTintAlpha(0.2f), 0.0001f)
        assertEquals(blur, both.linkedTint())
        assertTrue(both.linkedTint().overridesOuterTintSlider)
        assertTrue(!both.linkedTint().resetBlur().overridesOuterTintSlider)
        assertTrue(!both.resetBlur().linkedTint().overridesOuterTintSlider)
        assertEquals(GlassOpticalParams.DEFAULT, blur.resetBlur())
    }

    @Test fun manualAlphaOverridesInactiveGlassWithoutDimmingActiveControls() {
        for (style in LiquidGlassStyle.entries) {
            for (alpha in listOf(0f, 0.62f, 0.95f)) {
                val params = GlassOpticalParams(customTint = true, tintAlphaScale = alpha)
                for (scale in listOf(0f, 1f, 2f)) {
                    fun tint(argb: Int, enabled: Boolean) = NativeLiquidGlass.systemUiGlassTint(
                        argb, LiquidGlassScope.CONTROL_CENTER, LiquidGlassSurfaceRole.BUTTON,
                        scale, enabled, true, style, params,
                    )[3]
                    assertEquals(alpha, tint(0, true), 0.0001f)
                    assertEquals(alpha, tint(0x66444444, true), 0.0001f)
                    assertEquals(0f, tint(0, false), 0.0001f)
                    assertEquals(0.96f, tint(0xFFFFFFFF.toInt(), true), 0.001f)
                }
            }
        }
    }

    @Test fun tintChangesLeaveBothButtonLensAxesAndMenuGeometryFixed() {
        for (params in listOf(GlassOpticalParams.DEFAULT, GlassOpticalParams(bevelScale = 0.7f, refractionScale = 0.4f))) {
            val clear = InAppGlassOpticalState(params = params, tintLevel = 0f)
            for (step in 0..100) {
                val state = clear.copy(tintLevel = step / 100f)
                val button = state.buttonStyle()
                val group = state.previewGroupStyle()
                assertEquals(clear.buttonStyle().copy(blurRadius = button.blurRadius), button)
                assertEquals(clear.previewGroupStyle().copy(blurRadius = group.blurRadius), group)
                for (night in listOf(true, false)) {
                    val menu = state.menuOpticalParams(night)
                    assertEquals(params.refractionScale, menu.refractionScale, 0.0001f)
                    assertEquals(params.bevelScale, menu.bevelScale, 0.0001f)
                }
            }
        }
    }

    @Test fun previewGroupUsesSeparateRefractionAndBevelControls() {
        val state = InAppGlassOpticalState()
        val base = state.previewGroupStyle()
        val bevel = state.copy(params = state.params.copy(bevelScale = 0.8f)).previewGroupStyle()
        val refraction = state.copy(params = state.params.copy(refractionScale = 0.5f)).previewGroupStyle()
        assertEquals(19.2f, base.lensRadiusX.value, 0.001f)
        assertEquals(12f, base.lensRadiusY.value, 0.001f)
        assertEquals(base.lensRadiusX, bevel.lensRadiusX)
        assertEquals(6f, bevel.lensRadiusY.value, 0.001f)
        assertEquals(base.lensRadiusY, refraction.lensRadiusY)
        assertEquals(9.6f, refraction.lensRadiusX.value, 0.001f)
    }

    @Test fun lightButtonMatchesReferenceContrastLossWithoutChangingCustomOpacity() {
        fun surface(level: Float) = InAppGlassOpticalState(tintLevel = level).surfaceColor(false)
        val clear = surface(0f)
        val balanced = surface(0.5f)
        val transmissionRatio = (1f - balanced.alpha) / (1f - clear.alpha)
        assertEquals(15f / 60f, transmissionRatio, 0.015f)
        for (color in listOf(clear, balanced)) {
            val blank = 211f * (1f - color.alpha) + color.green * 255f * color.alpha
            assertEquals(227f, blank, 2f)
        }
        for (level in listOf(0f, 0.5f, 1f)) {
            val lockscreenButton = NativeLiquidGlass.systemUiGlassTint(
                0, LiquidGlassScope.LOCKSCREEN, LiquidGlassSurfaceRole.BUTTON, level * 2f,
                whiteVeilEnabled = true, night = false, style = LiquidGlassStyle.IOS27,
            )
            assertEquals(surface(level).alpha, lockscreenButton[3], 0.003f)
            val notifPanel = NativeLiquidGlass.systemUiGlassTint(
                0, LiquidGlassScope.NOTIFICATION, LiquidGlassSurfaceRole.PANEL, level * 2f,
                whiteVeilEnabled = true, night = false, style = LiquidGlassStyle.IOS27,
            )
            val ccButton = NativeLiquidGlass.systemUiGlassTint(
                0, LiquidGlassScope.CONTROL_CENTER, LiquidGlassSurfaceRole.BUTTON, level * 2f,
                whiteVeilEnabled = true, night = false, style = LiquidGlassStyle.IOS27,
            )
            val ccSlider = NativeLiquidGlass.systemUiGlassTint(
                0, LiquidGlassScope.CONTROL_CENTER, LiquidGlassSurfaceRole.SLIDER_TRACK, level * 2f,
                whiteVeilEnabled = true, night = false, style = LiquidGlassStyle.IOS27,
            )
            val notifButton = NativeLiquidGlass.systemUiGlassTint(
                0, LiquidGlassScope.NOTIFICATION, LiquidGlassSurfaceRole.BUTTON, level * 2f,
                whiteVeilEnabled = true, night = false, style = LiquidGlassStyle.IOS27,
            )
            assertEquals(notifPanel[3], ccButton[3], 0.001f)
            assertEquals(notifPanel[3], ccSlider[3], 0.001f)
            assertEquals(notifPanel[3], notifButton[3], 0.001f)
            val manual = GlassOpticalParams(customTint = true, tintAlphaScale = 0.62f)
            assertEquals(0.62f, InAppGlassOpticalState(params = manual, tintLevel = level).surfaceColor(false).alpha, 0.003f)
        }
    }

    @Test fun lightButtonMatchesBlackAndPaperThroughoutDrag() {
        var previous = 0f
        for (step in 0..100) {
            val state = InAppGlassOpticalState(tintLevel = step / 100f)
            val black = state.surfaceColor(false, backdropLuma = 0f)
            val center = black.green * black.alpha * 255f
            val expected = if (step <= 50) 94f + 28f * step / 50f else 122f + 42f * (step - 50) / 50f
            assertEquals(expected, center, 1f)
            assertTrue(center >= previous)
            previous = center
            val paper = state.surfaceColor(false, backdropLuma = 211f / 255f)
            assertEquals(227f, 211f * (1f - paper.alpha) + paper.green * paper.alpha * 255f, 1f)
            val mixed = state.surfaceColor(false, backdropLuma = 0.325f)
            assertEquals((black.alpha + paper.alpha) / 2f, mixed.alpha, 0.004f)
        }
    }

    @Test fun fieldAdaptationIsLimitedToAutomaticLightButtons() {
        val state = InAppGlassOpticalState(tintLevel = 0.5f)
        for (other in listOf(
            state.copy(params = GlassOpticalParams(customTint = true, tintAlphaScale = 0.62f)),
            state.copy(whiteVeil = false),
            state.copy(style = LiquidGlassStyle.IOS26),
        )) {
            assertEquals(other.surfaceColor(false, 1f), other.surfaceColor(false, 0f))
        }
        assertEquals(state.surfaceColor(true, 1f), state.surfaceColor(true, 0f))
        for (role in LiquidGlassSurfaceRole.entries) {
            val tier = LiquidGlassParams.ios27TintProfile(0.5f, night = false, role)
            assertEquals(role == LiquidGlassSurfaceRole.BUTTON, tier.blackVeilAlpha != null)
        }
    }

    @Test fun lastSegmentIncreasesBlurBeforeTheLensWithoutExtraTint() {
        val base = LiquidGlassParams.previewBlurDp(0.2f)
        var previous = base
        for (step in 0..100) {
            val level = step / 100f
            val state = InAppGlassOpticalState(tintLevel = level)
            val radius = state.previewGroupStyle().blurRadius.value
            assertEquals(radius, state.buttonStyle().blurRadius.value, 0.0001f)
            assertTrue(radius >= previous)
            val effective = PanelSettings().withOuterTintLevel(level).effectiveOpticalParams(LiquidGlassStyle.IOS27)
            if (step <= 70) assertEquals(0.2f, effective.blurScale, 0.0001f)
            if (step == 81) assertEquals(0.6f, effective.blurScale, 0.001f)
            if (step >= 92) assertEquals(1f, effective.blurScale, 0.001f)
            assertEquals(effective.previewBlurDp, radius, 0.0001f)
            val extra = effective.extraButtonBlurDp()
            assertEquals(radius * radius, base * base + extra * extra, 0.001f)
            for (dark in listOf(false, true)) {
                assertEquals(state.surfaceColor(dark).alpha, state.tabBarSurfaceColor(dark).alpha, 0f)
            }
            previous = radius
        }
    }

    @Test fun manualBlurSkipsAutomaticBlurBoost() {
        for (params in listOf(
            GlassOpticalParams(blurScale = 0f, customBlur = true),
            GlassOpticalParams(blurScale = 1.75f, customBlur = true),
        )) {
            val state = InAppGlassOpticalState(tintLevel = 1f, params = params)
            assertEquals(params.previewBlurDp, state.previewGroupStyle().blurRadius.value, 0.0001f)
            assertEquals(0f, params.extraButtonBlurDp(), 0f)
        }
        val old = InAppGlassOpticalState(style = LiquidGlassStyle.IOS26, tintLevel = 1f)
        assertEquals(4.5f, old.buttonStyle().blurRadius.value, 0.0001f)
    }

    @Test fun tabBarUsesNeutralThemeTintAndHonorsOverrides() {
        for (level in listOf(0f, 0.5f, 0.8f, 1f)) {
            val state = InAppGlassOpticalState(tintLevel = level)
            val light = state.tabBarSurfaceColor(false)
            assertEquals(1f, light.red, 0f)
            assertEquals(1f, light.green, 0f)
            assertEquals(1f, light.blue, 0f)
            val dark = state.tabBarSurfaceColor(true)
            assertEquals(state.surfaceColor(true), dark)
            for (night in listOf(false, true)) {
                assertEquals(0f, state.copy(whiteVeil = false).tabBarSurfaceColor(night).alpha, 0f)
                val manual = state.copy(params = GlassOpticalParams(customTint = true, tintAlphaScale = 0.62f))
                assertEquals(0.62f, manual.tabBarSurfaceColor(night).alpha, 0.003f)
                val old = state.copy(style = LiquidGlassStyle.IOS26)
                assertEquals(old.surfaceColor(night), old.tabBarSurfaceColor(night))
            }
        }
    }

    @Test fun ios27ThreeStopProfileScalesOverlayMonotonically() {
        val clearLight = LiquidGlassParams.ios27TintProfile(0f, night = false, LiquidGlassSurfaceRole.BUTTON)
        val midLight = LiquidGlassParams.ios27TintProfile(0.5f, night = false, LiquidGlassSurfaceRole.BUTTON)
        val tintedLight = LiquidGlassParams.ios27TintProfile(1f, night = false, LiquidGlassSurfaceRole.BUTTON)

        assertTrue(clearLight.veilAlpha < midLight.veilAlpha && midLight.veilAlpha < tintedLight.veilAlpha)
        assertTrue(clearLight.veilR > midLight.veilR && midLight.veilR > tintedLight.veilR)

        assertEquals(0f, LiquidGlassParams.snapIos27TintLevel(0.1f), 0.001f)
        assertEquals(0.5f, LiquidGlassParams.snapIos27TintLevel(0.45f), 0.001f)
        assertEquals(1f, LiquidGlassParams.snapIos27TintLevel(0.9f), 0.001f)

        // During drag, center snaps within ±0.035 while ends remain continuous;
        // on release, values past the left/right dots snap all the way to 0.0 / 1.0.
        assertEquals(0.05f, LiquidGlassParams.magneticDragIos27TintLevel(0.05f), 0.001f)
        assertEquals(0.5f, LiquidGlassParams.magneticDragIos27TintLevel(0.48f), 0.001f)
        assertEquals(0.95f, LiquidGlassParams.magneticDragIos27TintLevel(0.95f), 0.001f)

        assertEquals(0f, LiquidGlassParams.releaseSnapIos27TintLevel(0.07f), 0.001f)
        assertEquals(0.5f, LiquidGlassParams.releaseSnapIos27TintLevel(0.48f), 0.001f)
        assertEquals(1f, LiquidGlassParams.releaseSnapIos27TintLevel(0.94f), 0.001f)
        assertEquals(0.25f, LiquidGlassParams.releaseSnapIos27TintLevel(0.25f), 0.001f)
        assertEquals(0.73f, LiquidGlassParams.releaseSnapIos27TintLevel(0.73f), 0.001f)

        // iOS 26 keeps 0% veil at opacityScale == 0 while iOS 27 uses its Clear tier baseline.
        val ios26Clear = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = 0,
            scope = LiquidGlassScope.NOTIFICATION,
            role = LiquidGlassSurfaceRole.PANEL,
            opacityScale = 0f,
            whiteVeilEnabled = true,
            night = false,
            style = LiquidGlassStyle.IOS26,
        )
        val ios27Clear = NativeLiquidGlass.systemUiGlassTint(
            sampledTintArgb = 0,
            scope = LiquidGlassScope.NOTIFICATION,
            role = LiquidGlassSurfaceRole.PANEL,
            opacityScale = 0f,
            whiteVeilEnabled = true,
            night = false,
            style = LiquidGlassStyle.IOS27,
        )
        assertEquals(0f, ios26Clear[3], 0.001f)
        assertTrue(ios27Clear[3] > 0.10f)
    }

    @Test fun unifiedRadiusIsAbsoluteAndRespectsNativeShapes() {
        val params = LiquidGlassParams
        for (dp in listOf(1, 18, 28, 48)) {
            val px = dp * 3.5f
            assertEquals(px, params.launcherCornerRadius(480f, 480f, 3.5f, radiusDp = dp), 0.001f)
            assertEquals(minOf(96f, px), params.launcherCornerRadius(480f, 192f, 3.5f, radiusDp = dp), 0.001f)
            assertEquals(minOf(98f, px), params.launcherCornerRadius(196f, 196f, 3.5f, 42f, dp), 0.001f)
            fun radius(role: LiquidGlassSurfaceRole, w: Float, h: Float) =
                params.unifiedSystemUiCornerRadius(role, w, h, 3.5f, dp)
            assertEquals(px, radius(LiquidGlassSurfaceRole.PANEL, 1158f, 505f))
            assertEquals(minOf(px, 104f), radius(LiquidGlassSurfaceRole.BUTTON, 480f, 208f))
            assertEquals(98f, radius(LiquidGlassSurfaceRole.BUTTON, 196f, 196f))
            assertEquals(null, radius(LiquidGlassSurfaceRole.SLIDER_TRACK, 196f, 480f))
            assertEquals(null, radius(LiquidGlassSurfaceRole.SLIDER_PROGRESS, 196f, 480f))
        }
    }

    @Test fun smallFolderKeepsLauncherRadiusAndOtherFoldersShareThePanelMaterial() {
        val density = 3.5f
        assertEquals(LiquidGlassSurfaceRole.BUTTON, LiquidGlassParams.launcherRole(2, 56f))
        for (nativeRadius in listOf(42f, 90f, 120f)) {
            val radius = LiquidGlassParams.launcherCornerRadius(196f, 196f, density, nativeRadius)
            assertEquals(minOf(nativeRadius, 98f), radius, 0.001f)
        }
        val large = LiquidGlassParams.launcherRole(1, 138f)
        assertEquals(LiquidGlassSurfaceRole.PANEL, large)
        for (type in listOf(15, 16)) {
            val strip = LiquidGlassParams.launcherRole(type, 55f)
            assertEquals(large, strip)
            for (night in listOf(true, false)) {
                fun veil(role: LiquidGlassSurfaceRole) = NativeLiquidGlass.systemUiGlassTint(
                    0, LiquidGlassScope.LAUNCHER, role, 2f, whiteVeilEnabled = true, night = night,
                )
                assertTrue(veil(large).contentEquals(veil(strip)))
                assertEquals(LiquidGlassParams.ios27Spec(large, night), LiquidGlassParams.ios27Spec(strip, night))
            }
        }
        assertEquals(LiquidGlassSurfaceRole.BUTTON, LiquidGlassParams.launcherRole(null, 45f))
    }

    @Test fun launcherUsesOneCircularRadiusForFoldersAndClampsSearchCaps() {
        val density = 3.5f
        for ((w, h) in listOf(530f to 528f, 480f to 192f, 192f to 480f, 1080f to 640f)) {
            assertEquals(81.725f, LiquidGlassParams.launcherCornerRadius(w, h, density), 0.01f)
        }
        assertEquals(46.7f, LiquidGlassParams.launcherCornerRadius(530f, 528f, 2f), 0.01f)
        assertEquals(78f, LiquidGlassParams.launcherCornerRadius(1118f, 156f, density), 0.01f)
    }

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

    @Test fun scopedGlassConfigOverridesPerFeatureAndRoundTripsJson() {
        val base = PanelSettings(
            shadeOverlayOpacity = 0.5f,
            ios26Preset = GlassOpticalPreset.DEFAULT.key,
            ios27Preset = GlassOpticalPreset.DEFAULT.key,
        )
        assertEquals(false, base.hasFeatureOverride(LiquidGlassFeature.NOTIFICATION))
        assertEquals(base, base.forFeature(LiquidGlassFeature.NOTIFICATION))

        val customParams = GlassOpticalParams(blurScale = 0.4f, customBlur = true, tintAlphaScale = 0.75f, customTint = true).encode()
        val notifEdit = base.forFeature(LiquidGlassFeature.NOTIFICATION).copy(
            shadeOverlayOpacity = 0.8f,
            ios27Preset = GlassOpticalPreset.CUSTOM.key,
            ios27CustomParams = customParams,
        )
        val launcherEdit = base.forFeature(LiquidGlassFeature.LAUNCHER).copy(
            shadeOverlayOpacity = 0.2f,
            ios26Preset = GlassOpticalPreset.CUSTOM.key,
            ios26CustomParams = customParams,
            ios27SavedPresets = SavedGlassPreset.encodeList(listOf(SavedGlassPreset("id1", "PresetA", GlassOpticalParams.DEFAULT))),
        )
        val combined = base
            .withFeatureConfig(LiquidGlassFeature.NOTIFICATION, notifEdit)
            .withFeatureConfig(LiquidGlassFeature.LAUNCHER, launcherEdit)

        assertTrue(combined.hasFeatureOverride(LiquidGlassFeature.NOTIFICATION))
        assertTrue(combined.hasFeatureOverride(LiquidGlassFeature.LAUNCHER))
        assertEquals(false, combined.hasFeatureOverride(LiquidGlassFeature.CONTROL_CENTER))
        assertEquals(0.5f, combined.shadeOverlayOpacity, 0.001f)
        assertEquals(0.8f, combined.forFeature(LiquidGlassFeature.NOTIFICATION).shadeOverlayOpacity, 0.001f)
        assertEquals(customParams, combined.forFeature(LiquidGlassFeature.NOTIFICATION).ios27CustomParams)
        assertEquals(0.2f, combined.forFeature(LiquidGlassFeature.LAUNCHER).shadeOverlayOpacity, 0.001f)
        assertEquals(customParams, combined.forFeature(LiquidGlassFeature.LAUNCHER).ios26CustomParams)
        assertEquals(0.5f, combined.forFeature(LiquidGlassFeature.CONTROL_CENTER).shadeOverlayOpacity, 0.001f)
        assertTrue(combined.ios27SavedPresets.contains("PresetA"))

        val json = PanelSettingsJson.encode(combined)
        val decoded = PanelSettingsJson.decode(json).getOrThrow()
        assertEquals(combined.scopedGlassConfigs, decoded.scopedGlassConfigs)
        assertEquals(0.8f, decoded.forFeature(LiquidGlassFeature.NOTIFICATION).shadeOverlayOpacity, 0.001f)
        assertEquals(0.2f, decoded.forFeature(LiquidGlassFeature.LAUNCHER).shadeOverlayOpacity, 0.001f)

        val reset = decoded.withoutFeatureConfig(LiquidGlassFeature.NOTIFICATION)
        assertEquals(false, reset.hasFeatureOverride(LiquidGlassFeature.NOTIFICATION))
        assertEquals(0.5f, reset.forFeature(LiquidGlassFeature.NOTIFICATION).shadeOverlayOpacity, 0.001f)
        assertTrue(reset.hasFeatureOverride(LiquidGlassFeature.LAUNCHER))
    }
}
