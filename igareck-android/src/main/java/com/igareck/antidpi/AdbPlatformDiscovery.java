package com.igareck.antidpi;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;

import java.lang.reflect.Method;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/** Android 17's public service picker and discovery of services approved in that picker. */
final class AdbPlatformDiscovery {
    static final String CONNECTION_SERVICE = "_adb-tls-connect._tcp";
    static final int PERMISSION_DENIED = 7; // NsdManager.FAILURE_PERMISSION_DENIED in API 37.

    private AdbPlatformDiscovery() {}

    // LinkProperties is authoritative even on builds that restrict NetworkInterface enumeration.
    // An mDNS answer alone must never select another handset on the same Wi-Fi.
    static List<InetAddress> wifiAddresses(Context context) {
        List<InetAddress> result = new ArrayList<>();
        if (context == null) return result;
        try {
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            if (cm == null) return result;
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                LinkProperties properties = cm.getLinkProperties(network);
                if (properties == null) continue;
                for (LinkAddress link : properties.getLinkAddresses()) {
                    InetAddress ip = link.getAddress();
                    if (!ip.isAnyLocalAddress() && !ip.isLoopbackAddress() && !ip.isLinkLocalAddress()
                            && !ip.isMulticastAddress() && !result.contains(ip)) result.add(ip);
                }
            }
        } catch (SecurityException denied) {
            result.clear();
        }
        return result;
    }

    static boolean isOwnService(Context context, NsdServiceInfo info) {
        if (AdbDiscovery.own(info)) return true;
        List<InetAddress> addresses = wifiAddresses(context);
        if (Build.VERSION.SDK_INT >= 34) {
            for (InetAddress host : info.getHostAddresses()) if (addresses.contains(host)) return true;
        }
        return info.getHost() != null && addresses.contains(info.getHost());
    }

    static boolean isAvailable() {
        return Build.VERSION.SDK_INT >= 37 && Api37.METHODS != null;
    }

    static void discoverApproved(NsdManager manager, Executor executor, NsdManager.DiscoveryListener listener)
            throws ReflectiveOperationException {
        Api37 api = requireApi();
        api.discover.invoke(manager, api.request("FLAG_USER_APPROVED_ONLY"), executor, listener);
    }

    static AutoCloseable pickConnectionPort(Context context, IntConsumer result) throws ReflectiveOperationException {
        Api37 api = requireApi();
        NsdManager manager = context.getSystemService(NsdManager.class);
        if (manager == null) throw new IllegalStateException("Android service discovery is unavailable");
        AtomicBoolean finished = new AtomicBoolean();
        NsdManager.ServiceInfoCallback callback = new NsdManager.ServiceInfoCallback() {
            private void complete(int port) {
                if (!finished.compareAndSet(false, true)) return;
                try { manager.unregisterServiceInfoCallback(this); }
                catch (IllegalArgumentException ignored) { /* System already unregistered the picker. */ }
                result.accept(port);
            }

            @Override public void onServiceUpdated(NsdServiceInfo info) {
                int port = info.getPort();
                if (port < 1024 || port > 65535 || info.getHostAddresses().isEmpty()) return;
                complete(isOwnService(context, info) ? port : 0);
            }

            @Override public void onServiceInfoCallbackRegistrationFailed(int code) {
                AppLog.line("ADB_DISCOVERY", "Android service picker failed code=" + code);
                complete(0);
            }

            @Override public void onServiceLost() {}

            @Override public void onServiceInfoCallbackUnregistered() { complete(0); }
        };
        api.register.invoke(manager, api.request("FLAG_SHOW_PICKER"), context.getMainExecutor(), callback);
        return () -> {
            if (!finished.compareAndSet(false, true)) return;
            try {
                manager.unregisterServiceInfoCallback(callback);
            } catch (IllegalArgumentException ignored) {
                // Android may have already unregistered the picker.
            }
        };
    }

    private static Api37 requireApi() {
        if (!isAvailable()) throw new IllegalStateException("Android service picker is unavailable");
        return Api37.METHODS;
    }

    // These APIs run only on Android 17+. The rest of the project still compiles with SDK 35.
    private static final class Api37 {
        static final Api37 METHODS = load();
        final Class<?> request;
        final Class<?> builder;
        final Method discover;
        final Method register;

        private Api37() throws ReflectiveOperationException {
            request = Class.forName("android.net.nsd.DiscoveryRequest");
            builder = Class.forName("android.net.nsd.DiscoveryRequest$Builder");
            request.getField("FLAG_SHOW_PICKER");
            request.getField("FLAG_USER_APPROVED_ONLY");
            discover = NsdManager.class.getMethod("discoverServices", request, Executor.class,
                    NsdManager.DiscoveryListener.class);
            register = NsdManager.class.getMethod("registerServiceInfoCallback", request, Executor.class,
                    NsdManager.ServiceInfoCallback.class);
        }

        Object request(String flag) throws ReflectiveOperationException {
            Object value = builder.getConstructor(String.class).newInstance(CONNECTION_SERVICE);
            builder.getMethod("setFlags", long.class).invoke(value, request.getField(flag).getLong(null));
            return builder.getMethod("build").invoke(value);
        }

        private static Api37 load() {
            try {
                return new Api37();
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }
}
