package com.igareck.antidpi;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * Autonomous UID 0 (`su`) app_process worker that drives the bundled `libnfqws2.so`
 * on Android 8.0+ (API 26+) and Android TV (including wired Ethernet `eth0`).
 */
public final class RootPacketWorker {
    static final String READY_PREFIX = "SPLATE_ROOT_WORKER_READY:";
    static final String ERROR_PREFIX = "SPLATE_ROOT_WORKER_ERROR:";
    static final String NICE_NAME_SUFFIX = ":root_packet_worker";
    private static final String EXEC_READY = "SPLATE_ROOT_EXEC_READY";
    private static final long EXEC_TIMEOUT_MS = 35_000L;
    private static final long TAP_TIMEOUT_MS = 12_000L;
    private static final long SOCKS_TIMEOUT_MS = 8_000L;
    static final int START_REQUEST_TIMEOUT_MS = (int) (EXEC_TIMEOUT_MS + TAP_TIMEOUT_MS + SOCKS_TIMEOUT_MS + 10_000L);
    private static final int SHELL_UID = 2000;
    private static final int INET_GID = 3003;

    // A fake segment relying on PAWS can become valid stream data when TCP timestamps
    // are absent. In that case retain the other recipe steps, including the real split.
    private static final String TIMESTAMP_GUARD = """
        local send_fake = fake
        function fake(ctx, desync)
            local tcp, arg = desync.dis.tcp, desync.arg
            if tcp and arg.tcp_ts and not arg.tcp_seq then
                local index = find_tcp_option(tcp.options, TCP_KIND_TS)
                local data = index and tcp.options[index].data
                if not data or #data ~= 8 then return end
            end
            return send_fake(ctx, desync)
        end
        """;

    /**
     * In-place privilege drop so bundled libnfqws2.so executes as UID 2000 (shell) with
     * GID 3003 (inet) as enforced by libnfqws2.so, while RootPacketWorker remains UID 0
     * to manage RootVethTap (veth/AF_PACKET/iptables/ip rule) and pass the TAP FD via SCM_RIGHTS.
     */
    public static final class Uid2000Exec {
        public static void main(String[] args) throws Exception {
            if (args == null || args.length < 1) {
                throw new IllegalArgumentException("Missing executable");
            }
            Os.setgid(INET_GID);
            Os.setuid(SHELL_UID);
            System.out.println(EXEC_READY);
            System.out.flush();
            Os.execv(args[0], args);
        }
    }

    private final Context context;
    private final ApplicationInfo application;
    private final String serviceEpoch = UUID.randomUUID().toString();
    private final Object operation = new Object();
    private final Object stateLock = new Object();
    private final Object logsLock = new Object();
    private final ArrayDeque<String> logs = new ArrayDeque<>();
    private Catalogue cachedCatalogue;

    private volatile String state = "STOPPED";
    private volatile String error = "";
    private volatile String profile = "";
    private volatile String instance = "";
    private volatile int port = 0;
    private volatile String youtubePorts = "{}";
    private volatile boolean cancelled = false;
    private volatile java.lang.Process child;
    private volatile RootVethTap tap;
    private volatile File work;
    private volatile Thread outputThread;

    private RootPacketWorker(Context context, ApplicationInfo application) {
        this.context = context;
        this.application = application;
    }

    private static Context createAppContext(int appUid) throws Exception {
        Looper.prepareMainLooper();
        Class<?> threadClass = Class.forName("android.app.ActivityThread");
        Object thread = threadClass.getMethod("systemMain").invoke(null);
        Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
        Method asUser = Context.class.getDeclaredMethod("createPackageContextAsUser", String.class, int.class, UserHandle.class);
        asUser.setAccessible(true);
        return (Context) asUser.invoke(system, AppIdentity.PACKAGE_NAME, 0, UserHandle.getUserHandleForUid(appUid));
    }

