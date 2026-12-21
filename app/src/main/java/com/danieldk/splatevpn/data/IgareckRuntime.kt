package com.danieldk.splatevpn.data

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.core.os.bundleOf
import com.danieldk.splatevpn.BuildConfig
import java.lang.reflect.InvocationTargetException
import java.util.function.BiConsumer
import java.util.function.BiPredicate
import java.util.function.IntConsumer
import java.util.function.Supplier
import java.util.function.ToIntFunction
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object IgareckRuntime {
    const val SETUP_ACTION = "com.danieldk.splatevpn.action.ANTI_DPI_SETUP"
    private val nfqwsSupportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64")
    @Volatile private var verifiedNativeBinaryPresent: Boolean? = null

    /** Built-in Anti-DPI is available on every Android 8.0+ (API 26+) phone and Android TV. */
    val isSupported: Boolean = true

    /** Bundled `libnfqws2.so` is present for this device ABI (arm64-v8a / armeabi-v7a / x86_64). */
    val isNfqwsBinaryAvailable: Boolean
        get() {
            if (!BuildConfig.IGARECK_BUILT_IN) return false
            verifiedNativeBinaryPresent?.let { return it }
            return Build.SUPPORTED_ABIS.firstOrNull() in nfqwsSupportedAbis
        }

    private fun refreshNativeBinaryPresence(context: Context) {
        if (!BuildConfig.IGARECK_BUILT_IN) {
            verifiedNativeBinaryPresent = false
            return
        }
        if (verifiedNativeBinaryPresent != null) return
        val nativeDir = runCatching { context.applicationInfo?.nativeLibraryDir }.getOrNull()
        if (!nativeDir.isNullOrBlank()) {
            val dir = java.io.File(nativeDir)
            if (dir.isDirectory) {
                verifiedNativeBinaryPresent = java.io.File(dir, "libnfqws2.so").canExecute()
            }
        }
    }

    /** Tier 1: Root (`su`) + `libnfqws2.so` works from Android 8.0+ (API 26+) and on wired Android TV (`eth0`). */
    val isRootNfqwsSupported: Boolean
        get() = isNfqwsBinaryAvailable

    /** Tier 2: Rootless ADB TapSession + `libnfqws2.so` requires Android 11+ (API 30+). */
    val isAdbNfqwsSupported: Boolean
        get() = isNfqwsBinaryAvailable && Build.VERSION.SDK_INT >= 30

    /** Tier 3: Zero-Root / Zero-ADB SocketDesync works on all Android 8.0+ devices, all ABIs, and all Android TVs. */
    val isSocketDesyncSupported: Boolean = true

    fun isTelevision(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode
        val isTvMode = (uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        val hasLeanback = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        }.getOrDefault(false)
        return isTvMode || hasLeanback
    }

    private val bridge by lazy { Class.forName("com.igareck.antidpi.SplateIgareckBridge") }
    private val activePortMethod by lazy { runCatching { bridge.getMethod("activePort") }.getOrNull() }
    private val isRootRunningProfileMethod by lazy {
        runCatching { bridge.getMethod("isRootRunningProfile", String::class.java) }.getOrNull()
    }
    private val isAdbRunningRequestMethod by lazy {
        runCatching { bridge.getMethod("isAdbRunningRequest", Long::class.javaPrimitiveType) }.getOrNull()
    }
    @Volatile private var publishedNfqwsPort: Int = 0

    internal fun isRootRunningProfile(profile: String): Boolean {
        if (!BuildConfig.IGARECK_BUILT_IN) return false
        val method = isRootRunningProfileMethod ?: return false
        return runCatching { (method.invoke(null, profile) as? Boolean) == true }.getOrDefault(false)
    }

    internal fun isAdbRunningRequest(request: Long): Boolean {
        if (!BuildConfig.IGARECK_BUILT_IN) return false
        val method = isAdbRunningRequestMethod ?: return false
        return runCatching { (method.invoke(null, request) as? Boolean) == true }.getOrDefault(false)
    }

    private fun queryLiveNfqwsPort(): Int {
        if (!BuildConfig.IGARECK_BUILT_IN) return 0
        val method = activePortMethod ?: return publishedNfqwsPort
        return runCatching { (method.invoke(null) as? Int) ?: 0 }.getOrDefault(publishedNfqwsPort)
    }

    internal fun activeSocksEndpoint(): ChainFrontOutbound.LocalSocks? {
        SocketDesyncRuntime.runningInstance()?.let { instance ->
            if (instance.boundPort in 1..65535) {
                val creds = instance.credentials
                return ChainFrontOutbound.LocalSocks(
                    host = ChainProxyConfig.DEFAULT_SOCKS_HOST,
                    port = instance.boundPort,
                    username = creds?.username.orEmpty(),
                    password = creds?.password.orEmpty(),
                    forceIpv4Targets = true
                )
            }
        }
        val nfqwsPort = queryLiveNfqwsPort()
        publishedNfqwsPort = if (nfqwsPort in 1..65535) nfqwsPort else 0
        if (nfqwsPort in 1..65535) {
            return ChainFrontOutbound.LocalSocks(
                host = ChainProxyConfig.DEFAULT_SOCKS_HOST,
                port = nfqwsPort,
                forceIpv4Targets = true
            )
        }
        return null
    }

    data class Status(
        val activated: Boolean,
        val running: Boolean,
        val profile: String,
        val failure: String,
        val paired: Boolean,
        val pairingRequired: Boolean = false,
        val searching: Boolean,
        val activationBusy: Boolean,
        val activationFailed: Boolean,
        val awaitingUsb: Boolean,
        val pairingPort: Int,
        val connectPort: Int = 0,
        val configuredConnectPort: Int = 0,
        val adbLocalNetworkDenied: Boolean = false,
        val adbPickerAvailable: Boolean = false,
        val wifiConnected: Boolean = false,
        val wirelessEnabled: Int = -1,
        val wirelessCanEnable: Boolean = false,
        val restoreOnWifi: Boolean = true,
        val networkPermission: Boolean = true,
        val activationDetail: String = "",
        val plainAdbStage: String = "",
        val startRequest: Long,
        val startComplete: Boolean,
        val startFailure: String,
        // Tier 1 (Root nfqws2, Android 8+ / TV eth0)
        val rootSuPresent: Boolean = false,
        val rootActivated: Boolean = false,
        val rootRunning: Boolean = false,
        val rootPort: Int = 0,
        val rootProfile: String = "",
        val rootFailure: String = "",
        val rootTransport: String = "",
        val rootActivating: Boolean = false,
        // Tier 2 (ADB nfqws2) active loopback port
        val adbPort: Int = 0,
        // Tier 3 (Zero-Root / Zero-ADB SocketDesync, Android 8+ / all TV)
        val socketRunning: Boolean = false,
        val socketPort: Int = 0,
        val socketProfile: String = "",
        val socketFailure: String = "",
        // Environment diagnostics for ADB TapSession on Android TV
        val adbTapCompatible: Boolean = false,
        val hasPhysicalEth: Boolean = false,
        val physicalEthName: String = "",
        val adbEthernetUnavailable: Boolean = false
    ) {
        val activeEngine: HybridBypassEngine?
            get() = when {
                rootRunning -> HybridBypassEngine.ROOT_NFQWS2
                running -> HybridBypassEngine.ADB_NFQWS2
                socketRunning -> HybridBypassEngine.SOCKET_ZERO_ROOT
                else -> null
            }

        val activePort: Int
            get() = when {
                rootRunning && rootPort in 1..65535 -> rootPort
                running && adbPort in 1..65535 -> adbPort
                socketRunning && socketPort in 1..65535 -> socketPort
                else -> 0
            }

        val anyRunning: Boolean
            get() = rootRunning || running || socketRunning

        val effectiveProfile: String
            get() = when {
                rootRunning && rootProfile.isNotBlank() -> rootProfile
                running && profile.isNotBlank() -> profile
                socketRunning && socketProfile.isNotBlank() -> socketProfile
                else -> ""
            }

        val effectiveFailure: String
            get() = when {
                rootFailure.isNotBlank() -> rootFailure
                failure.isNotBlank() -> failure
                socketFailure.isNotBlank() -> socketFailure
                else -> ""
            }
    }

    internal fun resolveEffectiveEngine(
        preferred: HybridBypassEngine,
        status: Status,
        isTv: Boolean = false,
        rootSupported: Boolean = isRootNfqwsSupported,
        adbSupported: Boolean = isAdbNfqwsSupported
    ): HybridBypassEngine {
        // On TV an explicit choice must survive transport and compatibility changes.
        if (isTv && preferred != HybridBypassEngine.AUTO) return preferred
        val adbUsable = adbSupported && status.adbTapCompatible
        return when (preferred) {
            HybridBypassEngine.ROOT_NFQWS2 -> when {
                rootSupported -> HybridBypassEngine.ROOT_NFQWS2
                adbUsable -> HybridBypassEngine.ADB_NFQWS2
                else -> HybridBypassEngine.SOCKET_ZERO_ROOT
            }
            HybridBypassEngine.ADB_NFQWS2 -> when {
                adbUsable -> HybridBypassEngine.ADB_NFQWS2
                rootSupported && status.rootActivated -> HybridBypassEngine.ROOT_NFQWS2
                else -> HybridBypassEngine.SOCKET_ZERO_ROOT
            }
            HybridBypassEngine.SOCKET_ZERO_ROOT -> preferred
            HybridBypassEngine.AUTO -> when {
                status.socketRunning && !status.running && !status.rootRunning -> HybridBypassEngine.SOCKET_ZERO_ROOT
                rootSupported && status.rootActivated -> HybridBypassEngine.ROOT_NFQWS2
                status.adbEthernetUnavailable -> HybridBypassEngine.SOCKET_ZERO_ROOT
                !isTv && adbUsable -> HybridBypassEngine.ADB_NFQWS2
                isTv && adbUsable && status.activated -> HybridBypassEngine.ADB_NFQWS2
                else -> HybridBypassEngine.SOCKET_ZERO_ROOT
            }
        }
    }

    fun status(context: Context): Status {
        refreshNativeBinaryPresence(context)
        val socketRunning = SocketDesyncRuntime.isRunning
        val socketPort = SocketDesyncRuntime.activePort
        val socketProfile = SocketDesyncRuntime.activeProfile
        val socketFailure = SocketDesyncRuntime.failure

        if (!BuildConfig.IGARECK_BUILT_IN) {
            publishedNfqwsPort = 0
            return Status(
                activated = false,
                running = false,
                profile = "",
                failure = "",
                paired = false,
                searching = false,
                activationBusy = false,
                activationFailed = false,
                awaitingUsb = false,
                pairingPort = 0,
                startRequest = 0L,
                startComplete = true,
                startFailure = "",
                socketRunning = socketRunning,
                socketPort = socketPort,
                socketProfile = socketProfile,
                socketFailure = socketFailure
            )
        }
        val status = invokeBridge("status", context) as Bundle
        val adbRunning = status.getBoolean("running")
        val adbPort = status.getInt("adb_port")
        val rootRunning = status.getBoolean("root_running")
        val rootPort = status.getInt("root_port")
        publishedNfqwsPort = when {
            rootRunning && rootPort in 1..65535 -> rootPort
            adbRunning && adbPort in 1..65535 -> adbPort
            else -> 0
        }
        return Status(
            activated = status.getBoolean("activated"),
            running = adbRunning,
            profile = status.getString("profile").orEmpty(),
            failure = status.getString("failure").orEmpty(),
            paired = status.getBoolean("paired"),
            pairingRequired = status.getBoolean("pairing_required"),
            searching = status.getBoolean("searching"),
            activationBusy = status.getBoolean("activation_busy"),
            activationFailed = status.getBoolean("activation_failed"),
            awaitingUsb = status.getBoolean("awaiting_usb"),
            pairingPort = status.getInt("pairing_port"),
            connectPort = status.getInt("connect_port"),
            configuredConnectPort = status.getInt("configured_connect_port"),
            adbLocalNetworkDenied = status.getBoolean("adb_local_network_denied"),
            adbPickerAvailable = status.getBoolean("adb_picker_available"),
            wifiConnected = status.getBoolean("wifi_connected"),
            wirelessEnabled = status.getInt("wireless_enabled", -1),
            wirelessCanEnable = status.getBoolean("wireless_can_enable"),
            restoreOnWifi = status.getBoolean("restore_on_wifi", true),
            networkPermission = context.checkSelfPermission(android.Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED,
            activationDetail = status.getString("activation_detail").orEmpty(),
            plainAdbStage = status.getString("plain_adb_stage").orEmpty(),
            startRequest = status.getLong("start_request"),
            startComplete = status.getBoolean("start_complete"),
            startFailure = status.getString("start_failure").orEmpty(),
            rootSuPresent = status.getBoolean("root_su_present"),
            rootActivated = status.getBoolean("root_activated"),
            rootRunning = rootRunning,
            rootPort = rootPort,
            rootProfile = status.getString("root_profile").orEmpty(),
            rootFailure = status.getString("root_failure").orEmpty(),
            rootTransport = status.getString("root_transport").orEmpty(),
            rootActivating = status.getBoolean("root_activating"),
            adbPort = adbPort,
            socketRunning = socketRunning,
            socketPort = socketPort,
            socketProfile = socketProfile,
            socketFailure = socketFailure,
            adbTapCompatible = status.getBoolean("adb_tap_compatible"),
            adbEthernetUnavailable = status.getBoolean("adb_ethernet_unavailable"),
            hasPhysicalEth = status.getBoolean("has_physical_eth"),
            physicalEthName = status.getString("physical_eth_name").orEmpty()
        )
    }

    fun observeStatus(context: Context, idleMs: Long = 1_500L) = flow {
        while (true) {
            val current = status(context)
            emit(current)
            delay(if (current.activationBusy || current.searching || current.rootActivating) 500L else idleMs)
        }
    }.flowOn(Dispatchers.IO)

    fun profiles(context: Context): List<String> =
        if (BuildConfig.IGARECK_BUILT_IN) {
            (invokeBridge("profiles", context) as List<*>).filterIsInstance<String>()
        } else {
            emptyList()
        }

    fun profilesForEngine(context: Context, engine: HybridBypassEngine): List<String> = when (engine) {
        HybridBypassEngine.SOCKET_ZERO_ROOT -> SocketDesyncCatalog.ids
        HybridBypassEngine.ROOT_NFQWS2, HybridBypassEngine.ADB_NFQWS2 ->
            profiles(context).ifEmpty { SocketDesyncCatalog.ids }
        HybridBypassEngine.AUTO -> {
            val st = runCatching { status(context) }.getOrNull()
            val resolved = if (st != null) {
                resolveEffectiveEngine(HybridBypassEngine.AUTO, st, isTv = isTelevision(context))
            } else if (isAdbNfqwsSupported && !isTelevision(context)) {
                HybridBypassEngine.ADB_NFQWS2
            } else {
                HybridBypassEngine.SOCKET_ZERO_ROOT
            }
            profilesForEngine(context, resolved)
        }
    }

    enum class ActivationAction(val id: String) {
        SEARCH("search"), PAIR("pair"), RECONNECT("reconnect"), USB("usb"), CANCEL("cancel"), RELEASE("release"), RESET_PAIRING("reset_pairing")
    }

    fun syncWifiRestore(context: Context, config: ChainProxyConfig, boot: Boolean = false) {
        if (!isAdbNfqwsSupported) return
        val selected = config.mode == ChainProxyMode.IGARECK &&
            (config.engine == HybridBypassEngine.ADB_NFQWS2 ||
                (config.engine == HybridBypassEngine.AUTO && !isTelevision(context)))
        invokeBridge("configureWifiRestore", context, Bundle::class.java, bundleOf("selected" to selected, "boot" to boot))
    }

    fun setRestoreOnWifi(context: Context, enabled: Boolean) {
        invokeBridge("configureWifiRestore", context, Bundle::class.java, bundleOf("restore_on_wifi" to enabled))
    }

    fun reattach(context: Context) {
        refreshNativeBinaryPresence(context)
        if (BuildConfig.IGARECK_BUILT_IN) {
            invokeBridge("reattach", context)
            publishedNfqwsPort = queryLiveNfqwsPort()
        }
    }

    fun setDiagnosticListener(context: Context, listener: BiConsumer<String, String>) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            invokeBridge("setDiagnosticListener", context, BiConsumer::class.java, listener)
        }
    }

    fun setProxyNotificationChannel(context: Context, channel: Supplier<String>) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            invokeBridge("setProxyNotificationChannel", context, Supplier::class.java, channel)
        }
    }

    fun setNotificationStyleProvider(context: Context, provider: Supplier<Bundle>) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            invokeBridge("setNotificationStyleProvider", context, Supplier::class.java, provider)
        }
    }

    fun setForegroundCoordinator(
        context: Context,
        recorder: BiConsumer<String, Int>,
        releaser: ToIntFunction<String>,
        otherOwnerChecker: BiPredicate<String, Int>
    ) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            val method = bridge.getMethod(
                "setForegroundCoordinator",
                Context::class.java,
                BiConsumer::class.java,
                ToIntFunction::class.java,
                BiPredicate::class.java
            )
            method.invoke(null, context, recorder, releaser, otherOwnerChecker)
        }
    }

    fun refreshProxyNotification(context: Context) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            runCatching { invokeBridge("refreshProxyNotification", context) }
        }
    }

    suspend fun pickAdbConnectionPort(context: Context): Int = suspendCancellableCoroutine { continuation ->
        check(isAdbNfqwsSupported) { "ADB picker requires Android 11+" }
        val listener = IntConsumer { port -> if (continuation.isActive) continuation.resume(port) }
        val picker = invokeBridge("pickAdbConnectionPort", context, IntConsumer::class.java, listener) as AutoCloseable
        continuation.invokeOnCancellation { runCatching { picker.close() } }
    }

    fun activate(context: Context, action: ActivationAction, code: String = "", port: Int = 0) {
        check(isAdbNfqwsSupported) { "ADB Anti-DPI требует Android 11+" }
        invokeBridge("activate", context, Bundle::class.java, bundleOf("action" to action.id, "code" to code, "port" to port))
    }

    suspend fun activatePlainAdb(context: Context, port: Int = 5555) = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
        check(isAdbNfqwsSupported) { "ADB Anti-DPI требует Android 11+" }
        invokeBridge("activatePlainAdb", context, Int::class.javaPrimitiveType, port)
    }

    // --- Tier 1: Root (su + nfqws2) ---

    suspend fun rootActivate(context: Context) = withContext(Dispatchers.IO) {
        check(isRootNfqwsSupported) { "Модуль nfqws2 недоступен для текущей архитектуры устройства" }
        invokeBridge("rootActivate", context)
    }

    suspend fun rootApply(context: Context, profile: String) = withContext(Dispatchers.IO) {
        check(isRootNfqwsSupported) { "Модуль nfqws2 недоступен для текущей архитектуры устройства" }
        SocketDesyncRuntime.stop()
        if (isAdbNfqwsSupported) runCatching { stopAdbOnly(context) }
        invokeBridge("rootStart", context, String::class.java, profile)
        runCatching { status(context) }
    }

    suspend fun rootStartBatch(context: Context, numbers: IntArray): Map<String, Int> = withContext(Dispatchers.IO) {
        check(isRootNfqwsSupported) { "Модуль nfqws2 недоступен для текущей архитектуры устройства" }
        SocketDesyncRuntime.stop()
        if (isAdbNfqwsSupported) runCatching { stopAdbOnly(context) }
        val bundle = invokeBridge("rootStartBatch", context, IntArray::class.java, numbers) as Bundle
        bundle.keySet().associateWith { bundle.getInt(it) }
    }

    fun rootStop(context: Context) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            runCatching { invokeBridge("rootStop", context) }
        }
        publishedNfqwsPort = 0
    }

    fun rootShutdown(context: Context) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            runCatching { invokeBridge("rootShutdown", context) }
        }
        publishedNfqwsPort = 0
    }

    fun rootRefreshUplink(context: Context) {
        if (BuildConfig.IGARECK_BUILT_IN) {
            runCatching { invokeBridge("rootRefreshUplink", context) }
        }
    }

    // --- Tier 3: Zero-Root / Zero-ADB SocketDesync ---

    fun socketApply(context: Context, profile: String, restart: Boolean = false) {
        rootStop(context)
        stopAdbAndWait(context)
        SocketDesyncRuntime.start(profile, port = 0, restart = restart)
    }

    fun socketApply(profile: String, restart: Boolean = false) {
        SocketDesyncRuntime.start(profile, port = 0, restart = restart)
    }

    fun socketStartBatch(context: Context, profiles: List<String>): Map<String, Int> {
        rootStop(context)
        stopAdbAndWait(context)
        return SocketDesyncRuntime.startBatch(profiles)
    }

    fun socketStartBatch(profiles: List<String>): Map<String, Int> =
        SocketDesyncRuntime.startBatch(profiles)

    fun socketStop() {
        SocketDesyncRuntime.stop()
    }

    // --- Unified stop / Tier 2 ADB ---

    fun stop(context: Context) {
        SocketDesyncRuntime.stop()
        publishedNfqwsPort = 0
        if (BuildConfig.IGARECK_BUILT_IN) {
            runCatching { invokeBridge("stop", context) }
        }
    }

    fun stopAdbAndWait(context: Context) {
        publishedNfqwsPort = 0
        if (BuildConfig.IGARECK_BUILT_IN && isAdbNfqwsSupported) {
            runCatching { invokeBridge("stopAdbAndWait", context) }
        }
    }

    private fun stopAdbOnly(context: Context) {
        stopAdbAndWait(context)
    }

    fun startBatch(context: Context, numbers: IntArray): Map<String, Int> {
        check(isAdbNfqwsSupported) { "ADB batch scan requires Android 11+" }
        SocketDesyncRuntime.stop()
        rootStop(context)
        val bundle = invokeBridge("startBatch", context, IntArray::class.java, numbers) as Bundle
        return bundle.keySet().associateWith { bundle.getInt(it) }
    }

    fun stopBatch(context: Context) {
        SocketDesyncRuntime.stopBatch()
        if (BuildConfig.IGARECK_BUILT_IN) {
            runCatching { invokeBridge("stopBatch", context) }
        }
    }

    suspend fun apply(
        context: Context,
        profile: String,
        timeoutMs: Long = 45_000L,
        restart: Boolean = false,
        onStart: (Long) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        check(isAdbNfqwsSupported) { "ADB Anti-DPI требует Android 11+" }
        SocketDesyncRuntime.stop()
        rootStop(context)
        if (!restart && status(context).let { it.running && it.profile == profile }) return@withContext
        val request = invokeBridge("start", context, String::class.java, profile) as Long
        onStart(request)
        val ready = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val current = status(context)
                check(current.startRequest == request) { "Запуск стратегии отменён новым запросом" }
                if (current.startComplete) {
                    check(current.startFailure.isBlank()) { current.startFailure }
                    check(current.running && current.profile == profile) { "Стратегия $profile остановилась при запуске" }
                    break
                }
                delay(250)
            }
            true
        }
        check(ready == true) { "Сетевой модуль не подтвердил запуск стратегии $profile" }
    }

    private fun invokeBridge(method: String, context: Context, argumentType: Class<*>? = null, argument: Any? = null): Any? {
        check(BuildConfig.IGARECK_BUILT_IN) { "Built-in Igareck module is not included in this build." }
        try {
            return if (argumentType == null) {
                bridge.getMethod(method, Context::class.java).invoke(null, context)
            } else {
                bridge.getMethod(method, Context::class.java, argumentType).invoke(null, context, argument)
            }
        } catch (error: InvocationTargetException) {
            throw error.targetException
        }
    }
}
