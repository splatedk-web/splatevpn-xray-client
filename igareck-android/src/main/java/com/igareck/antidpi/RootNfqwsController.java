package com.igareck.antidpi;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * App-side controller for the UID 0 (`su`) RootPacketWorker.
 * Works on Android 8.0+ (API 26+) and Android TV (including wired Ethernet `eth0`).
 */
final class RootNfqwsController {
    private static final String[] SU_PATHS = {
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/vendor/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/product/bin/su"
    };

    private static final Object LOCK = new Object();
    private static volatile WorkerChannel.Client client;
    private static volatile boolean workerAlive = false;
    private static volatile String activeProfile = "";
    private static volatile int activePort = 0;
    private static volatile boolean running = false;
    private static volatile String lastFailure = "";
    private static volatile String transport = "";
    private static volatile boolean activating = false;
    private static Thread heartbeatThread;

    private static final long SU_CACHE_TTL_MS = 60_000L;
    private static volatile Boolean cachedSuPresent;
    private static volatile long cachedSuCheckedAtMs;

    /** Non-invasive check: looks for an executable `su` binary without prompting Magisk/KernelSU. */
    static boolean isSuBinaryPresent() {
        long now = SystemClock.elapsedRealtime();
        Boolean cached = cachedSuPresent;
        if (cached != null && now - cachedSuCheckedAtMs < SU_CACHE_TTL_MS) {
            return cached;
        }
        boolean found = scanSuBinaryPresent();
        cachedSuPresent = found;
        cachedSuCheckedAtMs = now;
        return found;
    }

    static void invalidateSuCache() {
        cachedSuPresent = null;
        cachedSuCheckedAtMs = 0L;
    }

