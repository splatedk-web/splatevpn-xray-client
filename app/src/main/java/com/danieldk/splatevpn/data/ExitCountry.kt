package com.danieldk.splatevpn.data

import java.util.Locale

internal object ExitCountry {
    enum class Match { MEASURED, REMEMBERED, ENDPOINT, LABEL, UNKNOWN, DIFFERENT }

    val codes: Set<String> = Locale.getISOCountries().toSet()

    fun normalize(value: String?): String? = value?.trim()?.uppercase(Locale.ROOT)?.takeIf { it in codes }

    fun fromTrace(trace: String): String? = normalize(trace.lineSequence()
        .firstOrNull { it.startsWith("loc=") }?.substringAfter('='))

    fun flag(code: String): String = normalize(code)?.map {
        Character.toChars(0x1F1E6 + it.code - 'A'.code).concatToString()
    }?.joinToString("").orEmpty()

    fun match(preferred: String, measured: String?, remembered: String?, endpointMatches: Boolean, label: String?): Match = when {
        measured == preferred -> Match.MEASURED
        measured != null -> Match.DIFFERENT
        remembered == preferred -> Match.REMEMBERED
        remembered != null -> Match.UNKNOWN
        endpointMatches -> Match.ENDPOINT
        label == preferred -> Match.LABEL
        else -> Match.UNKNOWN
    }

    /** A measured exit overrides labels. Labels only guide discovery before a tunnel is checked. */
    fun priority(preferred: String, measured: String?, hint: String? = null): Int =
        if (preferred.isEmpty() || (normalize(measured) ?: normalize(hint)) == preferred) 0 else 1

    fun score(preferred: String, measured: String?, base: Long): Long = if (preferred.isEmpty()) base else
        priority(preferred, measured) * 1_000_000_000_001L + base.coerceIn(1L, 1_000_000_000_000L)
}
