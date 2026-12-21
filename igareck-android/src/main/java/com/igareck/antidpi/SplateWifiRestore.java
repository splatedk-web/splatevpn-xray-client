package com.igareck.antidpi;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

/** Restore the paired helper independently of VPN auto-connect. Never approve a Wi-Fi network. */
final class SplateWifiRestore {
    private static final String OPTION = "restore_on_wifi";
    private static boolean selected;
    private static ConnectivityManager.NetworkCallback networkCallback;
    private static ContentObserver debuggingObserver;

    private SplateWifiRestore() {}

    static boolean allowed(Context c) {
        return AutoActivation.prefs(c).getBoolean(OPTION, true);
    }

    static synchronized void configure(Context c, Bundle options) {
        if (options.containsKey("selected")) selected = options.getBoolean("selected");
        if (options.containsKey(OPTION)) {
            boolean enabled = options.getBoolean(OPTION);
            AutoActivation.prefs(c).edit().putBoolean(OPTION, enabled).apply();
            if (enabled) AutoActivation.setRestorePaused(c, false);
        }
        boolean wanted = selected && allowed(c);
        boolean changed = wanted != AutoActivation.restoreEnabled(c);
        if (changed) AutoActivation.setRestoreEnabled(c, wanted);
        if (!wanted) {
            if (changed || networkCallback != null || debuggingObserver != null) {
                stopObserving(c);
                ServiceRestoration.cancelCurrent();
                ServiceRestoration.cancelJobs(c);
            }
            return;
        }
        AppLog.init(c);
        PacketBridge.init(c);
        observe(c);
        if (options.getBoolean("boot")) {
            ServiceRestoration.boot(c, "boot_completed");
        } else {
            ServiceRestoration.reconcile(c);
            if (!PacketBridge.hasActiveWorker()) ServiceRestoration.scheduleRetry(c, 1000);
        }
    }

    static boolean ready(Context c) {
        return c.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED
                && WirelessDebugging.enabled(c) == 1 && AutoActivation.wifiConnected(c)
                && !RootNfqwsController.isActive()
                && PlainAdbActivator.diagnoseTapCompatibility(c).getBoolean("tap_compatible");
    }

    // The Wi-Fi callback often arrives before Android has restored wireless debugging.
    // A persisted job can be the only surviving observer after a cold start.
    static void awaitAndroid(Context c, ServiceRestoration.Attempt attempt) throws InterruptedException {
        if (c.checkSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED
                || RootNfqwsController.isActive()
                || !PlainAdbActivator.diagnoseTapCompatibility(c).getBoolean("tap_compatible")) return;
        long deadline = SystemClock.elapsedRealtime() + 15000;
        while (attempt.wanted(c) && SystemClock.elapsedRealtime() < deadline
                && !PacketBridge.hasActiveWorker() && !EmbeddedAdb.busy()) {
            if (WirelessDebugging.enabled(c) == 1 && AutoActivation.wifiConnected(c)) return;
            Thread.sleep(500);
        }
    }

    private static void observe(Context c) {
        if (networkCallback == null) {
            ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    if (!PacketBridge.hasActiveWorker()) ServiceRestoration.scheduleRetry(c, 1000);
                }
            };
            try {
                c.getSystemService(ConnectivityManager.class).registerNetworkCallback(ServiceRestoration.wifiRequest(), callback);
                networkCallback = callback;
            } catch (RuntimeException e) {
                AppLog.line("SERVICE_RESTORE", "Wi-Fi callback unavailable: " + e.getClass().getSimpleName());
            }
        }
        if (debuggingObserver == null) {
            ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange) {
                    if (WirelessDebugging.enabled(c) == 1 && !PacketBridge.hasActiveWorker())
                        ServiceRestoration.scheduleRetry(c, 0);
                }
            };
            try {
                c.getContentResolver().registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, observer);
                debuggingObserver = observer;
            } catch (RuntimeException e) {
                AppLog.line("SERVICE_RESTORE", "Wireless debugging observer unavailable: " + e.getClass().getSimpleName());
            }
        }
    }

    private static void stopObserving(Context c) {
        if (networkCallback != null) {
            try { c.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback); }
            catch (IllegalArgumentException ignored) {}
            networkCallback = null;
        }
        if (debuggingObserver != null) {
            c.getContentResolver().unregisterContentObserver(debuggingObserver);
            debuggingObserver = null;
        }
    }
}
