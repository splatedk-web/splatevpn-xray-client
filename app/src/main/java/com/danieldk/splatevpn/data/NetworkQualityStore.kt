package com.danieldk.splatevpn.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.launch

/**
 * Compact per-network quality record persisted across app/service restarts and Wi-Fi <-> Cellular switches.
 * Keyed by [NetworkFingerprint] (e.g. wifi_<hash>, mobile_<mccmnc>) so returning to a known network
 * immediately restores proven fast nodes and their working DPI-bypass fragment profiles.
 */
data class PersistedNodeQuality(
    val serverId: String,
    val rttEwmaMs: Double,
    val jitterMs: Double,
    val reliability: Double,
    val trials: Int,
    val failures: Int,
    val lastSuccessWallMs: Long,
    val fragmentProfileId: String? = null
)

internal class NetworkQualityStore(
    private val prefs: SharedPreferences,
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val debouncePersistMs: Long = 0L
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        debouncePersistMs = 2_500L
    )

    private val lock = Any()
    private var pendingPersistJob: kotlinx.coroutines.Job? = null
    private val cache = linkedMapOf<String, LinkedHashMap<String, PersistedNodeQuality>>()
    private val networkLastTouched = linkedMapOf<String, Long>()
    private var loaded = false

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = prefs.getString(KEY_PAYLOAD, null) ?: return
        val now = wallClockMs()
        runCatching {
            val root = JsonParser.parseString(raw).asJsonObject
            val networks = root.getAsJsonObject("networks") ?: return@runCatching
            for (fp in networks.keySet()) {
                val netObj = networks.getAsJsonObject(fp) ?: continue
                val touched = netObj.get("touched")?.asLong ?: 0L
                if (now - touched > NETWORK_TTL_MS || now < touched - 86_400_000L) continue
                val nodesArr = netObj.getAsJsonArray("nodes") ?: continue
                val map = LinkedHashMap<String, PersistedNodeQuality>()
                for (el in nodesArr) {
                    val obj = el.asJsonObject
                    val id = obj.get("id")?.asString?.takeIf { it.isNotBlank() } ?: continue
                    val lastSuccess = obj.get("ls")?.asLong ?: 0L
                    if (lastSuccess > 0L && now - lastSuccess > NETWORK_TTL_MS) continue
                    map[id] = PersistedNodeQuality(
                        serverId = id,
                        rttEwmaMs = obj.get("rtt")?.asDouble ?: 0.0,
                        jitterMs = obj.get("jit")?.asDouble ?: 0.0,
                        reliability = (obj.get("rel")?.asDouble ?: 0.75).coerceIn(0.02, 1.0),
                        trials = (obj.get("tr")?.asInt ?: 0).coerceAtLeast(0),
                        failures = (obj.get("fl")?.asInt ?: 0).coerceIn(0, 5),
                        lastSuccessWallMs = lastSuccess,
                        fragmentProfileId = obj.get("fp")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                    )
                }
                if (map.isNotEmpty()) {
                    cache[fp] = map
                    networkLastTouched[fp] = touched
                }
            }
        }
    }

    fun snapshotForNetwork(fingerprint: String): Map<String, PersistedNodeQuality> = synchronized(lock) {
        if (fingerprint.isBlank() || fingerprint == "none") return emptyMap()
        ensureLoadedLocked()
        val now = wallClockMs()
        val map = cache[fingerprint] ?: return emptyMap()
        map.filterValues { it.lastSuccessWallMs == 0L || now - it.lastSuccessWallMs <= NETWORK_TTL_MS }
    }

    fun upsert(fingerprint: String, record: PersistedNodeQuality) {
        if (fingerprint.isBlank() || fingerprint == "none" || record.serverId.isBlank()) return
        synchronized(lock) {
            ensureLoadedLocked()
            val now = wallClockMs()
            val map = cache.getOrPut(fingerprint) { LinkedHashMap() }
            map[record.serverId] = record.copy(
                fragmentProfileId = record.fragmentProfileId ?: map[record.serverId]?.fragmentProfileId
            )
            networkLastTouched[fingerprint] = now
            pruneLocked(now)
            persistLocked()
        }
    }

    fun updateFragmentProfile(fingerprint: String, serverId: String, profileId: String) {
        if (fingerprint.isBlank() || fingerprint == "none" || serverId.isBlank() || profileId.isBlank()) return
        synchronized(lock) {
            ensureLoadedLocked()
            val now = wallClockMs()
            val map = cache.getOrPut(fingerprint) { LinkedHashMap() }
            val existing = map[serverId]
            map[serverId] = existing?.copy(fragmentProfileId = profileId)
                ?: PersistedNodeQuality(
                    serverId = serverId,
                    rttEwmaMs = 0.0,
                    jitterMs = 0.0,
                    reliability = 0.75,
                    trials = 1,
                    failures = 0,
                    lastSuccessWallMs = now,
                    fragmentProfileId = profileId
                )
            networkLastTouched[fingerprint] = now
            pruneLocked(now)
            persistLocked()
        }
    }

    fun forget(serverId: String) = synchronized(lock) {
        ensureLoadedLocked()
        var changed = false
        for (records in cache.values) if (records.remove(serverId) != null) changed = true
        if (changed) persistLocked()
    }

    fun clear() = synchronized(lock) {
        cache.clear()
        networkLastTouched.clear()
        loaded = true
        prefs.edit().remove(KEY_PAYLOAD).apply()
    }

    private fun pruneLocked(now: Long) {
        val expiredNetworks = networkLastTouched.filterValues { now - it > NETWORK_TTL_MS }.keys.toList()
        expiredNetworks.forEach {
            cache.remove(it)
            networkLastTouched.remove(it)
        }
        if (cache.size > MAX_NETWORKS) {
            val victims = networkLastTouched.entries.sortedBy { it.value }.take(cache.size - MAX_NETWORKS)
            victims.forEach { (fp, _) ->
                cache.remove(fp)
                networkLastTouched.remove(fp)
            }
        }
        cache.values.forEach { map ->
            if (map.size > MAX_NODES_PER_NETWORK) {
                val drop = map.entries
                    .sortedBy { it.value.lastSuccessWallMs }
                    .take(map.size - MAX_NODES_PER_NETWORK)
                drop.forEach { map.remove(it.key) }
            }
        }
    }

    private fun persistLocked() {
        if (debouncePersistMs <= 0L) {
            writeSnapshotLocked()
            return
        }
        pendingPersistJob?.cancel()
        pendingPersistJob = com.danieldk.splatevpn.di.SharedNetworkPools.applicationScope.launch {
            kotlinx.coroutines.delay(debouncePersistMs)
            synchronized(lock) { writeSnapshotLocked() }
        }
    }

    private fun writeSnapshotLocked() {
        val networksObj = JsonObject()
        for ((fp, map) in cache) {
            val arr = JsonArray()
            for (rec in map.values) {
                arr.add(JsonObject().apply {
                    addProperty("id", rec.serverId)
                    addProperty("rtt", rec.rttEwmaMs)
                    addProperty("jit", rec.jitterMs)
                    addProperty("rel", rec.reliability)
                    addProperty("tr", rec.trials)
                    addProperty("fl", rec.failures)
                    addProperty("ls", rec.lastSuccessWallMs)
                    if (!rec.fragmentProfileId.isNullOrBlank()) addProperty("fp", rec.fragmentProfileId)
                })
            }
            networksObj.add(fp, JsonObject().apply {
                addProperty("touched", networkLastTouched[fp] ?: wallClockMs())
                add("nodes", arr)
            })
        }
        val root = JsonObject().apply { add("networks", networksObj) }
        prefs.edit().putString(KEY_PAYLOAD, root.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "splate_balancer_quality_v1"
        private const val KEY_PAYLOAD = "network_quality_json"
        const val MAX_NETWORKS = 5
        const val MAX_NODES_PER_NETWORK = 256
        const val NETWORK_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    }
}
