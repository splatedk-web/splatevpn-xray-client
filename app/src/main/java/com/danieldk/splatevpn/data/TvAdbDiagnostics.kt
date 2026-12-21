package com.danieldk.splatevpn.data

import android.content.Context
import android.os.Build
import java.net.InetSocketAddress
import java.net.Socket

/** A snapshot requested by the TV user. Do not start ADB, send a key or collect raw logs. */
internal data class TvAdbDiagnostics(
    val model: String,
    val android: String,
    val abi: String,
    val transport: IgareckTransport?,
    val preferred: HybridBypassEngine,
    val enabled: Boolean,
    val status: IgareckRuntime.Status,
    val supported: Boolean,
    val loopbackOpen: Boolean?,
    val lastResult: String,
    val lastSuccessMs: Long
) {
    companion object {
        fun read(context: Context, config: ChainProxyConfig, route: IgareckTransport?): TvAdbDiagnostics {
            val status = IgareckRuntime.status(context)
            val history = context.getSharedPreferences("tv_adb_diagnostics", Context.MODE_PRIVATE)
            val open = if (status.activationBusy || status.adbLocalNetworkDenied) null else {
                try {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", 5555), 700) }
                    true
                } catch (_: SecurityException) {
                    null
                } catch (_: java.io.IOException) {
                    false
                }
            }
            return TvAdbDiagnostics(
                Build.MODEL, Build.VERSION.RELEASE, Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
                route, config.engine, config.mode == ChainProxyMode.IGARECK, status,
                IgareckRuntime.isAdbNfqwsSupported, open, history.getString("result", "").orEmpty(),
                history.getLong("success_ms", 0L)
            )
        }
    }
}
