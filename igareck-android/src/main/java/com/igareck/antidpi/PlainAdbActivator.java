package com.igareck.antidpi;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.github.muntashirakon.adb.AdbConnection;
import io.github.muntashirakon.adb.AdbPairingRequiredException;
import io.github.muntashirakon.adb.AdbStream;

/**
 * Local plain ADB TCP (default port 5555, no TLS pairing) bootstrap for Android TV 11+
 * devices that expose "Network debugging" instead of Wireless Debugging with a 6-digit code.
 */
final class PlainAdbActivator {
    static final int DEFAULT_PORT = 5555;

    private static final int AUTH_TIMEOUT_MS = 60_000;
    private static final AtomicBoolean active = new AtomicBoolean();
    private static volatile String stage = "";

    static String stage() { return stage; }

    private static void progress(String value) {
        stage = value;
        AppLog.line("TV_ADB", "stage=" + value);
    }

    private static final long TAP_COMPAT_CACHE_TTL_MS = 5_000L;
    private static volatile String cachedPhysicalEth;
    private static volatile long cachedPhysicalEthCheckedAtMs;

    static Bundle diagnoseTapCompatibility(Context context) {
        Bundle b = new Bundle();
        boolean sdkOk = Build.VERSION.SDK_INT >= 30;
        String conflictingEth = findPhysicalEthernetInterfaceCached();
        // Do NOT gate on context.getSystemService("ethernet") != null here:
        // EthernetManager is @SystemApi and returns null in unprivileged app UIDs on Android 13-17
        // even when shell UID 2000 TapSession works normally.
        b.putBoolean("sdk_ok", sdkOk);
        b.putBoolean("has_physical_eth", !conflictingEth.isEmpty());
        b.putString("physical_eth_name", conflictingEth);
        b.putBoolean("tap_compatible", sdkOk && conflictingEth.isEmpty());
        return b;
    }

    private static String findPhysicalEthernetInterfaceCached() {
        long now = SystemClock.elapsedRealtime();
        String cached = cachedPhysicalEth;
        if (cached != null && now - cachedPhysicalEthCheckedAtMs < TAP_COMPAT_CACHE_TTL_MS) {
            return cached;
        }
        String found = findPhysicalEthernetInterface();
        cachedPhysicalEth = found;
        cachedPhysicalEthCheckedAtMs = now;
        return found;
    }

    static boolean possibleConflict(String name, int sdk) {
        return name.matches("eth[0-9]+") || (sdk >= 35 && name.matches("usb[0-9]+"));
    }

