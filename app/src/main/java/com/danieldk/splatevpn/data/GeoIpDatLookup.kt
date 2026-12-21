package com.danieldk.splatevpn.data

import android.content.Context
import android.util.LruCache
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Streaming, low-memory IPv4 lookup over Xray's bundled/updated `geoip.dat` (GeoIPList protobuf).
 * Only loads CIDR ranges for the requested country code (typically 5–60 KB in merged sorted LongArray),
 * allowing <2 ms matching across 10,000+ servers regardless of random or misleading server names.
 */
internal object GeoIpDatLookup {

    internal class CountryIpMatcher(private val mergedRanges: LongArray) {
        val rangeCount: Int get() = mergedRanges.size

        fun containsIpv4(ipUnsigned: Long): Boolean {
            var lo = 0
            var hi = mergedRanges.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val packed = mergedRanges[mid]
                val start = packed ushr 32
                val end = packed and 0xFFFFFFFFL
                when {
                    ipUnsigned < start -> hi = mid - 1
                    ipUnsigned > end -> lo = mid + 1
                    else -> return true
                }
            }
            return false
        }

        fun matchesAddress(address: String): Boolean {
            val ip = parseIpv4Unsigned(address) ?: return false
            if (isCdnAnycastIpv4(ip)) return false
            return containsIpv4(ip)
        }
    }

    private fun cidr(a: Int, b: Int, c: Int, d: Int, prefix: Int): Long {
        val ipVal = ((a.toLong() and 0xFFL) shl 24) or
            ((b.toLong() and 0xFFL) shl 16) or
            ((c.toLong() and 0xFFL) shl 8) or
            (d.toLong() and 0xFFL)
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val start = ipVal and mask
        val end = start or (mask.inv() and 0xFFFFFFFFL)
        return (start shl 32) or end
    }

    // Global CDN anycast ranges (Cloudflare / Fastly) that geoip.dat tags as US even when exit traffic is elsewhere.
    private val cdnAnycastMatcher: CountryIpMatcher by lazy {
        CountryIpMatcher(
            mergeIntervals(
                longArrayOf(
                    // Cloudflare IPv4
                    cidr(173, 245, 48, 0, 20),
                    cidr(103, 21, 244, 0, 22),
                    cidr(103, 22, 200, 0, 22),
                    cidr(103, 31, 4, 0, 22),
                    cidr(141, 101, 64, 0, 18),
                    cidr(108, 162, 192, 0, 18),
                    cidr(190, 93, 240, 0, 20),
                    cidr(188, 114, 96, 0, 20),
                    cidr(197, 234, 240, 0, 22),
                    cidr(198, 41, 128, 0, 17),
                    cidr(162, 158, 0, 0, 15),
                    cidr(104, 16, 0, 0, 13),
                    cidr(104, 24, 0, 0, 14),
                    cidr(172, 64, 0, 0, 13),
                    cidr(131, 0, 72, 0, 22),
                    // Fastly IPv4
                    cidr(23, 235, 32, 0, 20),
                    cidr(43, 249, 72, 0, 22),
                    cidr(103, 244, 50, 0, 24),
                    cidr(103, 245, 222, 0, 23),
                    cidr(103, 245, 224, 0, 24),
                    cidr(104, 156, 80, 0, 20),
                    cidr(140, 248, 64, 0, 18),
                    cidr(140, 248, 128, 0, 17),
                    cidr(146, 75, 0, 0, 17),
                    cidr(151, 101, 0, 0, 16),
                    cidr(157, 52, 64, 0, 18),
                    cidr(167, 82, 0, 0, 17),
                    cidr(167, 82, 128, 0, 20),
                    cidr(167, 82, 160, 0, 20),
                    cidr(167, 82, 224, 0, 20),
                    cidr(172, 111, 64, 0, 18),
                    cidr(185, 31, 16, 0, 22),
                    cidr(199, 27, 72, 0, 21),
                    cidr(199, 232, 0, 0, 16)
                )
            )
        )
    }

    internal fun isCdnAnycastIpv4(ipUnsigned: Long): Boolean = cdnAnycastMatcher.containsIpv4(ipUnsigned)

    internal fun isCdnAnycastAddress(address: String): Boolean =
        parseIpv4Unsigned(address)?.let(::isCdnAnycastIpv4) == true

    private data class CacheKey(val country: String, val fingerprint: Long)
    private val cache = LruCache<CacheKey, CountryIpMatcher>(6)
    private val isoCountries: Set<String> = Locale.getISOCountries().toSet()
    private val torGeoIpLock = Any()

    private fun resolveActiveGeoIpFile(context: Context): File? {
        val versionsRoot = File(context.filesDir, "geodata-versions")
        val activePointer = android.util.AtomicFile(File(versionsRoot, "active"))
        val versioned = runCatching {
            val name = activePointer.openRead().use { it.readBytes().toString(Charsets.UTF_8) }
            if (!name.matches(Regex("[0-9]{12}-[a-f0-9-]{36}"))) null
            else File(File(versionsRoot, name), "geoip.dat").takeIf { it.isFile && it.length() > 0L }
        }.getOrNull()
        if (versioned != null) return versioned
        return File(context.filesDir, "geoip.dat").takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Generates (or reuses cached) Tor-compatible IPv4 GeoIP CSV (`start,end,CC`) from Xray's `geoip.dat`
     * so Tor can resolve `{de}`, `{nl}`, `{ru}` etc. in `ExitNodes` / `ExcludeNodes` / `EntryNodes`.
     */
    fun ensureTorGeoIpFile(context: Context, outFile: File): File? = synchronized(torGeoIpLock) {
        val filesGeoIp = resolveActiveGeoIpFile(context)
        val fingerprint = if (filesGeoIp != null) {
            "file:${filesGeoIp.absolutePath}:${filesGeoIp.lastModified()}:${filesGeoIp.length()}"
        } else {
            "asset:geoip.dat"
        }
        val fpFile = File(outFile.parentFile, "${outFile.name}.fp")
        if (outFile.isFile && outFile.length() > 1024L && fpFile.isFile &&
            runCatching { fpFile.readText() }.getOrNull() == fingerprint
        ) {
            return outFile
        }
        val tmp = File(outFile.parentFile, "${outFile.name}.tmp")
        val written = runCatching {
            outFile.parentFile?.mkdirs()
            val stream: InputStream = if (filesGeoIp != null) {
                BufferedInputStream(FileInputStream(filesGeoIp), 64 * 1024)
            } else {
                BufferedInputStream(context.assets.open("geoip.dat"), 64 * 1024)
            }
            stream.use { input ->
                tmp.bufferedWriter(Charsets.US_ASCII, 64 * 1024).use { writer ->
                    exportTorGeoIpCsv(input, writer)
                }
            }
        }.getOrDefault(0)
        if (written <= 0 || !tmp.isFile || tmp.length() == 0L) {
            tmp.delete()
            return outFile.takeIf { it.isFile && it.length() > 1024L }
        }
        if (outFile.exists()) outFile.delete()
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            tmp.delete()
        }
        runCatching { fpFile.writeText(fingerprint) }
        outFile
    }

    internal fun exportTorGeoIpCsv(input: InputStream, writer: java.io.BufferedWriter): Int {
        // Each entry is packed as (startUInt32, endUInt32) plus its 2-letter country index.
        val countries = ArrayList<String>(260)
        val allRanges = LongArrayList(65_536)
        val allCountryIdx = IntArrayList(65_536)
        val entryRanges = LongArrayList(1024)

        while (true) {
            val tag = readVarintOrEof(input)
            if (tag < 0L) break
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            if (field == 1 && wire == 2) {
                val entryLen = readVarint(input).toInt()
                if (entryLen <= 0) continue
                entryRanges.truncate(0)
                val code = parseGeoIpEntryForExport(input, entryLen, entryRanges)
                if (code != null && entryRanges.size > 0) {
                    val idx = countries.size
                    countries.add(code)
                    val merged = mergeIntervals(entryRanges.toArray())
                    for (packed in merged) {
                        allRanges.add(packed)
                        allCountryIdx.add(idx)
                    }
                }
            } else {
                skipField(input, wire)
            }
        }
        val n = allRanges.size
        if (n == 0) return 0

        // Sort indices by unsigned start IPv4 ascending, then end IPv4 descending.
        val order = Array(n) { it }
        val ranges = allRanges.rawArray()
        val ccIdx = allCountryIdx.rawArray()
        java.util.Arrays.sort(order) { a, b ->
            val ra = ranges[a]
            val rb = ranges[b]
            val sa = (ra ushr 32)
            val sb = (rb ushr 32)
            if (sa != sb) sa.compareTo(sb) else (rb and 0xFFFFFFFFL).compareTo(ra and 0xFFFFFFFFL)
        }

        var written = 0
        var lastEnd = -1L
        for (idx in order) {
            val packed = ranges[idx]
            var start = packed ushr 32
            val end = packed and 0xFFFFFFFFL
            if (end <= lastEnd) continue
            if (start <= lastEnd) start = lastEnd + 1L
            if (start > end) continue
            writer.write(start.toString())
            writer.write(",")
            writer.write(end.toString())
            writer.write(",")
            writer.write(countries[ccIdx[idx]])
            writer.newLine()
            lastEnd = end
            written++
        }
        return written
    }

    private fun parseGeoIpEntryForExport(
        input: InputStream,
        entryLen: Int,
        out: LongArrayList
    ): String? {
        val limited = BoundedInputStream(input, entryLen.toLong())
        var code: String? = null
        var validCountry = false
        var codeSeen = false
        while (limited.remaining > 0L) {
            val tag = readVarintOrEof(limited)
            if (tag < 0L) break
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 1 && wire == 2 -> {
                    val strLen = readVarint(limited).toInt()
                    val bytes = readExact(limited, strLen)
                    val parsed = String(bytes, Charsets.US_ASCII).trim().uppercase(Locale.ROOT)
                    codeSeen = true
                    if (parsed.length == 2 && parsed in isoCountries) {
                        code = parsed
                        validCountry = true
                    } else {
                        out.truncate(0)
                        limited.skipRemaining()
                        return null
                    }
                }
                field == 2 && wire == 2 -> {
                    val cidrLen = readVarint(limited).toInt()
                    if (!codeSeen || validCountry) {
                        parseCidr(limited, cidrLen, out)
                    } else {
                        skipExact(limited, cidrLen.toLong())
                    }
                }
                else -> skipField(limited, wire)
            }
        }
        limited.skipRemaining()
        return if (validCountry) code else null
    }

    fun matcherForCountry(context: Context, countryCode: String): CountryIpMatcher? {
        val code = ExitCountry.normalize(countryCode) ?: return null
        val filesGeoIp = resolveActiveGeoIpFile(context)
        val useFile = filesGeoIp != null
        val fingerprint = if (filesGeoIp != null) {
            filesGeoIp.absolutePath.hashCode().toLong() shl 32 xor (filesGeoIp.lastModified() xor (filesGeoIp.length() shl 16))
        } else -1L
        val key = CacheKey(code, fingerprint)
        synchronized(cache) {
            cache.get(key)?.let { return it }
        }
        val matcher = runCatching {
            val stream: InputStream = if (filesGeoIp != null) {
                BufferedInputStream(FileInputStream(filesGeoIp), 64 * 1024)
            } else {
                BufferedInputStream(context.assets.open("geoip.dat"), 64 * 1024)
            }
            stream.use { loadCountryMatcher(it, code) }
        }.getOrNull() ?: return null
        synchronized(cache) {
            cache.put(key, matcher)
        }
        return matcher
    }

    internal fun loadCountryMatcher(input: InputStream, countryCode: String): CountryIpMatcher {
        val target = countryCode.trim().uppercase(Locale.ROOT)
        val rawRanges = LongArrayList()
        while (true) {
            val tag = readVarintOrEof(input)
            if (tag < 0L) break
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            if (field == 1 && wire == 2) {
                val entryLen = readVarint(input).toInt()
                if (entryLen <= 0) continue
                parseGeoIpEntry(input, entryLen, target, rawRanges)
            } else {
                skipField(input, wire)
            }
        }
        return CountryIpMatcher(mergeIntervals(rawRanges.toArray()))
    }

    private fun parseGeoIpEntry(
        input: InputStream,
        entryLen: Int,
        targetCountry: String,
        out: LongArrayList
    ) {
        val limited = BoundedInputStream(input, entryLen.toLong())
        val startSize = out.size
        var matched = false
        var codeSeen = false
        while (limited.remaining > 0L) {
            val tag = readVarintOrEof(limited)
            if (tag < 0L) break
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 1 && wire == 2 -> {
                    val strLen = readVarint(limited).toInt()
                    val bytes = readExact(limited, strLen)
                    val code = String(bytes, Charsets.US_ASCII).trim().uppercase(Locale.ROOT)
                    codeSeen = true
                    matched = (code == targetCountry)
                    if (!matched) {
                        out.truncate(startSize)
                        limited.skipRemaining()
                        return
                    }
                }
                field == 2 && wire == 2 -> {
                    val cidrLen = readVarint(limited).toInt()
                    if (!codeSeen || matched) {
                        parseCidr(limited, cidrLen, out)
                    } else {
                        skipExact(limited, cidrLen.toLong())
                    }
                }
                else -> skipField(limited, wire)
            }
        }
        if (!matched) out.truncate(startSize)
        limited.skipRemaining()
    }

    private fun parseCidr(input: InputStream, cidrLen: Int, out: LongArrayList) {
        val limited = BoundedInputStream(input, cidrLen.toLong())
        var ipBytes: ByteArray? = null
        var prefix = -1
        while (limited.remaining > 0L) {
            val tag = readVarintOrEof(limited)
            if (tag < 0L) break
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 1 && wire == 2 -> {
                    val len = readVarint(limited).toInt()
                    if (len == 4) {
                        ipBytes = readExact(limited, 4)
                    } else {
                        skipExact(limited, len.toLong())
                    }
                }
                field == 2 && wire == 0 -> {
                    prefix = readVarint(limited).toInt()
                }
                else -> skipField(limited, wire)
            }
        }
        limited.skipRemaining()
        val ip = ipBytes ?: return
        if (prefix !in 0..32) return
        val ipVal = ((ip[0].toLong() and 0xFFL) shl 24) or
            ((ip[1].toLong() and 0xFFL) shl 16) or
            ((ip[2].toLong() and 0xFFL) shl 8) or
            (ip[3].toLong() and 0xFFL)
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val start = ipVal and mask
        val end = start or (mask.inv() and 0xFFFFFFFFL)
        out.add((start shl 32) or end)
    }

    internal fun parseIpv4Unsigned(raw: String): Long? {
        val s = raw.trim()
        if (s.length < 7 || s.length > 15) return null
        var result = 0L
        var octet = 0
        var digits = 0
        var dots = 0
        for (i in 0 until s.length) {
            val ch = s[i]
            if (ch == '.') {
                if (digits == 0 || octet > 255 || dots == 3) return null
                result = (result shl 8) or octet.toLong()
                octet = 0
                digits = 0
                dots++
            } else if (ch in '0'..'9') {
                octet = octet * 10 + (ch - '0')
                if (octet > 255) return null
                digits++
            } else {
                return null
            }
        }
        if (dots != 3 || digits == 0 || octet > 255) return null
        return (result shl 8) or octet.toLong()
    }

    internal fun mergeIntervals(raw: LongArray): LongArray {
        if (raw.size <= 1) return raw
        // Flip sign bit so signed LongArray.sort() produces strict unsigned IPv4 ordering (0.0.0.0..255.255.255.255).
        for (i in raw.indices) raw[i] = raw[i] xor Long.MIN_VALUE
        raw.sort()
        for (i in raw.indices) raw[i] = raw[i] xor Long.MIN_VALUE
        val merged = LongArray(raw.size)
        var count = 0
        var curStart = raw[0] ushr 32
        var curEnd = raw[0] and 0xFFFFFFFFL
        for (i in 1 until raw.size) {
            val start = raw[i] ushr 32
            val end = raw[i] and 0xFFFFFFFFL
            if (start <= curEnd + 1L) {
                if (end > curEnd) curEnd = end
            } else {
                merged[count++] = (curStart shl 32) or curEnd
                curStart = start
                curEnd = end
            }
        }
        merged[count++] = (curStart shl 32) or curEnd
        return merged.copyOf(count)
    }

    private fun readVarintOrEof(input: InputStream): Long {
        val first = input.read()
        if (first < 0) return -1L
        var result = (first and 0x7F).toLong()
        var shift = 7
        var b = first
        while ((b and 0x80) != 0) {
            b = input.read()
            if (b < 0) throw EOFException("Truncated varint")
            result = result or ((b and 0x7F).toLong() shl shift)
            shift += 7
        }
        return result
    }

    private fun readVarint(input: InputStream): Long {
        val value = readVarintOrEof(input)
        if (value < 0L) throw EOFException("Unexpected EOF")
        return value
    }

    private fun skipField(input: InputStream, wireType: Int) {
        when (wireType) {
            0 -> readVarint(input)
            1 -> skipExact(input, 8L)
            2 -> skipExact(input, readVarint(input))
            5 -> skipExact(input, 4L)
            else -> throw IllegalArgumentException("Unsupported protobuf wire type: $wireType")
        }
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buf, offset, count - offset)
            if (read < 0) throw EOFException("Unexpected EOF")
            offset += read
        }
        return buf
    }

    private fun skipExact(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) throw EOFException("Unexpected EOF while skipping")
                remaining--
            }
        }
    }

    private class BoundedInputStream(private val delegate: InputStream, var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n > 0) remaining -= n
            return n
        }

        override fun skip(n: Long): Long {
            if (remaining <= 0L) return 0L
            val toSkip = minOf(n, remaining)
            val s = delegate.skip(toSkip)
            if (s > 0L) remaining -= s
            return s
        }

        fun skipRemaining() {
            if (remaining > 0L) skipExact(this, remaining)
        }
    }

    private class LongArrayList(initialCapacity: Int = 256) {
        private var data = LongArray(initialCapacity)
        var size: Int = 0
            private set

        fun add(value: Long) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        fun truncate(newSize: Int) {
            if (newSize in 0..size) size = newSize
        }

        fun toArray(): LongArray = data.copyOf(size)
        fun rawArray(): LongArray = data
    }

    private class IntArrayList(initialCapacity: Int = 256) {
        private var data = IntArray(initialCapacity)
        var size: Int = 0
            private set

        fun add(value: Int) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        fun rawArray(): IntArray = data
    }
}
