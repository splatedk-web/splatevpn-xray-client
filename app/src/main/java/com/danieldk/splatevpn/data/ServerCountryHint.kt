package com.danieldk.splatevpn.data

import java.util.Locale

/**
 * Locality-aware heuristic for server geographic tiering and discovery.
 * Decodes flag emojis, country tags, country/city names (EN/RU), and domain ccTLDs in O(len).
 */
internal object ServerCountryHint {

    private val COMMON_COUNTRY_CODES = setOf(
        "RU", "NL", "DE", "FI", "SE", "US", "GB", "FR", "PL", "KZ", "BY",
        "TR", "UA", "SG", "JP", "HK", "CA", "AT", "CH", "EE", "LV", "LT",
        "CN", "TW", "KR", "IR", "AE", "IN", "AU", "MD", "GE", "AM", "UZ",
        "CZ", "ES", "IT", "BR", "NO", "DK", "IE", "BE", "PT", "RO", "BG",
        "HU", "GR", "SK", "HR", "RS", "VN", "TH", "MY", "PH", "MX", "AR",
        "CL", "ZA", "IL", "NZ", "IS", "CY", "LU", "MT", "SI", "AL", "BA",
        "MK", "KG", "AZ", "CO", "PE", "EG", "SA", "QA", "MO"
    )

    // Ambiguous 2-letter words that should only match when enclosed in brackets/delimiters or uppercase in original text
    private val AMBIGUOUS_TAG_CODES = setOf("IN", "AT", "NO", "IS", "IT", "BY", "AM", "MY", "US", "BE", "AL", "AR", "SI", "HR")

