package com.danieldk.splatevpn.data

import java.io.IOException

/** Handshake transport resets can be retried, but trust and hostname failures cannot. */
internal fun isSubscriptionCertificateFailure(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    if (causes.any { it is java.security.cert.CertificateException ||
            it is java.security.cert.CertPathValidatorException || it is javax.net.ssl.SSLPeerUnverifiedException }) return true
    val handshake = causes.filterIsInstance<javax.net.ssl.SSLHandshakeException>().firstOrNull() ?: return false
    val transportClosed = causes.any { it is java.io.EOFException || it is java.net.SocketException || it is java.net.SocketTimeoutException }
    val message = handshake.message.orEmpty().lowercase()
    val resetMessage = listOf("connection reset", "broken pipe", "unexpected eof", "remote host terminated", "connection closed", "connection abort", "timed out")
        .any(message::contains)
    return !transportClosed && !resetMessage
}

internal fun isSubscriptionRouteFailure(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    return causes.any { it is IOException } && causes.none {
        it is WifiRequiredException || it is SubscriptionHwidException || it is SubscriptionHttpException ||
            it is SubscriptionDowngradeException || it is IllegalArgumentException || it is java.net.UnknownServiceException
    } && !isSubscriptionCertificateFailure(error)
}

internal fun isRetryableSubscriptionFailure(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    if (causes.any { it is WifiRequiredException }) return true
    if (causes.any { it is SubscriptionHwidException }) return false
    if (causes.any { it is SubscriptionDowngradeException }) return false
    val http = causes.filterIsInstance<SubscriptionHttpException>().firstOrNull()
    if (http != null) return http.status in setOf(408, 425, 429) || http.status in 500..599
    if (causes.any { it is IllegalArgumentException }) return false
    if (isSubscriptionCertificateFailure(error)) return false
    return causes.any { it is IOException }
}

/** Persist only categories, never a URL containing a private subscription token. */
internal fun subscriptionFailureLabel(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    if (causes.any { it is WifiRequiredException }) return "Wi-Fi required"
    causes.filterIsInstance<SubscriptionHwidException>().firstOrNull()?.let {
        return when (it.reason) {
            SubscriptionHwidFailure.REQUIRED -> "HWID required"
            SubscriptionHwidFailure.DEVICE_LIMIT -> "HWID device limit reached"
        }
    }
    if (causes.any { it is SubscriptionDowngradeException }) return "HTTPS downgrade rejected"
    causes.filterIsInstance<SubscriptionHttpException>().firstOrNull()?.let { return "HTTP ${it.status}" }
    if (causes.any { it is SubscriptionPlaceholderException }) return "Subscription contains only service placeholders"
    if (causes.any { it is IllegalArgumentException }) return "Invalid subscription data"
    if (isSubscriptionCertificateFailure(error)) return "TLS certificate error"
    return if (causes.any { it is IOException }) "Network error" else "Invalid subscription data"
}
