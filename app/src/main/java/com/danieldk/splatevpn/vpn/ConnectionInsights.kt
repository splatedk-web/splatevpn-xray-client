package com.danieldk.splatevpn.vpn

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class LinkHistory(
    val samples: List<Long> = emptyList(),
    val mtu: Int = 0,
    val confirmed: Long = 0
) {
    val good get() = samples.filter { it > 0 }
    val median get() = good.sorted().let { it.getOrNull(it.size / 2) }
    val jitter get() = good.zipWithNext { a, b -> kotlin.math.abs(a - b) }
        .takeIf { it.isNotEmpty() }?.average()?.toLong()
    fun automaticMtu(link: Int, now: Long): Int {
        val ceiling = if (link > 0) (link - 100).coerceIn(1280, 1400) else 1400
        return if (mtu in 1280..ceiling && now - confirmed in 0..86_400_000L) mtu else ceiling
    }
    fun sample(ms: Long) = copy(samples = (samples + ms).takeLast(32))
}

internal data class ResolverHistory(val samples: List<Long>) {
    val cost: Long get() = samples.map { if (it < 0) 5000L else it }.average().toLong()
    val success: Int get() = samples.count { it > 0 } * 100 / samples.size.coerceAtLeast(1)
}

internal data class ExitStatus(val slot: String, val tag: String, val name: String?, val delay: Long?, val fallback: Boolean)
internal data class Decision(val time: Long, val ru: String, val en: String)
internal data class LinkStatus(val key: String = "", val mtu: Int = 0, val dns: String = "",
    val routes: Int = 0, val failed: Int = 0, val history: LinkHistory = LinkHistory())

internal class ConnectionInsights(context: Context, store: String = "link_history_v1") {
    private val prefs by lazy { context.getSharedPreferences(store, Context.MODE_PRIVATE) }
    private val resolverPrefs by lazy { context.getSharedPreferences(store + "_dns", Context.MODE_PRIVATE) }
    val resolvers = MutableStateFlow<Map<String, ResolverHistory>>(emptyMap())

    @Synchronized fun resolverSample(provider: String, result: Long?) {
        val key = link.value.key
        if (key.isBlank() || com.danieldk.splatevpn.data.DnsProviderCatalog.standard.none { it.key == provider }) return
        val samples = (resolvers.value[provider]?.samples.orEmpty() + (result ?: -1L)).takeLast(48)
        resolvers.value = resolvers.value + (provider to ResolverHistory(samples))
        if (key.startsWith("session_")) return
        val id = "$key/$provider"
        val edit = resolverPrefs.edit()
        (resolverPrefs.all - id).entries.sortedBy { (it.value as? String)?.substringBefore(",")?.toLongOrNull() ?: 0 }
            .dropLast(79).forEach { edit.remove(it.key) }
        edit.putString(id, (listOf(System.currentTimeMillis()) + samples).joinToString(",")).apply()
    }

    private fun restoreResolvers(key: String) {
        resolvers.value = if (key.startsWith("session_")) emptyMap() else
            com.danieldk.splatevpn.data.DnsProviderCatalog.standard.mapNotNull { endpoint ->
                val data = resolverPrefs.getString("$key/${endpoint.key}", null)?.split(",") ?: return@mapNotNull null
                val stamp = data.first().toLongOrNull() ?: return@mapNotNull null
                if (System.currentTimeMillis() - stamp !in 0..604_800_000L) return@mapNotNull null
                val values = data.drop(1).mapNotNull { it.toLongOrNull() }.takeLast(48)
                if (values.isEmpty()) null else endpoint.key to ResolverHistory(values)
            }.toMap()
    }

    val physical = MutableStateFlow<Map<String, UplinkSample>>(emptyMap())
    val payloadDrops = MutableStateFlow(0)
    val exits = MutableStateFlow(emptyList<ExitStatus>())
    val dnsMs = MutableStateFlow<Long?>(null)
    private val _link = MutableStateFlow(LinkStatus())
    val link = _link.asStateFlow()
    private val _events = MutableStateFlow(emptyList<Decision>())
    val events = _events.asStateFlow()

