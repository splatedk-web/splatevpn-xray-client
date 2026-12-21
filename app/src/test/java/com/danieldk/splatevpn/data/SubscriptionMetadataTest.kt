package com.danieldk.splatevpn.data

import okhttp3.Headers
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class SubscriptionMetadataTest {
    private fun response(vararg headers: Pair<String, String>) = SubscriptionResponse(200, "", Headers.Builder().apply {
        headers.forEach { (key, value) -> add(key, value) }
    }.build())
    private fun encoded(text: String) = "base64:" + Base64.getEncoder().encodeToString(text.toByteArray())

    @Test fun decodesPanelTitleAnnouncementLinksAndRecommendedInterval() {
        val metadata = SubscriptionMetadata.from(response("Profile-Title" to encoded("Название провайдера"),
            "Announce" to encoded("Описание\nВторая строка"), "Profile-Web-Page-Url" to "https://example.com/portal",
            "Support-Url" to "https://t.me/example", "Profile-Update-Interval" to "12"))
        assertEquals("Название провайдера", metadata.title)
        assertEquals("Описание\nВторая строка", metadata.announcement)
        assertEquals("https://example.com/portal", metadata.website)
        assertEquals("https://t.me/example", metadata.support)
        assertEquals(12, metadata.updateHours)
        assertEquals(metadata, SubscriptionMetadata.decode(metadata.encode()))
    }

    @Test fun rejectsExecutableLinksAndInvalidIntervalsWithoutRejectingTheSubscription() {
        val metadata = SubscriptionMetadata.from(response("profile-title" to "base64:not-base64!",
            "support-url" to "javascript:alert(1)", "profile-web-page-url" to "file:///private/data",
            "profile-update-interval" to "-1"))
        assertEquals(SubscriptionMetadata(), metadata)
    }

    @Test fun remoteTitleReplacesAddressAndTracksPreviouslyAutomaticName() {
        val fresh = SubscriptionMetadata(title = "New title")
        val previous = SubscriptionMetadata(title = "Old title")
        val sub = SubscriptionEntity("source", "https://example.com/sub", "https://example.com/sub")
        assertEquals("New title", fresh.displayName(sub))
        assertEquals("New title", fresh.displayName(sub.copy(name = "example.com")))
        assertEquals("New title", fresh.displayName(sub.copy(name = "Old title", publisherMetadataJson = previous.encode())))
    }

    @Test fun updatesPreserveUserDefinedNames() {
        val sub = SubscriptionEntity("source", "My custom name", "https://example.com/sub",
            publisherMetadataJson = SubscriptionMetadata(title = "Provider title").encode())
        assertEquals("My custom name", SubscriptionMetadata(title = "Renamed by provider").displayName(sub))
    }

    @Test fun oldBackupsAndMalformedMetadataAreSafe() {
        assertEquals(SubscriptionMetadata(), SubscriptionMetadata.decode(null))
        assertEquals(SubscriptionMetadata(), SubscriptionMetadata.decode("{"))
        assertEquals(SubscriptionMetadata(), SubscriptionMetadata.decode("{}"))
        assertEquals("", SubscriptionMetadata.decode("{\"website\":\"data:text/html,test\"}").website)
    }

    @Test fun parsesSubscriptionUserInfoFromHeaderScientificAndMillis() {
        val info = SubscriptionUserInfo.parse("upload=1.5e6; download=2500000.0, total=1.073741824e+10 expire=1799999999000")
        assertTrue(info.present)
        assertEquals(1_500_000L, info.upload)
        assertEquals(2_500_000L, info.download)
        assertEquals(10_737_418_240L, info.total)
        assertEquals(1_799_999_999L, info.expire)

        val unlimited = SubscriptionUserInfo.parse("upload=0; download=52428800; total=0; expire=0")
        assertTrue(unlimited.present)
        assertEquals(52_428_800L, unlimited.download)
        assertEquals(0L, unlimited.total)
    }

    @Test fun readsUserInfoAndMetadataFromPlainAndBase64BodyDirectives() {
        val plainBody = """
            #profile-title: ${encoded("Тест провайдер")}
            #subscription-userinfo: upload=1024; download=2048; total=1048576; expire=1800000000
            #support-url: https://t.me/testsupport
            vless://00000000-0000-0000-0000-000000000000@example.com:443#Node1
        """.trimIndent()
        val plainResp = SubscriptionResponse(200, plainBody, Headers.Builder().build())
        val plainMeta = SubscriptionMetadata.from(plainResp)
        val plainInfo = SubscriptionUserInfo.from(plainResp)
        assertEquals("Тест провайдер", plainMeta.title)
        assertEquals("https://t.me/testsupport", plainMeta.support)
        assertTrue(plainInfo.present)
        assertEquals(1024L, plainInfo.upload)
        assertEquals(2048L, plainInfo.download)
        assertEquals(1048576L, plainInfo.total)
        assertEquals(1800000000L, plainInfo.expire)

        val base64Body = Base64.getEncoder().encodeToString(plainBody.toByteArray(Charsets.UTF_8))
        val b64Resp = SubscriptionResponse(200, base64Body, Headers.Builder().build())
        val b64Meta = SubscriptionMetadata.from(b64Resp)
        val b64Info = SubscriptionUserInfo.from(b64Resp)
        assertEquals("Тест провайдер", b64Meta.title)
        assertTrue(b64Info.present)
        assertEquals(1048576L, b64Info.total)
    }
}