    private val KEYWORD_TO_COUNTRY: Map<String, String> = mapOf(
        // Germany
        "germany" to "DE", "deutschland" to "DE", "frankfurt" to "DE", "berlin" to "DE",
        "munich" to "DE", "nuremberg" to "DE", "falkenstein" to "DE", "dusseldorf" to "DE",
        "германия" to "DE", "франкфурт" to "DE", "берлин" to "DE", "мюнхен" to "DE",
        // Netherlands
        "netherlands" to "NL", "holland" to "NL", "amsterdam" to "NL", "rotterdam" to "NL",
        "нидерланды" to "NL", "голландия" to "NL", "амстердам" to "NL",
        // Finland
        "finland" to "FI", "helsinki" to "FI", "tampere" to "FI",
        "финляндия" to "FI", "хельсинки" to "FI",
        // United States
        "usa" to "US", "america" to "US", "ashburn" to "US", "dallas" to "US",
        "miami" to "US", "seattle" to "US", "chicago" to "US", "atlanta" to "US",
        "phoenix" to "US", "denver" to "US", "virginia" to "US", "california" to "US",
        "texas" to "US", "newyork" to "US", "losangeles" to "US", "sanjose" to "US",
        "сша" to "US", "америка" to "US", "майами" to "US", "даллас" to "US", "сиэтл" to "US",
        // United Kingdom
        "uk" to "GB", "britain" to "GB", "england" to "GB", "london" to "GB", "manchester" to "GB",
        "великобритания" to "GB", "англия" to "GB", "лондон" to "GB",
        // France
        "france" to "FR", "paris" to "FR", "marseille" to "FR", "strasbourg" to "FR", "gravelines" to "FR",
        "франция" to "FR", "париж" to "FR", "марсель" to "FR",
        // Poland
        "poland" to "PL", "warsaw" to "PL", "krakow" to "PL", "gdansk" to "PL",
        "польша" to "PL", "варшава" to "PL",
        // Sweden
        "sweden" to "SE", "stockholm" to "SE", "gothenburg" to "SE",
        "швеция" to "SE", "стокгольм" to "SE",
        // Switzerland
        "switzerland" to "CH", "zurich" to "CH", "geneva" to "CH",
        "швейцария" to "CH", "цюрих" to "CH", "женева" to "CH",
        // Austria
        "austria" to "AT", "vienna" to "AT", "австрия" to "AT", "вена" to "AT",
        // Czechia
        "czech" to "CZ", "czechia" to "CZ", "prague" to "CZ", "чехия" to "CZ", "прага" to "CZ",
        // Spain
        "spain" to "ES", "madrid" to "ES", "barcelona" to "ES", "испания" to "ES", "мадрид" to "ES",
        // Italy
        "italy" to "IT", "milan" to "IT", "rome" to "IT", "италия" to "IT", "милан" to "IT",
        // Turkey
        "turkey" to "TR", "turkiye" to "TR", "istanbul" to "TR", "ankara" to "TR",
        "турция" to "TR", "стамбул" to "TR",
        // Russia
        "russia" to "RU", "moscow" to "RU", "spb" to "RU", "novosibirsk" to "RU",
        "россия" to "RU", "москва" to "RU", "петербург" to "RU",
        // Kazakhstan
        "kazakhstan" to "KZ", "almaty" to "KZ", "astana" to "KZ",
        "казахстан" to "KZ", "алматы" to "KZ", "астана" to "KZ",
        // Baltics
        "estonia" to "EE", "tallinn" to "EE", "эстония" to "EE", "таллин" to "EE",
        "latvia" to "LV", "riga" to "LV", "латвия" to "LV", "рига" to "LV",
        "lithuania" to "LT", "vilnius" to "LT", "литва" to "LT", "вильнюс" to "LT",
        // Eastern & Southern Europe
        "ukraine" to "UA", "kyiv" to "UA", "kiev" to "UA", "украина" to "UA", "киев" to "UA",
        "belarus" to "BY", "minsk" to "BY", "беларусь" to "BY", "минск" to "BY",
        "moldova" to "MD", "chisinau" to "MD", "молдова" to "MD",
        "romania" to "RO", "bucharest" to "RO", "румыния" to "RO", "бухарест" to "RO",
        "bulgaria" to "BG", "sofia" to "BG", "болгария" to "BG", "софия" to "BG",
        "hungary" to "HU", "budapest" to "HU", "венгрия" to "HU", "будапешт" to "HU",
        "greece" to "GR", "athens" to "GR", "греция" to "GR", "афины" to "GR",
        "serbia" to "RS", "belgrade" to "RS", "сербия" to "RS", "белград" to "RS",
        "slovakia" to "SK", "bratislava" to "SK", "словакия" to "SK",
        "croatia" to "HR", "zagreb" to "HR", "хорватия" to "HR",
        "slovenia" to "SI", "ljubljana" to "SI", "словения" to "SI",
        "norway" to "NO", "oslo" to "NO", "норвегия" to "NO", "осло" to "NO",
        "denmark" to "DK", "copenhagen" to "DK", "дания" to "DK",
        "ireland" to "IE", "dublin" to "IE", "ирландия" to "IE", "дублин" to "IE",
        "belgium" to "BE", "brussels" to "BE", "бельгия" to "BE", "брюссель" to "BE",
        "portugal" to "PT", "lisbon" to "PT", "португалия" to "PT", "лиссабон" to "PT",
        "iceland" to "IS", "reykjavik" to "IS", "исландия" to "IS",
        "luxembourg" to "LU", "люксембург" to "LU",
        "cyprus" to "CY", "limassol" to "CY", "кипр" to "CY",
        // Caucasus & Middle East
        "georgia" to "GE", "tbilisi" to "GE", "грузия" to "GE", "тбилиси" to "GE",
        "armenia" to "AM", "yerevan" to "AM", "армения" to "AM", "ереван" to "AM",
        "azerbaijan" to "AZ", "baku" to "AZ", "азербайджан" to "AZ", "баку" to "AZ",
        "uzbekistan" to "UZ", "tashkent" to "UZ", "узбекистан" to "UZ",
        "uae" to "AE", "dubai" to "AE", "оаэ" to "AE", "дубай" to "AE",
        "israel" to "IL", "telaviv" to "IL", "израиль" to "IL",
        "iran" to "IR", "tehran" to "IR", "иран" to "IR",
        // Asia-Pacific
        "singapore" to "SG", "сингапур" to "SG",
        "japan" to "JP", "tokyo" to "JP", "osaka" to "JP", "япония" to "JP", "токио" to "JP",
        "hongkong" to "HK", "гонконг" to "HK",
        "korea" to "KR", "seoul" to "KR", "корея" to "KR", "сеул" to "KR",
        "taiwan" to "TW", "taipei" to "TW", "тайвань" to "TW",
        "china" to "CN", "beijing" to "CN", "shanghai" to "CN", "китай" to "CN",
        "india" to "IN", "mumbai" to "IN", "bangalore" to "IN", "индия" to "IN",
        "vietnam" to "VN", "hanoi" to "VN", "вьетнам" to "VN",
        "thailand" to "TH", "bangkok" to "TH", "таиланд" to "TH",
        "indonesia" to "ID", "jakarta" to "ID", "индонезия" to "ID",
        "malaysia" to "MY", "малайзия" to "MY",
        "philippines" to "PH", "manila" to "PH", "филиппины" to "PH",
        "australia" to "AU", "sydney" to "AU", "melbourne" to "AU", "австралия" to "AU", "сидней" to "AU",
        "newzealand" to "NZ", "auckland" to "NZ",
        // Americas & Africa
        "canada" to "CA", "toronto" to "CA", "montreal" to "CA", "vancouver" to "CA",
        "канада" to "CA", "торонто" to "CA",
        "brazil" to "BR", "saopaulo" to "BR", "бразилия" to "BR",
        "mexico" to "MX", "мексика" to "MX",
        "argentina" to "AR", "аргентина" to "AR",
        "chile" to "CL", "santiago" to "CL", "чили" to "CL",
        "colombia" to "CO", "колумбия" to "CO",
        "southafrica" to "ZA", "johannesburg" to "ZA"
    )

