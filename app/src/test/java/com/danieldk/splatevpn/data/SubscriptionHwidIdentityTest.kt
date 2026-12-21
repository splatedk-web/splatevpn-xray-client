package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.SplateConstants
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class SubscriptionHwidIdentityTest {
    private val source = "https://private.example/sub/token"
    private val id = "a".repeat(64)

    @Test fun installationAndSourceBothContributeToTheStableId() {
        val secret = ByteArray(32) { it.toByte() }
        val first = deriveSubscriptionHwid(secret, source)
        assertTrue(first.matches(Regex("[a-f0-9]{64}")))
        assertEquals(first, deriveSubscriptionHwid(secret, source))
        assertNotEquals(first, deriveSubscriptionHwid(secret, "$source-2"))
        assertNotEquals(first, deriveSubscriptionHwid(ByteArray(32) { 7 }, source))
    }

    @Test fun canonicalSourceHandlesWrappersHostCaseAndFragmentsWithoutMergingAccounts() {
        assertEquals(SubscriptionHwidPolicy.key(source), SubscriptionHwidPolicy.key("https://PRIVATE.example:443/sub/token#title"))
        assertEquals(SubscriptionHwidPolicy.key(source), SubscriptionHwidPolicy.key("happ://add/$source"))
        assertNotEquals(SubscriptionHwidPolicy.key(source), SubscriptionHwidPolicy.key("$source?account=2"))
        assertNotEquals(SubscriptionHwidPolicy.key(source), SubscriptionHwidPolicy.key("https://private.example:8443/sub/token"))
    }

    @Test fun privateSourcesRequireExplicitChoiceExceptForTheExistingSponsor() {
        assertFalse(SubscriptionHwidPolicy.enabled(source, emptyMap()))
        val key = requireNotNull(SubscriptionHwidPolicy.key(source))
        assertTrue(SubscriptionHwidPolicy.enabled(source, mapOf(key to true)))
        assertFalse(SubscriptionHwidPolicy.enabled(source, mapOf(key to false)))
        val sponsor = SplateConstants.PRESET_SUB_SPONSOR_URL
        assertTrue(SubscriptionHwidPolicy.enabled(sponsor, emptyMap()))
        assertFalse(SubscriptionHwidPolicy.enabled(sponsor, mapOf(requireNotNull(SubscriptionHwidPolicy.key(sponsor)) to false)))
    }

    @Test fun httpPublicFeedsAndUrlsWithCredentialsNeverReceiveIdentity() {
        for (url in listOf("http://private.example/sub", "https://user:password@private.example/sub",
            "https://raw.githubusercontent.com/owner/project/main/sub.txt", "https://github.com/owner/project/raw/sub.txt",
            "https://raw.githack.com/owner/project/main/tor.txt", "https://bridges.torproject.org/bridges",
            "https://cdn.jsdelivr.net/gh/owner/project@main/sub.txt",
            "https://gitlab.com/owner/project/-/raw/main/sub.txt",
            "https://hub.mos.ru/rkp/sub-roskompozor/raw/main/wl",
            SplateConstants.PRESET_SUB_CIDR_URL, SplateConstants.PRESET_SUB_CIDR_FALLBACK_URL)) {
            assertFalse(SubscriptionHwidPolicy.canSend(url))
            val key = SubscriptionHwidPolicy.key(url)
            assertFalse(SubscriptionHwidPolicy.enabled(url, if (key == null) emptyMap() else mapOf(key to true)))
        }
    }

    @Test fun identityStaysOnItsOriginalHttpsOriginAndCannotReturnAfterLeavingIt() {
        val identity = SubscriptionRequestIdentity(source, id)
        assertFalse(identity.toString().contains(id))
        assertFalse(identity.toString().contains("token"))
        assertNull(identity.redirectStateFor("$source-other"))
        val state = requireNotNull(identity.redirectStateFor(source))
        fun request(url: String) = state.apply(
            Request.Builder().url(url)
                .header("X-HWID", "stale")
                .header("X-Device-OS", "stale")
                .header("X-Ver-OS", "stale")
                .header("X-Device-Model", "stale")
                .build()
        )
        // Headers are attached (or absent when Build fields are null in JVM tests) while on the
        // original origin; stale values must never survive in any case.
        val onOrigin = request("https://private.example/resolved")
        assertEquals(id, onOrigin.header("X-HWID"))
        assertEquals("Android", onOrigin.header("X-Device-OS"))
        assertNotEquals("stale", onOrigin.header("X-Ver-OS"))
        assertNotEquals("stale", onOrigin.header("X-Device-Model"))
        // All identity headers are stripped once the request leaves the original origin.
        assertNull(request("https://other.example/sub").header("X-HWID"))
        // After leaving origin the state is permanently revoked.
        assertNull(request(source).header("X-HWID"))
        assertNull(request(source).header("X-Device-OS"))
        assertNull(request(source).header("X-Ver-OS"))
        assertNull(request(source).header("X-Device-Model"))
        for (target in listOf("http://private.example/sub", "https://private.example:8443/sub")) {
            val otherState = requireNotNull(identity.redirectStateFor(source))
            assertNull(otherState.apply(Request.Builder().url(target).build()).header("X-HWID"))
        }
    }

    @Test fun definitiveHwidDenialStopsBeforeParsingAndNeverRetriesAnotherClientOrMirror() = runBlocking {
        for ((header, reason) in listOf("x-hwid-not-supported" to SubscriptionHwidFailure.REQUIRED,
            "x-hwid-max-devices-reached" to SubscriptionHwidFailure.DEVICE_LIMIT)) {
            var requests = 0
            var parses = 0
            val loader = SubscriptionSourceLoader(fetch = { _, _, _ ->
                requests++
                SubscriptionResponse(200, "placeholder config", Headers.Builder().add(header, "true").build())
            }, candidates = { listOf(it, "https://other.example/sub") })
            val error = runCatching { loader.load(source, false) { parses++; listOf("node") } }.exceptionOrNull()
            assertEquals(reason, (error as SubscriptionHwidException).reason)
            assertFalse(isRetryableSubscriptionFailure(error))
            assertEquals(1, requests)
            assertEquals(0, parses)
        }
    }

    @Test fun legacyLimitFlagOnHttp200IsAcceptedButNotOnDeniedResponse() {
        val headers = Headers.Builder().add("x-hwid-limit", "true").build()
        SubscriptionResponse(200, "config", headers).checkHwidAccess()
        val error = assertThrows(SubscriptionHwidException::class.java) {
            SubscriptionResponse(403, "denied", headers).checkHwidAccess()
        }
        assertEquals("HWID device limit reached", subscriptionFailureLabel(error))
        assertEquals("HWID required", subscriptionFailureLabel(SubscriptionHwidException(SubscriptionHwidFailure.REQUIRED, 404)))
    }

    @Test fun customDeviceIdentityHeadersStayOriginBoundAndRedacted() {
        val customHwid = "550e8400-e29b-41d4-a716-446655440000"
        val identity = SubscriptionRequestIdentity(
            sourceUrl = source,
            hwid = customHwid,
            deviceOs = "iOS",
            osVersion = "18.2",
            deviceModel = "iPhone 15 Pro"
        )
        assertFalse(identity.toString().contains(customHwid))
        assertFalse(identity.toString().contains("iPhone"))
        val state = requireNotNull(identity.redirectStateFor(source))
        assertFalse(state.toString().contains(customHwid))

        val onOrigin = state.apply(Request.Builder().url("https://private.example/sub/next").build())
        assertEquals(customHwid, onOrigin.header("X-HWID"))
        assertEquals("iOS", onOrigin.header("X-Device-OS"))
        assertEquals("18.2", onOrigin.header("X-Ver-OS"))
        assertEquals("iPhone 15 Pro", onOrigin.header("X-Device-Model"))

        val offOrigin = state.apply(Request.Builder().url("https://other.example/sub").build())
        assertNull(offOrigin.header("X-HWID"))
        assertNull(offOrigin.header("X-Device-OS"))
        assertNull(offOrigin.header("X-Ver-OS"))
        assertNull(offOrigin.header("X-Device-Model"))
    }

    @Test fun deviceProfileNormalizationValidationAndSerializationWorkCleanly() {
        val defaults = SubscriptionDeviceDefaults(
            hwid = id,
            deviceOs = "Android",
            osVersion = "15",
            deviceModel = "Pixel 8 Pro"
        )
        assertFalse(defaults.toString().contains(id))

        val unchanged = SubscriptionDeviceProfile.fromInputs(
            hwidInput = id,
            deviceOsInput = "Android",
            osVersionInput = "15",
            deviceModelInput = "Pixel 8 Pro",
            defaults = defaults
        )
        assertTrue(unchanged.isEmpty)

        val cleared = SubscriptionDeviceProfile.fromInputs(
            hwidInput = "   ",
            deviceOsInput = "",
            osVersionInput = "",
            deviceModelInput = "",
            defaults = defaults
        )
        assertTrue(cleared.isEmpty)

        val customHwid = "a1b2c3d4e5f60708"
        val custom = SubscriptionDeviceProfile.fromInputs(
            hwidInput = " $customHwid ",
            deviceOsInput = "iOS",
            osVersionInput = "18.2",
            deviceModelInput = "iPhone 15 Pro",
            defaults = defaults
        )
        assertFalse(custom.isEmpty)
        assertFalse(custom.toString().contains(customHwid))
        assertEquals(
            SubscriptionDeviceDefaults(customHwid, "iOS", "18.2", "iPhone 15 Pro"),
            custom.resolve(defaults)
        )

        val random = SubscriptionDeviceProfile.generateRandomHwid()
        assertTrue(isValidCustomHwid(random))
        assertTrue(random.matches(Regex("[a-f0-9]{32}")))

        assertFalse(isValidCustomHwid("abc"))
        assertFalse(isValidCustomHwid("bad hwid"))
        assertFalse(isValidCustomHwid("bad\nhwid"))
        assertFalse(isValidCustomHwid("кириллица1234"))
        assertFalse(isValidDeviceHeaderValue("Model\r\nInjected"))
        assertFalse(isValidDeviceHeaderValue("Модель"))

        val key = requireNotNull(SubscriptionHwidPolicy.key(source))
        val encoded = SubscriptionHwidPreferences.encodeProfiles(
            mapOf(key to custom, "b".repeat(64) to SubscriptionDeviceProfile())
        )
        assertEquals(mapOf(key to custom), SubscriptionHwidPreferences.decodeProfiles(encoded))
        for (invalid in listOf(
            "[]",
            """{"not-a-key":{"os":"iOS"}}""",
            """{"$key":{"unknown":"x"}}""",
            """{"$key":{"hwid":"ab"}}""",
            """{"$key":{"model":"Модель"}}""",
            """{"$key":{"os":123}}"""
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                SubscriptionHwidPreferences.decodeProfiles(invalid)
            }
        }
    }
}