    @Synchronized fun note(ru: String, en: String) {
        _events.value = (listOf(Decision(System.currentTimeMillis(), ru, en)) + _events.value).take(40)
    }

    @Synchronized fun history(key: String): LinkHistory {
        if (key == link.value.key) return link.value.history
        if (key.startsWith("session_")) return LinkHistory()
        return runCatching {
            val parts = prefs.getString(key, null)?.split(",") ?: return LinkHistory()
            if (System.currentTimeMillis() - parts[0].toLong() !in 0..604_800_000L) return LinkHistory()
            LinkHistory(parts.drop(3).takeLast(32).map { it.toLong() }, parts[1].toInt(), parts[2].toLong())
        }.getOrDefault(LinkHistory())
    }

    @Synchronized fun applied(key: String, mtu: Int, dns: String, routes: Int, failed: Int) {
        val old = link.value
        if (old.key != key || old.dns != dns) dnsMs.value = null
        _link.value = LinkStatus(key, mtu, dns, routes, failed, history(key))
        val kind = key.removePrefix("session_").substringBefore("_")
        if (key != old.key) {
            payloadDrops.value = 0
            restoreResolvers(key)
        }
        if (key != old.key) note("Сеть · $kind", "Network · $kind")
        if (mtu != old.mtu) note("Применён MTU $mtu", "Applied MTU $mtu")
        if (dns != old.dns) note("Применён DNS · $dns", "Applied DNS · $dns")
        if (routes != old.routes || failed != old.failed)
            note("Multi-Egress · правил $routes, на резерве $failed", "Multi-Egress · $routes rules, $failed on fallback")
    }

    @Synchronized fun update(ms: Long? = null, mtu: Int? = null) {
        val state = link.value
        if (state.key.isEmpty()) return
        val now = System.currentTimeMillis()
        val next = when {
            mtu != null -> state.history.copy(mtu = mtu, confirmed = now)
            ms != null -> state.history.sample(ms)
            else -> return
        }
        _link.value = state.copy(history = next)
        if (state.key.startsWith("session_")) return
        val edit = prefs.edit()
        val entries = prefs.all - state.key
        entries.entries.sortedBy { (it.value as? String)?.substringBefore(",")?.toLongOrNull() ?: 0 }
            .dropLast(15).forEach { edit.remove(it.key) }
        edit.putString(state.key, (listOf(now, next.mtu.toLong(), next.confirmed) + next.samples).joinToString(",")).apply()
    }

    @Synchronized fun clear() {
        prefs.edit().clear().apply()
        resolverPrefs.edit().clear().apply()
        resolvers.value = emptyMap()
        physical.value = emptyMap()
        _events.value = emptyList()
        _link.value = link.value.copy(history = LinkHistory())
    }

    @Synchronized fun disconnect() {
        if (link.value.key.isNotBlank()) note("VPN отключён", "VPN disconnected")
        physical.value = emptyMap()
        payloadDrops.value = 0
        resolvers.value = emptyMap()
        exits.value = emptyList()
        _link.value = LinkStatus()
    }
}

internal class MtuBackoff {
    private val errors = ArrayDeque<Long>()
    private var lastDrop: Long? = null
    var limit = 1500
        private set

    fun onStall(now: Long, applied: Int): Boolean {
        if (applied <= 1280 || lastDrop?.let { now - it < 60_000 } == true) return false
        errors.clear()
        lastDrop = now
        limit = (applied - 60).coerceAtLeast(1280)
        return true
    }

    fun onError(now: Long, applied: Int): Boolean {
        if (applied <= 1280 || lastDrop?.let { now - it < 60_000 } == true) return false
        while (errors.isNotEmpty() && now - errors.first() > 30_000) errors.removeFirst()
        errors.addLast(now)
        return errors.size >= 3 && onStall(now, applied)
    }
}
