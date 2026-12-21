package com.danieldk.splatevpn.data

import java.nio.charset.StandardCharsets

internal enum class DesyncMethod {
    TLS_RECORD_SPLIT,
    TCP_MULTI_SPLIT,
    DISORDER_TTL,
    OOB_URGENT,
    TLS_RECORD_AND_DISORDER,
    TLS_RECORD_AND_OOB,
    DISORDER_AND_OOB,
    TLS_RECORD_MICRO_SPLIT,
    HTTP_AND_TLS_COMBO
}

internal data class SocketDesyncStrategy(
    val id: String,
    val titleRu: String,
    val titleEn: String,
    val method: DesyncMethod,
    val ttl: Int = 2,
    val splitDelayMs: Long = 2L,
    val recordChunkBytes: Int = 0,
    val splitAtPos1: Boolean = true,
    val httpHostCase: Boolean = true,
    val oobByte: Byte = 'a'.code.toByte(),
    val recommended: Boolean = false
)

internal data class TlsClientHelloInfo(
    val recordStart: Int,
    val recordLength: Int,
    val tlsVersionMajor: Byte,
    val tlsVersionMinor: Byte,
    val payloadStart: Int,
    val payloadEnd: Int,
    val sniExtOffset: Int?,
    val hostStart: Int?,
    val midSld: Int?,
    val hostEnd: Int?
)

internal object SocketDesyncCatalog {
    val all: List<SocketDesyncStrategy> = listOf(
        SocketDesyncStrategy(
            id = "S1",
            titleRu = "TLS-разрез + Disorder (TTL=2)",
            titleEn = "TLS record split + Disorder (TTL=2)",
            method = DesyncMethod.TLS_RECORD_AND_DISORDER,
            ttl = 2,
            splitDelayMs = 2L,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S2",
            titleRu = "TLS-разрез по середине SNI",
            titleEn = "TLS record split at SNI midpoint",
            method = DesyncMethod.TLS_RECORD_SPLIT,
            splitDelayMs = 2L,
            splitAtPos1 = false,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S3",
            titleRu = "TLS-разрез (1 + SNI) + MultiSplit",
            titleEn = "TLS record split (1 + SNI) + MultiSplit",
            method = DesyncMethod.TLS_RECORD_SPLIT,
            splitDelayMs = 2L,
            splitAtPos1 = true,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S4",
            titleRu = "TLS-разрез + Disorder (TTL=1)",
            titleEn = "TLS record split + Disorder (TTL=1)",
            method = DesyncMethod.TLS_RECORD_AND_DISORDER,
            ttl = 1,
            splitDelayMs = 2L,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S5",
            titleRu = "TLS-разрез + Disorder (TTL=3)",
            titleEn = "TLS record split + Disorder (TTL=3)",
            method = DesyncMethod.TLS_RECORD_AND_DISORDER,
            ttl = 3,
            splitDelayMs = 2L,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S6",
            titleRu = "TLS-разрез + OOB (SNI)",
            titleEn = "TLS record split + OOB (SNI)",
            method = DesyncMethod.TLS_RECORD_AND_OOB,
            splitDelayMs = 2L,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S7",
            titleRu = "TCP Disorder (TTL=1, SNI)",
            titleEn = "TCP Disorder (TTL=1, SNI)",
            method = DesyncMethod.DISORDER_TTL,
            ttl = 1,
            splitDelayMs = 2L
        ),
        SocketDesyncStrategy(
            id = "S8",
            titleRu = "TCP Disorder (TTL=2, SNI)",
            titleEn = "TCP Disorder (TTL=2, SNI)",
            method = DesyncMethod.DISORDER_TTL,
            ttl = 2,
            splitDelayMs = 2L
        ),
        SocketDesyncStrategy(
            id = "S9",
            titleRu = "TCP Disorder (TTL=3, SNI)",
            titleEn = "TCP Disorder (TTL=3, SNI)",
            method = DesyncMethod.DISORDER_TTL,
            ttl = 3,
            splitDelayMs = 2L
        ),
        SocketDesyncStrategy(
            id = "S10",
            titleRu = "Disorder (TTL=2) + OOB",
            titleEn = "Disorder (TTL=2) + OOB",
            method = DesyncMethod.DISORDER_AND_OOB,
            ttl = 2,
            splitDelayMs = 2L,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S11",
            titleRu = "TCP OOB Urgent (pos=1)",
            titleEn = "TCP OOB Urgent (pos=1)",
            method = DesyncMethod.OOB_URGENT,
            splitAtPos1 = true,
            splitDelayMs = 2L
        ),
        SocketDesyncStrategy(
            id = "S12",
            titleRu = "TCP OOB Urgent (середина SNI)",
            titleEn = "TCP OOB Urgent (SNI midpoint)",
            method = DesyncMethod.OOB_URGENT,
            splitAtPos1 = false,
            splitDelayMs = 2L
        ),
        SocketDesyncStrategy(
            id = "S13",
            titleRu = "TCP MultiSplit (1, host+1, midsld, end)",
            titleEn = "TCP MultiSplit (1, host+1, midsld, end)",
            method = DesyncMethod.TCP_MULTI_SPLIT,
            splitDelayMs = 3L,
            recommended = true
        ),
        SocketDesyncStrategy(
            id = "S14",
            titleRu = "TLS Микро-нарезка (16 байт)",
            titleEn = "TLS Micro-split (16 bytes)",
            method = DesyncMethod.TLS_RECORD_MICRO_SPLIT,
            recordChunkBytes = 16,
            splitDelayMs = 1L
        ),
        SocketDesyncStrategy(
            id = "S15",
            titleRu = "TLS Микро-нарезка (40 байт)",
            titleEn = "TLS Micro-split (40 bytes)",
            method = DesyncMethod.TLS_RECORD_MICRO_SPLIT,
            recordChunkBytes = 40,
            splitDelayMs = 1L
        ),
        SocketDesyncStrategy(
            id = "S16",
            titleRu = "HTTP HoSt + TLS Комбо (TTL=2)",
            titleEn = "HTTP HoSt + TLS Combo (TTL=2)",
            method = DesyncMethod.HTTP_AND_TLS_COMBO,
            ttl = 2,
            splitDelayMs = 2L,
            httpHostCase = true,
            recommended = true
        )
    )

