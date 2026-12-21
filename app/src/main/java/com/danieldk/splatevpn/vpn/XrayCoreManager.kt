package com.danieldk.splatevpn.vpn

import android.content.Context
import android.util.Log
import com.danieldk.splatevpn.SplateConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import com.danieldk.splatevpn.data.AppLogManager
import com.google.gson.JsonParser
import java.io.InputStreamReader
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min
import java.util.concurrent.TimeUnit

@Singleton
class XrayCoreManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLogManager: AppLogManager,
    private val vpnStatusManager: VpnStatusManager,
    private val liveConnectionTracker: LiveConnectionTracker,
    private val tunnelHealthAdvisor: com.danieldk.splatevpn.data.TunnelHealthAdvisor,
    private val geoData: com.danieldk.splatevpn.data.GeoDataRepository = com.danieldk.splatevpn.data.GeoDataRepository(context)
) {
    private val TAG = "XrayCoreManager"
    private val xrayStartedRegex = Regex("\\[warning] core: xray [^\\s]+ started$")
    @Volatile private var xrayProcess: Process? = null
    @Volatile private var activeProcessPid: Int? = null
    private var logJob: Job? = null
    private var watchdogJob: Job? = null
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
            if (throwable !is CancellationException) {
                Log.e(TAG, "Uncaught XrayCoreManager coroutine failure", throwable)
            }
        }
    )
    private val lifecycleMutex = Mutex()
    private val generation = AtomicLong()
    @Volatile private var isIntentionallyStopped = false

    @Volatile var activeAssetDirectory: File? = null
        private set

    @Volatile private var currentConfigJson: String? = null
    @Volatile private var preparedTransports: PreparedTransports? = null
    @Volatile private var activeSocksPort: Int = SplateConstants.XRAY_SOCKS_PORT
    @Volatile private var activeConfigSlot: Int = 0
    @Volatile var onCoreUnrecoverableFailure: ((String) -> Unit)? = null
    @Volatile var onCoreRestartedByWatchdog: (() -> Unit)? = null
    @Volatile var onXrayLogLine: ((String) -> Unit)? = null

    fun currentSocksPort(): Int = activeSocksPort

    private fun mainConfigFile(slot: Int): File =
        File(context.filesDir, if (slot % 2 == 0) "xray_config_a.json" else "xray_config_b.json")

    private fun extractSocksPort(configJson: String): Int = runCatching {
        val root = JsonParser.parseString(configJson).asJsonObject
        val inbounds = root.getAsJsonArray("inbounds")?.mapNotNull { it.asJsonObject }.orEmpty()
        inbounds.firstOrNull { it["tag"]?.asString == "socks-in" }?.get("port")?.asInt
            ?.takeIf { it in 1..65535 }
            ?: SplateConstants.XRAY_SOCKS_PORT
    }.getOrDefault(SplateConstants.XRAY_SOCKS_PORT)

    internal fun extractPid(process: Process): Int? {
        try {
            val pidMethod = process.javaClass.getMethod("pid")
            val pidVal = pidMethod.invoke(process)
            if (pidVal is Number) return pidVal.toInt()
        } catch (_: Throwable) { }
        try {
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            return field.getInt(process)
        } catch (_: Throwable) { }
        return null
    }

    internal fun isPortFree(port: Int, address: String = SplateConstants.XRAY_SOCKS_ADDRESS): Boolean {
        return try {
            java.net.ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(java.net.InetSocketAddress(java.net.InetAddress.getByName(address), port), 1)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun waitForPortRelease(
        port: Int = SplateConstants.XRAY_SOCKS_PORT,
        address: String = SplateConstants.XRAY_SOCKS_ADDRESS,
        timeoutMs: Long = 3000L
    ): Boolean = withTimeoutOrNull(timeoutMs) {
        while (!isPortFree(port, address)) delay(50)
        true
    } ?: isPortFree(port, address)

    suspend fun startCore(configJson: String, replaceBusySocksPort: (suspend (Int) -> String)? = null): Boolean {
        val request = generation.incrementAndGet()
        return withContext(Dispatchers.IO) { lifecycleMutex.withLock {
        if (request != generation.get()) return@withLock false
        currentConfigJson = configJson
        isIntentionallyStopped = false
        startCoreInternal(configJson, request, attempt = 1, replaceBusySocksPort = replaceBusySocksPort)
        } }
    }

    /**
     * Make-before-break Xray reload: starts the replacement core on a fresh ephemeral SOCKS5 port
     * while the current core keeps serving, invokes [onReadyBeforeStoppingOld] as soon as the new
     * listener passes readiness (so HEV can deliver an instant TCP RST and rebind in <10 ms),
     * and only then terminates the previous Xray process.
     */
    suspend fun swapCore(
        configJson: String,
        replaceBusySocksPort: (suspend (Int) -> String)? = null,
        onReadyBeforeStoppingOld: suspend () -> Unit
    ): Boolean {
        val request = generation.incrementAndGet()
        return withContext(Dispatchers.IO) {
            lifecycleMutex.withLock {
                if (request != generation.get()) return@withLock false
                val oldProcess = xrayProcess
                if (oldProcess == null || !oldProcess.isAlive) {
                    currentConfigJson = configJson
                    isIntentionallyStopped = false
                    val started = startCoreInternal(configJson, request, attempt = 1, replaceBusySocksPort = replaceBusySocksPort)
                    if (started) {
                        onReadyBeforeStoppingOld()
                    }
                    return@withLock started
                }
                isIntentionallyStopped = false
                swapCoreInternal(
                    configJson = configJson,
                    startingGeneration = request,
                    attempt = 1,
                    replaceBusySocksPort = replaceBusySocksPort,
                    onReadyBeforeStoppingOld = onReadyBeforeStoppingOld
                )
            }
        }
    }

    private suspend fun swapCoreInternal(
        configJson: String,
        startingGeneration: Long,
        attempt: Int,
        replaceBusySocksPort: (suspend (Int) -> String)?,
        onReadyBeforeStoppingOld: suspend () -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (startingGeneration != generation.get()) return@withContext false
        var candidateProcess: Process? = null
        var candidatePid: Int? = null
        var candidateTransports: PreparedTransports? = null
        var candidateLogJob: Job? = null
        var switched = false
        try {
            ensureAssetsExtracted()
            val targetSocksPort = extractSocksPort(configJson)
            val portAvailable = targetSocksPort != activeSocksPort &&
                waitForPortRelease(port = targetSocksPort, timeoutMs = 1000L)
            if (startingGeneration != generation.get()) return@withContext false
            if (!portAvailable) {
                if (replaceBusySocksPort != null) {
                    appLogManager.w(TAG, "Локальный порт Xray $targetSocksPort занят при бесшовной замене, выбираем другой")
                    val replacementConfig = replaceBusySocksPort(targetSocksPort)
                    if (startingGeneration != generation.get()) return@withContext false
                    return@withContext swapCoreInternal(
                        replacementConfig,
                        startingGeneration,
                        attempt,
                        replaceBusySocksPort = null,
                        onReadyBeforeStoppingOld = onReadyBeforeStoppingOld
                    )
                }
                return@withContext false
            }

            val xrayBin = getXrayBinary()
            if (xrayBin == null || !xrayBin.exists()) {
                val err = "Бинарный файл Xray не найден!"
                appLogManager.e(TAG, err)
                vpnStatusManager.setState(VpnState.FAILED, err)
                return@withContext false
            }

            val nextSlot = (activeConfigSlot + 1) % 2
            val configFile = mainConfigFile(nextSlot)
            val transports = PreparedTransports.prepare(context, configJson)
            candidateTransports = transports
            configFile.writeText(transports.json)
            appLogManager.i(TAG, "Бесшовный запуск нового ядра Xray (${configFile.length()} байт) [Attempt $attempt]")

            val assetDir = geoData.assetDirectory()
            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", configFile.absolutePath)
            pb.directory(context.filesDir)
            pb.environment()["XRAY_LOCATION_ASSET"] = assetDir.absolutePath
            pb.redirectErrorStream(true)

            val process = pb.start()
            candidateProcess = process
            candidatePid = extractPid(process)

            candidateLogJob = scope.launch {
                try {
                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            if (!isActive) break
                            if (xrayProcess === process || !switched) {
                                parseAndLogXrayLine(line)
                            }
                        }
                    }
                } catch (e: Exception) {
                    appLogManager.w(TAG, "Поток логов Xray закрыт: ${e.message}")
                }
            }

            val expectedCredentials = extractExpectedCredentials(configJson, targetSocksPort)
            val ready = waitForSocksReadiness(process, targetSocksPort, startingGeneration, expectedCredentials)
            if (startingGeneration != generation.get()) {
                withContext(NonCancellable) {
                    terminateCandidate(candidateProcess, candidatePid, candidateTransports, candidateLogJob)
                }
                return@withContext false
            }

            if (!ready || !process.isAlive) {
                val error = if (process.isAlive) "Xray SOCKS listener startup timed out" else "Xray exited with code ${process.exitValue()}"
                appLogManager.e(TAG, "Новое ядро Xray не готово при бесшовной замене: $error")
                terminateCandidate(candidateProcess, candidatePid, candidateTransports, candidateLogJob)
                candidateProcess = null; candidatePid = null; candidateTransports = null; candidateLogJob = null
                if (attempt == 1 && startingGeneration == generation.get()) {
                    if (assetDir != context.filesDir) {
                        appLogManager.w(TAG, "Updated geodata startup failed; restoring previous databases")
                        geoData.rollback()
                    }
                    return@withContext swapCoreInternal(
                        configJson,
                        startingGeneration,
                        attempt = 2,
                        replaceBusySocksPort = replaceBusySocksPort,
                        onReadyBeforeStoppingOld = onReadyBeforeStoppingOld
                    )
                }
                return@withContext false
            }

            // Capture old core references before publishing the new core.
            val oldProcess = xrayProcess
            val oldPid = activeProcessPid
            val oldTransports = preparedTransports
            val oldLogJob = logJob
            val oldWatchdogJob = watchdogJob
            watchdogJob = null
            oldWatchdogJob?.cancel()

            xrayProcess = process
            activeProcessPid = candidatePid
            activeSocksPort = targetSocksPort
            activeConfigSlot = nextSlot
            activeAssetDirectory = assetDir
            preparedTransports = candidateTransports
            logJob = candidateLogJob
            currentConfigJson = configJson
            switched = true

            // Rebind HEV/TUN against the already-ready new core (<10 ms gap, immediate TCP RST to clients).
            onReadyBeforeStoppingOld()

            // Tear down the previous Xray core now that HEV points at the new core.
            withContext(NonCancellable) {
                terminateCandidate(oldProcess, oldPid, oldTransports, oldLogJob)
            }

            appLogManager.i(TAG, "Ядро Xray бесшовно заменено (PID=${activeProcessPid ?: "unknown"} активен)")
            startWatchdog(startingGeneration)
            true
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (!switched) {
                    terminateCandidate(candidateProcess, candidatePid, candidateTransports, candidateLogJob)
                } else {
                    stopCoreInternal()
                }
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) {
                if (!switched) {
                    terminateCandidate(candidateProcess, candidatePid, candidateTransports, candidateLogJob)
                } else {
                    stopCoreInternal()
                }
            }
            appLogManager.e(TAG, "Ошибка при бесшовной замене ядра Xray", e)
            false
        }
    }

    private fun extractExpectedCredentials(configJson: String, targetSocksPort: Int): Pair<String, String>? =
        runCatching {
            val root = JsonParser.parseString(configJson).asJsonObject
            val inbounds = root.getAsJsonArray("inbounds")
            inbounds?.mapNotNull { it.asJsonObject }?.firstOrNull {
                it["tag"]?.asString == "socks-in" || it["port"]?.asInt == targetSocksPort
            }?.let { inbound ->
                val settings = inbound.getAsJsonObject("settings")
                if (settings?.get("auth")?.asString == "password") {
                    val accounts = settings.getAsJsonArray("accounts")
                    val first = accounts?.firstOrNull()?.asJsonObject
                    val user = first?.get("user")?.asString
                    val pass = first?.get("pass")?.asString
                    if (!user.isNullOrBlank() && pass != null) user to pass else null
                } else null
            }
        }.getOrNull() ?: LocalProxyAccess.active?.let { it.username to it.password }

    private suspend fun waitForSocksReadiness(
        process: Process,
        targetSocksPort: Int,
        startingGeneration: Long,
        expectedCredentials: Pair<String, String>?
    ): Boolean = withTimeoutOrNull(15_000L) {
        while (process.isAlive && startingGeneration == generation.get()) {
            val listening = try {
                java.net.Socket().use { socket ->
                    socket.soTimeout = 500
                    socket.connect(
                        java.net.InetSocketAddress(SplateConstants.XRAY_SOCKS_ADDRESS, targetSocksPort),
                        200
                    )
                    LocalProxyAccess.probeReadiness(socket, expectedCredentials)
                }
            } catch (_: java.io.IOException) { false }
            if (listening && process.isAlive && startingGeneration == generation.get()) {
                return@withTimeoutOrNull true
            }
            delay(50)
        }
        false
    } == true

    private suspend fun terminateCandidate(
        proc: Process?,
        pid: Int?,
        transports: PreparedTransports?,
        readerJob: Job?
    ) {
        readerJob?.cancel()
        runCatching { transports?.close() }.onFailure {
            appLogManager.e(TAG, "AWG cleanup failed: ${it.javaClass.simpleName}")
        }
        if (proc == null) return
        if (pid != null) {
            try { android.system.Os.kill(pid, android.system.OsConstants.SIGTERM) } catch (_: Exception) { }
        }
        proc.destroy()
        var waited = 0
        while (proc.isAlive && waited < 1000) {
            delay(50)
            waited += 50
        }
        if (proc.isAlive) {
            if (pid != null) {
                try { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) } catch (_: Exception) { }
            }
            proc.destroyForcibly()
        }
        try { proc.waitFor(1500, TimeUnit.MILLISECONDS) } catch (_: Exception) { }
        runCatching { proc.outputStream.close() }
        runCatching { proc.inputStream.close() }
        runCatching { proc.errorStream.close() }
    }

    private suspend fun startCoreInternal(
        configJson: String,
        startingGeneration: Long,
        attempt: Int,
        restartWatchdog: Boolean = true,
        replaceBusySocksPort: (suspend (Int) -> String)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (startingGeneration != generation.get()) return@withContext false
        try {
            stopCoreInternal() // Ensure clean state before starting
            if (startingGeneration != generation.get()) return@withContext false
            isIntentionallyStopped = false

            ensureAssetsExtracted()

            val targetSocksPort = extractSocksPort(configJson)
            val portAvailable = waitForPortRelease(port = targetSocksPort, timeoutMs = 2000L)
            if (startingGeneration != generation.get()) return@withContext false
            if (!portAvailable) {
                if (replaceBusySocksPort != null) {
                    appLogManager.w(TAG, "Локальный порт Xray $targetSocksPort занят, выбираем другой")
                    val replacementConfig = replaceBusySocksPort(targetSocksPort)
                    if (startingGeneration != generation.get()) return@withContext false
                    currentConfigJson = replacementConfig
                    return@withContext startCoreInternal(replacementConfig, startingGeneration, attempt, restartWatchdog)
                }
                val portErr = "Порт $targetSocksPort занят другим процессом перед запуском Xray!"
                appLogManager.e(TAG, portErr)
                vpnStatusManager.setState(VpnState.FAILED, portErr)
                return@withContext false
            }

            val xrayBin = getXrayBinary()
            if (xrayBin == null || !xrayBin.exists()) {
                val err = "Бинарный файл Xray не найден!"
                appLogManager.e(TAG, err)
                vpnStatusManager.setState(VpnState.FAILED, err)
                return@withContext false
            }

            val configFile = mainConfigFile(activeConfigSlot)
            val transports = PreparedTransports.prepare(context, configJson)
            preparedTransports = transports
            configFile.writeText(transports.json)
            appLogManager.i(TAG, "Конфигурация Xray записана (${configFile.length()} байт) [Attempt $attempt]")

            appLogManager.i(TAG, "Запуск ядра Xray: ${xrayBin.absolutePath}")
            val assetDir = geoData.assetDirectory()
            activeAssetDirectory = assetDir
            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", configFile.absolutePath)
            pb.directory(context.filesDir)
            pb.environment()["XRAY_LOCATION_ASSET"] = assetDir.absolutePath
            pb.redirectErrorStream(true)

            val process = pb.start()
            xrayProcess = process
            activeSocksPort = targetSocksPort
            activeProcessPid = extractPid(process)

            logJob = scope.launch {
                try {
                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            if (!isActive || xrayProcess !== process) break
                            parseAndLogXrayLine(line)
                        }
                    }
                } catch (e: Exception) {
                    appLogManager.w(TAG, "Поток логов Xray закрыт: ${e.message}")
                }
            }

            val expectedCredentials = extractExpectedCredentials(configJson, targetSocksPort)

            // An alive process may still be loading geodata. Wait for the actual local listener.
            val ready = waitForSocksReadiness(process, targetSocksPort, startingGeneration, expectedCredentials)
            if (startingGeneration != generation.get()) {
                withContext(NonCancellable) { stopCoreInternal() }
                return@withContext false
            }

            if (!ready || !process.isAlive) {
                val error = if (process.isAlive) "Xray SOCKS listener startup timed out" else "Xray exited with code ${process.exitValue()}"
                appLogManager.e(TAG, "Ядро Xray не готово: $error")
                stopCoreInternal()
                if (attempt == 1 && startingGeneration == generation.get()) {
                    if (assetDir != context.filesDir) {
                        appLogManager.w(TAG, "Updated geodata startup failed; restoring previous databases")
                        geoData.rollback()
                    }
                    return@withContext startCoreInternal(configJson, startingGeneration, attempt = 2, restartWatchdog = restartWatchdog,
                        replaceBusySocksPort = replaceBusySocksPort)
                }
                vpnStatusManager.setState(VpnState.FAILED, error)
                return@withContext false
            }

            appLogManager.i(TAG, "Ядро Xray успешно запущено (PID=${activeProcessPid ?: "unknown"} активен)")

            // Start Watchdog
            if (restartWatchdog) startWatchdog(startingGeneration)

            true
        } catch (e: CancellationException) {
            withContext(NonCancellable) { stopCoreInternal() }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) { stopCoreInternal() }
            appLogManager.e(TAG, "Ошибка при запуске ядра Xray", e)
            if (startingGeneration == generation.get()) vpnStatusManager.setState(VpnState.FAILED, e.message)
            false
        }
    }

    private val logPolicy = XrayLogPolicy()

    private fun parseAndLogXrayLine(rawLine: String) {
        tunnelHealthAdvisor.inspectXrayLog(rawLine)
        onXrayLogLine?.invoke(rawLine)
        // If this is a real-time connection routing entry, record it in LiveConnectionTracker
        val isAccessLog = liveConnectionTracker.recordLine(rawLine)
        if (isAccessLog) {
            return
        }
        val line = logPolicy.select(rawLine) ?: return

        val lowerLine = line.lowercase()
        var level = "INFO"

        when {
            xrayStartedRegex.containsMatchIn(lowerLine) -> level = "INFO"
            lowerLine.contains("cannot find the pending request") -> {
                // Безобидное уведомление Xray ядра о запоздалом/дублированном UDP DNS ответе, не является ошибкой приложения
                level = "DEBUG"
            }
            lowerLine.contains("read tcp 127.0.0.1:") && lowerLine.contains("connection reset") -> {
                // Штатное закрытие локального сокета приложением Android при завершении HTTP-запроса или закрытии вкладки
                level = "INFO"
            }
            lowerLine.contains("address already in use") || lowerLine.contains("bind") && lowerLine.contains("in use") -> {
                level = "ERROR"
                appLogManager.e(TAG, "КРИТИЧЕСКАЯ ОШИБКА: Порт Xray занят (Address already in use). Возможен конфликт.")
                vpnStatusManager.setState(VpnState.FAILED, "Port already in use")
            }
            lowerLine.contains("tls: user canceled") || lowerLine.contains("read: connection reset") ||
                (lowerLine.contains("handshake") && (lowerLine.contains("failed") || lowerLine.contains("error") || lowerLine.contains("rejected"))) -> {
                level = "WARN"
            }
            lowerLine.contains("i/o timeout") || lowerLine.contains("eof") -> {
                level = "WARN"
            }
            line.contains("[Error]", ignoreCase = false) || line.contains("[Critical]", ignoreCase = false) || lowerLine.contains("panic") -> {
                level = "ERROR"
            }
            line.contains("[Warning]", ignoreCase = false) -> {
                level = "WARN"
            }
        }

        appLogManager.log("Xray", line, level)
    }

    private fun startWatchdog(expectedGeneration: Long) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            val restartBudget = CoreRestartBudget().apply { started() }
            var connectedId = vpnStatusManager.connectedServerId
            var connectedProfile = vpnStatusManager.connectedServerProfile
            val maxRetries = restartBudget.maxRetries

            while (isActive) {
                val liveProc = xrayProcess
                if (liveProc != null && liveProc.isAlive) {
                    val waitSeconds = if (preparedTransports != null) 5L else 15L
                    try {
                        liveProc.waitFor(waitSeconds, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        if (!isActive) break
                    }
                } else {
                    delay(2000)
                }
                if (isIntentionallyStopped || expectedGeneration != generation.get()) break

                val proc = xrayProcess
                if ((proc == null || !proc.isAlive || preparedTransports?.alive == false) && currentConfigJson != null) {
                    val mayRestart = restartBudget.crashed()
                    val crashCount = restartBudget.failures

                    if (!mayRestart) {
                        appLogManager.e(TAG, "Watchdog: Превышен лимит перезапусков Xray ($maxRetries). Остановка.")
                        var notifyReason: String? = null
                        lifecycleMutex.withLock {
                            if (expectedGeneration == generation.get()) {
                                val reason = "Xray crashed continuously"
                                vpnStatusManager.setState(VpnState.FAILED, reason)
                                notifyReason = reason
                            }
                        }
                        notifyReason?.let { onCoreUnrecoverableFailure?.invoke(it) }
                        break
                    }

                    appLogManager.e(TAG, "Watchdog: Ядро Xray неожиданно завершилось! (Попытка $crashCount из $maxRetries)")

                    connectedId = vpnStatusManager.connectedServerId ?: connectedId
                    connectedProfile = vpnStatusManager.connectedServerProfile ?: connectedProfile

                    // Exponential backoff
                    val backoff = min(15000L, (1000L * (1 shl (crashCount - 1))))
                    appLogManager.i(TAG, "Watchdog: Ожидание ${backoff}мс перед перезапуском...")
                    delay(backoff)

                    var exhaustedReason: String? = null
                    lifecycleMutex.withLock {
                        if (!isIntentionallyStopped && expectedGeneration == generation.get() && currentConfigJson != null) {
                            vpnStatusManager.setState(VpnState.RECONNECTING)
                            appLogManager.i(TAG, "Watchdog: Перезапуск ядра Xray (попытка $crashCount из $maxRetries)...")
                            val restarted = startCoreInternal(currentConfigJson!!, expectedGeneration,
                                attempt = crashCount + 1, restartWatchdog = false)
                            if (expectedGeneration != generation.get()) return@withLock
                            if (restarted) {
                                runCatching { onCoreRestartedByWatchdog?.invoke() }
                                val isHealthy = vpnStatusManager.performHealthCheck()
                                if (expectedGeneration != generation.get()) return@withLock
                                if (isHealthy) {
                                    restartBudget.started()
                                    appLogManager.i(TAG, "Watchdog: Xray успешно перезапущен, трафик подтверждён.")
                                } else {
                                    appLogManager.w(TAG, "Watchdog: ядро запущено, но проверка трафика не прошла")
                                }
                                // Keep tunnel monitoring alive even when this node fails the restart probe.
                                vpnStatusManager.setState(VpnState.CONNECTED)
                                vpnStatusManager.connectedServerId = connectedId
                                vpnStatusManager.connectedServerProfile = connectedProfile
                            } else {
                                appLogManager.e(TAG, "Watchdog: Не удалось перезапустить ядро Xray (попытка $crashCount из $maxRetries)")
                                if (restartBudget.isExhausted()) {
                                    val reason = "Xray failed to restart after $maxRetries attempts"
                                    vpnStatusManager.setState(VpnState.FAILED, reason)
                                    exhaustedReason = reason
                                    return@withLock
                                }
                            }
                        }
                    }
                    if (exhaustedReason != null) {
                        onCoreUnrecoverableFailure?.invoke(exhaustedReason!!)
                        break
                    }
                }
            }
        }
    }

    fun generationToken(): Long = generation.get()

    suspend fun stopCore(expectedGeneration: Long? = null) {
        val request = if (expectedGeneration == null) generation.incrementAndGet() else {
            if (!generation.compareAndSet(expectedGeneration, expectedGeneration + 1)) return
            expectedGeneration + 1
        }
        withContext(NonCancellable + Dispatchers.IO) { lifecycleMutex.withLock {
        if (request != generation.get()) return@withLock
        isIntentionallyStopped = true
        watchdogJob?.cancel()
        watchdogJob = null
        currentConfigJson = null
        liveConnectionTracker.clear()
        stopCoreInternal()
        } }
    }

    private fun findOwnedMainCorePids(): List<Int> {
        val mainConfigs = setOf(
            File(context.filesDir, "xray_config.json").absolutePath,
            File(context.filesDir, "xray_config_a.json").absolutePath,
            File(context.filesDir, "xray_config_b.json").absolutePath
        )
        return File("/proc").listFiles().orEmpty().mapNotNull { entry ->
            if (!entry.name.all { it.isDigit() }) return@mapNotNull null
            try {
                if (android.system.Os.stat(entry.absolutePath).st_uid != android.os.Process.myUid()) {
                    return@mapNotNull null
                }
                val args = File(entry, "cmdline").readText().split('\u0000')
                if (args.any { it.endsWith("/libxray.so") || it.endsWith("/xray") } && args.any { it in mainConfigs }) entry.name.toInt() else null
            } catch (_: Exception) { null }
        }
    }

    private suspend fun stopCoreInternal(): Boolean = withContext(Dispatchers.IO) {
        try {
            logJob?.cancel()
            logJob = null
            val transports = preparedTransports
            preparedTransports = null
            runCatching { transports?.close() }.onFailure { appLogManager.e(TAG, "AWG cleanup failed: ${it.javaClass.simpleName}") }

            val proc = xrayProcess
            val pid = activeProcessPid
            if (proc != null) {
                // Signal before closing Java streams: destroy() can block behind a reader
                // when a native process is stalled.
                if (pid != null) {
                    try { android.system.Os.kill(pid, android.system.OsConstants.SIGTERM) } catch (_: Exception) { }
                }
                val ownedPids = findOwnedMainCorePids()
                ownedPids.forEach { p ->
                    try { android.system.Os.kill(p, android.system.OsConstants.SIGTERM) } catch (_: Exception) { }
                }

                proc.destroy()

                var waited = 0
                while (proc.isAlive && waited < 1000) {
                    delay(50)
                    waited += 50
                }
                if (proc.isAlive) {
                    if (pid != null) {
                        try { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) } catch (_: Exception) { }
                    }
                    ownedPids.forEach { p ->
                        try { android.system.Os.kill(p, android.system.OsConstants.SIGKILL) } catch (_: Exception) { }
                    }
                    proc.destroyForcibly()
                }
                try {
                    proc.waitFor(1500, TimeUnit.MILLISECONDS)
                } catch (_: Exception) { }
                runCatching { proc.outputStream.close() }
                runCatching { proc.inputStream.close() }
                runCatching { proc.errorStream.close() }
                Log.d(TAG, "Xray process terminated.")
            }
            xrayProcess = null
            activeProcessPid = null

            // Recover a main core orphaned by a previous app process without killing probes.
            findOwnedMainCorePids().forEach { p ->
                try { android.system.Os.kill(p, android.system.OsConstants.SIGKILL) } catch (_: Exception) { }
            }

            // Ensure SOCKS port is completely released before returning
            val portToRelease = activeSocksPort
            val portFree = waitForPortRelease(port = portToRelease, timeoutMs = 3000L)
            if (!portFree) {
                Log.w(TAG, "Warning: port $portToRelease still bound after stopping core, retrying kill...")
                if (pid != null) {
                    try { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) } catch (_: Exception) { }
                }
                findOwnedMainCorePids().forEach { p ->
                    try { android.system.Os.kill(p, android.system.OsConstants.SIGKILL) } catch (_: Exception) { }
                }
                return@withContext waitForPortRelease(port = portToRelease, timeoutMs = 1500L)
            }
            return@withContext true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping Xray core", e)
            return@withContext false
        }
    }

    fun isRunning(): Boolean {
        return xrayProcess?.isAlive == true && preparedTransports?.alive != false
    }

    fun getXrayBinary(): File? {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val libXray = File(nativeDir, "libxray.so")
        if (libXray.exists()) {
            return libXray
        }

        // Fallback: check filesDir/xray
        val fallbackBin = File(context.filesDir, "xray")
        if (fallbackBin.exists()) {
            fallbackBin.setExecutable(true)
            return fallbackBin
        }

        return null
    }

    @Synchronized
    fun ensureAssetsExtracted() {
        val prefs = context.getSharedPreferences("xray_assets_prefs", Context.MODE_PRIVATE)
        val currentVersion = try {
            val pInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                pInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pInfo.versionCode.toLong()
            }
        } catch (e: Exception) {
            0L
        }

        val lastExtractedVersion = prefs.getLong("last_extracted_version", -1L)
        val lastGeoDataRevision = prefs.getString("geodata_revision", null)
        val forceReExtract = currentVersion != lastExtractedVersion ||
            lastGeoDataRevision != SplateConstants.GEO_DATA_REVISION

        val assetNames = listOf("geoip.dat", "geosite.dat")
        var allExtracted = true
        for (asset in assetNames) {
            val destFile = File(context.filesDir, asset)
            // Re-extract if app updated, file doesn't exist, or is 0 bytes
            if (forceReExtract || !destFile.exists() || destFile.length() == 0L) {
                try {
                    context.assets.open(asset).use { input ->
                        FileOutputStream(destFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    Log.d(TAG, "Extracted asset $asset to ${destFile.absolutePath}")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to extract asset: $asset", e)
                    allExtracted = false
                }
            }
        }
        if (allExtracted && currentVersion > 0L) {
            prefs.edit()
                .putLong("last_extracted_version", currentVersion)
                .putString("geodata_revision", SplateConstants.GEO_DATA_REVISION)
                .apply()
        }
    }
}
