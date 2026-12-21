package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test

class TorMoatClientTest {
    private val fp = "A".repeat(40)

    @Test fun parsesAndValidatesMoatResponseWhileDroppingMalformedLines() {
        val validWeb = "webtunnel 192.0.2.3:443 $fp url=https://bridge.example.org/secret"
        val validMeek = "meek_lite 192.0.2.4:443 $fp url=https://meek.example.org/ front=cdn.example.org"
        val injected = "obfs4 192.0.2.5:443 $fp\nSocksPort 0.0.0.0:9050"
        val json = """
            {
              "country": "ru",
              "settings": [
                {
                  "bridges": {
                    "type": "webtunnel",
                    "bridge_strings": ["$validWeb", "$injected", "invalid-line"]
                  }
                },
                {
                  "bridges": {
                    "type": "meek_lite",
                    "bridge_strings": ["$validMeek"]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = TorMoatClient.parseMoatResponse(json)
        assertEquals("ru", parsed.country)
        assertEquals("webtunnel", parsed.transport)
        assertEquals(listOf(validWeb, validMeek), parsed.bridges)
    }
}
