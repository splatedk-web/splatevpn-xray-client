package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.LocalProxyAccess
import com.danieldk.splatevpn.vpn.LocalProxyCredentials
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/** Keeps DNS at the configured proxy and authentication confined to this request's sockets. */
internal fun subscriptionSocksClient(base: OkHttpClient, proxy: ChainFrontOutbound.LocalSocks): OkHttpClient {
    val credentials = if (proxy.username.isEmpty() && proxy.password.isEmpty()) null
        else LocalProxyCredentials(proxy.username, proxy.password)
    val factory = object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                val destination = endpoint as? InetSocketAddress ?: throw IOException("Unsupported subscription address")
                val timeoutMs = timeout.coerceAtLeast(1_500)
                super.connect(InetSocketAddress(proxy.host, proxy.port), timeoutMs)
                val previousTimeout = soTimeout
                soTimeout = timeoutMs
                try {
                    LocalProxyAccess.negotiateSocks(this, credentials, destination.hostString, destination.port,
                        timeoutMs, requireRunningVpn = false)
                } finally {
                    soTimeout = previousTimeout
                }
            }
        }
        override fun createSocket(host: String, port: Int): Socket = createSocket().apply {
            try { connect(InetSocketAddress.createUnresolved(host, port), 15_000) }
            catch (error: Exception) { close(); throw error }
        }
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) = createSocket(host, port)
        override fun createSocket(host: InetAddress, port: Int) = createSocket(host.hostAddress ?: host.hostName, port)
        override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int) = createSocket(host, port)
    }
    return base.newBuilder().proxy(Proxy.NO_PROXY).socketFactory(factory)
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
        })
        .build()
}