    val byId: Map<String, SocketDesyncStrategy> = all.associateBy { it.id }
    val ids: List<String> = all.map { it.id }
    val recommendedIds: Set<String> = all.filter { it.recommended }.mapTo(linkedSetOf()) { it.id }
    const val DEFAULT_ID = "S1"

    fun resolve(id: String?): SocketDesyncStrategy =
        id?.trim()?.uppercase()?.let(byId::get) ?: byId.getValue(DEFAULT_ID)

    fun isSocketProfile(id: String?): Boolean =
        id != null && id.trim().uppercase() in byId
}

internal object TlsClientHelloParser {
    private const val TLS_HANDSHAKE: Byte = 0x16
    private const val HANDSHAKE_CLIENT_HELLO: Byte = 0x01
    private const val EXT_SERVER_NAME = 0x0000

    fun parse(data: ByteArray, length: Int = data.size): TlsClientHelloInfo? {
        if (length < 44 || data[0] != TLS_HANDSHAKE || data[1] != 0x03.toByte()) return null
        val minor = data[2].toInt() and 0xFF
        if (minor > 0x04) return null
        val recLen = u16(data, 3)
        if (recLen < 39 || 5 + recLen > length) return null
        if (data[5] != HANDSHAKE_CLIENT_HELLO) return null

        val hsLen = ((data[6].toInt() and 0xFF) shl 16) or
            ((data[7].toInt() and 0xFF) shl 8) or
            (data[8].toInt() and 0xFF)
        if (hsLen < 38 || 9 + hsLen > 5 + recLen) return null

        var pos = 9
        pos += 2 + 32 // client_version + random
        if (pos >= 5 + recLen) return basic(data, recLen)
        val sessionLen = data[pos].toInt() and 0xFF
        pos += 1 + sessionLen
        if (pos + 2 > 5 + recLen) return basic(data, recLen)
        val cipherLen = u16(data, pos)
        pos += 2 + cipherLen
        if (pos + 1 > 5 + recLen) return basic(data, recLen)
        val compLen = data[pos].toInt() and 0xFF
        pos += 1 + compLen
        if (pos + 2 > 5 + recLen) return basic(data, recLen)
        val extTotalLen = u16(data, pos)
        pos += 2
        val extEnd = minOf(pos + extTotalLen, 5 + recLen)

        while (pos + 4 <= extEnd) {
            val extType = u16(data, pos)
            val extLen = u16(data, pos + 2)
            val extBody = pos + 4
            if (extBody + extLen > extEnd) break
            if (extType == EXT_SERVER_NAME && extLen >= 5) {
                val listLen = u16(data, extBody)
                var sPos = extBody + 2
                val sEnd = minOf(sPos + listLen, extBody + extLen)
                while (sPos + 3 <= sEnd) {
                    val nameType = data[sPos].toInt() and 0xFF
                    val nameLen = u16(data, sPos + 1)
                    val hostStart = sPos + 3
                    val hostEnd = hostStart + nameLen
                    if (hostEnd > sEnd) break
                    if (nameType == 0 && nameLen > 0) {
                        val host = String(data, hostStart, nameLen, StandardCharsets.US_ASCII)
                        val mid = computeMidSldOffset(host, hostStart)
                        return TlsClientHelloInfo(
                            recordStart = 0,
                            recordLength = recLen,
                            tlsVersionMajor = data[1],
                            tlsVersionMinor = data[2],
                            payloadStart = 5,
                            payloadEnd = 5 + recLen,
                            sniExtOffset = pos,
                            hostStart = hostStart,
                            midSld = mid,
                            hostEnd = hostEnd
                        )
                    }
                    sPos = hostEnd
                }
            }
            pos = extBody + extLen
        }
        return basic(data, recLen)
    }

