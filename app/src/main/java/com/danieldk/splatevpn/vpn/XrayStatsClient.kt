package com.danieldk.splatevpn.vpn

import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

data class OutboundTrafficStats(
    val tag: String,
    val uplinkBytes: Long = 0L,
    val downlinkBytes: Long = 0L
) {
    val totalBytes: Long get() = uplinkBytes + downlinkBytes
}

/**
 * Lightweight client for Xray's native StatsService gRPC API invoked via the bundled `libxray.so` binary.
 * Tracks exact per-outbound uplink/downlink bytes (`proxy`, `direct`, `block`, Multi-Egress tags, hot-standby tags)
 * with zero extra gRPC/protobuf runtime dependencies.
 */
object XrayStatsClient {

    /**
     * Parses JSON produced by `xray api statsquery --server=127.0.0.1:<port> -pattern outbound>>>`.
     * Example entry: `{"name":"outbound>>>proxy>>>traffic>>>downlink","value":123456}`.
     */
    fun parseStatsQueryJson(rawJson: String): Map<String, OutboundTrafficStats> {
        if (rawJson.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, OutboundTrafficStats>()
        runCatching {
            val root = JsonParser.parseString(rawJson).asJsonObject
            val stats = root.getAsJsonArray("stat") ?: return@runCatching
            for (el in stats) {
                val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                val value = obj.get("value")?.takeIf { it.isJsonPrimitive }?.let { prim ->
                    runCatching { prim.asLong }.getOrDefault(0L)
                } ?: 0L
                val parts = name.split(">>>")
                if (parts.size == 4 && parts[0] == "outbound" && parts[2] == "traffic") {
                    val tag = parts[1]
                    val direction = parts[3]
                    val prev = result[tag] ?: OutboundTrafficStats(tag)
                    result[tag] = when (direction) {
                        "uplink" -> prev.copy(uplinkBytes = value.coerceAtLeast(0L))
                        "downlink" -> prev.copy(downlinkBytes = value.coerceAtLeast(0L))
                        else -> prev
                    }
                }
            }
        }
        return result
    }

    suspend fun queryOutboundStats(
        xrayBinary: File,
        apiPort: Int,
        timeoutMs: Long = 2_000L
    ): Map<String, OutboundTrafficStats> = withContext(Dispatchers.IO) {
        if (!xrayBinary.exists() || apiPort !in 1..65535) return@withContext emptyMap()
        var proc: Process? = null
        try {
            val pb = ProcessBuilder(
                xrayBinary.absolutePath,
                "api",
                "statsquery",
                "--server=127.0.0.1:$apiPort",
                "-pattern",
                "outbound>>>"
            )
            pb.environment()["GOMAXPROCS"] = "1"
            pb.environment()["GOMEMLIMIT"] = "16MiB"
            pb.redirectErrorStream(true)
            proc = pb.start()
            val p = proc
            // Drain stdout concurrently with waitFor() so >64 KiB JSON never deadlocks the pipe buffer.
            val outputDeferred = async(Dispatchers.IO) {
                runCatching { p.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            }
            val finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                p.destroyForcibly()
                outputDeferred.cancel()
                return@withContext emptyMap()
            }
            if (p.exitValue() != 0) {
                outputDeferred.cancel()
                return@withContext emptyMap()
            }
            val output = outputDeferred.await()
            parseStatsQueryJson(output)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        } finally {
            proc?.let { p ->
                runCatching { if (p.isAlive) p.destroyForcibly() }
                runCatching { p.inputStream.close() }
                runCatching { p.outputStream.close() }
                runCatching { p.errorStream.close() }
            }
        }
    }
}
