package com.danieldk.splatevpn.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Only consent choices travel in plaintext backups; installation secrets stay on the device. */
internal object SubscriptionHwidPreferences {
    private val sourceKey = Regex("[a-f0-9]{64}")
    private val profileFields = setOf("hwid", "os", "osVer", "model")

    fun decode(json: String): Map<String, Boolean> {
        require(json.length <= 100_000) { "HWID preferences are too large" }
        val root = JsonParser.parseString(json)
        require(root.isJsonObject && root.asJsonObject.size() <= 1_000) { "Invalid HWID preferences" }
        return root.asJsonObject.entrySet().associate { (key, value) ->
            require(sourceKey.matches(key) && value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) {
                "Invalid HWID preference"
            }
            key to value.asBoolean
        }
    }

    fun encode(overrides: Map<String, Boolean>): String = JsonObject().apply {
        overrides.toSortedMap().forEach { (key, enabled) -> addProperty(key, enabled) }
    }.toString().also { decode(it) }

    fun decodeProfiles(json: String): Map<String, SubscriptionDeviceProfile> {
        require(json.length <= 200_000) { "HWID device profiles are too large" }
        val root = JsonParser.parseString(json)
        require(root.isJsonObject && root.asJsonObject.size() <= 1_000) { "Invalid HWID device profiles" }
        val result = linkedMapOf<String, SubscriptionDeviceProfile>()
        for ((key, value) in root.asJsonObject.entrySet()) {
            require(sourceKey.matches(key) && value.isJsonObject) { "Invalid HWID device profile" }
            val obj = value.asJsonObject
            require(obj.keySet().all { it in profileFields }) { "Unknown HWID device profile field" }
            fun stringField(name: String): String? {
                val elem = obj.get(name) ?: return null
                require(elem.isJsonPrimitive && elem.asJsonPrimitive.isString) { "Invalid HWID field: $name" }
                return elem.asString.trim().takeIf { it.isNotEmpty() }
            }
            val profile = SubscriptionDeviceProfile(
                hwid = stringField("hwid"),
                deviceOs = stringField("os"),
                osVersion = stringField("osVer"),
                deviceModel = stringField("model")
            )
            if (!profile.isEmpty) result[key] = profile
        }
        return result
    }

    fun encodeProfiles(overrides: Map<String, SubscriptionDeviceProfile>): String = JsonObject().apply {
        overrides.toSortedMap().forEach { (key, profile) ->
            if (!profile.isEmpty) {
                add(key, JsonObject().apply {
                    profile.hwid?.let { addProperty("hwid", it) }
                    profile.deviceOs?.let { addProperty("os", it) }
                    profile.osVersion?.let { addProperty("osVer", it) }
                    profile.deviceModel?.let { addProperty("model", it) }
                })
            }
        }
    }.toString().also { decodeProfiles(it) }
}