    public static void main(String[] args) {
        try {
            if (Process.myUid() != 0) {
                throw new SecurityException("RootPacketWorker requires UID 0, got " + Process.myUid());
            }
            try {
                WorkerSession.detach();
            } catch (Throwable ignored) {
                // Some su implementations already run in a dedicated session.
            }
            JSONObject input = new JSONObject(WorkerChannel.line(System.in, WorkerChannel.MAX_REQUEST));
            String capability = input.getString("capability");
            WorkerChannel.validateToken(capability);
            if (input.getInt("protocol") != WorkerChannel.PROTOCOL) {
                throw new SecurityException("Protocol mismatch");
            }
            int appUid = input.getInt("app_uid");
            Context context = createAppContext(appUid);
            ApplicationInfo app = AppIdentity.resolve(context);
            if (app.uid != appUid) {
                throw new SecurityException("App UID mismatch");
            }

            terminateStaleRootWorkers();
            RootVethTap.cleanupStaleStatic();

            final RootPacketWorker worker = new RootPacketWorker(context, app);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { worker.stopSync(); } catch (Throwable ignored) { }
            }, "root-worker-shutdown"));

            final WorkerChannel.Server server = new WorkerChannel.Server(
                capability,
                worker.serviceEpoch,
                new WorkerChannel.Endpoint() {
                    @Override
                    public String call(String op, JSONObject a) throws Exception {
                        switch (op) {
                            case "uid":
                                return Integer.toString(Process.myUid());
                            case "status":
                                return worker.statusJson();
                            case "logs":
                                return worker.drainLogs();
                            case "start":
                                return worker.startProfile(
                                    a.getString("profile"),
                                    a.getInt("port"),
                                    a.optString("uplink_iface", "")
                                );
                            case "scan":
                                JSONArray arr = a.getJSONArray("numbers");
                                if (arr.length() < 1 || arr.length() > 5) {
                                    throw new IllegalArgumentException("Parallel count must be 1-5");
                                }
                                int[] numbers = new int[arr.length()];
                                for (int i = 0; i < arr.length(); i++) numbers[i] = arr.getInt(i);
                                return worker.startYoutubeBatch(numbers, a.optString("uplink_iface", ""));
                            case "refresh_uplink":
                                return worker.refreshUplink(a.optString("uplink_iface", ""));
                            case "stop":
                                return worker.stopSync();
                            case "shutdown":
                                new Thread(() -> {
                                    try { Thread.sleep(200); } catch (InterruptedException ignored) { }
                                    worker.stopSync();
                                    System.exit(0);
                                }, "root-worker-exit").start();
                                return "{}";
                            default:
                                throw new SecurityException("Unknown root worker operation: " + op);
                        }
                    }

                    @Override
                    public void ownerLost() {
                        // Clean up libnfqws2.so, veth/TAP, iptables, and ip rules when the app
                        // disappears; the authenticated idle launcher stays ready for reattach.
                        worker.stopSync();
                    }

                    @Override
                    public void abandoned() {
                        worker.stopSync();
                        System.exit(0);
                    }
                },
                WorkerChannel.LEASE_MS,
                true
            );

            // Terminate automatically if SplateVPN is uninstalled, disabled, or updated.
            Thread packageWatch = new Thread(() -> {
                for (;;) {
                    try {
                        Thread.sleep(5000);
                        ApplicationInfo now = context.getPackageManager().getApplicationInfo(AppIdentity.PACKAGE_NAME, 0);
                        if (now.uid != appUid || !now.enabled || !app.sourceDir.equals(now.sourceDir)) {
                            worker.stopSync();
                            System.exit(0);
                            return;
                        }
                    } catch (InterruptedException e) {
                        return;
                    } catch (Throwable removed) {
                        worker.stopSync();
                        System.exit(0);
                        return;
                    }
                }
            }, "root-package-watch");
            packageWatch.setDaemon(true);
            packageWatch.start();

            String descriptor = new JSONObject()
                .put("protocol", WorkerChannel.PROTOCOL)
                .put("port", server.port())
                .put("epoch", worker.serviceEpoch)
                .put("pid", Process.myPid())
                .put("uid", Process.myUid())
                .put("application_id", AppIdentity.PACKAGE_NAME)
                .toString();

            System.out.println(READY_PREFIX + descriptor);
            System.out.flush();
            try {
                WorkerSession.releaseBootstrapStdio();
            } catch (Throwable ignored) {
            }
            Looper.loop();
        } catch (Throwable e) {
            System.out.println(ERROR_PREFIX + e.getClass().getSimpleName() + ": " + e.getMessage());
            System.out.flush();
            System.exit(1);
        }
    }

    private void log(String line) {
        synchronized (logsLock) {
            logs.addLast(line.length() > 2048 ? line.substring(0, 2048) : line);
            while (logs.size() > 256) logs.removeFirst();
        }
    }

    private String drainLogs() {
        JSONArray arr = new JSONArray();
        synchronized (logsLock) {
            while (!logs.isEmpty()) arr.put(logs.removeFirst());
        }
        return arr.toString();
    }

    private String startProfile(String id, int chosenPort, String preferredUplink) {
        String canonical = TcpIds.canonical(id);
        return startInternal(canonical, chosenPort, null, preferredUplink);
    }

    private String startYoutubeBatch(int[] numbers, String preferredUplink) {
        Set<Integer> seen = new HashSet<>();
        for (int n : numbers) {
            if (n < 1 || n > 484 || !seen.add(n)) {
                throw new IllegalArgumentException("Invalid strategy number: " + n);
            }
        }
        return startInternal("T" + numbers[0], 0, numbers, preferredUplink);
    }

    private Catalogue getCatalogue() throws Exception {
        Catalogue loaded = cachedCatalogue;
        if (loaded == null) {
            try {
                loaded = Catalogue.fromApk(application.sourceDir);
            } catch (JSONException e) {
                throw new IOException("Invalid catalogue JSON", e);
            }
            cachedCatalogue = loaded;
        }
        return loaded;
    }

    private String startInternal(String id, int chosenPort, int[] probes, String preferredUplink) {
        synchronized (operation) {
            try {
                cancelled = false;
                boolean reuseTap = tap != null && tap.isReusable() && work != null && work.isDirectory();
                if (reuseTap) {
                    stopNativeChild();
                    tap.refreshUplink(preferredUplink);
                } else {
                    stopInternal();
                }

                String newInstance = UUID.randomUUID().toString();
                synchronized (stateLock) {
                    instance = newInstance;
                    state = "STARTING";
                    error = "";
                    profile = probes == null ? id : "YOUTUBE";
                    port = chosenPort;
                    youtubePorts = "{}";
                }

                Catalogue catalogue = getCatalogue();
                catalogue.get(id);

                if (!reuseTap) {
                    work = createWorkDir(newInstance);
                    extractLuaAssets(work);
                    tap = new RootVethTap(context);
                    tap.open(preferredUplink);
                }

                File executable = new File(application.nativeLibraryDir, "libnfqws2.so");
                if (!executable.canExecute()) {
                    throw new IOException("libnfqws2.so отсутствует или не исполняемый для текущего ABI");
                }

                String endpoint = "splate-root-tap-" + newInstance;
                // Bind the abstract TAP handoff socket under euid=2000 / egid=3003 so libnfqws2.so's
                // SO_PEERCRED check sees the exact UID/GID it runs under, then immediately restore UID 0.
                LocalServerSocket server = openUid2000ServerSocket(endpoint);
                try {
                    List<String> nativeCmd = probes == null
                        ? PacketCommand.build(catalogue, executable.getAbsolutePath(), work, endpoint, id, newInstance, chosenPort, false, false, "Q1", "D0")
                        : PacketCommand.youtube(catalogue, executable.getAbsolutePath(), work, endpoint, newInstance, probes);

                    List<String> command = wrapUid2000Exec(nativeCmd);
                    ProcessBuilder pb = new ProcessBuilder(command).directory(work).redirectErrorStream(true);
                    pb.environment().put("CLASSPATH", application.sourceDir);
                    pb.environment().put("LD_LIBRARY_PATH", application.nativeLibraryDir);
                    for (String key : new String[]{"LUA_PATH", "LUA_CPATH", "LUA_INIT", "LUA_INIT_5_4"}) {
                        pb.environment().remove(key);
                    }
                    CountDownLatch execReady = new CountDownLatch(1);
                    CountDownLatch socksReady = new CountDownLatch(1);
                    long execStarted = SystemClock.elapsedRealtime();
                    java.lang.Process owned = pb.start();
                    child = owned;
                    outputThread = new Thread(() -> readChildOutput(owned, newInstance, execReady, socksReady), "root-nfqws2-out");
                    outputThread.setDaemon(true);
                    outputThread.start();

                    awaitNativeSignal(owned, execReady, EXEC_TIMEOUT_MS, "Не удалось запустить процесс nfqws2");
                    log("[SPLATE_ROOT_EXEC] startup_ms=" + (SystemClock.elapsedRealtime() - execStarted));
                    long deadline = SystemClock.elapsedRealtime() + TAP_TIMEOUT_MS;
                    StructPollfd poll = new StructPollfd();
                    poll.fd = server.getFileDescriptor();
                    poll.events = (short) OsConstants.POLLIN;
                    while (Os.poll(new StructPollfd[]{poll}, 100) == 0) {
                        if (cancelled) throw new IOException("Запуск отменён");
                        if (!owned.isAlive()) throw new IOException("nfqws2 завершился до подключения TAP");
                        if (SystemClock.elapsedRealtime() > deadline) throw new IOException("nfqws2 не запросил Root TAP FD");
                    }

                    try (LocalSocket peer = server.accept()) {
                        int peerUid = peer.getPeerCredentials().getUid();
                        if (peerUid != SHELL_UID && peerUid != 0) {
                            throw new SecurityException("Unexpected root FD recipient UID: " + peerUid);
                        }
                        peer.setFileDescriptorsForSend(new FileDescriptor[]{tap.descriptor()});
                        peer.getOutputStream().write(tap.configuration());
                        peer.getOutputStream().flush();
                        peer.setFileDescriptorsForSend(null);
                    }

                    awaitNativeSignal(owned, socksReady, SOCKS_TIMEOUT_MS, "nfqws2 не подтвердил SOCKS-вход");
                    if (!owned.isAlive()) throw new IOException("nfqws2 остановился после старта");

                    List<Integer> guardedPorts = collectActiveLoopbackPorts(probes, chosenPort);
                    boolean loGuarded = RootVethTap.applyLoopbackGuard(application.uid, guardedPorts);

                    synchronized (stateLock) {
                        state = "RUNNING";
                        error = "";
                    }
                    log("[SPLATE_ROOT_READY] profile=" + profile + " port=" + port + " lo_guard=" + loGuarded + " tap=" + tap.statusJson());
                } finally {
                    try { server.close(); } catch (Throwable ignored) { }
                }
            } catch (Throwable e) {
                String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
                log("[SPLATE_ROOT_ERROR] " + msg);
                stopInternal();
                synchronized (stateLock) {
                    error = msg;
                    state = cancelled ? "STOPPED" : "ERROR";
                }
            }
            return statusJson();
        }
    }

    private String refreshUplink(String preferredUplink) {
        synchronized (operation) {
            try {
                RootVethTap current = tap;
                if (current != null && current.isReusable()) {
                    current.refreshUplink(preferredUplink);
                }
            } catch (Throwable e) {
                log("[SPLATE_ROOT_UPLINK_WARN] " + e.getMessage());
            }
            return statusJson();
        }
    }

    private String stopSync() {
        cancelled = true;
        synchronized (operation) {
            stopInternal();
            synchronized (stateLock) {
                state = "STOPPED";
                error = "";
                profile = "";
                port = 0;
                youtubePorts = "{}";
            }
            return statusJson();
        }
    }

    private void stopInternal() {
        stopNativeChild();
        RootVethTap currentTap = tap;
        tap = null;
        if (currentTap != null) {
            try { currentTap.close(); } catch (Throwable ignored) { }
        }
        File currentWork = work;
        work = null;
        if (currentWork != null) {
            deleteRecursive(currentWork);
        }
    }

    private void stopNativeChild() {
        RootVethTap.clearLoopbackGuard();
        java.lang.Process owned = child;
        child = null;
        if (owned != null && owned.isAlive()) {
            owned.destroy();
            try {
                if (!owned.waitFor(1500, TimeUnit.MILLISECONDS)) {
                    owned.destroyForcibly();
                    owned.waitFor(1500, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Thread reader = outputThread;
        outputThread = null;
        if (reader != null && reader != Thread.currentThread()) {
            try { reader.join(400); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
    }

    private void awaitNativeSignal(java.lang.Process owned, CountDownLatch signal, long timeoutMs, String timeoutMessage)
            throws IOException, InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (!signal.await(100, TimeUnit.MILLISECONDS)) {
            if (cancelled) throw new IOException("Запуск отменён");
            if (!owned.isAlive()) {
                outputThread.join(300);
                throw new IOException("nfqws2 завершился при инициализации (код " + owned.exitValue() + ")");
            }
            if (SystemClock.elapsedRealtime() >= deadline) throw new IOException(timeoutMessage);
        }
    }

    private void readChildOutput(java.lang.Process owned, String expectedInstance, CountDownLatch execReady, CountDownLatch socksReady) {
        Pattern probePattern = Pattern.compile("profile=(T[0-9]+) port=([0-9]+) ");
        try (BufferedReader in = new BufferedReader(new InputStreamReader(owned.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (EXEC_READY.equals(line)) {
                    execReady.countDown();
                    continue;
                }
                log(line);
                if (child == owned && line.startsWith("[IGARECK_PROBE_PORT]") && line.endsWith("instance=" + expectedInstance)) {
                    Matcher m = probePattern.matcher(line);
                    if (m.find()) {
                        synchronized (stateLock) {
                            try {
                                youtubePorts = new JSONObject(youtubePorts)
                                    .put(m.group(1), Integer.parseInt(m.group(2)))
                                    .toString();
                            } catch (Exception ignored) { }
                        }
                    }
                }
                if (child == owned && line.startsWith("[IGARECK_LISTEN_READY]") && line.contains("instance=" + expectedInstance)) {
                    socksReady.countDown();
                }
            }
        } catch (IOException ignored) {
        }
        if (child == owned && "RUNNING".equals(state)) {
            new Thread(() -> {
                synchronized (operation) {
                    if (child == owned && "RUNNING".equals(state)) {
                        int code = -1;
                        try { code = owned.exitValue(); } catch (IllegalThreadStateException ignored) { }
                        stopInternal();
                        synchronized (stateLock) {
                            error = "nfqws2 завершился (код " + code + ")";
                            state = "ERROR";
                        }
                    }
                }
            }, "root-nfqws2-exit-cleanup").start();
        }
    }

    private static LocalServerSocket openUid2000ServerSocket(String endpoint) throws Exception {
        Os.setegid(INET_GID);
        try {
            Os.seteuid(SHELL_UID);
            try {
                return new LocalServerSocket(endpoint);
            } finally {
                Os.seteuid(0);
            }
        } finally {
            Os.setegid(0);
        }
    }

    private List<String> wrapUid2000Exec(List<String> nativeCmd) {
        String appProcess = Process.is64Bit() ? "/system/bin/app_process64" : "/system/bin/app_process32";
        if (!new File(appProcess).canExecute()) {
            appProcess = "/system/bin/app_process";
        }
        ArrayList<String> wrapped = new ArrayList<>(nativeCmd.size() + 4);
        wrapped.add(appProcess);
        wrapped.add("/system/bin");
        wrapped.add(Uid2000Exec.class.getName());
        wrapped.addAll(nativeCmd);
        wrapped.add("--lua-init=" + TIMESTAMP_GUARD);
        return wrapped;
    }

    private File createWorkDir(String runId) throws IOException {
        File base = new File("/data/local/tmp/splate-root-antidpi");
        if (!base.isDirectory() && !base.mkdirs()) {
            throw new IOException("Cannot create root work directory");
        }
        try { Os.chown(base.getAbsolutePath(), SHELL_UID, INET_GID); } catch (Throwable ignored) { }
        try { Os.chmod(base.getAbsolutePath(), 0711); } catch (Throwable ignored) { }
        File dir = new File(base, runId);
        if (!dir.mkdirs()) {
            throw new IOException("Cannot create instance work directory");
        }
        try { Os.chown(dir.getAbsolutePath(), SHELL_UID, INET_GID); } catch (Throwable ignored) { }
        try { Os.chmod(dir.getAbsolutePath(), 0700); } catch (Throwable ignored) { }
        return dir;
    }

    private void extractLuaAssets(File destDir) throws IOException {
        try (ZipFile apk = new ZipFile(application.sourceDir)) {
            for (String name : new String[]{"zapret-lib.lua", "zapret-antidpi.lua", "igareck-actual-tls.lua"}) {
                File dest = new File(destDir, name);
                try (InputStream in = apk.getInputStream(apk.getEntry("assets/nfqws2/" + name));
                     FileOutputStream out = new FileOutputStream(dest)) {
                    byte[] bytes = Catalogue.bytes(in);
                    if ("igareck-actual-tls.lua".equals(name) && !Catalogue.GUARD_SHA256.equals(Catalogue.digest(bytes))) {
                        throw new IOException("ActualTLS guard SHA-256 mismatch");
                    }
                    out.write(bytes);
                }
                try { Os.chown(dest.getAbsolutePath(), SHELL_UID, INET_GID); } catch (Throwable ignored) { }
                try { Os.chmod(dest.getAbsolutePath(), 0600); } catch (Throwable ignored) { }
            }
        }
    }

    private List<Integer> collectActiveLoopbackPorts(int[] probes, int chosenPort) {
        ArrayList<Integer> result = new ArrayList<>();
        if (probes == null) {
            if (chosenPort > 0 && chosenPort <= 65535) result.add(chosenPort);
            return result;
        }
        synchronized (stateLock) {
            try {
                JSONObject obj = new JSONObject(youtubePorts);
                java.util.Iterator<String> keys = obj.keys();
                while (keys.hasNext()) {
                    int p = obj.optInt(keys.next(), 0);
                    if (p > 0 && p <= 65535) result.add(p);
                }
            } catch (Exception ignored) { }
        }
        return result;
    }

    private String statusJson() {
        synchronized (stateLock) {
            try {
                return new JSONObject()
                    .put("state", state)
                    .put("error", error)
                    .put("profile", profile)
                    .put("port", port)
                    .put("instance", instance)
                    .put("youtube_ports", new JSONObject(youtubePorts))
                    .put("uid", Process.myUid())
                    .put("service_epoch", serviceEpoch)
                    .put("native_alive", child != null && child.isAlive())
                    .put("tap", tap != null ? tap.statusJson() : new JSONObject())
                    .put("application_id", AppIdentity.PACKAGE_NAME)
                    .toString();
            } catch (Exception e) {
                return "{\"state\":\"ERROR\",\"error\":\"JSON error\"}";
            }
        }
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        file.delete();
    }

    private static void terminateStaleRootWorkers() {
        int myPid = Process.myPid();
        String niceName = AppIdentity.PACKAGE_NAME + NICE_NAME_SUFFIX;
        File procDir = new File("/proc");
        File[] entries = procDir.listFiles();
        if (entries == null) return;
        for (File entry : entries) {
            String name = entry.getName();
            if (!name.matches("[1-9][0-9]*")) continue;
            int pid = Integer.parseInt(name);
            if (pid == myPid) continue;
            try {
                int stUid = Os.stat(entry.getPath()).st_uid;
                if (stUid != 0 && stUid != SHELL_UID) continue;
                File cmdline = new File(entry, "cmdline");
                byte[] buf = new byte[4096];
                int n;
                try (InputStream in = new java.io.FileInputStream(cmdline)) {
                    n = in.read(buf);
                }
                if (n <= 0) continue;
                String cmd = new String(buf, 0, n, StandardCharsets.UTF_8);
                if (cmd.contains(niceName) || cmd.contains(RootPacketWorker.class.getName()) ||
                    (cmd.contains("/libnfqws2.so") && cmd.contains("splate-root-tap-"))) {
                    try { Os.kill(pid, OsConstants.SIGTERM); } catch (Throwable ignored) { }
                }
            } catch (Throwable ignored) {
            }
        }
        deleteRecursive(new File("/data/local/tmp/splate-root-antidpi"));
    }
}