    private val REGION_RU_NEARBY = setOf("RU", "KZ", "BY", "FI", "SE", "EE", "LV", "LT")
    private val REGION_RU_EUROPE = setOf("DE", "NL", "PL", "AT", "CH", "FR", "GB", "CZ", "TR", "MD")

    private val REGION_CN_PRIMARY = setOf("CN", "HK", "TW", "MO")
    private val REGION_CN_NEARBY = setOf("JP", "KR", "SG")

    private val REGION_IR_PRIMARY = setOf("IR", "TR", "AE")
    private val REGION_IR_NEARBY = setOf("DE", "NL", "RU", "FR")

    private val CASCADE_EXIT_ARROWS = arrayOf("->", "→", "=>", ">>", "»")

    private fun extractFromTextSegment(text: String): String? =
        extractFlagEmoji(text) ?: extractFromName(text)

    private fun extractCascadeExitSegment(name: String): String? {
        var bestArrowEnd = -1
        for (arrow in CASCADE_EXIT_ARROWS) {
            val idx = name.lastIndexOf(arrow)
            if (idx >= 0) {
                val after = idx + arrow.length
                if (after > bestArrowEnd) bestArrowEnd = after
            }
        }
        if (bestArrowEnd in 1 until name.length) {
            return name.substring(bestArrowEnd)
        }
        val viaIdx = name.indexOf("via", ignoreCase = true)
        if (viaIdx > 0) {
            val before = name[viaIdx - 1]
            val afterIdx = viaIdx + 3
            val after = if (afterIdx < name.length) name[afterIdx] else ' '
            if (!before.isLetterOrDigit() && !after.isLetterOrDigit()) {
                return name.substring(0, viaIdx)
            }
        }
        return null
    }

    /**
     * Extracts an ISO 3166-1 alpha-2 uppercase country code from server metadata in O(len).
     * Checks: 1) cascade exit segment (e.g. `RU -> FI` or `FI via RU`), 2) flag emojis,
     * 3) explicit country/city names or bracketed/uppercase 2-letter tags, 4) domain ccTLD.
     */
    fun extractCountry(server: ServerNode): String? {
        extractCascadeExitSegment(server.name)?.let { exitPart ->
            extractFromTextSegment(exitPart)?.let { return it }
        }

        extractFromTextSegment(server.name)?.let { return it }

        return extractFromAddress(server.address)
    }

    /**
     * Assigns a locality tier (0 = primary/lowest expected latency, 1 = secondary, 2 = remote).
     */
    fun geoTier(server: ServerNode, preferredRegion: String, clientCountry: String? = null): Int =
        geoTierForCountry(extractCountry(server), preferredRegion, clientCountry)

    fun geoTierForCountry(country: String?, preferredRegion: String, clientCountry: String? = null): Int {
        if (country == null) return 1

        val normalizedClient = clientCountry?.uppercase(Locale.ROOT)
        if (normalizedClient != null && country == normalizedClient) return 0

        return when (preferredRegion.lowercase(Locale.ROOT)) {
            "ru" -> when (country) {
                in REGION_RU_NEARBY -> 0
                in REGION_RU_EUROPE -> 1
                else -> 2
            }
            "cn" -> when (country) {
                in REGION_CN_PRIMARY -> 0
                in REGION_CN_NEARBY -> 1
                else -> 2
            }
            "ir" -> when (country) {
                in REGION_IR_PRIMARY -> 0
                in REGION_IR_NEARBY -> 1
                else -> 2
            }
            else -> 1
        }
    }

