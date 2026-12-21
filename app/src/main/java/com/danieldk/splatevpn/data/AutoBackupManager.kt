package com.danieldk.splatevpn.data

import android.content.Context
import android.util.Log
import android.util.AtomicFile
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AutoBackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val serverDao: ServerDao,
    private val subscriptionDao: SubscriptionDao,
    private val appLogManager: AppLogManager,
    private val database: AppDatabase
) {
    private val TAG = "AutoBackupManager"
    private val VAULT_FILE_NAME = "auto_backup_vault.json"
    private val DAILY_DIR_NAME = "daily_backups"
    private val MAX_DAILY_BACKUPS = 7
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val vaultMutex = Mutex()
    private val metadata = context.getSharedPreferences("vault_metadata", Context.MODE_PRIVATE)

    data class DailyBackupEntry(
        val dateKey: String,
        val updatedAt: Long,
        val serverCount: Int,
        val subscriptionCount: Int,
        val sizeBytes: Long
    )

    /** Persist before deleting: an interrupted delete must never resurrect credentials. */
    fun prepareForDeletion() {
        check(metadata.edit().putBoolean("intentional_deletion", true).commit())
    }

    suspend fun <T> deleteAndBackup(afterCommit: () -> Unit = {}, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        vaultMutex.withLock {
            prepareForDeletion()
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                val result = database.withTransaction { block() }
                afterCommit()
                backupLocked()
                result
            }
        }
    }

    data class VaultPayload(
        val version: Int = 1,
        val updatedAt: Long = System.currentTimeMillis(),
        val servers: List<ServerNode> = emptyList(),
        val subscriptions: List<SubscriptionEntity> = emptyList()
    )

    private fun getVaultFile(): File = File(context.filesDir, VAULT_FILE_NAME)

    private fun getDailyBackupsDir(): File = File(context.noBackupFilesDir, DAILY_DIR_NAME)

    internal fun currentDateKey(): String = java.time.LocalDate.now().toString()

    private fun listDailyBackupFilesLocked(): List<File> {
        val dir = getDailyBackupsDir()
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && !f.name.endsWith(".bak") }
            ?.sortedByDescending { it.name }
            .orEmpty()
    }

    private fun saveDailySnapshotLocked(json: String, payload: VaultPayload) {
        // Never overwrite a daily snapshot with an empty database so accidental wipes
        // never destroy the 7-day rolling recovery history.
        if (payload.servers.isEmpty() && payload.subscriptions.isEmpty()) return
        val dir = getDailyBackupsDir()
        if (!dir.exists()) dir.mkdirs()
        val dailyFile = File(dir, "${currentDateKey()}.json")
        val atomic = AtomicFile(dailyFile)
        val output = atomic.startWrite()
        try {
            output.write(json.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
        // Keep only the latest 7 calendar days
        val allDaily = listDailyBackupFilesLocked()
        if (allDaily.size > MAX_DAILY_BACKUPS) {
            allDaily.drop(MAX_DAILY_BACKUPS).forEach { old ->
                runCatching { old.delete() }
                runCatching { File(old.path + ".bak").delete() }
            }
        }
    }

    /**
     * Сохраняет текущее состояние серверов и подписок в защищённый локальный файл-снапшот
     * и обновляет ежедневную ротацию за последние 7 дней.
     */
    suspend fun backupToVault() = withContext(Dispatchers.IO) { vaultMutex.withLock { backupLocked() } }

    private suspend fun backupLocked() {
        try {
            val payload = database.withTransaction {
                VaultPayload(servers = serverDao.getAllServersSync(), subscriptions = subscriptionDao.getAllSubscriptionsSync())
            }
            val json = AwgLocalVault.seal(gson.toJsonTree(payload).asJsonObject).toString()
            require(json.toByteArray(Charsets.UTF_8).size <= 32 * 1024 * 1024) { "Vault exceeds 32 MB" }
            val file = AtomicFile(getVaultFile())
            val output = file.startWrite()
            try { output.write(json.toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
            catch (error: Exception) { file.failWrite(output); throw error }
            runCatching { saveDailySnapshotLocked(json, payload) }
                .onFailure { Log.w(TAG, "Не удалось сохранить ежедневный автобэкап: ${it.message}") }
            if (payload.servers.isNotEmpty() || payload.subscriptions.isNotEmpty()) {
                metadata.edit().putBoolean("intentional_deletion", false).commit()
            }
            Log.d(TAG, "Снапшот базы данных сохранён (${payload.servers.size} узлов, ${payload.subscriptions.size} подписок)")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка сохранения снапшота базы данных: ${e.message}", e)
        }
    }

    /**
     * Возвращает список доступных ежедневных автобэкапов (до 7 дней, от новых к старым).
     */
    suspend fun listDailyBackups(): List<DailyBackupEntry> = withContext(Dispatchers.IO) {
        vaultMutex.withLock {
            listDailyBackupFilesLocked().mapNotNull { file ->
                runCatching {
                    val content = AtomicFile(file).openRead().use { it.readLimited(32 * 1024 * 1024).toString(Charsets.UTF_8) }
                    val document = AwgLocalVault.open(JsonParser.parseString(content).asJsonObject)
                    val servers = document.getAsJsonArray("servers")?.size() ?: 0
                    val subs = document.getAsJsonArray("subscriptions")?.size() ?: 0
                    val updatedAt = document.get("updatedAt")?.asLong ?: file.lastModified()
                    DailyBackupEntry(
                        dateKey = file.name.removeSuffix(".json"),
                        updatedAt = updatedAt,
                        serverCount = servers,
                        subscriptionCount = subs,
                        sizeBytes = file.length()
                    )
                }.getOrNull()
            }
        }
    }

    /**
     * Восстанавливает данные из конкретного ежедневного автобэкапа (формат yyyy-MM-dd).
     */
    suspend fun restoreFromDailyBackup(dateKey: String): Result<Int> = withContext(Dispatchers.IO) {
        vaultMutex.withLock {
            val safeKey = dateKey.trim()
            if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(safeKey)) {
                return@withLock Result.failure(IllegalArgumentException("Некорректная дата резервной копии"))
            }
            val file = File(getDailyBackupsDir(), "$safeKey.json")
            restoreFromFileLocked(file, onlyIfEmpty = false)
        }
    }

    /**
     * Проверяет наличие сохранённого снапшота (основного или ежедневного).
     */
    fun hasVaultBackup(): Boolean {
        val file = getVaultFile()
        if (file.exists() || File(file.path + ".bak").exists()) return true
        return listDailyBackupFilesLocked().isNotEmpty()
    }

    /**
     * Восстанавливает узлы и подписки из локального снапшота (с автоматическим откатом к ежедневным копиям за 7 дней).
     */
    suspend fun restoreFromVault(): Result<Int> = withContext(Dispatchers.IO) {
        vaultMutex.withLock {
            val primary = restoreFromFileLocked(getVaultFile(), onlyIfEmpty = false)
            if (primary.isSuccess && (primary.getOrNull() ?: 0) > 0) return@withLock primary
            for (daily in listDailyBackupFilesLocked()) {
                val res = restoreFromFileLocked(daily, onlyIfEmpty = false)
                if (res.isSuccess && (res.getOrNull() ?: 0) > 0) return@withLock res
            }
            primary
        }
    }

    private suspend fun restoreFromFileLocked(file: File, onlyIfEmpty: Boolean = false): Result<Int> {
        try {
            if (!file.exists() && !File(file.path + ".bak").exists()) {
                return Result.failure(Exception("Файл резервной автокопии не найден"))
            }

            val content = AtomicFile(file).openRead().use { it.readLimited(32 * 1024 * 1024).toString(Charsets.UTF_8) }
            val document = AwgLocalVault.open(JsonParser.parseString(content).asJsonObject)
            require(document["version"]?.asInt == 1) { "Unsupported vault version" }
            document.addProperty("app", "SplateVPN")
            document.add("settings", JsonObject())
            document.add("perAppPackages", com.google.gson.JsonArray())
            document.add("customRoutes", com.google.gson.JsonArray())

            // Try strict validation first; fall back to tolerant legacy recovery so a single
            // older record from 1.2.x never blocks restoring all remaining servers/subscriptions.
            val (serversToRestore, subsToRestore) = runCatching {
                val validated = BackupValidation.decode(document.toString())
                validated.servers to validated.subscriptions
            }.getOrElse {
                val payload = gson.fromJson(document, VaultPayload::class.java)
                    ?: return Result.failure(Exception("Не удалось прочитать резервную автокопию"))
                val safeServers = payload.servers.filter {
                    !it.id.isNullOrBlank() && !it.name.isNullOrBlank() &&
                        !it.protocol.isNullOrBlank() && !it.address.isNullOrBlank() &&
                        it.port in 1..65535
                }
                val safeSubs = payload.subscriptions.filter {
                    !it.id.isNullOrBlank() && !it.name.isNullOrBlank()
                }
                val retiredIds = retiredWtpnIds(safeSubs)
                safeServers.filterNot { it.subId in retiredIds } to safeSubs.filterNot { it.id in retiredIds }
            }

            var restoredCount = 0
            database.withTransaction {
                if (onlyIfEmpty && serverDao.getAllServersSync().isNotEmpty()) return@withTransaction
                if (serversToRestore.isNotEmpty()) {
                    val selected = serverDao.getSelectedServerSync()?.id ?: serversToRestore.firstOrNull { it.isSelected }?.id
                    serverDao.insertServers(serversToRestore.map { it.copy(isSelected = it.id == selected) })
                    restoredCount += serversToRestore.size
                }
                if (subsToRestore.isNotEmpty()) {
                    subscriptionDao.insertSubscriptions(subsToRestore)
                }
            }

            appLogManager.i(TAG, "Восстановлено из автокопии (${file.name}): $restoredCount серверов, ${subsToRestore.size} подписок")
            return Result.success(restoredCount)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка восстановления из автокопии (${file.name}): ${e.message}", e)
            return Result.failure(e)
        }
    }

    /**
     * Аварийное самовосстановление: вызывается при инициализации, если база данных пуста.
     * Проверяет основной снапшот, затем ротацию ежедневных автобэкапов за 7 дней,
     * а если их нет — пытается спасти узел из последнего конфига Xray.
     */
    suspend fun tryAutoRestoreIfEmpty(): Int = withContext(Dispatchers.IO) { vaultMutex.withLock {
        try {
            val currentServers = serverDao.getAllServersSync()
            val currentSubs = subscriptionDao.getAllSubscriptionsSync()
            if (currentServers.isNotEmpty() || currentSubs.isNotEmpty()) {
                // База не пуста: пропускаем лишние двойные fsync-записи при холодном старте, если сегодняшний снапшот уже актуален.
                val primaryExists = getVaultFile().isFile && getVaultFile().length() > 0L
                val todayDaily = File(getDailyBackupsDir(), "${currentDateKey()}.json")
                if (!primaryExists || !todayDaily.isFile || todayDaily.length() == 0L) {
                    backupLocked()
                }
                return@withLock 0
            }
            if (metadata.getBoolean("intentional_deletion", false)) return@withLock 0

            // 1. Попытка восстановить из основного vault-снапшота
            val primaryFile = getVaultFile()
            if (primaryFile.exists() || File(primaryFile.path + ".bak").exists()) {
                val res = restoreFromFileLocked(primaryFile, onlyIfEmpty = true)
                if (res.isSuccess && (res.getOrNull() ?: 0) > 0) {
                    val count = res.getOrNull() ?: 0
                    appLogManager.w(TAG, "🛡️ База данных была пуста. Автоматически восстановлено $count серверов из резервной автокопии!")
                    return@withLock count
                }
            }

            // 2. Если основной снапшот пуст/повреждён — проверяем ежедневные автобэкапы (до 7 дней)
            for (dailyFile in listDailyBackupFilesLocked()) {
                val res = restoreFromFileLocked(dailyFile, onlyIfEmpty = true)
                if (res.isSuccess && (res.getOrNull() ?: 0) > 0) {
                    val count = res.getOrNull() ?: 0
                    appLogManager.w(TAG, "🛡️ База данных была пуста. Автоматически восстановлено $count серверов из ежедневной копии ${dailyFile.name}!")
                    backupLocked()
                    return@withLock count
                }
            }

            // 3. Если автокопий нет (первый запуск после неудачной миграции), ищем последний рабочий xray_config.json
            val rescuedServer = rescueFromXrayConfig()
            if (rescuedServer != null) {
                val inserted = database.withTransaction {
                    if (serverDao.getAllServersSync().isNotEmpty()) false else {
                        serverDao.insertServer(rescuedServer.copy(isSelected = true)); true
                    }
                }
                if (!inserted) return@withLock 0
                appLogManager.w(TAG, "🛡️ База данных была пуста после обновления. Автоматически спасён и восстановлен рабочий узел: ${rescuedServer.name} (${rescuedServer.address}:${rescuedServer.port})")
                backupLocked()
                return@withLock 1
            }

            0
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка в tryAutoRestoreIfEmpty: ${e.message}", e)
            0
        }
    } }

    /**
     * Извлекает узел из последнего сохранённого xray_config.json, если база была стёрта.
     */
    private fun rescueFromXrayConfig(): ServerNode? {
        return try {
            val configFile = File(context.filesDir, "xray_config.json")
            if (!configFile.exists() || configFile.length() < 20L) return null

            val jsonContent = configFile.readText()
            val root = JsonParser.parseString(jsonContent).asJsonObject
            val outbounds = root.getAsJsonArray("outbounds") ?: return null

            for (elem in outbounds) {
                val out = elem.asJsonObject
                val tag = out.get("tag")?.asString ?: ""
                val protocol = out.get("protocol")?.asString?.lowercase() ?: ""

                if (tag == "proxy" || protocol in listOf("vless", "vmess", "trojan", "shadowsocks")) {
                    val settings = out.getAsJsonObject("settings")
                    var address = ""
                    var port = 443
                    var uuid = ""
                    var flow = ""
                    var encryption = "none"

                    if (settings != null && settings.has("vnext")) {
                        val vnext = settings.getAsJsonArray("vnext")
                        if (vnext.size() > 0) {
                            val target = vnext[0].asJsonObject
                            address = target.get("address")?.asString ?: ""
                            port = target.get("port")?.asInt ?: 443
                            val users = target.getAsJsonArray("users")
                            if (users != null && users.size() > 0) {
                                val user = users[0].asJsonObject
                                uuid = user.get("id")?.asString ?: ""
                                flow = user.get("flow")?.asString ?: ""
                                encryption = user.get("encryption")?.asString ?: "none"
                            }
                        }
                    }

                    if (address.isBlank()) continue

                    val stream = out.getAsJsonObject("streamSettings")
                    var network = "tcp"
                    var security = "none"
                    var sni = ""
                    var fingerprint = "chrome"
                    var publicKey = ""
                    var shortId = ""
                    var spiderX = ""
                    var path = ""
                    var host = ""
                    var mode = "auto"

                    if (stream != null) {
                        network = stream.get("network")?.asString ?: "tcp"
                        security = stream.get("security")?.asString ?: "none"

                        if (stream.has("realitySettings")) {
                            val r = stream.getAsJsonObject("realitySettings")
                            sni = r.get("serverName")?.asString ?: ""
                            fingerprint = r.get("fingerprint")?.asString ?: "chrome"
                            publicKey = r.get("publicKey")?.asString ?: ""
                            shortId = r.get("shortId")?.asString ?: ""
                            spiderX = r.get("spiderX")?.asString ?: ""
                        } else if (stream.has("tlsSettings")) {
                            val t = stream.getAsJsonObject("tlsSettings")
                            sni = t.get("serverName")?.asString ?: ""
                            fingerprint = t.get("fingerprint")?.asString ?: "chrome"
                        }

                        if (stream.has("wsSettings")) {
                            val w = stream.getAsJsonObject("wsSettings")
                            path = w.get("path")?.asString ?: ""
                            val headers = w.getAsJsonObject("headers")
                            host = headers?.get("Host")?.asString ?: ""
                        } else if (stream.has("xhttpSettings")) {
                            val x = stream.getAsJsonObject("xhttpSettings")
                            path = x.get("path")?.asString ?: ""
                            mode = x.get("mode")?.asString ?: "auto"
                            val headers = x.getAsJsonObject("headers")
                            host = headers?.get("Host")?.asString ?: ""
                        }
                    }

                    return ServerNode(
                        id = UUID.randomUUID().toString(),
                        name = "Восстановленный ($address)",
                        protocol = protocol,
                        address = address,
                        port = port,
                        uuid = uuid,
                        flow = flow,
                        encryption = encryption,
                        network = network,
                        security = security,
                        sni = sni,
                        fingerprint = fingerprint,
                        publicKey = publicKey,
                        shortId = shortId,
                        spiderX = spiderX,
                        path = path,
                        host = host,
                        mode = mode,
                        isSelected = true,
                        subId = "recovered",
                        subName = "Восстановленные"
                    )
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка извлечения узла из xray_config.json: ${e.message}", e)
            null
        }
    }
}
