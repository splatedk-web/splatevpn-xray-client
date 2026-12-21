package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

class SubscriptionDiagnosticsTest {
    private val sampleUrl = "https://panel.spl-project.cyou:8443/services_vk/api/secret-token"

    @Test
    fun reportsRejectedDownloadAsLocalFailure() {
        val rejected = InterruptedIOException("executor rejected").apply {
            initCause(java.util.concurrent.RejectedExecutionException())
        }
        val error = subscriptionNetworkError(rejected, sampleUrl)
        assertSame(rejected, error.cause)
        assertTrue(error.message.orEmpty().contains("перезапустите SplateVPN"))
        assertFalse(error.message.orEmpty().contains("panel.spl-project.cyou"))
    }

    @Test
    fun reportsHttpStatusAndHost() {
        val error = subscriptionNetworkError(SubscriptionHttpException(403), sampleUrl)
        assertTrue(error is IOException)
        assertEquals("Ошибка загрузки подписки: сервер вернул HTTP 403 (panel.spl-project.cyou)", error.message)
    }

    @Test
    fun reportsTimeoutForSocketAndOkHttpCallTimeout() {
        val socketTimeout = subscriptionNetworkError(SocketTimeoutException("Read timed out"), sampleUrl)
        assertEquals("Ошибка загрузки подписки: превышено время ожидания (panel.spl-project.cyou)", socketTimeout.message)

        val callTimeout = subscriptionNetworkError(InterruptedIOException("timeout"), sampleUrl)
        assertEquals("Ошибка загрузки подписки: превышено время ожидания (panel.spl-project.cyou)", callTimeout.message)

        val handshakeTimeout = SSLHandshakeException("Handshake timed out").apply {
            initCause(SocketTimeoutException("connect timed out"))
        }
        assertEquals(
            "Ошибка загрузки подписки: превышено время ожидания (panel.spl-project.cyou)",
            subscriptionNetworkError(handshakeTimeout, sampleUrl).message
        )
    }

    @Test
    fun reportsDnsAndConnectFailuresSeparately() {
        val dns = subscriptionNetworkError(UnknownHostException("panel.spl-project.cyou"), sampleUrl)
        assertEquals(
            "Ошибка загрузки подписки: ошибка DNS (не удалось определить адрес) (panel.spl-project.cyou)",
            dns.message
        )

        val connect = subscriptionNetworkError(ConnectException("Connection refused"), sampleUrl)
        assertEquals(
            "Ошибка загрузки подписки: не удалось подключиться к серверу (panel.spl-project.cyou)",
            connect.message
        )
    }

    @Test
    fun reportsConnectionResetAndTlsTransportResetWithoutBreakingCertErrors() {
        val reset = subscriptionNetworkError(SocketException("Connection reset"), sampleUrl)
        assertEquals("Ошибка загрузки подписки: обрыв соединения (panel.spl-project.cyou)", reset.message)

        val tlsReset = SSLHandshakeException("Remote host terminated the handshake").apply {
            initCause(EOFException("TLS peer closed"))
        }
        assertEquals(
            "Ошибка загрузки подписки: обрыв соединения (panel.spl-project.cyou)",
            subscriptionNetworkError(tlsReset, sampleUrl).message
        )

        val certFailure = SSLHandshakeException("TLS handshake failed").apply {
            initCause(CertificateException("Untrusted certificate"))
        }
        assertTrue(
            subscriptionNetworkError(certFailure, sampleUrl).message.orEmpty()
                .contains("не прошёл проверку")
        )
    }

    @Test
    fun usesSuppressedRouteFailureWhenTopLevelWrapperIsGeneric() {
        val antiDpiWrapper = IOException("Anti-DPI network module is not ready").apply {
            addSuppressed(SocketException("Connection reset by peer"))
        }
        assertEquals(
            "Ошибка загрузки подписки: обрыв соединения (panel.spl-project.cyou)",
            subscriptionNetworkError(antiDpiWrapper, sampleUrl).message
        )
    }

    @Test
    fun preservesDomainExceptionsAndOmitsEmptyHost() {
        val wifi = WifiRequiredException()
        assertSame(wifi, subscriptionNetworkError(wifi, sampleUrl))

        val parserError = subscriptionNetworkError(IllegalArgumentException("В подписке не найдено подходящих узлов"), "")
        assertEquals("В подписке не найдено подходящих узлов", parserError.message)

        val noHostReset = subscriptionNetworkError(EOFException("unexpected end of stream"), "")
        assertEquals("Ошибка загрузки подписки: обрыв соединения", noHostReset.message)

        val vpnRequired = subscriptionNetworkError(IOException("VPN must be connected for this request"), sampleUrl)
        assertEquals(
            "Ошибка загрузки подписки: включена «Загрузка только через VPN», но VPN не подключён (panel.spl-project.cyou)",
            vpnRequired.message
        )
    }

    @Test
    fun logSummaryIncludesCausesAndSuppressedWhileRedactingUrls() {
        val direct = SocketException("Connection reset for $sampleUrl")
        val fallback = IOException("Anti-DPI failed").apply { addSuppressed(direct) }
        val summary = subscriptionFailureLogSummary(fallback)

        assertTrue(summary.contains("IOException(Anti-DPI failed)"))
        assertTrue(summary.contains("SocketException(Connection reset for [url])"))
        assertFalse(summary.contains("secret-token"))
    }
}