    private static boolean scanSuBinaryPresent() {
        for (String path : SU_PATHS) {
            File f = new File(path);
            if (f.exists() && f.canExecute()) return true;
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(":")) {
                if (dir.isEmpty()) continue;
                File f = new File(dir, "su");
                if (f.exists() && f.canExecute()) return true;
            }
        }
        return false;
    }

    /** Non-blocking cached status updated by heartbeat/RPC so status() never blocks UI or polling. */
    static boolean isActive() {
        return client != null && workerAlive;
    }

    static boolean isRunning() {
        return running && client != null && workerAlive;
    }

    static String activeProfile() {
        return isRunning() ? activeProfile : "";
    }

    static int activePort() {
        return isRunning() ? activePort : 0;
    }

    private static void markWorkerLost(WorkerChannel.Client expected) {
        synchronized (LOCK) {
            if (expected != null && client != expected) return;
            client = null;
            workerAlive = false;
            running = false;
            activeProfile = "";
            activePort = 0;
        }
    }

    static String lastFailure() {
        return lastFailure;
    }

    static String transport() {
        return transport;
    }

    static boolean isActivating() {
        return activating;
    }

    static void reattachSaved(Context context) {
        synchronized (LOCK) {
            if (client != null) return;
            SharedPreferences prefs = prefs(context);
            String raw = prefs.getString("root_worker_descriptor", "");
            String apk = prefs.getString("root_worker_apk", "");
            if (raw.isEmpty() || !context.getApplicationInfo().sourceDir.equals(apk)) return;
            try {
                WorkerChannel.Client candidate = new WorkerChannel.Client(new JSONObject(raw));
                candidate.call("retain", new JSONObject(), 2000);
                JSONObject st = new JSONObject(candidate.call("status", new JSONObject(), 2500));
                if (st.optInt("uid", -1) == 0 && AppIdentity.PACKAGE_NAME.equals(st.optString("application_id"))) {
                    client = candidate;
                    workerAlive = true;
                    syncState(st);
                    ensureHeartbeatLocked();
                }
            } catch (Exception ignored) {
                prefs.edit().remove("root_worker_descriptor").remove("root_worker_apk").apply();
            }
        }
    }

    static JSONObject activate(Context context) throws Exception {
        synchronized (LOCK) {
            reattachSaved(context);
            if (client != null) {
                try {
                    JSONObject st = new JSONObject(client.call("status", new JSONObject(), 3000));
                    if (st.optInt("uid", -1) == 0) {
                        workerAlive = true;
                        syncState(st);
                        return st;
                    }
                } catch (Exception ignored) {
                    markWorkerLost(client);
                }
            }
            activating = true;
            lastFailure = "";
            invalidateSuCache();
            try {
                ApplicationInfo app = AppIdentity.resolve(context);
                String capability = WorkerChannel.token();
                String appProcess = Process.is64Bit() ? "/system/bin/app_process64" : "/system/bin/app_process32";
                JSONObject bootstrapPayload = new JSONObject()
                    .put("protocol", WorkerChannel.PROTOCOL)
                    .put("capability", capability)
                    .put("app_uid", app.uid);

                String script = buildSuScript(app.sourceDir, app.nativeLibraryDir, appProcess, bootstrapPayload.toString());
                String descriptorLine = launchViaSu(script);
                JSONObject descriptor = new JSONObject(descriptorLine);
                if (descriptor.optInt("uid", -1) != 0 ||
                    !AppIdentity.PACKAGE_NAME.equals(descriptor.optString("application_id"))) {
                    throw new IOException("Root-воркер не подтвердил UID 0");
                }
                descriptor.put("capability", capability);
                WorkerChannel.Client next = new WorkerChannel.Client(descriptor);
                next.call("retain", new JSONObject(), 3000);
                JSONObject st = new JSONObject(next.call("status", new JSONObject(), 3000));
                if (st.optInt("uid", -1) != 0) {
                    throw new IOException("Root-воркер не подтвердил статус UID 0");
                }
                client = next;
                workerAlive = true;
                prefs(context).edit()
                    .putString("root_worker_descriptor", descriptor.toString())
                    .putString("root_worker_apk", app.sourceDir)
                    .apply();
                syncState(st);
                ensureHeartbeatLocked();
                return st;
            } catch (Exception e) {
                lastFailure = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                throw e;
            } finally {
                activating = false;
            }
        }
    }

    static JSONObject start(Context context, String profile, int port) throws Exception {
        synchronized (LOCK) {
            if (client == null) activate(context);
            String uplink = detectPhysicalUplinkInterface(context);
            JSONObject args = new JSONObject()
                .put("profile", profile)
                .put("port", port)
                .put("uplink_iface", uplink);
            JSONObject st = callWithReconnect(context, "start", args, RootPacketWorker.START_REQUEST_TIMEOUT_MS);
            syncState(st);
            if (!"RUNNING".equals(st.optString("state")) || !st.optBoolean("native_alive")) {
                String err = st.optString("error", "Не удалось запустить Root Anti-DPI");
                lastFailure = err;
                throw new IOException(err);
            }
            return st;
        }
    }

    static Bundle startBatch(Context context, int[] numbers) throws Exception {
        synchronized (LOCK) {
            if (client == null) activate(context);
            String uplink = detectPhysicalUplinkInterface(context);
            JSONArray arr = new JSONArray();
            for (int n : numbers) arr.put(n);
            JSONObject args = new JSONObject()
                .put("numbers", arr)
                .put("uplink_iface", uplink);
            JSONObject st = callWithReconnect(context, "scan", args, RootPacketWorker.START_REQUEST_TIMEOUT_MS);
            syncState(st);
            if (!"RUNNING".equals(st.optString("state")) || !st.optBoolean("native_alive")) {
                String err = st.optString("error", "Не удалось запустить подбор Root Anti-DPI");
                lastFailure = err;
                throw new IOException(err);
            }
            JSONObject ports = st.getJSONObject("youtube_ports");
            Bundle bundle = new Bundle();
            for (int n : numbers) {
                String id = "T" + n;
                bundle.putInt(id, ports.getInt(id));
            }
            return bundle;
        }
    }

    static void refreshUplink(Context context) {
        WorkerChannel.Client current = client;
        if (current == null || !running) return;
        String uplink = detectPhysicalUplinkInterface(context);
        if (uplink.isEmpty()) return;
        try {
            current.call("refresh_uplink", new JSONObject().put("uplink_iface", uplink), 5000);
        } catch (Exception ignored) {
        }
    }

    static void stop() {
        synchronized (LOCK) {
            WorkerChannel.Client current = client;
            running = false;
            activeProfile = "";
            activePort = 0;
            if (current != null) {
                try {
                    JSONObject st = new JSONObject(current.call("stop", new JSONObject(), 10000));
                    syncState(st);
                } catch (Exception ignored) {
                    markWorkerLost(current);
                }
            }
        }
    }

    static void shutdown(Context context) {
        synchronized (LOCK) {
            WorkerChannel.Client current = client;
            client = null;
            workerAlive = false;
            running = false;
            activeProfile = "";
            activePort = 0;
            transport = "";
            lastFailure = "";
            prefs(context).edit().remove("root_worker_descriptor").remove("root_worker_apk").apply();
            if (current != null) {
                try { current.call("stop", new JSONObject(), 5000); } catch (Exception ignored) { }
                try { current.call("shutdown", new JSONObject(), 2000); } catch (Exception ignored) { }
            }
        }
    }

    static JSONObject pollStatus() {
        WorkerChannel.Client current = client;
        if (current == null) return null;
        try {
            JSONObject st = new JSONObject(current.call("status", new JSONObject(), 2000));
            workerAlive = st.optInt("uid", -1) == 0;
            if (!workerAlive) {
                markWorkerLost(current);
                return null;
            }
            syncState(st);
            return st;
        } catch (Exception e) {
            markWorkerLost(current);
            return null;
        }
    }

    private static JSONObject callWithReconnect(Context context, String op, JSONObject args, int timeoutMs) throws Exception {
        try {
            return new JSONObject(client.call(op, args, timeoutMs));
        } catch (Exception first) {
            markWorkerLost(client);
            activate(context);
            return new JSONObject(client.call(op, args, timeoutMs));
        }
    }

    private static void syncState(JSONObject st) {
        boolean alive = st.optBoolean("native_alive") && "RUNNING".equals(st.optString("state"));
        running = alive;
        activeProfile = alive ? st.optString("profile", "") : "";
        activePort = alive ? st.optInt("port", 0) : 0;
        String err = st.optString("error", "");
        if (!err.isEmpty()) lastFailure = err;
        else if (alive) lastFailure = "";
        JSONObject tap = st.optJSONObject("tap");
        if (tap != null) {
            String t = tap.optString("transport", "");
            if (!t.isEmpty()) transport = t;
        }
    }

    private static void ensureHeartbeatLocked() {
        if (heartbeatThread != null && heartbeatThread.isAlive()) return;
        heartbeatThread = new Thread(() -> {
            int consecutiveFailures = 0;
            while (true) {
                try { Thread.sleep(10000); } catch (InterruptedException e) { return; }
                WorkerChannel.Client current = client;
                if (current == null) return;
                try {
                    JSONObject st = new JSONObject(current.call("status", new JSONObject(), 3000));
                    if (st.optInt("uid", -1) == 0) {
                        consecutiveFailures = 0;
                        workerAlive = true;
                        syncState(st);
                    } else {
                        markWorkerLost(current);
                        return;
                    }
                } catch (Exception ignored) {
                    consecutiveFailures++;
                    if (consecutiveFailures >= 2) {
                        markWorkerLost(current);
                        return;
                    }
                    try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                    if (client == current) {
                        try {
                            JSONObject retrySt = new JSONObject(current.call("status", new JSONObject(), 2000));
                            if (retrySt.optInt("uid", -1) == 0) {
                                consecutiveFailures = 0;
                                workerAlive = true;
                                syncState(retrySt);
                                continue;
                            }
                        } catch (Exception ignored2) {
                        }
                        markWorkerLost(current);
                        return;
                    }
                }
            }
        }, "root-worker-heartbeat");
        heartbeatThread.setDaemon(true);
        heartbeatThread.start();
    }

    private static String buildSuScript(String apkPath, String nativeDir, String appProcess, String jsonInput) throws IOException {
        String qApk = AdbBootstrap.quote(apkPath);
        String qLib = AdbBootstrap.quote(nativeDir);
        String niceName = AppIdentity.PACKAGE_NAME + RootPacketWorker.NICE_NAME_SUFFIX;
        String marker = "SPLATE_ROOT_EOF_" + Long.toHexString(System.nanoTime());
        // Start in a detached session (toybox setsid when available) so `su` cannot SIGHUP the worker.
        return "if [ \"$(id -u)\" != 0 ]; then echo \"" + RootPacketWorker.ERROR_PREFIX + "NotRoot\"; exit 1; fi\n"
            + "export CLASSPATH=" + qApk + "\n"
            + "export LD_LIBRARY_PATH=" + qLib + "\n"
            + "if [ -x /system/bin/toybox ]; then\n"
            + "  ( /system/bin/toybox setsid " + appProcess + " /system/bin --nice-name=" + niceName + " " + RootPacketWorker.class.getName()
            + " <<'" + marker + "'\n" + jsonInput + "\n" + marker + "\n  ) &\n"
            + "else\n"
            + "  ( " + appProcess + " /system/bin --nice-name=" + niceName + " " + RootPacketWorker.class.getName()
            + " <<'" + marker + "'\n" + jsonInput + "\n" + marker + "\n  ) &\n"
            + "fi\n"
            + "wait \"$!\"\n";
    }

    private static String launchViaSu(String script) throws Exception {
        String[][] invocations = {
            {"su", "-mm", "-c", "sh"},
            {"su", "-c", "sh"},
            {"su"}
        };
        Exception lastErr = null;
        for (String[] cmd : invocations) {
            try {
                return runSuAndAwaitReady(cmd, script);
            } catch (Exception e) {
                lastErr = e;
                if (isExplicitSuDenial(e)) break;
            }
        }
        throw new IOException(
            "Не удалось получить Root-доступ (su): " + (lastErr != null ? lastErr.getMessage() : "отклонено"),
            lastErr
        );
    }

    static boolean isExplicitSuDenial(Throwable error) {
        if (error == null || error.getMessage() == null) return false;
        String msg = error.getMessage().toLowerCase(java.util.Locale.ROOT);
        return msg.contains("permission denied")
            || msg.contains("notroot")
            || msg.contains("not allowed")
            || msg.contains("denied")
            || msg.contains("отклонено");
    }

    private static String runSuAndAwaitReady(String[] cmd, String script) throws Exception {
        final java.lang.Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<String> readyLine = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<Exception> readError = new java.util.concurrent.atomic.AtomicReference<>();
        final StringBuilder log = new StringBuilder();
        try {
            OutputStream stdin = proc.getOutputStream();
            stdin.write(script.getBytes(StandardCharsets.UTF_8));
            stdin.flush();
            stdin.close();

            Thread readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith(RootPacketWorker.READY_PREFIX)) {
                            readyLine.set(line.substring(RootPacketWorker.READY_PREFIX.length()).trim());
                            return;
                        }
                        if (line.startsWith(RootPacketWorker.ERROR_PREFIX)) {
                            readError.set(new IOException(line.substring(RootPacketWorker.ERROR_PREFIX.length()).trim()));
                            return;
                        }
                        synchronized (log) {
                            if (log.length() < 2048) {
                                if (log.length() > 0) log.append("; ");
                                log.append(line);
                            }
                        }
                    }
                } catch (Exception e) {
                    readError.compareAndSet(null, e);
                } finally {
                    done.countDown();
                }
            }, "root-su-ready");
            readerThread.setDaemon(true);
            readerThread.start();

            if (!done.await(15000L, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly();
                throw new IOException("Тайм-аут запуска Root-воркера");
            }
            String ready = readyLine.get();
            if (ready != null) return ready;
            Exception err = readError.get();
            if (err != null) throw err;
            proc.waitFor(2, TimeUnit.SECONDS);
            synchronized (log) {
                throw new IOException("Root-воркер не ответил" + (log.length() > 0 ? ": " + log : ""));
            }
        } catch (Exception e) {
            proc.destroyForcibly();
            throw e;
        }
    }

    static String detectPhysicalUplinkInterface(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "";
            Network active = cm.getActiveNetwork();
            String fromActive = physicalIfaceName(cm, active);
            if (!fromActive.isEmpty()) return fromActive;
            for (Network net : cm.getAllNetworks()) {
                String candidate = physicalIfaceName(cm, net);
                if (!candidate.isEmpty()) return candidate;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String physicalIfaceName(ConnectivityManager cm, Network net) {
        if (net == null) return "";
        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
        if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "";
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return "";
        LinkProperties lp = cm.getLinkProperties(net);
        if (lp == null) return "";
        String name = lp.getInterfaceName();
        return RootVethTap.isPhysicalUplinkDevice(name) ? name : "";
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences("splate_root_antidpi", Context.MODE_PRIVATE);
    }

    private RootNfqwsController() {
    }
}
