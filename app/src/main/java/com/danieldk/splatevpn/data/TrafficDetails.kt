package com.danieldk.splatevpn.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.danieldk.splatevpn.vpn.SplateTunBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class TrafficPoint(val time: Long, val rx: Long, val tx: Long, val ms: Long, val pingSum: Long, val pings: Long)
internal data class TrafficEntry(val label: String, val rx: Long, val tx: Long, val time: Long = 0, val end: Long = 0)
internal data class TrafficRoute(val time: Long, val destination: String, val route: String)
internal data class TrafficReport(
    val points: List<TrafficPoint> = emptyList(), val servers: List<TrafficEntry> = emptyList(),
    val sessions: List<TrafficEntry> = emptyList(), val apps: List<TrafficEntry> = emptyList(),
    val hosts: List<TrafficEntry> = emptyList(), val routes: List<TrafficRoute> = emptyList()
)

private class HistoryDb(context: Context) : SQLiteOpenHelper(context, "traffic_details.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE samples(hour INTEGER, session INTEGER, server TEXT, start INTEGER, end INTEGER, rx INTEGER, tx INTEGER, ms INTEGER, ping INTEGER, n INTEGER, PRIMARY KEY(hour,session,server))")
        db.execSQL("CREATE TABLE totals(day INTEGER, kind INTEGER, label TEXT, rx INTEGER, tx INTEGER, PRIMARY KEY(day,kind,label))")
        db.execSQL("CREATE TABLE routes(time INTEGER, destination TEXT, route TEXT)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown traffic schema")
}

private data class FlowKey(val proto: Int, val local: Int, val remote: String, val port: Int)
private data class Bucket(val hour: Long, val session: Long, val server: String)
private data class Total(val day: Long, val kind: Int, val label: String)
private class Bytes(val start: Long) {
    var end = start
    var rx = 0L
    var tx = 0L
    var ms = 0L
    var ping = 0L
    var n = 0L
    fun add(down: Long, up: Long) { rx += down; tx += up }
}

