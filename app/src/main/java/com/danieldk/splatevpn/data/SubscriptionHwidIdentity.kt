package com.danieldk.splatevpn.data

import android.content.Context
import android.os.Build
import com.danieldk.splatevpn.SplateConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/** A source-specific identifier, unrelated to Android's hardware or advertising IDs. */
object SubscriptionHwidPolicy {
    internal fun canonicalUrl(raw: String): HttpUrl? {
        val normalized = LinkParser.normalizeSubscriptionUrl(raw) ?: return null
        val url = normalized.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return url.newBuilder().fragment(null).build()
    }

    fun key(url: String): String? = canonicalUrl(url)?.toString()?.let {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8)).hex()
    }

    fun canSend(url: String): Boolean {
        val parsed = canonicalUrl(url) ?: return false
        val host = parsed.host
        if (host in PUBLIC_HOSTS || host.endsWith(".githubusercontent.com") ||
            host.endsWith(".githack.com") || host.endsWith(".torproject.org") ||
            host.endsWith(".jsdelivr.net")) return false
        return true
    }

    fun enabled(url: String, overrides: Map<String, Boolean>): Boolean {
        if (!canSend(url)) return false
        val sourceKey = key(url) ?: return false
        return overrides[sourceKey] ?: (sourceKey == key(SplateConstants.PRESET_SUB_SPONSOR_URL))
    }

    private val PUBLIC_HOSTS = setOf(
        "github.com", "githubusercontent.com", "githack.com", "torproject.org",
        "gitlab.com", "hub.mos.ru", "jsdelivr.net",
        "translate.yandex.ru", "translate.yandex.com", "white.igareck.net"
    )
}

@Singleton
class SubscriptionHwidStore @Inject constructor(@ApplicationContext private val context: Context) {
    fun idForSource(url: String): String {
        val canonical = SubscriptionHwidPolicy.canonicalUrl(url)
            ?: throw IllegalArgumentException("HWID requires an HTTPS subscription")
        require(SubscriptionHwidPolicy.canSend(url)) { "HWID is unavailable for public feeds" }
        return deriveSubscriptionHwid(installationSecret(), canonical.toString())
    }

    private fun installationSecret(): ByteArray = synchronized(FILE_LOCK) {
        val directory = context.noBackupFilesDir
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot store subscription identity")
        RandomAccessFile(File(directory, "subscription-hwid-v1.key"), "rw").use { file ->
            file.channel.lock().use {
                if (file.length() == 0L) {
                    val secret = ByteArray(32).also(SecureRandom()::nextBytes)
                    file.write(secret)
                    file.fd.sync()
                    secret
                } else {
                    // Never silently register a different device after a damaged local file.
                    if (file.length() != 32L) throw IOException("Stored subscription identity is damaged")
                    ByteArray(32).also(file::readFully)
                }
            }
        }
    }

    private companion object { val FILE_LOCK = Any() }
}

internal fun deriveSubscriptionHwid(secret: ByteArray, canonicalSource: String): String {
    require(secret.size == 32)
    return Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(secret, "HmacSHA256"))
        doFinal(("splate-subscription-hwid-v1\u0000" + canonicalSource).toByteArray(Charsets.UTF_8)).hex()
    }
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }

private val CUSTOM_HWID_REGEX = Regex("[!-~]{4,128}")
private val DEVICE_HEADER_REGEX = Regex("[ -~]{1,64}")

internal const val DEFAULT_DEVICE_OS = "Android"

internal fun defaultOsVersion(): String? = Build.VERSION.RELEASE?.trim()?.takeIf(::isValidDeviceHeaderValue)

internal fun defaultDeviceModel(): String? = Build.MODEL?.trim()?.takeIf(::isValidDeviceHeaderValue)

fun isValidCustomHwid(value: String): Boolean = CUSTOM_HWID_REGEX.matches(value.trim())

fun isValidDeviceHeaderValue(value: String): Boolean = DEVICE_HEADER_REGEX.matches(value.trim())

/** Real installation + device identity values sent by default when HWID is enabled. */
data class SubscriptionDeviceDefaults(
    val hwid: String,
    val deviceOs: String = DEFAULT_DEVICE_OS,
    val osVersion: String = defaultOsVersion().orEmpty(),
    val deviceModel: String = defaultDeviceModel().orEmpty()
) {
    override fun toString() =
        "SubscriptionDeviceDefaults(hwid=[redacted], deviceOs=$deviceOs, osVersion=$osVersion, deviceModel=$deviceModel)"
}

