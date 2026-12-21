package com.danieldk.splatevpn.data

import java.util.Base64

/** Reads ClientConfig from mieru://. Only the active remote endpoint is imported, never local listeners. */
internal object MieruConfig {
    private class Message(bytes: ByteArray) {
        val strings = mutableMapOf<Int, MutableList<ByteArray>>()
        val numbers = mutableMapOf<Int, Int>()
        init {
            var pos = 0
            fun varint(): Int {
                var value = 0
                for (shift in 0..28 step 7) {
                    val b = bytes[pos++].toInt() and 255
                    value = value or ((b and 127) shl shift)
                    if (b < 128) return value
                }
                error("Invalid protobuf varint")
            }
            while (pos < bytes.size) {
                val tag = varint()
                val field = tag ushr 3
                require(field > 0)
                when (tag and 7) {
                    0 -> numbers[field] = varint()
                    1 -> pos += 8
                    2 -> {
                        val n = varint()
                        require(n in 0..bytes.size - pos)
                        strings.getOrPut(field) { mutableListOf() }.add(bytes.copyOfRange(pos, pos + n))
                        pos += n
                    }
                    5 -> pos += 4
                    else -> error("Unsupported protobuf type")
                }
                require(pos <= bytes.size)
            }
        }
        fun bytes(key: Int) = strings[key]?.firstOrNull()
        fun child(key: Int) = Message(requireNotNull(bytes(key)))
        fun text(key: Int) = bytes(key)?.toString(Charsets.UTF_8).orEmpty()
    }

    fun decodeProfile(data: ByteArray): Map<String, String> {
        val config = Message(data)
        val active = config.text(2)
        val profile = config.strings.getValue(1).asSequence().map(::Message)
            .first { active.isBlank() || it.text(1) == active }
        require(profile.bytes(8) == null) { "Nested Mieru dialer is unsupported" }
        val user = profile.child(2)
        val server = profile.child(3)
        val binding = server.child(3)
        return buildMap {
            put("type", "mieru")
            put("name", profile.text(1))
            put("username", user.text(1))
            put("password", user.text(2))
            put("server", server.text(2).ifBlank { server.text(1) })
            if (binding.text(3).isNotEmpty()) put("port-range", binding.text(3))
            else put("port", binding.numbers.getValue(1).toString())
            put("transport", when (binding.numbers[2]) { 1 -> "UDP"; 2 -> "TCP"; else -> error("Missing transport") })
            if (profile.bytes(5) != null) put("multiplexing", "MULTIPLEXING_" +
                listOf("DEFAULT", "OFF", "LOW", "MIDDLE", "HIGH")[profile.child(5).numbers[1] ?: 0])
            profile.numbers[6]?.let { put("handshake-mode", listOf("HANDSHAKE_DEFAULT", "HANDSHAKE_STANDARD", "HANDSHAKE_NO_WAIT")[it]) }
            profile.bytes(7)?.let { put("traffic-pattern", Base64.getEncoder().encodeToString(it)) }
        }
    }
}