@Singleton
class TrafficDetails @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("traffic_history", Context.MODE_PRIVATE)
    private val db = HistoryDb(context)
    private val _enabled = MutableStateFlow(prefs.getBoolean("details", false))
    val enabled = _enabled.asStateFlow()
    private val routeByEndpoint = android.util.LruCache<String, Pair<Long, String>>(2048)
    private val _directions = MutableStateFlow<Map<String, Long>>(emptyMap())
    internal val directions = _directions.asStateFlow()
    private var directionSession = 0L
    private val owners = android.util.LruCache<FlowKey, String>(4096)
    private val buffer by lazy { ByteBuffer.allocateDirect(2048 * 40).order(ByteOrder.nativeOrder()) }
    private val samples = mutableMapOf<Bucket, Bytes>()
    private val totals = mutableMapOf<Total, Bytes>()
    private val routes = java.util.concurrent.ArrayBlockingQueue<TrafficRoute>(512)
    private var lastWrite = 0L
    private var lastCleanup = 0L
    private var collecting = false

    fun owner(protocol: Int, localPort: Int, remote: String, port: Int, name: String) {
        if (enabled.value) owners.put(FlowKey(protocol, localPort, remote, port), name.take(128))
    }

    internal fun route(time: Long, destination: String, tag: String) {
        if (!enabled.value) return
        val endpoint = destination.lowercase()
        synchronized(routeByEndpoint) {
            val last = routeByEndpoint.get(endpoint)
            // Do not credit ambiguous destinations shared by different rules to either one.
            val unique = last == null || time - last.first !in 0..60_000 || last.second == tag
            routeByEndpoint.put(endpoint, time to if (unique) tag else "")
        }
        val item = TrafficRoute(time, destination.take(270), tag.take(100))
        if (!routes.offer(item)) { routes.poll(); routes.offer(item) }
    }

    @Synchronized fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean("details", value).apply()
        if (!value) clearPrivate()
    }

    private fun clearPrivate() {
        owners.evictAll()
        routeByEndpoint.evictAll()
        _directions.value = emptyMap()
        routes.clear()
        totals.clear()
        if (collecting) SplateTunBridge.drainTraffic(null)
        collecting = false
        db.writableDatabase.delete("totals", null, null)
        db.writableDatabase.delete("routes", null, null)
    }

    @Synchronized fun clear() {
        samples.clear()
        clearPrivate()
        db.writableDatabase.delete("samples", null, null)
    }

    @Synchronized fun record(now: Long, elapsed: Long, rx: Long, tx: Long, ping: Long, session: Long,
                             server: String, resolve: (String) -> String) {
        val zone = ZoneId.systemDefault()
        val end = Instant.ofEpochMilli(now - 1).atZone(zone)
        val hour = end.truncatedTo(java.time.temporal.ChronoUnit.HOURS).toInstant().toEpochMilli()
        val span = elapsed.coerceAtLeast(1)
        val earlier = (hour - (now - span)).coerceIn(0, span)
        fun add(at: Long, from: Long, until: Long, down: Long, up: Long) {
            val bucket = Bucket(at, session, server.take(128))
            val item = samples.getOrPut(bucket) { Bytes(from) }
            item.end = until
            item.add(down, up)
            item.ms += until - from
            if (ping > 0) { item.ping += ping * (until - from); item.n += until - from }
        }
        val prevRx = (rx.toDouble() * earlier / span).toLong()
        val prevTx = (tx.toDouble() * earlier / span).toLong()
        if (earlier > 0) add(hour - 3600000, now - span, hour, prevRx, prevTx)
        add(hour, now - span + earlier, now, rx - prevRx, tx - prevTx)
        if (enabled.value) {
            if (directionSession != session) {
                _directions.value = emptyMap()
                if (directionSession != 0L) routeByEndpoint.evictAll()
                directionSession = session
            }
            val counts = _directions.value.toMutableMap()
            collecting = true
            buffer.clear()
            buffer.limit(SplateTunBridge.drainTraffic(buffer))
            val day = end.toLocalDate().toEpochDay()
            while (buffer.remaining() >= 40) {
                val down = buffer.long
                val up = buffer.long
                val address = ByteArray(16)
                buffer.get(address)
                fun unsigned() = buffer.get().toInt() and 255
                val local = unsigned() * 256 + unsigned()
                val port = unsigned() * 256 + unsigned()
                val family = unsigned()
                val proto = unsigned()
                buffer.short
                val ip = InetAddress.getByAddress(if (family == 4) address.copyOf(4) else address).hostAddress ?: continue
                val app = owners.get(FlowKey(proto, local, ip, port)).orEmpty()
                totals.getOrPut(Total(day, 0, app)) { Bytes(now) }.add(down, up)
                val host = resolve(ip).take(253)
                totals.getOrPut(Total(day, 1, host)) { Bytes(now) }.add(down, up)
                val protocol = if (proto == 17) "udp" else "tcp"
                val match = routeByEndpoint.get("$protocol ${host.lowercase()}:$port")
                if (match != null && now - match.first in 0..60_000 && match.second.isNotBlank() &&
                    (match.second.endsWith("-egress") || match.second.startsWith("dedicated-server-"))) {
                    counts[match.second] = (counts[match.second] ?: 0L) + up + down
                }
            }
            _directions.value = counts
        }
        if (now - lastWrite >= 15000 || now < lastWrite || totals.size > 2048) flush()
    }

    @Synchronized fun flush() {
        if (samples.isEmpty() && totals.isEmpty() && routes.isEmpty()) return
        val sql = db.writableDatabase
        val now = System.currentTimeMillis()
        val events = mutableListOf<TrafficRoute>()
        if (enabled.value) routes.drainTo(events) else routes.clear()
        sql.beginTransaction()
        try {
            for ((k, v) in samples) {
                val keys = arrayOf<Any>(k.hour, k.session, k.server)
                sql.execSQL("INSERT OR IGNORE INTO samples VALUES(?,?,?,?,?,0,0,0,0,0)", arrayOf(*keys, v.start, v.end))
                sql.execSQL("UPDATE samples SET end=?,rx=rx+?,tx=tx+?,ms=ms+?,ping=ping+?,n=n+? WHERE hour=? AND session=? AND server=?",
                    arrayOf(v.end, v.rx, v.tx, v.ms, v.ping, v.n, *keys))
            }
            for ((k, v) in totals) {
                val keys = arrayOf<Any>(k.day, k.kind, k.label)
                sql.execSQL("INSERT OR IGNORE INTO totals VALUES(?,?,?,0,0)", keys)
                sql.execSQL("UPDATE totals SET rx=rx+?,tx=tx+? WHERE day=? AND kind=? AND label=?", arrayOf(v.rx, v.tx, *keys))
            }
            events.forEach { sql.execSQL("INSERT INTO routes VALUES(?,?,?)", arrayOf<Any>(it.time, it.destination, it.route)) }
            if (events.isNotEmpty()) sql.execSQL("DELETE FROM routes WHERE rowid <= (SELECT MAX(rowid)-2000 FROM routes)")
            if (now - lastCleanup > 3600000 || now < lastCleanup) {
                val cutoff = LocalDate.now().minusDays(34)
                val first = cutoff.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli().toString()
                sql.delete("samples", "hour < ?", arrayOf(first))
                sql.delete("routes", "time < ?", arrayOf(first))
                sql.delete("totals", "day < ?", arrayOf(cutoff.toEpochDay().toString()))
                sql.execSQL("DELETE FROM totals WHERE rowid <= (SELECT MAX(rowid)-50000 FROM totals)")
                lastCleanup = now
            }
            sql.setTransactionSuccessful()
        } finally { sql.endTransaction() }
        lastWrite = now
        totals.clear()
        samples.clear()
    }

    @Synchronized internal fun report(first: LocalDate, last: LocalDate): TrafficReport {
        flush()
        val zone = ZoneId.systemDefault()
        val times = arrayOf(first.atStartOfDay(zone).toInstant().toEpochMilli().toString(),
            last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli().toString())
        val days = arrayOf(first.toEpochDay().toString(), last.toEpochDay().toString())
        fun <T> query(sql: String, args: Array<String>, row: (android.database.Cursor) -> T): List<T> =
            db.readableDatabase.rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(row(cursor)) } }
        val range = "FROM samples WHERE hour>=? AND hour<?"
        val points = query("SELECT hour,SUM(rx),SUM(tx),SUM(ms),SUM(ping),SUM(n) $range GROUP BY hour ORDER BY hour", times) {
            TrafficPoint(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getLong(5))
        }
        fun groups(kind: Int) = query("SELECT label,SUM(rx),SUM(tx) FROM totals WHERE day BETWEEN ? AND ? AND kind=$kind GROUP BY label ORDER BY SUM(rx+tx) DESC LIMIT 50", days) {
            TrafficEntry(it.getString(0), it.getLong(1), it.getLong(2))
        }
        return TrafficReport(points,
            query("SELECT server,SUM(rx),SUM(tx) $range GROUP BY server ORDER BY SUM(rx+tx) DESC LIMIT 50", times) {
                TrafficEntry(it.getString(0), it.getLong(1), it.getLong(2))
            },
            query("SELECT server,SUM(rx),SUM(tx),MIN(start),MAX(end) $range GROUP BY session,server ORDER BY MAX(end) DESC LIMIT 50", times) {
                TrafficEntry(it.getString(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4))
            }, groups(0), groups(1),
            query("SELECT time,destination,route FROM routes WHERE time>=? AND time<? ORDER BY rowid DESC LIMIT 50", times) {
                TrafficRoute(it.getLong(0), it.getString(1), it.getString(2))
            })
    }
}