/** Per-subscription overrides for HWID device headers; null fields keep real device defaults. */
data class SubscriptionDeviceProfile(
    val hwid: String? = null,
    val deviceOs: String? = null,
    val osVersion: String? = null,
    val deviceModel: String? = null
) {
    init {
        hwid?.let { require(isValidCustomHwid(it)) { "Invalid custom HWID" } }
        deviceOs?.let { require(isValidDeviceHeaderValue(it)) { "Invalid custom device OS" } }
        osVersion?.let { require(isValidDeviceHeaderValue(it)) { "Invalid custom OS version" } }
        deviceModel?.let { require(isValidDeviceHeaderValue(it)) { "Invalid custom device model" } }
    }

    val isEmpty: Boolean
        get() = hwid == null && deviceOs == null && osVersion == null && deviceModel == null

    fun resolve(defaults: SubscriptionDeviceDefaults): SubscriptionDeviceDefaults = SubscriptionDeviceDefaults(
        hwid = hwid ?: defaults.hwid,
        deviceOs = deviceOs ?: defaults.deviceOs,
        osVersion = osVersion ?: defaults.osVersion,
        deviceModel = deviceModel ?: defaults.deviceModel
    )

    override fun toString() =
        "SubscriptionDeviceProfile(hasCustomHwid=${hwid != null}, deviceOs=$deviceOs, osVersion=$osVersion, deviceModel=$deviceModel)"

    companion object {
        fun fromInputs(
            hwidInput: String,
            deviceOsInput: String,
            osVersionInput: String,
            deviceModelInput: String,
            defaults: SubscriptionDeviceDefaults
        ): SubscriptionDeviceProfile {
            fun normalize(raw: String, defaultValue: String): String? {
                val trimmed = raw.trim()
                return if (trimmed.isEmpty() || trimmed == defaultValue) null else trimmed
            }
            return SubscriptionDeviceProfile(
                hwid = normalize(hwidInput, defaults.hwid),
                deviceOs = normalize(deviceOsInput, defaults.deviceOs),
                osVersion = normalize(osVersionInput, defaults.osVersion),
                deviceModel = normalize(deviceModelInput, defaults.deviceModel)
            )
        }

        fun generateRandomHwid(): String = ByteArray(16).also(SecureRandom()::nextBytes).hex()
    }
}

/** Deliberately not a data class: neither the source token nor the ID belongs in logs. */
class SubscriptionRequestIdentity(
    sourceUrl: String,
    private val hwid: String,
    deviceOs: String = DEFAULT_DEVICE_OS,
    osVersion: String? = defaultOsVersion(),
    deviceModel: String? = defaultDeviceModel()
) {
    private val source = SubscriptionHwidPolicy.canonicalUrl(sourceUrl)
    private val normalizedHwid = hwid.trim()
    private val effectiveDeviceOs = deviceOs.trim().ifEmpty { DEFAULT_DEVICE_OS }
    private val effectiveOsVersion = osVersion?.trim()?.takeIf { it.isNotEmpty() }
    private val effectiveDeviceModel = deviceModel?.trim()?.takeIf { it.isNotEmpty() }

    init {
        require(isValidCustomHwid(normalizedHwid)) { "Invalid subscription identity" }
        require(isValidDeviceHeaderValue(effectiveDeviceOs)) { "Invalid device OS header" }
        effectiveOsVersion?.let { require(isValidDeviceHeaderValue(it)) { "Invalid OS version header" } }
        effectiveDeviceModel?.let { require(isValidDeviceHeaderValue(it)) { "Invalid device model header" } }
    }

    internal fun redirectStateFor(url: String): SubscriptionIdentityRedirectState? {
        val requested = SubscriptionHwidPolicy.canonicalUrl(url) ?: return null
        if (source != requested || !SubscriptionHwidPolicy.canSend(url)) return null
        return SubscriptionIdentityRedirectState(
            source = requested,
            hwid = normalizedHwid,
            deviceOs = effectiveDeviceOs,
            osVersion = effectiveOsVersion,
            deviceModel = effectiveDeviceModel
        )
    }

    override fun toString() = "SubscriptionRequestIdentity([redacted])"
}

internal class SubscriptionIdentityRedirectState(
    private val source: HttpUrl,
    private val hwid: String,
    private val deviceOs: String = DEFAULT_DEVICE_OS,
    private val osVersion: String? = defaultOsVersion(),
    private val deviceModel: String? = defaultDeviceModel()
) {
    private var allowed = true

    fun apply(request: Request): Request {
        val target = request.url
        if (!target.isHttps || target.scheme != source.scheme || target.host != source.host || target.port != source.port) {
            allowed = false
        }
        return request.newBuilder()
            .removeHeader("X-HWID")
            .removeHeader("X-Device-OS")
            .removeHeader("X-Ver-OS")
            .removeHeader("X-Device-Model")
            .apply {
                if (allowed) {
                    header("X-HWID", hwid)
                    header("X-Device-OS", deviceOs)
                    osVersion?.takeIf { it.isNotEmpty() }?.let { header("X-Ver-OS", it) }
                    deviceModel?.takeIf { it.isNotEmpty() }?.let { header("X-Device-Model", it) }
                }
            }.build()
    }

    override fun toString() = "SubscriptionIdentityRedirectState([redacted])"
}

enum class SubscriptionHwidFailure { REQUIRED, DEVICE_LIMIT }

class SubscriptionHwidException(val reason: SubscriptionHwidFailure, val status: Int) : IOException(
    when (reason) {
        SubscriptionHwidFailure.REQUIRED -> "Subscription requires a device ID (HWID)"
        SubscriptionHwidFailure.DEVICE_LIMIT -> "Subscription device limit reached"
    }
)

internal fun SubscriptionResponse.checkHwidAccess() {
    fun enabled(name: String) = header(name)?.trim()?.let { it.equals("true", true) || it == "1" } == true
    when {
        enabled("x-hwid-max-devices-reached") -> throw SubscriptionHwidException(SubscriptionHwidFailure.DEVICE_LIMIT, code)
        enabled("x-hwid-not-supported") -> throw SubscriptionHwidException(SubscriptionHwidFailure.REQUIRED, code)
        // 3x-ui also sets x-hwid-limit on successful access to the last available slot.
        !isSuccessful && enabled("x-hwid-limit") -> throw SubscriptionHwidException(SubscriptionHwidFailure.DEVICE_LIMIT, code)
    }
}
