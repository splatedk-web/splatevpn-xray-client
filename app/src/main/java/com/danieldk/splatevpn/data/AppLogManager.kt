package com.danieldk.splatevpn.data

import android.content.Context
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class LogEntry(
    val timestamp: String,
    val level: String,
    val tag: String,
    val message: String
) {
    override fun toString(): String {
        return "[$timestamp] [$level/$tag]: $message"
    }
}

@Singleton
class AppLogManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val anonymousReports: AnonymousReportStore? = null
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
            if (throwable !is kotlinx.coroutines.CancellationException) {
                Log.w("AppLogManager", "Uncaught log coroutine failure", throwable)
            }
        }
    )
    private val dateFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val historyDateFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    private val reportDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val maxBufferEntries = 3000
    private val maxErrorEntries = 1000
    private val maxPersistedErrorEntries = 400
    private val maxErrorFileBytes = 256 * 1024L
    private val bufferLock = Any()
    private val logQueue = ArrayDeque<LogEntry>()
    private val errorQueue = ArrayDeque<LogEntry>()
    private val persistedErrorQueue = ArrayDeque<LogEntry>()
    private var hasPendingLogsUpdate = false
    private var hasPendingErrorsUpdate = false
    private var hasPendingPersistedUpdate = false
    private var journalCleared = false
    private var historyCleared = false

    private val _logsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val logsFlow: StateFlow<List<LogEntry>> = _logsFlow.asStateFlow()

    private val _errorsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val errorsFlow: StateFlow<List<LogEntry>> = _errorsFlow.asStateFlow()

    private val _persistedErrorsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val persistedErrorsFlow: StateFlow<List<LogEntry>> = _persistedErrorsFlow.asStateFlow()

    private val logFile by lazy {
        File(context.filesDir, "splate_debug.log")
    }
    private val errorHistoryFile by lazy {
        File(context.filesDir, "splate_errors_history.log")
    }
    private val errorHistoryLock = Any()

    private val writes = LogWriteQueue<LogEntry>(capacity = 1000)
    private val persistedWrites = LogWriteQueue<LogEntry>(capacity = 400)
    private val writerWakeup = Channel<Unit>(Channel.CONFLATED)
    private val uiWakeup = Channel<Unit>(Channel.CONFLATED)

    private fun flushUiSnapshots() {
        val logsObserved = _logsFlow.subscriptionCount.value > 0
        val errorsObserved = _errorsFlow.subscriptionCount.value > 0
        val persistedObserved = _persistedErrorsFlow.subscriptionCount.value > 0
        if (!logsObserved && !errorsObserved && !persistedObserved) return
        synchronized(bufferLock) {
            if (logsObserved && hasPendingLogsUpdate) {
                hasPendingLogsUpdate = false
                _logsFlow.value = logQueue.toList()
            }
            if (errorsObserved && hasPendingErrorsUpdate) {
                hasPendingErrorsUpdate = false
                _errorsFlow.value = errorQueue.toList()
            }
            if (persistedObserved && hasPendingPersistedUpdate) {
                hasPendingPersistedUpdate = false
                _persistedErrorsFlow.value = persistedErrorQueue.toList()
            }
        }
    }

    init {
        // Event-driven UI snapshot publisher: sleeps with 0 wakeups when no logs arrive or UI is not observing.
        scope.launch {
            for (signal in uiWakeup) {
                delay(200L)
                flushUiSnapshots()
            }
        }
        scope.launch {
            _logsFlow.subscriptionCount.collect { count ->
                if (count > 0) flushUiSnapshots()
            }
        }
        scope.launch {
            _errorsFlow.subscriptionCount.collect { count ->
                if (count > 0) flushUiSnapshots()
            }
        }
        scope.launch {
            _persistedErrorsFlow.subscriptionCount.collect { count ->
                if (count > 0) flushUiSnapshots()
            }
        }
        scope.launch {
            restoreJournal()
            loadPersistedErrorsFromDisk()
            var sessionHeaderWrittenToHistory = false
            var diskClearPending = false
            var historyClearPending = false
            val batch = StringBuilder(2048)
            val historyBatch = StringBuilder(1024)
            fun flushBatch() {
                if (batch.isEmpty()) return
                try {
                    if (logFile.length() > 5 * 1024 * 1024L) {
                        val backupFile = File(context.filesDir, "splate_debug.log.1")
                        if (backupFile.exists()) backupFile.delete()
                        logFile.renameTo(backupFile)
                    }
                    FileOutputStream(logFile, true).use { output ->
                        output.write(batch.toString().toByteArray(Charsets.UTF_8))
                    }
                } catch (_: Exception) {
                    // Memory logging remains available if storage cannot be written.
                } finally {
                    batch.setLength(0)
                }
            }
            fun flushHistoryBatch() {
                if (historyBatch.isEmpty()) return
                try {
                    synchronized(errorHistoryLock) {
                        if (errorHistoryFile.length() > maxErrorFileBytes) {
                            val backup = File(context.filesDir, "splate_errors_history.log.1")
                            if (backup.exists()) backup.delete()
                            errorHistoryFile.renameTo(backup)
                        }
                        FileOutputStream(errorHistoryFile, true).use { output ->
                            output.write(historyBatch.toString().toByteArray(Charsets.UTF_8))
                        }
                    }
                } catch (_: Exception) {
                    // Non-fatal if storage is full or unavailable.
                } finally {
                    historyBatch.setLength(0)
                }
            }
            for (signal in writerWakeup) {
                while (true) {
                    val write = writes.poll() ?: break
                    if (write == LogWrite.Clear) {
                        batch.setLength(0)
                        diskClearPending = true
                    }
                    try {
                        if (diskClearPending) {
                            for (file in listOf(logFile, File(context.filesDir, "splate_debug.log.1"))) {
                                check(!file.exists() || file.delete() || !file.exists()) { "Could not clear log file" }
                            }
                            diskClearPending = false
                        }
                        if (write is LogWrite.Append) {
                            batch.append(write.entry).append('\n')
                            if (batch.length >= 16 * 1024) flushBatch()
                        }
                    } catch (_: Exception) {
                        // Memory logging remains available if storage cannot be written.
                    }
                }
                while (true) {
                    val hWrite = persistedWrites.poll() ?: break
                    if (hWrite == LogWrite.Clear) {
                        sessionHeaderWrittenToHistory = false
                        historyBatch.setLength(0)
                        historyClearPending = true
                    }
                    try {
                        if (historyClearPending) {
                            synchronized(errorHistoryLock) {
                                listOf(errorHistoryFile, File(context.filesDir, "splate_errors_history.log.1")).forEach {
                                    if (it.exists()) it.delete()
                                }
                            }
                            historyClearPending = false
                        }
                        if (hWrite is LogWrite.Append) {
                            if (!sessionHeaderWrittenToHistory) {
                                sessionHeaderWrittenToHistory = true
                                val ver = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
                                val ts = synchronized(historyDateFormat) { historyDateFormat.format(Date()) }
                                historyBatch.append("[$ts] [INFO/Session]: === Сеанс v$ver (API ${Build.VERSION.SDK_INT}) ===\n")
                            }
                            val compactMsg = hWrite.entry.message.replace('\r', ' ').replace('\n', '↵').take(1200)
                            historyBatch.append('[')
                                .append(hWrite.entry.timestamp)
                                .append("] [")
                                .append(hWrite.entry.level)
                                .append('/')
                                .append(hWrite.entry.tag)
                                .append("]: ")
                                .append(compactMsg)
                                .append('\n')
                            if (historyBatch.length >= 8 * 1024) flushHistoryBatch()
                        }
                    } catch (_: Exception) {
                        // Non-fatal
                    }
                }
                flushBatch()
                flushHistoryBatch()
            }
        }
        log("Session", "Запуск SplateVPN")
    }

    private fun restoreJournal() {
        val loaded = ArrayDeque<LogEntry>()
        for (file in listOf(File(context.filesDir, "splate_debug.log.1"), logFile)) {
            if (!file.isFile) continue
            runCatching {
                file.bufferedReader().useLines { lines ->
                    var header: LogEntry? = null
                    val message = StringBuilder()
                    fun finish() {
                        val entry = header ?: return
                        loaded.addLast(entry.copy(message = message.toString()))
                        if (loaded.size > maxBufferEntries) loaded.removeFirst()
                    }
                    for (line in lines) {
                        val entry = parsePersistedLine(line)
                        if (entry != null) {
                            finish()
                            header = entry
                            message.setLength(0)
                            message.append(entry.message.take(8192))
                        } else if (header != null && message.length < 8192) {
                            message.append('\n').append(line.take(8192 - message.length))
                        }
                    }
                    finish()
                }
            }
        }
        synchronized(bufferLock) {
            if (journalCleared || loaded.isEmpty()) return
            loaded.addAll(logQueue)
            logQueue.clear()
            logQueue.addAll(loaded.takeLast(maxBufferEntries))
            errorQueue.clear()
            errorQueue.addAll(logQueue.filter { it.level == "WARN" || it.level == "ERROR" }.takeLast(maxErrorEntries))
            hasPendingLogsUpdate = true
            hasPendingErrorsUpdate = true
        }
        flushUiSnapshots()
    }

    private fun loadPersistedErrorsFromDisk() {
        val loaded = runCatching {
            val files = listOf(
                File(context.filesDir, "splate_errors_history.log.1"),
                errorHistoryFile
            ).filter { it.isFile && it.length() > 0L }
            val parsed = ArrayDeque<LogEntry>(maxPersistedErrorEntries)
            synchronized(errorHistoryLock) {
                for (file in files) {
                    file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.forEach { raw ->
                            parsePersistedLine(raw)?.let { entry ->
                                parsed.addLast(entry)
                                while (parsed.size > maxPersistedErrorEntries) parsed.removeFirst()
                            }
                        }
                    }
                }
            }
            parsed.toList()
        }.getOrDefault(emptyList())
        if (loaded.isEmpty()) return
        synchronized(bufferLock) {
            if (historyCleared) return
            val currentSession = persistedErrorQueue.toList()
            persistedErrorQueue.clear()
            loaded.forEach { persistedErrorQueue.addLast(it) }
            currentSession.forEach { persistedErrorQueue.addLast(it) }
            while (persistedErrorQueue.size > maxPersistedErrorEntries) persistedErrorQueue.removeFirst()
            hasPendingPersistedUpdate = true
            _persistedErrorsFlow.value = persistedErrorQueue.toList()
        }
    }

    internal fun parsePersistedLine(line: String): LogEntry? {
        val match = PERSISTED_LINE_REGEX.matchEntire(line) ?: return null
        return LogEntry(
            timestamp = match.groupValues[1],
            level = match.groupValues[2],
            tag = match.groupValues[3],
            message = match.groupValues[4].replace('↵', '\n')
        )
    }

    fun log(tag: String, message: String, level: String = "INFO") {
        val now = synchronized(dateFormat) { dateFormat.format(Date()) }
        val entry = LogEntry(
            timestamp = now,
            level = level,
            tag = tag,
            message = message
        )

        synchronized(bufferLock) {
            logQueue.addLast(entry)
            while (logQueue.size > maxBufferEntries) logQueue.removeFirst()
            hasPendingLogsUpdate = true
            if (level == "ERROR" || level == "WARN") {
                errorQueue.addLast(entry)
                while (errorQueue.size > maxErrorEntries) errorQueue.removeFirst()
                hasPendingErrorsUpdate = true

                val historyTs = now.substringBefore('.')
                val historyEntry = entry.copy(timestamp = historyTs)
                persistedErrorQueue.addLast(historyEntry)
                while (persistedErrorQueue.size > maxPersistedErrorEntries) persistedErrorQueue.removeFirst()
                hasPendingPersistedUpdate = true
                persistedWrites.append(historyEntry)
            }
            writes.append(entry)
        }

        when (level) {
            "ERROR" -> Log.e(tag, message)
            "WARN" -> Log.w(tag, message)
            "DEBUG" -> Log.d(tag, message)
            else -> Log.i(tag, message)
        }

        writerWakeup.trySend(Unit)
        if (_logsFlow.subscriptionCount.value > 0 || _errorsFlow.subscriptionCount.value > 0 || _persistedErrorsFlow.subscriptionCount.value > 0) {
            uiWakeup.trySend(Unit)
        }
    }

    /** Synchronously records an uncaught crash into the local persistent error history before process exit. */
    fun recordCrashSync(threadName: String, throwable: Throwable) {
        runCatching {
            val ts = synchronized(historyDateFormat) { historyDateFormat.format(Date()) }
            val frames = throwable.stackTraceToString().lineSequence().take(24).joinToString("↵")
            val line = "[$ts] [ERROR/Crash]: Uncaught on '$threadName': ${DiagnosticRedactor.redact(frames)}\n"
            synchronized(errorHistoryLock) {
                FileOutputStream(errorHistoryFile, true).use { it.write(line.toByteArray(Charsets.UTF_8)) }
            }
        }
    }

    fun clearPersistedErrors() {
        synchronized(bufferLock) {
            persistedErrorQueue.clear()
            hasPendingPersistedUpdate = false
            _persistedErrorsFlow.value = emptyList()
            historyCleared = true
            persistedWrites.clear()
        }
        writerWakeup.trySend(Unit)
    }

    fun i(tag: String, message: String) = log(tag, message, "INFO")
    fun d(tag: String, message: String) = log(tag, message, "DEBUG")
    fun w(tag: String, message: String) = log(tag, message, "WARN")
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        if (throwable != null) anonymousReports?.recordError(throwable, when {
            tag.contains("qr", true) -> "QR"
            tag.contains("tor", true) -> "TOR"
            tag.contains("transfer", true) -> "TRANSFER"
            else -> "CONNECTION"
        })
        val fullMsg = if (throwable != null) {
            "$message\n${throwable.stackTraceToString()}"
        } else {
            message
        }
        log(tag, fullMsg, "ERROR")
    }

    fun clear() {
        synchronized(bufferLock) {
            logQueue.clear()
            errorQueue.clear()
            hasPendingLogsUpdate = false
            hasPendingErrorsUpdate = false
            _logsFlow.value = emptyList()
            _errorsFlow.value = emptyList()
            journalCleared = true
            writes.clear()
        }
        writerWakeup.trySend(Unit)
        log("AppLogManager", "Журнал очищен")
    }

    fun generateDiagnosticReport(
        activeServerProtocol: String? = null,
        routingMode: String? = null,
        dnsProvider: String? = null,
        vpnConnected: Boolean = false,
        aiDns: String? = null,
        privateValues: Collection<String> = emptyList()
    ): String {
        val sb = StringBuilder()
        val now = synchronized(reportDateFormat) { reportDateFormat.format(Date()) }

        sb.appendLine("SplateVPN · Отчёт о соединении")
        sb.appendLine("Дата и время: $now")
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        sb.appendLine("Версия SplateVPN: ${version ?: "unknown"}")
        sb.appendLine("Ядро Xray: ${com.danieldk.splatevpn.SplateConstants.XRAY_VERSION}")
        sb.appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("Версия Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Архитектура: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        sb.appendLine("Статус VPN: ${if (vpnConnected) "ПОДКЛЮЧЕНО" else "ОТКЛЮЧЕНО"}")
        sb.appendLine("Профиль: ${activeServerProtocol ?: "не выбран"}")
        sb.appendLine("Маршрутизация: ${routingMode ?: "?"}")
        sb.appendLine("DNS профиля: ${dnsProvider ?: "?"}")
        sb.appendLine("SmartDNS для AI: ${aiDns ?: "?"}")

        val (archive, events) = synchronized(bufferLock) {
            persistedErrorQueue.toList().takeLast(100) to logQueue.toList().takeLast(300)
        }
        sb.appendLine()
        sb.appendLine("Журнал событий (${events.size})")
        events.forEach { sb.appendLine(it) }
        // Archive timestamps have second precision. Include older warnings and synchronous crashes
        // that are absent from the visible tail of the main journal.
        fun key(entry: LogEntry) = Triple(entry.timestamp.substringBefore('.'), entry.tag,
            entry.message.replace('\r', ' ').take(1200))
        val recent = events.mapTo(mutableSetOf(), ::key)
        val older = archive.filter { it.tag != "Session" && key(it) !in recent }
        if (older.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Архив предупреждений и ошибок (${older.size})")
            older.forEach { sb.appendLine(it) }
        }
        return DiagnosticRedactor.redact(sb.toString(), privateValues)
    }

    companion object {
        private val PERSISTED_LINE_REGEX = Regex("""^\[([^\]]+)]\s+\[([A-Z]+)/([^\]]+)]:\s?(.*)$""")
    }
}
