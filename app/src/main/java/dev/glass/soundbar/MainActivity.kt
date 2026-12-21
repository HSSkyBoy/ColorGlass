package dev.glass.soundbar

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.liquidglass.GlassBackdropProvider
import dev.liquidglass.GlassMenuAction
import dev.liquidglass.GlassMenuMaterialScope
import dev.liquidglass.GlassMorphMenu
import dev.liquidglass.GlassTheme
import dev.liquidglass.currentGlassHighlight
import dev.liquidglass.ios27.Ios27ListTypography
import dev.liquidglass.ios27.Ios27PageContent
import dev.liquidglass.ios27.Ios27PageHeader
import dev.liquidglass.ios27.Ios27PageSurface
import dev.liquidglass.ios27.Ios27PageTheme
import dev.liquidglass.ios27.Ios27Tokens
import dev.liquidglass.ios27.LocalIos27ListTypography
import dev.liquidglass.ios27.LocalIos27PageColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.isForceDarkAllowed = false
        setContent {
            SettingsAppearanceHost(this) {
                CompositionLocalProvider(LocalIos27ListTypography provides SettingsListTypography) {
                    ActivationPage(this)
                }
            }
        }
    }
}

// ColorOS Settings: COUI preference titles/categories use sans-serif-medium.
internal val SettingsListTypography = Ios27ListTypography(
    title = Ios27Tokens.Type.Body.copy(fontWeight = FontWeight.Medium),
    sectionWeight = FontWeight.Medium,
)