    private static String findPhysicalEthernetInterface() {
        try {
            Enumeration<NetworkInterface> list = NetworkInterface.getNetworkInterfaces();
            while (list != null && list.hasMoreElements()) {
                NetworkInterface ni = list.nextElement();
                String name = ni.getName();
                // Android 15+ may expose an unused Ethernet device. The worker checks
                // EthernetManager's managed list before requesting any TAP.
                if (name != null && possibleConflict(name, Build.VERSION.SDK_INT) &&
                        (Build.VERSION.SDK_INT < 35 || ni.isUp())) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static void activate(Context context, int rawPort) throws Exception {
        if (Build.VERSION.SDK_INT < 30) {
            throw new IOException("ADB TapSession поддерживается с Android 11+. На Android 8–10 используйте Root (nfqws2) или Сокетный режим.");
        }
        int port = rawPort > 0 ? rawPort : DEFAULT_PORT;
        if (port < 1024 || port > 65535) {
            throw new IllegalArgumentException("Неверный порт ADB: " + port);
        }
        AppLog.init(context.getApplicationContext());
        PacketBridge.init(context.getApplicationContext());
        if (PacketBridge.hasActiveWorker()) return;

        if (!active.compareAndSet(false, true)) throw new IOException("Подключение к ADB уже выполняется.");
        try {
            if (EmbeddedAdb.busy()) throw new IOException("Дождитесь завершения другой операции ADB.");
            progress("connecting");
            AdbIdentity identity = AdbIdentity.load(context, true);
            try (AdbConnection client = LocalAdbTransport.connect(candidateHosts(context), host -> {
                String route = "127.0.0.1".equals(host) ? "loopback" : "local-interface";
                try {
                    return new AdbConnection.Builder(host, port)
                            .setApi(Build.VERSION_CODES.Q)
                            .setDeviceName("SplateVPN_TV")
                            .setPrivateKey(identity.privateKey)
                            .setCertificate(identity.certificate)
                            .build();
                } catch (IOException error) {
                    Throwable cause = error.getCause() == null ? error : error.getCause();
                    AppLog.line("TV_ADB", route + " " + cause.getClass().getSimpleName());
                    throw error;
                }
            })) {
                progress("handshake");
                client.onAuthorizationRequired(AUTH_TIMEOUT_MS, () -> progress("authorization"));
                boolean connected;
                try {
                    connected = client.connect(AUTH_TIMEOUT_MS, TimeUnit.MILLISECONDS, false);
                } catch (AdbPairingRequiredException error) {
                    throw new IOException("Этот порт требует сопряжения. Выберите порт обычной сетевой отладки ADB.");
                } catch (IOException error) {
                    AppLog.line("TV_ADB", "handshake failed: " +
                            (error.getCause() == null ? error : error.getCause()).getClass().getSimpleName());
                    throw new IOException("authorization".equals(stage)
                            ? "Разрешение ADB для SplateVPN не получено. Повторите подключение и подтвердите запрос на ТВ."
                            : "Порт доступен, но ADB не ответил. Проверьте режим сетевой отладки и порт.");
                }
                if (!connected) throw new IOException("authorization".equals(stage)
                        ? "Время подтверждения ADB истекло. Повторите подключение и подтвердите запрос на ТВ."
                        : "Истекло время подключения к ADB.");
                if (PacketBridge.hasActiveWorker()) {
                    progress("ready");
                    return;
                }
                if (EmbeddedAdb.busy()) throw new IOException("Дождитесь завершения другой операции ADB.");
                progress("starting");
                try {
                    launchWorker(client, port);
                } catch (InterruptedException | java.util.concurrent.CancellationException cancelled) {
                    throw cancelled;
                } catch (Exception failure) {
                    AppLog.line("TV_ADB", "worker start failed: " + failure.getClass().getSimpleName());
                    throw new IOException("ADB подключён, но сетевой модуль не подтвердил запуск. Проверьте совместимость ТВ.");
                }
                progress("ready");
            }
        } catch (InterruptedException | java.util.concurrent.CancellationException cancelled) {
            stage = "cancelled";
            throw cancelled;
        } finally {
            // Keep just the result code and time, never exceptions, addresses or launch material.
            if (!stage.isEmpty()) {
                try {
                    android.content.SharedPreferences.Editor record = context
                            .getSharedPreferences("tv_adb_diagnostics", Context.MODE_PRIVATE).edit()
                            .putString("result", stage);
                    if ("ready".equals(stage)) record.putLong("success_ms", System.currentTimeMillis());
                    record.apply();
                } catch (RuntimeException ignored) {
                    // Diagnostic storage must not affect activation or prevent another attempt.
                }
            }
            stage = "";
            active.set(false);
        }
    }

    // Prepare the one-use worker request only after Android accepts this app's own key.
    private static void launchWorker(AdbConnection client, int port) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> usbWaitError = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            try {
                PacketBridge.activateUsb();
            } catch (Throwable t) {
                usbWaitError.set(t);
            } finally {
                started.countDown();
            }
        }, "plain-adb-usb-waiter");
        waiter.setDaemon(true);
        waiter.start();
        AdbStream stream = null;
        try {
            long deadline = SystemClock.elapsedRealtime() + 3000L;
            while (!EmbeddedAdb.waitingForUsb() && SystemClock.elapsedRealtime() < deadline) {
                if (started.getCount() == 0) break;
                Thread.sleep(50L);
            }
            if (PacketBridge.hasActiveWorker()) return;
            if (!EmbeddedAdb.waitingForUsb()) {
                throw new IOException("ADB подключён, но подготовка модуля не завершилась.");
            }
            String script = EmbeddedAdb.usbScript();
            stream = client.open("exec:sh");
            OutputStream stdin = stream.openOutputStream();
            stdin.write(script.getBytes(StandardCharsets.UTF_8));
            stdin.flush();

            if (!started.await(20, TimeUnit.SECONDS)) {
                throw new IOException("Сетевой модуль не подтвердил запуск через ADB:" + port);
            }
            Throwable err = usbWaitError.get();
            if (err != null) {
                if (err instanceof Exception) throw (Exception) err;
                throw new IOException(err.getMessage(), err);
            }
            if (!PacketBridge.hasActiveWorker()) {
                throw new IOException("ADB-воркер не стал активным после запуска");
            }
        } finally {
            // Interrupt only our request. EmbeddedAdb.cancel() would cancel unrelated pairing or discovery.
            if (started.getCount() != 0) waiter.interrupt();
            if (stream != null) try { stream.close(); } catch (Exception ignored) { }
        }
    }

    private static List<String> candidateHosts(Context context) {
        List<String> hosts = new ArrayList<>();
        hosts.add("127.0.0.1");
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                for (Network net : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                    if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp == null) continue;
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress addr = la.getAddress();
                        if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                            String ip = addr.getHostAddress();
                            if (ip != null && !hosts.contains(ip)) hosts.add(ip);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return hosts;
    }

    private PlainAdbActivator() {
    }
}
