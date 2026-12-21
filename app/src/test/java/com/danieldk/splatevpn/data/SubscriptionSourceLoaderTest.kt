package com.danieldk.splatevpn.data

import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class SubscriptionSourceLoaderTest {

    @Test
    fun autoModeFallsBackThroughSplateHappIncyAndClash() = runBlocking {
        val seenAgents = mutableListOf<String>()
        val loader = SubscriptionSourceLoader(
            fetch = { _, agent, _ ->
                seenAgents += agent
                if (agent == SubscriptionUserAgent.INCY.header) {
                    SubscriptionResponse(200, "vless://ok", Headers.Builder().build())
                } else {
                    SubscriptionResponse(403, "", Headers.Builder().build())
                }
            },
            deviceBound = false,
            userAgent = SubscriptionUserAgent.AUTO,
            candidates = ::listOf
        )

        val loaded = loader.load("https://sub.example/token", viaVpn = false) { response ->
            if (response.content == "vless://ok") listOf("node1") else emptyList()
        }

        assertEquals(listOf("node1"), loaded.nodes)
        assertEquals(SubscriptionUserAgent.INCY, loaded.resolvedUserAgent)
        assertEquals(
            listOf(
                SubscriptionUserAgent.V2RAY.header,
                SubscriptionUserAgent.SPLATE.header,
                SubscriptionUserAgent.HAPP.header,
                SubscriptionUserAgent.INCY.header
            ),
            seenAgents
        )
    }

    @Test
    fun autoModeDoesNotRetryNetworkErrorsWithOtherUserAgents() {
        val seenAgents = mutableListOf<String>()
        val loader = SubscriptionSourceLoader(
            fetch = { _, agent, _ ->
                seenAgents += agent
                throw IOException("TLS handshake failed")
            },
            deviceBound = false,
            userAgent = SubscriptionUserAgent.AUTO,
            candidates = ::listOf
        )

        assertThrows(IOException::class.java) {
            runBlocking {
                loader.load("https://sub.example/token", viaVpn = false) { listOf("node1") }
            }
        }
        assertEquals(listOf(SubscriptionUserAgent.V2RAY.header), seenAgents)
    }
}
