package com.danieldk.splatevpn.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.vpn.LocalProxyAccess
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import kotlin.coroutines.coroutineContext

enum class GeoDataResult { UPDATED, CURRENT, ROLLED_BACK, NO_PREVIOUS, FAILED }
enum class GeoDataFailure { WIFI_REQUIRED, VPN_REQUIRED }

data class GeoDataStatus(val revision: String, val checkedAt: Long = 0, val error: Boolean = false,
    val result: GeoDataResult? = null, val busy: Boolean = false, val failure: GeoDataFailure? = null)

private const val GEO_RELEASES = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases"
private class GeoDataHttpException(val code: Int, val retryAfter: String?) : IOException("Geodata source returned HTTP $code")
private class GeoDataVpnRequired : IOException("Geodata downloads require an active VPN")

/** Only an atomic pointer is mutable; both databases are published as a validated pair. */
@Singleton
class GeoDataRepository @Inject constructor(@ApplicationContext private val context: Context,
    private val adFilters: AdFilterRepository? = null) {
    private val root = File(context.filesDir, "geodata-versions").apply { mkdirs() }
    private val pointer = AtomicFile(File(root, "active"))
    private val pointerLock = Any()
    private val prefs = context.getSharedPreferences("geodata_updates", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    @Volatile private var inUse: String? = null
    private val client by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .callTimeout(90, TimeUnit.SECONDS)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                check(chain.request().url.isHttps) { "HTTPS required" }
                chain.proceed(chain.request())
            }.build()
    }
    private val _status = MutableStateFlow(GeoDataStatus(currentRevision(), prefs.getLong("checked", 0)))
    val status = _status.asStateFlow()

    private fun selected(): File? = synchronized(pointerLock) { runCatching {
        val name = pointer.openRead().use { it.readBytes().toString(Charsets.UTF_8) }
        require(name.matches(Regex("[0-9]{12}-[a-f0-9-]{36}")))
        File(root, name).takeIf { directory ->
            name.substringBefore('-') >= SplateConstants.GEO_DATA_REVISION &&
                listOf("geoip.dat", "geosite.dat").all { File(directory, it).length() > 0 }
        }
    }.getOrNull() }
    fun currentRevision(): String = selected()?.name?.substringBefore('-') ?: SplateConstants.GEO_DATA_REVISION
    @Synchronized fun assetDirectory(): File {
        val directory = selected() ?: return context.filesDir
        inUse = directory.name
        // User-compiled ad rules share Xray's asset namespace with the geo databases.
        adFilters?.copyCompiledTo(directory)
        return directory
    }

    suspend fun refresh(): Boolean = refresh(client)

    internal suspend fun refresh(transport: OkHttpClient): Boolean = withContext(Dispatchers.IO) { mutex.withLock {
        var staging: File? = null
        _status.value = _status.value.copy(busy = true, error = false, result = null, failure = null)
        try {
            NetworkAccessPolicy.requireUpdates(context)
            val revision = latestRevision(transport)
            val checked = System.currentTimeMillis()
            val updated = revision > currentRevision()
            if (updated) {
                val directory = File(root, "$revision-${UUID.randomUUID()}").apply { check(mkdir()) }
                staging = directory
                val base = "$GEO_RELEASES/download/$revision"
                for (name in listOf("geoip.dat", "geosite.dat")) {
                    val hash = fetch(transport, "$base/$name.sha256sum", 4096).toString(Charsets.UTF_8)
                        .trim().takeWhile { !it.isWhitespace() }
                    require(hash.matches(Regex("[a-fA-F0-9]{64}")))
                    val targetFile = File(directory, name)
                    val digest = fetchToFileWithSha256(transport, "$base/$name", targetFile, 64 * 1024 * 1024)
                    require(digest.equals(hash, true)) { "Geodata checksum mismatch" }
                }
                validate(directory)
                coroutineContext.ensureActive()
                val previous = selected()?.name.orEmpty()
                check(prefs.edit().putString("previous", previous).commit())
                publish(directory.name)
                staging = null
                val keep = setOf(directory.name, previous, inUse)
                root.listFiles()?.filter { it.isDirectory && it.name.matches(Regex("[0-9]{12}-[a-f0-9-]{36}")) && it.name !in keep }
                    ?.forEach { obsolete -> if (obsolete.canonicalFile.parentFile == root.canonicalFile) obsolete.deleteRecursively() }
            }
            prefs.edit().putLong("checked", checked).apply()
            _status.value = GeoDataStatus(currentRevision(), checked, result = if (updated) GeoDataResult.UPDATED else GeoDataResult.CURRENT)
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            val failure = when (error) {
                is WifiRequiredException -> GeoDataFailure.WIFI_REQUIRED
                is GeoDataVpnRequired -> GeoDataFailure.VPN_REQUIRED
                else -> null
            }
            if (failure == null) Log.w("GeoData", "Update failed", error)
            _status.value = _status.value.copy(error = true, result = GeoDataResult.FAILED, failure = failure)
            false
        } finally { staging?.deleteRecursively(); _status.value = _status.value.copy(busy = false) }
    } }

    suspend fun rollback() = withContext(Dispatchers.IO) { mutex.withLock {
        _status.value = _status.value.copy(busy = true, error = false, result = null, failure = null)
        try {
            if (!prefs.contains("previous")) {
                _status.value = _status.value.copy(result = GeoDataResult.NO_PREVIOUS)
                return@withLock
            }
            val previous = prefs.getString("previous", "").orEmpty()
            if (previous.isEmpty()) {
                synchronized(pointerLock) { pointer.delete() }
            } else {
                require(previous.matches(Regex("[0-9]{12}-[a-f0-9-]{36}")))
                val directory = File(root, previous)
                check(directory.isDirectory)
                validate(directory)
                publish(previous)
            }
            prefs.edit().remove("previous").apply()
            _status.value = GeoDataStatus(currentRevision(), result = GeoDataResult.ROLLED_BACK)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("GeoData", "Rollback failed", error)
            _status.value = _status.value.copy(error = true, result = GeoDataResult.FAILED)
        } finally {
            _status.value = _status.value.copy(busy = false)
        }
    } }

    private fun publish(name: String) = synchronized(pointerLock) {
        val stream = pointer.startWrite()
        try { stream.write(name.toByteArray()); pointer.finishWrite(stream) }
        catch (error: Exception) { pointer.failWrite(stream); throw error }
    }
    private suspend fun latestRevision(transport: OkHttpClient): String {
        val latest = "$GEO_RELEASES/latest".toHttpUrl()
        val request = Request.Builder().url(latest).head().build()
        return consume(transport, request, followRedirects = false) { response ->
            check(response.isRedirect) { "Latest release did not redirect to a version" }
            val target = requireNotNull(response.header("Location")?.let(latest::resolve))
            val revision = target.pathSegments.last()
            require(target.isHttps && target.host == latest.host && target.port == latest.port &&
                target.pathSegments == latest.pathSegments.dropLast(1) + listOf("tag", revision) &&
                revision.matches(Regex("[0-9]{12}"))) { "Unexpected geodata release URL" }
            revision
        }
    }

    private suspend fun <T> consume(
        transport: OkHttpClient, request: Request, followRedirects: Boolean = true, read: (Response) -> T
    ): T {
        var attempt = 1
        while (true) {
            coroutineContext.ensureActive()
            val viaVpn = context.getSharedPreferences("splate_prefs", Context.MODE_PRIVATE)
                .getBoolean("source_downloads_via_vpn", false)
            try {
                return NetworkAccessPolicy.withUpdates(context) {
                    if (viaVpn && !LocalProxyAccess.isAvailable) throw GeoDataVpnRequired()
                    val route = if (viaVpn) LocalProxyAccess.socksClient(transport, requireRunningVpn = true) else transport
                    val download = if (followRedirects) route else route.newBuilder().followRedirects(false).build()
                    download.newAsyncCall(request.newBuilder().header("User-Agent", "SplateVPN-Geodata").build())
                        .awaitConsumedResponse { response ->
                            if (!response.isSuccessful && (followRedirects || !response.isRedirect)) {
                                throw GeoDataHttpException(response.code, response.header("Retry-After"))
                            }
                            read(response)
                        }
                }
            } catch (error: IOException) {
                if (error is WifiRequiredException || error is GeoDataVpnRequired) throw error
                if (viaVpn && !LocalProxyAccess.isAvailable) throw GeoDataVpnRequired()
                val retryable = when (error) {
                    is GeoDataHttpException -> error.retryAfter == null && (error.code == 408 || error.code in 500..599)
                    is SSLException -> false
                    else -> true
                }
                if (!retryable || attempt == 2) throw error
                delay(600)
                attempt++
            }
        }
    }

    private suspend fun fetchToFileWithSha256(transport: OkHttpClient, url: String, destination: File, limit: Int): String {
        val operationContext = coroutineContext
        return consume(transport, Request.Builder().url(url).build()) { response ->
            val body = requireNotNull(response.body)
            require(body.contentLength() <= limit)
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            body.byteStream().use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        operationContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        require(total <= limit)
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private suspend fun fetch(transport: OkHttpClient, url: String, limit: Int): ByteArray {
        val operationContext = coroutineContext
        return consume(transport, Request.Builder().url(url).build()) { response ->
            val body = requireNotNull(response.body)
            require(body.contentLength() <= limit)
            body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    operationContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    require(out.size().toLong() + read <= limit)
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        }
    }
    internal fun validate(directory: File) {
        val domains = RoutingRegion.entries.flatMap { it.domains }.joinToString(",") { "\"$it\"" }
        val ips = RoutingRegion.entries.mapNotNull { it.geoIp }.joinToString(",") { "\"$it\"" }
        val config = File(directory, "check.json").apply { writeText("""{"log":{"loglevel":"error"},"outbounds":[{"tag":"direct","protocol":"freedom"}],"routing":{"rules":[{"type":"field","outboundTag":"direct","domain":[$domains]},{"type":"field","outboundTag":"direct","ip":[$ips]}]}}""") }
        val binary = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
        check(binary.isFile)
        val process = ProcessBuilder(binary.absolutePath, "run", "-test", "-c", config.absolutePath)
            .apply { environment()["XRAY_LOCATION_ASSET"] = directory.absolutePath }
            .redirectErrorStream(true).redirectOutput(File(directory, "check.log")).start()
        try { check(process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0) { "Xray rejected geodata" } }
        finally { process.destroyForcibly(); config.delete(); File(directory, "check.log").delete() }
    }
}