    private fun basic(data: ByteArray, recLen: Int) = TlsClientHelloInfo(
        recordStart = 0,
        recordLength = recLen,
        tlsVersionMajor = data[1],
        tlsVersionMinor = data[2],
        payloadStart = 5,
        payloadEnd = 5 + recLen,
        sniExtOffset = null,
        hostStart = null,
        midSld = null,
        hostEnd = null
    )

    internal fun computeMidSldOffset(host: String, hostStart: Int): Int {
        val lastDot = host.lastIndexOf('.')
        val sldStart: Int
        val sldEnd: Int
        if (lastDot > 0) {
            val prevDot = host.lastIndexOf('.', lastDot - 1)
            sldStart = if (prevDot >= 0) prevDot + 1 else 0
            sldEnd = lastDot
        } else {
            sldStart = 0
            sldEnd = host.length
        }
        val sldMid = sldStart + ((sldEnd - sldStart) / 2).coerceAtLeast(1)
        return hostStart + sldMid.coerceIn(1, (host.length - 1).coerceAtLeast(1))
    }

    /**
     * Re-frames the first TLS Handshake record into valid smaller TLS records (RFC 5246/8446).
     * [payloadCutPoints] are byte offsets relative to the handshake payload (0..recordLength).
     * Returns the list of individual TLS record byte arrays (plus any trailing bytes appended to the last record).
     */
    fun splitFirstRecord(
        data: ByteArray,
        length: Int,
        info: TlsClientHelloInfo,
        payloadCutPoints: List<Int>
    ): List<ByteArray> {
        val recLen = info.recordLength
        val cuts = payloadCutPoints
            .filter { it in 1 until recLen }
            .distinct()
            .sorted()
        if (cuts.isEmpty()) return listOf(data.copyOf(length))

        val points = buildList {
            add(0)
            addAll(cuts)
            add(recLen)
        }
        val records = ArrayList<ByteArray>(points.size)
        for (i in 0 until points.lastIndex) {
            val from = points[i]
            val chunkLen = points[i + 1] - from
            if (chunkLen <= 0) continue
            val record = ByteArray(5 + chunkLen)
            record[0] = TLS_HANDSHAKE
            record[1] = info.tlsVersionMajor
            record[2] = info.tlsVersionMinor
            record[3] = ((chunkLen ushr 8) and 0xFF).toByte()
            record[4] = (chunkLen and 0xFF).toByte()
            System.arraycopy(data, info.payloadStart + from, record, 5, chunkLen)
            records.add(record)
        }
        val trailingLen = length - info.payloadEnd
        if (trailingLen > 0) {
            val trailing = ByteArray(trailingLen)
            System.arraycopy(data, info.payloadEnd, trailing, 0, trailingLen)
            records.add(trailing)
        }
        return records
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
}

internal object HttpDesyncTransform {
    private val methods = listOf("GET ", "POST ", "HEAD ", "PUT ", "DELETE ", "OPTIONS ", "PATCH ", "CONNECT ")