@Composable
private fun ActivationPage(activity: MainActivity) {
    val context: Context = activity
    val dark = isSystemInDarkTheme()
    var active by remember { mutableStateOf(ActivationStatus.isReady()) }
    var scopeSnapshot by remember { mutableStateOf(ActivationStatus.scopeSnapshot()) }
    var settings by remember { mutableStateOf(PanelSettings.local(context)) }
    var launcherVisible by remember { mutableStateOf(LauncherIcon.isVisible(context)) }
    var logSizeBytes by remember { mutableLongStateOf(PanelSettings.debugLogSizeBytes(context)) }
    var panelAdjustment by rememberSaveable { mutableStateOf(PanelAdjustment.TONE) }
    var panelInspectorVisible by rememberSaveable { mutableStateOf(false) }
    var logInspectorVisible by rememberSaveable { mutableStateOf(false) }
    var restartConfirmVisible by remember { mutableStateOf(false) }
    var resetConfirmVisible by remember { mutableStateOf(false) }
    var clearLogConfirmVisible by remember { mutableStateOf(false) }
    var popupTarget by remember { mutableStateOf<MaterialPopupTarget?>(null) }
    var popupMounted by remember { mutableStateOf(false) }
    var lastPopupTarget by remember { mutableStateOf(MaterialPopupTarget.PANEL) }
    if (popupTarget != null) lastPopupTarget = popupTarget!!
    var panelAnchorRect by remember { mutableStateOf(Rect.Zero) }
    var settingsAnchorRect by remember { mutableStateOf(Rect.Zero) }
    var panelAnchorView by remember { mutableStateOf<View?>(null) }
    var settingsAnchorView by remember { mutableStateOf<View?>(null) }
    var modalOrigin by remember { mutableStateOf(Offset.Zero) }
    var iconColorStream by rememberSaveable { mutableIntStateOf(0) }
    var iconColorVisible by rememberSaveable { mutableStateOf(false) }
    var iconColorRequest by rememberSaveable { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val panelScroll = rememberScrollState()
    val shortcutsScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val selectTab = rememberUpdatedState<(Int) -> Unit> { index ->
        popupTarget = null
        popupMounted = false
        if (index != tab) {
            tab = index
            activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    val onTabSelected = remember { { index: Int -> selectTab.value(index) } }
    val appearance = LocalSettingsAppearance.current
    LaunchedEffect(appearance.native) {
        if (appearance.native != null) popupMounted = false
    }
    fun saveSettings(value: PanelSettings) {
        settings = value
        PanelSettings.save(context, value)
    }

    val saveLogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { destination ->
        if (destination == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val source = PanelSettings.uri.buildUpon().path("debug-log").build()
                    val input = context.contentResolver.openInputStream(source)
                        ?: error("Unable to open diagnostic snapshot")
                    input.use { stream ->
                        val output = context.contentResolver.openOutputStream(destination, "w")
                            ?: error("Unable to open destination")
                        output.use { stream.copyTo(it) }
                    }
                }
            }
            Toast.makeText(
                context,
                context.getString(if (result.isSuccess) R.string.toast_log_saved else R.string.toast_log_save_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val exportConfigLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { destination ->
        if (destination == null) return@rememberLauncherForActivityResult
        val snapshot = settings
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val payload = PanelSettingsJson.encode(snapshot)
                    val output = context.contentResolver.openOutputStream(destination, "w")
                        ?: error("Unable to open destination")
                    output.bufferedWriter().use { it.write(payload) }
                }
            }
            Toast.makeText(
                context,
                context.getString(if (result.isSuccess) R.string.toast_config_exported else R.string.toast_config_export_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val importConfigLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { source ->
        if (source == null) return@rememberLauncherForActivityResult
        scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val input = context.contentResolver.openInputStream(source)
                        ?: error("Unable to open source")
                    val text = input.bufferedReader().use { it.readText() }
                    PanelSettingsJson.decode(text).getOrThrow()
                }
            }
            decoded.onSuccess { imported ->
                saveSettings(imported)
                Toast.makeText(context, context.getString(R.string.toast_config_imported), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(context, context.getString(R.string.toast_config_import_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                active = ActivationStatus.isReady()
                scopeSnapshot = ActivationStatus.scopeSnapshot()
                logSizeBytes = PanelSettings.debugLogSizeBytes(context)
                delay(2_000L)
            }
        }
    }

    SettingsPageTheme(dark) {
        ConfigureSoundbarSystemBars(activity, dark)
        SettingsPageScaffold(
            scrollState = when (tab) {
                0 -> panelScroll
                1 -> shortcutsScroll
                else -> settingsScroll
            },
            dark = dark,
            onRestart = { restartConfirmVisible = true },
            selectedTabIndex = tab,
            onTabSelected = onTabSelected,
            modalContent = { backdrop ->
                SettingsInspector(
                    title = stringResource(panelAdjustment.titleRes),
                    visible = panelInspectorVisible,
                    dark = dark,
                    backdrop = backdrop,
                    onDismiss = { panelInspectorVisible = false },
                ) {
                    androidx.compose.runtime.key(panelAdjustment) {
                        PanelAdjustmentControls(panelAdjustment, settings, ::saveSettings)
                    }
                }
                androidx.compose.runtime.key(iconColorRequest) {
                    val stream = VolumeIconStream.entries[iconColorStream]
                    VolumeIconColorPicker(
                        visible = iconColorVisible,
                        stream = stream,
                        initialColor = stream.color(settings),
                        dark = dark,
                        backdrop = backdrop,
                        onSave = { saveSettings(stream.withColor(settings, it)) },
                        onDismiss = { iconColorVisible = false },
                    )
                }
                HookLogInspector(
                    visible = logInspectorVisible,
                    priority = settings.hookLogLevel,
                    dark = dark,
                    backdrop = backdrop,
                    onDismiss = { logInspectorVisible = false },
                    onLevelSelected = { saveSettings(settings.copy(hookLogLevel = it)) },
                )
                SettingsConfirmDialog(
                    visible = restartConfirmVisible,
                    title = stringResource(R.string.dialog_restart_title),
                    message = stringResource(R.string.dialog_restart_message),
                    confirmText = stringResource(R.string.dialog_restart_confirm),
                    destructive = true,
                    dark = dark,
                    backdrop = backdrop,
                    onDismiss = { restartConfirmVisible = false },
                    onConfirm = {
                        Toast.makeText(context, context.getString(R.string.toast_restart_sent), Toast.LENGTH_SHORT).show()
                        ActivationStatus.requestScopeRestart { ok ->
                            if (!ok) {
                                activity.runOnUiThread {
                                    Toast.makeText(context, context.getString(R.string.toast_restart_failed), Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    },
                )
                SettingsConfirmDialog(
                    visible = resetConfirmVisible,
                    title = stringResource(R.string.dialog_reset_title),
                    message = stringResource(R.string.dialog_reset_message),
                    confirmText = stringResource(R.string.dialog_reset_confirm),
                    destructive = true,
                    dark = dark,
                    backdrop = backdrop,
                    onDismiss = { resetConfirmVisible = false },
                    onConfirm = {
                        saveSettings(PanelSettings())
                        Toast.makeText(context, context.getString(R.string.toast_config_reset), Toast.LENGTH_SHORT).show()
                    },
                )
                SettingsConfirmDialog(
                    visible = clearLogConfirmVisible,
                    title = stringResource(R.string.dialog_clear_log_title),
                    message = stringResource(R.string.dialog_clear_log_message),
                    confirmText = stringResource(R.string.dialog_clear_log_confirm),
                    destructive = true,
                    dark = dark,
                    backdrop = backdrop,
                    onDismiss = { clearLogConfirmVisible = false },
                    onConfirm = {
                        scope.launch {
                            val cleared = withContext(Dispatchers.IO) { PanelSettings.clearDebugLog(context) }
                            logSizeBytes = PanelSettings.debugLogSizeBytes(context)
                            Toast.makeText(
                                context,
                                context.getString(if (cleared) R.string.toast_log_cleared else R.string.toast_log_clear_failed),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                )
                Box(Modifier.fillMaxSize().onGloballyPositioned { modalOrigin = it.positionInWindow() }) {
                    val target = lastPopupTarget
                    val targetMaterial = when (target) {
                        MaterialPopupTarget.PANEL -> settings.materialStyle()
                        MaterialPopupTarget.SETTINGS -> appearance.material
                    }
                    val onSelectMaterial: (MaterialStyle) -> Unit = { style ->
                        when (target) {
                            MaterialPopupTarget.PANEL -> saveSettings(settings.withMaterialStyle(style))
                            MaterialPopupTarget.SETTINGS -> appearance.onMaterialChange(style)
                        }
                    }
                    if (appearance.native != null) {
                        NativeMaterialPopupMenu(
                            expanded = popupTarget != null,
                            anchorView = when (target) {
                                MaterialPopupTarget.PANEL -> panelAnchorView
                                MaterialPopupTarget.SETTINGS -> settingsAnchorView
                            },
                            selected = targetMaterial,
                            onSelect = onSelectMaterial,
                            onDismissRequest = { popupTarget = null },
                        )
                    } else {
                        val anchorWindow = when (target) {
                            MaterialPopupTarget.PANEL -> panelAnchorRect
                            MaterialPopupTarget.SETTINGS -> settingsAnchorRect
                        }
                        val actions = MaterialStyle.entries.map { candidate ->
                            GlassMenuAction(
                                text = candidate.title,
                                selected = candidate == targetMaterial,
                                onClick = {
                                    onSelectMaterial(candidate)
                                    popupTarget = null
                                },
                            )
                        }
                        val colors = LocalIos27PageColors.current
                        GlassBackdropProvider(backdrop) {
                            GlassMenuMaterialScope {
                                GlassMorphMenu(
                                    expanded = popupTarget != null && anchorWindow != Rect.Zero,
                                    anchor = anchorWindow.translate(-modalOrigin),
                                    actions = actions,
                                    dark = dark,
                                    onDismiss = { popupTarget = null },
                                    onReturnComplete = { if (popupTarget == null) popupMounted = false },
                                    highlightStyle = currentGlassHighlight(),
                                    sourceSurface = { MaterialPopupValue(targetMaterial, colors.secondaryLabel) },
                                    sourceContent = { MaterialPopupValue(targetMaterial, colors.secondaryLabel) },
                                )
                            }
                        }
                    }
                }
            },
        ) { topPadding ->
            SettingsTabPageTransition(tab, Modifier.fillMaxSize()) { page ->
                Ios27PageContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(
                            when (page) {
                                0 -> panelScroll
                                1 -> shortcutsScroll
                                else -> settingsScroll
                            },
                        )
                        .padding(top = topPadding, bottom = 108.dp),
                ) {
                    Ios27PageHeader(stringResource(SettingsTab.entries[page].titleRes), compact = false)
                    when (page) {
                        0 -> PanelTabContent(
                            settings = settings,
                            lifecycle = activity.lifecycle,
                            hideMaterialValue = appearance.native == null && popupMounted && lastPopupTarget == MaterialPopupTarget.PANEL,
                            onChange = ::saveSettings,
                            onMaterialAnchorRect = { panelAnchorRect = it },
                            onMaterialAnchorView = { panelAnchorView = it },
                            onMaterialAnchorViewRelease = { if (panelAnchorView === it) panelAnchorView = null },
                            onOpenMaterialMenu = {
                                if (appearance.native == null && panelAnchorRect != Rect.Zero) popupMounted = true
                                popupTarget = MaterialPopupTarget.PANEL
                            },
                            onOpenAdjustment = { adjustment ->
                                panelAdjustment = adjustment
                                panelInspectorVisible = true
                            },
                            onOpenIconColor = { stream ->
                                iconColorStream = stream.ordinal
                                iconColorRequest++
                                iconColorVisible = true
                            },
                        )
                        1 -> ShortcutsTabContent(
                            settings = settings,
                            onChange = ::saveSettings,
                        )
                        else -> SettingsTabContent(
                            settings = settings,
                            active = active,
                            scopeSnapshot = scopeSnapshot,
                            launcherVisible = launcherVisible,
                            logSizeBytes = logSizeBytes,
                            settingsMaterial = appearance.material,
                            hideMaterialValue = appearance.native == null && popupMounted && lastPopupTarget == MaterialPopupTarget.SETTINGS,
                            onChange = ::saveSettings,
                            onRequestScope = {
                                ActivationStatus.requestGameScope(context) { error ->
                                    activity.runOnUiThread {
                                        active = ActivationStatus.isReady()
                                        scopeSnapshot = ActivationStatus.scopeSnapshot()
                                        if (error != null) Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            onLauncherVisibleChange = { visible ->
                                LauncherIcon.setVisible(context, visible)
                                launcherVisible = LauncherIcon.isVisible(context)
                            },
                            onSettingsAnchorRect = { settingsAnchorRect = it },
                            onSettingsAnchorView = { settingsAnchorView = it },
                            onSettingsAnchorViewRelease = { if (settingsAnchorView === it) settingsAnchorView = null },
                            onOpenSettingsMaterialMenu = {
                                if (appearance.native == null && settingsAnchorRect != Rect.Zero) popupMounted = true
                                popupTarget = MaterialPopupTarget.SETTINGS
                            },
                            onExportConfig = { exportConfigLauncher.launch("soundbar-config.json") },
                            onImportConfig = { importConfigLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                            onRequestResetAll = { resetConfirmVisible = true },
                            onOpenLogLevel = { logInspectorVisible = true },
                            onExportLog = { saveLogLauncher.launch("soundbar-debug.log") },
                            onRequestClearLog = { clearLogConfirmVisible = true },
                            onOpenSponsor = { activity.startActivity(SponsorActivity.createIntent(activity)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsPageTheme(dark: Boolean, content: @Composable () -> Unit) {
    Ios27PageTheme(darkTheme = dark, surface = Ios27PageSurface.Grouped) {
        val colors = LocalIos27PageColors.current
        val standard = LocalSettingsAppearance.current.material.toGlassStandard()
        GlassTheme(
            standard = standard,
            darkTheme = dark,
            accentColor = colors.accent,
            backgroundColor = colors.page,
            content = content,
        )
    }
}

@Composable
internal fun ConfigureSoundbarSystemBars(activity: ComponentActivity, dark: Boolean) {
    val colors = LocalIos27PageColors.current
    DisposableEffect(activity, dark) {
        val barStyle = if (dark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        activity.enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        activity.window.isNavigationBarContrastEnforced = false
        onDispose {}
    }
    DisposableEffect(activity, colors.page) {
        activity.window.setBackgroundDrawable(ColorDrawable(colors.page.toArgb()))
        onDispose {}
    }
}
