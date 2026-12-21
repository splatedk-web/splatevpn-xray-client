package com.danieldk.splatevpn

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.danieldk.splatevpn.ui.theme.UiMotionDurationScale
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import android.widget.Toast
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.ui.components.IGARECK_MANAGE_MODULE
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.IgareckSetupDialog
import com.danieldk.splatevpn.ui.screens.MainScreen
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import com.danieldk.splatevpn.vpn.SplateVpnService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job

import android.os.Build
import android.content.pm.PackageManager
import android.Manifest
import android.util.Log

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var entryConnectionAttempted: Boolean
        get() = viewModel.entryConnectionAttempted
        set(value) { viewModel.entryConnectionAttempted = value }
    private var vpnPermissionPending = false
    private var entryConnectionJob: Job? = null
    private data class PendingGlassDialog(
        val title: String,
        val message: String,
        val confirmLabel: String,
        val onConfirm: () -> Unit
    )
    private var showIgareckSetup by mutableStateOf(false)
    private var manageIgareckModule by mutableStateOf(false)
    private var pendingGlassDialog by mutableStateOf<PendingGlassDialog?>(null)

    private val viewModel: MainViewModel by viewModels()

    private val vpnPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vpnPermissionPending = false
        entryConnectionAttempted = true
        Log.d("MainActivity", "vpnPermissionLauncher result: ${result.resultCode}")
        if (result.resultCode == Activity.RESULT_OK) startVpnServiceInternal()
    }

    private val qrShortcutLauncher = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        val raw = result.contents?.trim()
        if (!raw.isNullOrEmpty()) {
            val parsedUri = runCatching { android.net.Uri.parse(raw) }.getOrNull()
            handleExternalPayload(raw, parsedUri?.scheme, parsedUri?.host)
        } else if (result.originalIntent?.getBooleanExtra(
                com.google.zxing.client.android.Intents.Scan.MISSING_CAMERA_PERMISSION,
                false
            ) == true
        ) {
            Toast.makeText(this, getString(R.string.qr_camera_permission), Toast.LENGTH_LONG).show()
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        com.danieldk.splatevpn.data.AppDisguiseManager.applyTaskDescription(this, viewModel.appLanguage.value)
        val frames = com.danieldk.splatevpn.data.AppPerformance.observe(window)
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                window.removeOnFrameMetricsAvailableListener(frames)
            }
        })
        enableEdgeToEdge()

        showIgareckSetup = savedInstanceState?.getBoolean("show_anti_dpi_setup") == true && IgareckRuntime.isSupported
        manageIgareckModule = savedInstanceState?.getBoolean(IGARECK_MANAGE_MODULE) == true
        handleIntentExtras(intent)

        // Subscribe to server/settings change reconnect events with lifecycle safety
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.reconnectEvent.collect {
                    Log.d("MainActivity", "Reconnect event received (serviceActive=${SplateVpnService.isServiceActive})")
                    reloadVpnServiceInternal()
                }
            }
        }

        fun systemAnimationScale() = runCatching {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        val motionScale = UiMotionDurationScale(viewModel.performanceSettings.value.animationsEnabled, systemAnimationScale())
        val scaleObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { motionScale.setSystemScale(systemAnimationScale()) }
        }
        val observingScale = runCatching {
            contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, scaleObserver)
        }.isSuccess
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (observingScale) contentResolver.unregisterContentObserver(scaleObserver)
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.performanceSettings.collect { motionScale.setAnimationsEnabled(it.animationsEnabled) }
            }
        }
        val uiRecomposer = window.decorView.createLifecycleAwareWindowRecomposer(motionScale, lifecycle)
        setContent(parent = uiRecomposer) {
            val needsOnboarding by viewModel.needsOnboarding.collectAsState()
            val themeSetting by viewModel.appTheme.collectAsState()
            val languageSetting by viewModel.appLanguage.collectAsState()
            val performance by viewModel.performanceSettings.collectAsState()
            val customization by viewModel.uiCustomization.collectAsState()
            val securityPrefs by viewModel.securityPreferences.collectAsState()
            val lockSession by viewModel.appLockSession.collectAsState()
            val disguiseVersion by com.danieldk.splatevpn.data.AppDisguiseManager.disguiseVersion.collectAsState()
            LaunchedEffect(languageSetting, disguiseVersion) {
                com.danieldk.splatevpn.data.AppDisguiseManager.applyTaskDescription(this@MainActivity, languageSetting)
            }
            LaunchedEffect(securityPrefs.hideFromRecents) {
                if (securityPrefs.hideFromRecents) {
                    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            LaunchedEffect(securityPrefs.stealthCalculatorLock, securityPrefs.biometricAppLock) {
                viewModel.syncLockSessionWithPreferences(securityPrefs)
            }
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) {
                        viewModel.onAppStopped(isChangingConfigurations = isChangingConfigurations)
                    } else if (event == Lifecycle.Event.ON_START) {
                        viewModel.onAppStarted()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            val television = remember { com.danieldk.splatevpn.ui.screens.isTelevisionDevice(this@MainActivity) }
            CompositionLocalProvider(
                com.danieldk.splatevpn.ui.components.LocalTvControls provides television,
                com.danieldk.splatevpn.ui.components.LocalWindowSecure provides securityPrefs.hideFromRecents
            ) {
                SplateVPNTheme(
                    themeSetting = themeSetting,
                    languageSetting = languageSetting,
                    performanceSettings = performance,
                    customization = customization
                ) {
                    if (lockSession.decoyMode) {
                        com.danieldk.splatevpn.ui.components.StealthDecoyScreen()
                    } else if (securityPrefs.stealthCalculatorLock && !lockSession.calculatorUnlocked) {
                        com.danieldk.splatevpn.ui.components.StealthCalculatorGate(
                            secretCode = securityPrefs.stealthCalculatorCode,
                            duressCode = securityPrefs.duressCalculatorCode,
                            onUnlock = {
                                viewModel.onCalculatorUnlocked()
                                if (!viewModel.isAppLocked() && viewModel.autoConnectOnOpen.value && !viewModel.needsOnboarding.value) {
                                    requestVpnConnection()
                                }
                            },
                            onDuress = {
                                viewModel.triggerPanicAction()
                                viewModel.onDuressActivated()
                            }
                        )
                    } else if (securityPrefs.biometricAppLock && !lockSession.biometricUnlocked) {
                        com.danieldk.splatevpn.ui.components.BiometricAppLockGate(
                            onUnlocked = {
                                viewModel.onBiometricUnlocked()
                                if (!viewModel.isAppLocked() && viewModel.autoConnectOnOpen.value && !viewModel.needsOnboarding.value) {
                                    requestVpnConnection()
                                }
                            }
                        )
                    } else {
                        if (needsOnboarding) com.danieldk.splatevpn.ui.screens.OnboardingScreen(viewModel, themeSetting, ::requestVpnConnection) else MainScreen(
                            viewModel = viewModel,
                            onToggleConnect = {
                                val state = viewModel.vpnState.value
                                val shouldStart = state == com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED ||
                                    state == com.danieldk.splatevpn.vpn.VpnState.FAILED
                                Log.d("MainActivity", "onToggleConnect clicked, state=$state")
                                if (shouldStart) {
                                    requestVpnConnection()
                                } else {
                                    stopVpnServiceInternal()
                                }
                            }
                        )
                        if (showIgareckSetup) {
                            val chain by viewModel.chainProxyConfig.collectAsState()
                            val enabled = chain.mode == ChainProxyMode.IGARECK
                            IgareckSetupDialog(
                                enableOnConfirm = !manageIgareckModule && !enabled,
                                allowDisconnect = manageIgareckModule && !enabled,
                                onEnable = viewModel::enableIgareck,
                                onDismiss = { showIgareckSetup = false }
                            )
                        }
                        pendingGlassDialog?.let { dlg ->
                            com.danieldk.splatevpn.ui.components.SplateAlertDialog(
                                onDismissRequest = { pendingGlassDialog = null },
                                title = { androidx.compose.material3.Text(dlg.title) },
                                text = { androidx.compose.material3.Text(dlg.message) },
                                confirmButton = {
                                    com.danieldk.splatevpn.ui.components.SplateButton(
                                        onClick = {
                                            val action = dlg.onConfirm
                                            pendingGlassDialog = null
                                            action()
                                        }
                                    ) {
                                        androidx.compose.material3.Text(dlg.confirmLabel)
                                    }
                                },
                                dismissButton = {
                                    com.danieldk.splatevpn.ui.components.SplateTextButton(
                                        onClick = { pendingGlassDialog = null }
                                    ) {
                                        androidx.compose.material3.Text(localizedText("Отмена", "Cancel"))
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("show_anti_dpi_setup", showIgareckSetup)
        outState.putBoolean(IGARECK_MANAGE_MODULE, manageIgareckModule)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        if (entryConnectionAttempted || vpnPermissionPending) return
        entryConnectionAttempted = true
        entryConnectionJob = lifecycleScope.launch {
            viewModel.isStartupLoading.first { !it }
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
            if (viewModel.autoConnectOnOpen.value && !viewModel.needsOnboarding.value && !viewModel.isAppLocked()) {
                requestVpnConnection()
            }
        }
    }

    override fun onStop() {
        entryConnectionJob?.cancel()
        if (!vpnPermissionPending && !isChangingConfigurations) entryConnectionAttempted = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        com.danieldk.splatevpn.data.AppDisguiseManager.applyTaskDescription(this, viewModel.appLanguage.value)
        checkVpnStateSync()
    }

    private fun requestVpnConnection() {
        if (viewModel.shouldDeferTvSetupConnection()) return
        if (viewModel.vpnState.value !in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED) || vpnPermissionPending) return
        entryConnectionAttempted = true
        val permission = VpnService.prepare(this)
        if (permission != null) {
            vpnPermissionPending = true
            vpnPermissionLauncher.launch(permission)
        } else startVpnServiceInternal()
    }

    private fun checkVpnStateSync() {
        val needsPrepare = VpnService.prepare(this) != null
        val serviceAlive = SplateVpnService.isServiceActive || SplateVpnService.isServiceRunning
        val state = viewModel.vpnState.value
        val uiClaimsActive = state !in setOf(
            com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED,
            com.danieldk.splatevpn.vpn.VpnState.FAILED
        )
        if (needsPrepare || !serviceAlive) {
            if (uiClaimsActive) {
                Log.w("MainActivity", "VPN state out of sync (state=$state, needsPrepare=$needsPrepare, serviceAlive=$serviceAlive). Resetting UI to disconnected.")
                viewModel.syncDisconnectedState()
            }
        }
    }

    private fun startVpnServiceInternal() {
        if (viewModel.shouldDeferTvSetupConnection()) return
        Log.d("MainActivity", "startVpnServiceInternal starting SplateVpnService")
        val intent = Intent(this, SplateVpnService::class.java).apply {
            action = "START"
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun reloadVpnServiceInternal() {
        Log.d("MainActivity", "reloadVpnServiceInternal reloading SplateVpnService")
        val intent = Intent(this, SplateVpnService::class.java).apply {
            action = "RELOAD"
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopVpnServiceInternal() {
        val serviceAlive = SplateVpnService.isServiceActive || SplateVpnService.isServiceRunning
        if (!serviceAlive) {
            val state = viewModel.vpnState.value
            if (state !in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)) {
                viewModel.syncDisconnectedState()
            }
            return
        }
        Log.d("MainActivity", "stopVpnServiceInternal stopping SplateVpnService")
        val intent = Intent(this, SplateVpnService::class.java).apply {
            action = "STOP"
        }
        runCatching { startService(intent) }
            .onFailure {
                Log.w("MainActivity", "Could not deliver STOP to SplateVpnService: ${it.message}")
                viewModel.syncDisconnectedState()
            }
    }

    private fun localizedText(ru: String, en: String): String {
        val systemLocale = resources.configuration.locales[0] ?: java.util.Locale.getDefault()
        val locale = com.danieldk.splatevpn.ui.theme.appLocale(viewModel.appLanguage.value, systemLocale)
        return if (locale.language.equals("ru", ignoreCase = true)) ru else en
    }



    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        try { handleCheckedIntentExtras(intent) }
        catch (_: android.os.BadParcelableException) { Log.w("MainActivity", "Rejected invalid external intent data") }
        catch (_: ClassCastException) { Log.w("MainActivity", "Rejected invalid external intent extra types") }
    }

    private fun handleCheckedIntentExtras(intent: Intent?) {
        if (intent == null) return
        val appLocked = viewModel.isAppLocked()
        if (intent.action == IgareckRuntime.SETUP_ACTION) {
            manageIgareckModule = intent.getBooleanExtra(IGARECK_MANAGE_MODULE, false)
            intent.action = null
            if (!appLocked) showIgareckSetup = IgareckRuntime.isSupported
            return
        }
        if (intent.action == "com.danieldk.splatevpn.TV_QUICK_CONNECT") {
            intent.action = null
            if (!appLocked && InternalActivityEntry.isValidTvChannelIntent(this, intent)) {
                requestVpnConnection()
            } else {
                Log.w("MainActivity", "Rejected unauthorized or locked TV_QUICK_CONNECT intent")
            }
            return
        }
        if (intent.action == android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES) {
            viewModel.selectTab(com.danieldk.splatevpn.ui.screens.AppTab.HOME)
            return
        }
        if (intent.getBooleanExtra(com.danieldk.splatevpn.data.AppUpdateNotifier.EXTRA_OPEN_UPDATE, false)) {
            intent.removeExtra(com.danieldk.splatevpn.data.AppUpdateNotifier.EXTRA_OPEN_UPDATE)
            viewModel.selectTab(com.danieldk.splatevpn.ui.screens.AppTab.HOME)
            viewModel.requestOpenUpdateDialog()
        }
        val openTab = intent.getStringExtra("OPEN_TAB")
        if (openTab == "servers") {
            viewModel.selectTab(com.danieldk.splatevpn.ui.screens.AppTab.SERVERS)
            intent.removeExtra("OPEN_TAB")
        } else if (openTab == "apps") {
            viewModel.openAppsInPro()
            intent.removeExtra("OPEN_TAB")
        }
        val autoConnect = intent.getBooleanExtra("AUTO_CONNECT", false)
        if (autoConnect) {
            intent.removeExtra("AUTO_CONNECT")
            if (!appLocked && InternalActivityEntry.isInternal(this, intent)) requestVpnConnection()
        }

        val shortcutAction = intent.getStringExtra("SHORTCUT_ACTION")
        if (!shortcutAction.isNullOrBlank()) {
            intent.removeExtra("SHORTCUT_ACTION")
            if (appLocked || !InternalActivityEntry.isValidShortcutIntent(this, intent)) {
                Log.w("MainActivity", "Rejected unauthorized or locked SHORTCUT_ACTION: $shortcutAction")
                return
            }
            when (shortcutAction) {
                "toggle_vpn" -> {
                    val state = viewModel.vpnState.value
                    val shouldStart = state == com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED ||
                        state == com.danieldk.splatevpn.vpn.VpnState.FAILED
                    if (shouldStart) requestVpnConnection() else stopVpnServiceInternal()
                }
                "toggle_tgws" -> {
                    if (viewModel.tgWsState.value.running) {
                        viewModel.stopTgWs()
                        Toast.makeText(this, localizedText("TGWS прокси остановлен", "TGWS proxy stopped"), Toast.LENGTH_SHORT).show()
                    } else {
                        viewModel.startTgWs()
                        Toast.makeText(this, localizedText("TGWS прокси запущен", "TGWS proxy started"), Toast.LENGTH_SHORT).show()
                    }
                }
                "scan_qr" -> {
                    viewModel.selectTab(com.danieldk.splatevpn.ui.screens.AppTab.SERVERS)
                    runCatching {
                        qrShortcutLauncher.launch(
                            com.journeyapps.barcodescanner.ScanOptions()
                                .setCaptureActivity(com.danieldk.splatevpn.ui.components.QrScannerActivity::class.java)
                                .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                                .setBeepEnabled(false)
                                .setOrientationLocked(false)
                                .addExtra(
                                    com.google.zxing.client.android.Intents.Scan.SCAN_TYPE,
                                    com.google.zxing.client.android.Intents.Scan.MIXED_SCAN
                                )
                                .addExtra(com.google.zxing.client.android.Intents.Scan.CHARACTER_SET, "UTF-8")
                                .addExtra(
                                    com.danieldk.splatevpn.ui.components.QrScannerActivity.EXTRA_LANGUAGE,
                                    resources.configuration.locales[0].toLanguageTag()
                                )
                        )
                    }
                }
                "panic" -> {
                    viewModel.triggerPanicAction()
                    Toast.makeText(this, localizedText("Экстренное отключение выполнено", "Emergency disconnect completed"), Toast.LENGTH_SHORT).show()
                }
            }
        }

        // Handle incoming deep link URLs (vless://, vmess://, trojan://, ss://, warp://, wg://, splate-theme://, sub://, etc.)
        val uri = intent.data
        if (uri != null) {
            intent.data = null
            if (appLocked) {
                Log.w("MainActivity", "Rejected deep link while app is locked: ${uri.scheme}://...")
                return
            }
            val fullUrl = uri.toString()
            Log.d("MainActivity", "Received deep link: ${uri.scheme}://...")
            handleExternalPayload(fullUrl, uri.scheme, uri.host)
        }
    }

    private fun handleExternalPayload(fullUrl: String, scheme: String?, host: String?) {
        if (scheme.equals("splate-theme", ignoreCase = true)) {
            val decoded = com.danieldk.splatevpn.data.ThemeShareCodec.decode(fullUrl)
            if (decoded == null) {
                Toast.makeText(this, localizedText("Некорректная ссылка темы SplateVPN", "Invalid SplateVPN theme link"), Toast.LENGTH_SHORT).show()
            } else {
                pendingGlassDialog = PendingGlassDialog(
                    title = localizedText("Импорт темы SplateVPN", "Import SplateVPN theme"),
                    message = localizedText("Применить оформление из внешней ссылки?", "Apply theme from external link?"),
                    confirmLabel = localizedText("Применить", "Apply")
                ) {
                    if (decoded.themeKey.isNotBlank()) viewModel.setAppTheme(decoded.themeKey)
                    viewModel.setUiCustomization(decoded.customization)
                    Toast.makeText(this, localizedText("Тема применена", "Theme applied"), Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (com.danieldk.splatevpn.data.DeviceTransferProtocol.isInvitation(fullUrl)) {
            val parsed = runCatching { com.danieldk.splatevpn.data.DeviceTransferProtocol.parseInvitation(fullUrl) }.getOrNull()
            if (parsed == null) {
                Toast.makeText(this, localizedText("Некорректный код переноса настроек", "Invalid settings transfer code"), Toast.LENGTH_SHORT).show()
                return
            }
            val endpoint = runCatching { java.net.URI(parsed.url) }.getOrNull()
            val targetLabel = "${endpoint?.host ?: "?"}:${endpoint?.port ?: 0}"
            val directionLabel = if (parsed.direction == com.danieldk.splatevpn.data.DeviceTransferDirection.UPLOAD) {
                localizedText(
                    "Подготовить отправку настроек на локальное устройство ($targetLabel)?",
                    "Prepare to send settings to local device ($targetLabel)?"
                )
            } else {
                localizedText(
                    "Подключиться к локальному устройству ($targetLabel) для получения настроек?",
                    "Connect to local device ($targetLabel) to receive settings?"
                )
            }
            pendingGlassDialog = PendingGlassDialog(
                title = localizedText("Перенос настроек по LAN", "LAN settings transfer"),
                message = directionLabel,
                confirmLabel = localizedText("Продолжить", "Continue")
            ) {
                viewModel.receiveDeviceTransferInvitation(fullUrl)
            }
            return
        }

        val promptMessage = if (com.danieldk.splatevpn.data.LinkParser.isSubscriptionImportLink(fullUrl) ||
            fullUrl.startsWith("http://", ignoreCase = true) || fullUrl.startsWith("https://", ignoreCase = true)
        ) {
            localizedText("Импортировать подписку из внешней ссылки?", "Import subscription from external link?")
        } else {
            localizedText("Импортировать конфигурацию прокси из внешней ссылки?", "Import proxy configuration from external link?")
        }
        val preview = if (!scheme.isNullOrBlank()) "$scheme://${host ?: ""}" else fullUrl.take(64)

        pendingGlassDialog = PendingGlassDialog(
            title = localizedText("Импорт конфигурации", "Import configuration"),
            message = "$promptMessage\n\n$preview",
            confirmLabel = localizedText("Импортировать", "Import")
        ) {
            viewModel.addServersFromLinks(fullUrl, onImportError = { message ->
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }) { count ->
                if (count > 0) {
                    Toast.makeText(this, localizedText("Импортировано узлов: $count", "Imported nodes: $count"), Toast.LENGTH_SHORT).show()
                    viewModel.selectTab(com.danieldk.splatevpn.ui.screens.AppTab.SERVERS)
                } else {
                    Toast.makeText(this, localizedText("Не удалось распознать ссылку или подписку", "Failed to recognize link or subscription"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
