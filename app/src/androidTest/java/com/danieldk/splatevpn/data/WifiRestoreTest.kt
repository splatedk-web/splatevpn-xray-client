package com.danieldk.splatevpn.data

import android.app.job.JobScheduler
import android.content.Context
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class WifiRestoreTest {
    @Test fun pairedBootSchedulesOnlyWifiAndHonorsPauseAndModeChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") && IgareckRuntime.isAdbNfqwsSupported)
        val identity = File(context.filesDir, "adb_identity.enc")
        val adb = context.getSharedPreferences("embedded_adb", Context.MODE_PRIVATE)
        val options = context.getSharedPreferences("activation_options", Context.MODE_PRIVATE)
        val scheduler = requireNotNull(context.getSystemService(JobScheduler::class.java))
        val config = ChainProxyConfig(mode = ChainProxyMode.IGARECK, engine = HybridBypassEngine.ADB_NFQWS2)
        fun debugging() = Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", -1)
        fun watch() = scheduler.getPendingJob(9402)
        fun disabled() {
            assertNull(scheduler.getPendingJob(9401))
            assertNull(watch())
        }
        // Disposable emulator only. A presence marker tests scheduling, never ADB authentication.
        assumeTrue(debugging() == 0 && !identity.exists() && !File(identity.path + ".bak").exists())
        assumeTrue(!adb.getBoolean("paired", false) && !adb.getBoolean("repair_required", false))
        val oldOptions = listOf("restore_enabled", "restore_paused", "restore_on_wifi").associateWith {
            if (options.contains(it)) options.getBoolean(it, false) else null
        }
        val original = (context.applicationContext as com.danieldk.splatevpn.SplateApplication)
            .settingsManager.getChainProxyConfig()
        val hadPaired = adb.contains("paired")
        assertTrue(identity.createNewFile())
        try {
            IgareckRuntime.setRestoreOnWifi(context, true)
            IgareckRuntime.syncWifiRestore(context, config, boot = true)
            disabled()
            adb.edit().putBoolean("paired", true).commit()
            IgareckRuntime.syncWifiRestore(context, config, boot = true)
            val job = requireNotNull(watch())
            assertTrue(job.isPersisted)
            assertTrue(job.requiredNetwork!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
            assertTrue(job.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
            assertNotNull(scheduler.getPendingJob(9401))
            assertEquals(0, debugging())
            assertFalse(IgareckRuntime.status(context).activated)
            IgareckRuntime.setRestoreOnWifi(context, false)
            disabled()
            IgareckRuntime.syncWifiRestore(context, config, boot = true)
            disabled()
            IgareckRuntime.setRestoreOnWifi(context, true)
            assertNotNull(watch())
            options.edit().putBoolean("restore_paused", true).commit()
            IgareckRuntime.syncWifiRestore(context, config, boot = true)
            disabled()
            IgareckRuntime.setRestoreOnWifi(context, true)
            for (other in listOf(config.copy(engine = HybridBypassEngine.ROOT_NFQWS2),
                config.copy(engine = HybridBypassEngine.SOCKET_ZERO_ROOT), ChainProxyConfig())) {
                IgareckRuntime.syncWifiRestore(context, config)
                assertNotNull(watch())
                IgareckRuntime.syncWifiRestore(context, other)
                disabled()
            }
            assertEquals(0, debugging())
        } finally {
            IgareckRuntime.syncWifiRestore(context, ChainProxyConfig())
            identity.delete()
            adb.edit().apply { if (hadPaired) putBoolean("paired", false) else remove("paired") }.commit()
            options.edit().apply {
                oldOptions.forEach { (key, value) -> if (value == null) remove(key) else putBoolean(key, value) }
            }.commit()
            IgareckRuntime.syncWifiRestore(context, original)
        }
    }
}
