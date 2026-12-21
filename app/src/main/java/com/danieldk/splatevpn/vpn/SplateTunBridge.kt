package com.danieldk.splatevpn.vpn

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.annotation.Keep

class SplateTunBridge(private val vpnInterface: ParcelFileDescriptor) {

    /** Called once for each original TUN flow, on a dedicated native thread. */
    @Keep
    fun interface FlowIdentityResolver {
        fun resolve(
            protocol: Int,
            localAddress: String,
            localPort: Int,
            remoteAddress: String,
            remotePort: Int
        ): String?
    }

    companion object {
        private const val TAG = "SplateTunBridge"

        init {
            try {
                System.loadLibrary("splatetun")
                Log.d(TAG, "libsplatetun.so loaded successfully")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load libsplatetun.so", t)
            }
        }

        @JvmStatic
        private external fun TProxyStartService(configPath: String, fd: Int)

        @JvmStatic
        private external fun TProxyStopService()

        @JvmStatic
        private external fun TProxyStartServiceWithIdentity(configPath: String, fd: Int, resolver: Any?): Boolean

        @JvmStatic
        private external fun TProxyStopServiceWithIdentity(): Boolean

        @JvmStatic
        private external fun TProxyIsRunning(): Boolean

        @JvmStatic
        private external fun TProxyIdentityApiVersion(): Int

        @JvmStatic
        private external fun TProxyGetStats(): LongArray

        @JvmStatic
        private external fun TProxyDrainTraffic(buffer: java.nio.ByteBuffer?): Int

        internal fun drainTraffic(buffer: java.nio.ByteBuffer?): Int = TProxyDrainTraffic(buffer)

        fun identityApiVersion(): Int = runCatching { TProxyIdentityApiVersion() }.getOrDefault(0)
    }

    fun start(configPath: String, resolver: FlowIdentityResolver? = null) {
        try {
            if (resolver != null) check(identityApiVersion() == 1) {
                "Native TUN does not support authenticated app identities"
            }
            Log.d(TAG, "Starting native TUN bridge, fd: ${vpnInterface.fd}")
            if (identityApiVersion() == 1) {
                check(TProxyStartServiceWithIdentity(configPath, vpnInterface.fd, resolver)) {
                    "Native TUN rejected startup"
                }
            } else {
                TProxyStartService(configPath, vpnInterface.fd)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Error starting native TUN bridge", t)
            throw IllegalStateException("Failed to start native TUN tunnel", t)
        }
    }

    fun isRunning(): Boolean = runCatching { TProxyIsRunning() }.getOrDefault(false)

    fun stop() {
        try {
            Log.d(TAG, "Stopping native TUN bridge...")
            if (identityApiVersion() == 1) TProxyStopServiceWithIdentity() else TProxyStopService()
        } catch (t: Throwable) {
            Log.e(TAG, "Error stopping native TUN bridge", t)
        }
    }

    fun getStats(): LongArray {
        return try {
            TProxyGetStats()
        } catch (t: Throwable) {
            LongArray(0)
        }
    }
}