    private fun extractFlagEmoji(text: String): String? {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (cp in 0x1F1E6..0x1F1FF) {
                val nextIndex = i + Character.charCount(cp)
                if (nextIndex < text.length) {
                    val cp2 = text.codePointAt(nextIndex)
                    if (cp2 in 0x1F1E6..0x1F1FF) {
                        val first = ('A'.code + (cp - 0x1F1E6)).toChar()
                        val second = ('A'.code + (cp2 - 0x1F1E6)).toChar()
                        return "$first$second"
                    }
                }
            }
            i += Character.charCount(cp)
        }
        return null
    }

    /**
     * Single-pass O(len) scanner for country/city words and 2-letter ISO tags without regex allocations.
     */
    private fun extractFromName(name: String): String? {
        val len = name.length
        if (len == 0) return null
        var fallbackTag: String? = null
        var prevWordLower: String? = null
        var i = 0
        while (i < len) {
            val c = name[i]
            if (!c.isLetter()) {
                i++
                continue
            }
            val start = i
            while (i < len && name[i].isLetter()) i++
            val tokenLen = i - start
            val before = if (start > 0) name[start - 1] else ' '
            val after = if (i < len) name[i] else ' '

            if (tokenLen == 2) {
                val c0 = name[start]
                val c1 = name[start + 1]
                if (c0.isAsciiLetter() && c1.isAsciiLetter()) {
                    val upper = "${c0.uppercaseChar()}${c1.uppercaseChar()}"
                    val delimited = isTagDelimiterBefore(before) && isTagDelimiterAfter(after)
                    val bracketed = (before == '[' && after == ']') || (before == '(' && after == ')')
                    val allUpper = c0.isUpperCase() && c1.isUpperCase()
                    if (delimited && upper in COMMON_COUNTRY_CODES) {
                        if (bracketed || (allUpper && upper !in AMBIGUOUS_TAG_CODES)) {
                            return upper
                        }
                        if (fallbackTag == null && (allUpper || upper !in AMBIGUOUS_TAG_CODES)) {
                            fallbackTag = upper
                        }
                    } else if (upper == "UK" && delimited && (allUpper || bracketed)) {
                        return "GB"
                    }
                }
                prevWordLower = name.substring(start, i).lowercase(Locale.ROOT)
            } else if (tokenLen >= 3) {
                val wordLower = name.substring(start, i).lowercase(Locale.ROOT)
                KEYWORD_TO_COUNTRY[wordLower]?.let { return it }
                if (prevWordLower != null) {
                    val pair = prevWordLower + wordLower
                    when (pair) {
                        "unitedstates" -> return "US"
                        "unitedkingdom" -> return "GB"
                        "hongkong" -> return "HK"
                        "newyork" -> return "US"
                        "losangeles" -> return "US"
                        "sanjose" -> return "US"
                        "sanfrancisco" -> return "US"
                        "lasvegas" -> return "US"
                        "southkorea" -> return "KR"
                        "newzealand" -> return "NZ"
                        "southafrica" -> return "ZA"
                        "saopaulo" -> return "BR"
                        "telaviv" -> return "IL"
                        "kualalumpur" -> return "MY"
                        "czechrepublic" -> return "CZ"
                        "costarica" -> return "CR"
                        "saudiarabia" -> return "SA"
                        "новыййорк", "ньюйорк" -> return "US"
                    }
                }
                prevWordLower = wordLower
            } else {
                prevWordLower = null
            }
        }
        return fallbackTag
    }

    private fun Char.isAsciiLetter(): Boolean = (this in 'A'..'Z') || (this in 'a'..'z')

    private fun isTagDelimiterBefore(c: Char): Boolean =
        c.isWhitespace() || c == '[' || c == '(' || c == '_' || c == '-' || c == '|' || c == '/' || c == '#'

    private fun isTagDelimiterAfter(c: Char): Boolean =
        c.isWhitespace() || c == ']' || c == ')' || c == '_' || c == '-' || c == '/' || c == '|' || c.isDigit()

    private fun extractFromAddress(address: String): String? {
        val host = address.trim().lowercase(Locale.ROOT).removeSuffix(".")
        val dot = host.lastIndexOf('.')
        if (dot <= 0 || dot >= host.length - 1) return null
        val tld = host.substring(dot + 1)
        if (tld.length != 2) return null
        val code = tld.uppercase(Locale.ROOT)
        return if (code in COMMON_COUNTRY_CODES) code else null
    }
}