    data class HttpInfo(val headerNameStart: Int, val hostValueStart: Int, val hostValueEnd: Int)

    fun parse(data: ByteArray, length: Int = data.size): HttpInfo? {
        if (length < 16) return null
        val headLen = minOf(length, 4096)
        val prefix = String(data, 0, minOf(headLen, 10), StandardCharsets.ISO_8859_1)
        if (methods.none { prefix.startsWith(it) }) return null
        val text = String(data, 0, headLen, StandardCharsets.ISO_8859_1)
        val headerEnd = text.indexOf("\r\n\r\n").let { if (it >= 0) it else headLen }
        var lineStart = text.indexOf("\r\n")
        while (lineStart in 0 until headerEnd) {
            val contentStart = lineStart + 2
            val nextEnd = text.indexOf("\r\n", contentStart).let { if (it in contentStart..headerEnd) it else headerEnd }
            if (contentStart + 5 <= nextEnd &&
                text.regionMatches(contentStart, "host:", 0, 5, ignoreCase = true)
            ) {
                var valStart = contentStart + 5
                while (valStart < nextEnd && (text[valStart] == ' ' || text[valStart] == '\t')) valStart++
                var valEnd = nextEnd
                while (valEnd > valStart && (text[valEnd - 1] == ' ' || text[valEnd - 1] == '\t')) valEnd--
                if (valEnd > valStart) {
                    return HttpInfo(contentStart, valStart, valEnd)
                }
            }
            lineStart = if (nextEnd < headerEnd) nextEnd else -1
        }
        return null
    }

    fun applyHostCase(data: ByteArray, length: Int, info: HttpInfo): ByteArray {
        val copy = data.copyOf(length)
        // "Host:" -> "HoSt:" (RFC 9110 header names are case-insensitive)
        if (info.headerNameStart + 4 <= copy.size) {
            copy[info.headerNameStart] = 'H'.code.toByte()
            copy[info.headerNameStart + 1] = 'o'.code.toByte()
            copy[info.headerNameStart + 2] = 'S'.code.toByte()
            copy[info.headerNameStart + 3] = 't'.code.toByte()
        }
        // Toggle case of alternating letters inside domain portion (before optional :port).
        var end = info.hostValueEnd
        for (i in info.hostValueStart until info.hostValueEnd) {
            if (copy[i] == ':'.code.toByte()) {
                end = i
                break
            }
        }
        for (i in info.hostValueStart until end) {
            val c = copy[i].toInt() and 0xFF
            if ((i - info.hostValueStart) % 2 == 0 && c in 'a'.code..'z'.code) {
                copy[i] = (c - 32).toByte()
            }
        }
        return copy
    }
}
