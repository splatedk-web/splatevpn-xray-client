package com.igareck.antidpi;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/** Boundary between SplateVPN and the packaged Igareck Android implementation (ADB + Root). */
public final class SplateIgareckBridge {
    public static final int SOCKS_PORT = 10980;
    public static final int SHARED_STEALTH_NOTIFICATION_ID = 1;
    public static final String SETUP_ACTION = "com.danieldk.splatevpn.action.ANTI_DPI_SETUP";
    static final String START_REQUEST = "com.danieldk.splatevpn.extra.IGARECK_START_REQUEST";
    private static final AtomicLong STARTS = new AtomicLong();
    private static final AtomicReference<StartProgress> START_PROGRESS =
        new AtomicReference<>(new StartProgress(0, true, ""));
    private static volatile int requestedAdbPort = 0;
    private static volatile BiConsumer<String, String> diagnosticListener;
    private static volatile Supplier<String> proxyNotificationChannel;
    private static volatile Supplier<Bundle> notificationStyleProvider;
    private static volatile BiConsumer<String, Integer> foregroundOwnerRecorder;
    private static volatile ToIntFunction<String> foregroundOwnerReleaser;
    private static volatile BiPredicate<String, Integer> foregroundOtherOwnerChecker;

    private static int allocateEphemeralPort() throws java.io.IOException {
        java.net.InetAddress loopback = java.net.InetAddress.getByName("127.0.0.1");
        for (int attempt = 0; attempt < 32; attempt++) {
            try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 1, loopback)) {
                int candidate = probe.getLocalPort();
                if (candidate >= 1024 && candidate <= 65535 &&
                    candidate != 10808 && candidate != 10809 && candidate != 10818 && candidate != SOCKS_PORT) {
                    return candidate;
                }
            }
        }
        throw new java.io.IOException("Could not allocate an ephemeral Anti-DPI loopback port");
    }

    private static final class StartProgress {
        final long request;
        final boolean complete;
        final String failure;

        StartProgress(long request, boolean complete, String failure) {
            this.request = request;
            this.complete = complete;
            this.failure = failure;
        }
    }

    public static void configureWifiRestore(Context context, Bundle options) {
        if (Build.VERSION.SDK_INT >= 30) SplateWifiRestore.configure(context.getApplicationContext(), options);
    }

    /** Non-blocking lookup of the live nfqws2 (Root or ADB) loopback SOCKS5 port. */
    public static int activePort() {
        if (RootNfqwsController.isRunning()) {
            int rootPort = RootNfqwsController.activePort();
            if (rootPort >= 1024 && rootPort <= 65535) return rootPort;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            StartProgress progress = START_PROGRESS.get();
            int expectedPort = requestedAdbPort;
            int liveAdbPort = ProxyService.activePort;
            boolean portOk = liveAdbPort >= 1024 && liveAdbPort <= 65535 &&
                (expectedPort == 0 || liveAdbPort == expectedPort);
            if (progress.complete && ProxyService.running && portOk && "Работает".equals(ProxyService.state)) {
                return liveAdbPort;
            }
        }
        return 0;
    }

    /** Zero-syscall volatile check for subscription download watchers. */
    public static boolean isRootRunningProfile(String profile) {
        return profile != null && RootNfqwsController.isRunning() && profile.equals(RootNfqwsController.activeProfile());
    }

    /** Zero-syscall volatile check for subscription download watchers. */
    public static boolean isAdbRunningRequest(long request) {
        if (Build.VERSION.SDK_INT < 30) return false;
        StartProgress progress = START_PROGRESS.get();
        if (!progress.complete || progress.request != request) return false;
        int expectedPort = requestedAdbPort;
        int liveAdbPort = ProxyService.activePort;
        boolean portOk = liveAdbPort >= 1024 && liveAdbPort <= 65535 &&
            (expectedPort == 0 || liveAdbPort == expectedPort);
        return ProxyService.running && portOk && "Работает".equals(ProxyService.state);
    }

    public static Bundle status(Context context) {
        Bundle state = new Bundle();
        boolean adbSupported = Build.VERSION.SDK_INT >= 30;
        if (adbSupported) {
            AppLog.init(context.getApplicationContext());
            PacketBridge.init(context.getApplicationContext());
            StartProgress progress = START_PROGRESS.get();
            state.putBoolean("activated", PacketBridge.hasActiveWorker());
            state.putBoolean("adb_ethernet_unavailable", PacketBridge.ethernetUnavailable());
            int expectedPort = requestedAdbPort;
            int liveAdbPort = ProxyService.activePort;
            boolean portOk = liveAdbPort >= 1024 && liveAdbPort <= 65535 &&
                (expectedPort == 0 || liveAdbPort == expectedPort);
            boolean adbRunning = progress.complete && ProxyService.running && portOk &&
                "Работает".equals(ProxyService.state);
            state.putBoolean("running", adbRunning);
            state.putInt("adb_port", adbRunning ? liveAdbPort : 0);
            state.putString("profile", ProxyService.activeId);
            state.putString("failure", ProxyService.failure);
            state.putBoolean("paired", EmbeddedAdb.paired());
            state.putBoolean("pairing_required", EmbeddedAdb.pairingRequired());
            state.putBoolean("searching", EmbeddedAdb.searching());
            String localStage = PlainAdbActivator.stage();
            state.putString("plain_adb_stage", localStage);
            state.putBoolean("activation_busy", !localStage.isEmpty() || EmbeddedAdb.busy());
            state.putBoolean("activation_failed", EmbeddedAdb.activationFailed());
            state.putBoolean("awaiting_usb", localStage.isEmpty() && EmbeddedAdb.waitingForUsb());
            state.putInt("pairing_port", EmbeddedAdb.pairPort());
            state.putInt("connect_port", EmbeddedAdb.connectPort());
            state.putInt("configured_connect_port", EmbeddedAdb.configuredConnectPort());
            state.putBoolean("adb_local_network_denied", EmbeddedAdb.localDiscoveryPermissionDenied());
            state.putBoolean("adb_picker_available", AdbPlatformDiscovery.isAvailable());
            state.putBoolean("wifi_connected", EmbeddedAdb.wifiConnected());
            state.putInt("wireless_enabled", EmbeddedAdb.wirelessEnabled());
            state.putBoolean("restore_on_wifi", SplateWifiRestore.allowed(context));
            state.putBoolean("wireless_can_enable", AutoActivation.automatic(context) && AutoActivation.permission(context));
            state.putString("activation_detail", localStage.isEmpty() ? EmbeddedAdb.detail() : "");
            state.putLong("start_request", progress.request);
            state.putBoolean("start_complete", progress.complete);
            state.putString("start_failure", progress.failure);
        } else {
            state.putBoolean("activated", false);
            state.putBoolean("running", false);
            state.putInt("adb_port", 0);
            state.putString("profile", "");
            state.putString("failure", "");
            state.putBoolean("paired", false);
            state.putBoolean("pairing_required", false);
            state.putBoolean("searching", false);
            state.putBoolean("activation_busy", false);
            state.putBoolean("activation_failed", false);
            state.putBoolean("awaiting_usb", false);
            state.putInt("pairing_port", 0);
            state.putInt("connect_port", 0);
            state.putInt("configured_connect_port", 0);
            state.putBoolean("adb_local_network_denied", false);
            state.putBoolean("adb_picker_available", false);
            state.putBoolean("wifi_connected", false);
            state.putInt("wireless_enabled", -1);
            state.putString("activation_detail", "");
            state.putLong("start_request", 0L);
            state.putBoolean("start_complete", true);
            state.putString("start_failure", "");
        }
        // Root (UID 0) status works on Android 8.0+ (API 26+) and Android TV.
        state.putBoolean("root_su_present", RootNfqwsController.isSuBinaryPresent());
        state.putBoolean("root_activated", RootNfqwsController.isActive());
        state.putBoolean("root_running", RootNfqwsController.isRunning());
        state.putInt("root_port", RootNfqwsController.activePort());
        state.putString("root_profile", RootNfqwsController.activeProfile());
        state.putString("root_failure", RootNfqwsController.lastFailure());
        state.putString("root_transport", RootNfqwsController.transport());
        state.putBoolean("root_activating", RootNfqwsController.isActivating());
        Bundle compat = PlainAdbActivator.diagnoseTapCompatibility(context);
        state.putBoolean("adb_tap_compatible", compat.getBoolean("tap_compatible", false));
        state.putBoolean("has_physical_eth", compat.getBoolean("has_physical_eth", false));
        state.putString("physical_eth_name", compat.getString("physical_eth_name", ""));
        return state;
    }

    public static Bundle rootStatus(Context context) {
        Bundle b = new Bundle();
        b.putBoolean("root_su_present", RootNfqwsController.isSuBinaryPresent());
        boolean alive = RootNfqwsController.pollStatus() != null;
        b.putBoolean("root_activated", alive);
        b.putBoolean("root_running", RootNfqwsController.isRunning());
        b.putInt("root_port", RootNfqwsController.activePort());
        b.putString("root_profile", RootNfqwsController.activeProfile());
        b.putString("root_failure", RootNfqwsController.lastFailure());
        b.putString("root_transport", RootNfqwsController.transport());
        b.putBoolean("root_activating", RootNfqwsController.isActivating());
        return b;
    }

    public static void rootActivate(Context context) throws Exception {
        RootNfqwsController.activate(context);
    }

    public static void rootStart(Context context, String profile) throws Exception {
        RootNfqwsController.start(context, profile, allocateEphemeralPort());
    }

    public static Bundle rootStartBatch(Context context, int[] numbers) throws Exception {
        return RootNfqwsController.startBatch(context, numbers);
    }

    public static void rootStop(Context context) {
        RootNfqwsController.stop();
    }

    public static void rootShutdown(Context context) {
        RootNfqwsController.shutdown(context);
    }

    public static void rootRefreshUplink(Context context) {
        RootNfqwsController.refreshUplink(context);
    }

    public static void activatePlainAdb(Context context, int port) throws Exception {
        PlainAdbActivator.activate(context, port);
    }

    public static Bundle tapCompatibility(Context context) {
        return PlainAdbActivator.diagnoseTapCompatibility(context);
    }

    public static ArrayList<String> profiles(Context context) throws Exception {
        ArrayList<String> ids = new ArrayList<>();
        for (Catalogue.Recipe recipe : Catalogue.load(context).all()) {
            ids.add(recipe.id());
        }
        return ids;
    }

    public static void reattach(Context context) {
        RootNfqwsController.reattachSaved(context);
        if (Build.VERSION.SDK_INT >= 30) {
            status(context);
            PacketBridge.reattachSaved();
        }
    }

    public static void setDiagnosticListener(Context context, BiConsumer<String, String> listener) {
        diagnosticListener = listener;
    }

    public static void setProxyNotificationChannel(Context context, Supplier<String> channel) {
        proxyNotificationChannel = channel;
    }

    public static void setNotificationStyleProvider(Context context, Supplier<Bundle> provider) {
        notificationStyleProvider = provider;
    }

    public static void setForegroundCoordinator(
            Context context,
            BiConsumer<String, Integer> recorder,
            ToIntFunction<String> releaser,
            BiPredicate<String, Integer> otherOwnerChecker
    ) {
        foregroundOwnerRecorder = recorder;
        foregroundOwnerReleaser = releaser;
        foregroundOtherOwnerChecker = otherOwnerChecker;
    }

    static boolean isStealthNotificationActive() {
        Bundle style = notificationStyle();
        return style != null && style.getBoolean("stealth", false);
    }

    static int resolveForegroundNoticeId(int defaultId) {
        return isStealthNotificationActive() ? SHARED_STEALTH_NOTIFICATION_ID : defaultId;
    }

    static void recordForegroundOwner(String owner, int notificationId) {
        BiConsumer<String, Integer> recorder = foregroundOwnerRecorder;
        if (recorder != null) {
            try {
                recorder.accept(owner, notificationId);
            } catch (RuntimeException ignored) {}
        }
    }

    static int releaseForegroundOwner(String owner) {
        ToIntFunction<String> releaser = foregroundOwnerReleaser;
        if (releaser != null) {
            try {
                return releaser.applyAsInt(owner);
            } catch (RuntimeException ignored) {}
        }
        return Service.STOP_FOREGROUND_REMOVE;
    }

    static boolean canCancelNoticeId(String owner, int notificationId) {
        BiPredicate<String, Integer> checker = foregroundOtherOwnerChecker;
        if (checker != null) {
            try {
                return !checker.test(owner, notificationId);
            } catch (RuntimeException ignored) {}
        }
        return true;
    }

    public static void refreshProxyNotification(Context context) {
        if (Build.VERSION.SDK_INT >= 30) {
            ProxyService.refreshNotificationLanguage();
        }
    }

    static String proxyNotificationChannel() {
        Bundle style = notificationStyle();
        if (style != null) {
            String channel = style.getString("channel_id");
            if (channel != null && !channel.isEmpty()) return channel;
        }
        Supplier<String> supplier = proxyNotificationChannel;
        return supplier != null ? supplier.get() : "splate_vpn_channel_v2";
    }

    static Bundle notificationStyle() {
        Supplier<Bundle> provider = notificationStyleProvider;
        if (provider == null) return null;
        try {
            return provider.get();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static Notification buildProxyNotification(
            Context context,
            String fallbackChannelId,
            String text,
            PendingIntent open,
            PendingIntent stop
    ) {
        Bundle style = notificationStyle();
        boolean stealth = style != null && style.getBoolean("stealth", false);
        boolean disguised = style != null && style.getBoolean("disguised", false);
        String channelId = style != null ? style.getString("channel_id", fallbackChannelId) : fallbackChannelId;
        if (channelId == null || channelId.isEmpty()) channelId = fallbackChannelId;
        String title = style != null ? style.getString("title", "SplateVPN · Anti-DPI") : "SplateVPN · Anti-DPI";
        if (title == null || title.isEmpty()) title = "SplateVPN · Anti-DPI";
        int smallIcon = style != null ? style.getInt("small_icon", R.drawable.ic_stat_proxy) : R.drawable.ic_stat_proxy;
        if (smallIcon == 0) smallIcon = R.drawable.ic_stat_proxy;

        if (stealth) {
            Bundle extras = new Bundle();
            extras.putString("android.substName", title);
            return new Notification.Builder(context, channelId)
                .setSmallIcon(smallIcon)
                .setContentTitle(title)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setLocalOnly(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .addExtras(extras)
                .build();
        }

        Notification.Builder builder = new Notification.Builder(context, channelId)
            .setSmallIcon(disguised ? smallIcon : R.drawable.ic_stat_proxy)
            .setContentTitle(disguised ? title : "SplateVPN · Anti-DPI")
            .setContentText(UiLanguage.text(context, text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(new Notification.Action.Builder(null, UiLanguage.text(context, "Остановить"), stop).build());
        if (disguised) {
            Bundle extras = new Bundle();
            extras.putString("android.substName", title);
            builder.addExtras(extras);
        }
        return builder.build();
    }

    static Notification buildRestorationNotification(
            Context context,
            String fallbackChannelId,
            PendingIntent open
    ) {
        Bundle style = notificationStyle();
        boolean stealth = style != null && style.getBoolean("stealth", false);
        boolean disguised = style != null && style.getBoolean("disguised", false);
        String channelId = stealth && style != null
            ? style.getString("channel_id", fallbackChannelId)
            : fallbackChannelId;
        if (channelId == null || channelId.isEmpty()) channelId = fallbackChannelId;
        String title = style != null ? style.getString("title", "SplateVPN · Anti-DPI") : "SplateVPN · Anti-DPI";
        if (title == null || title.isEmpty()) title = "SplateVPN · Anti-DPI";
        int smallIcon = style != null ? style.getInt("small_icon", android.R.drawable.stat_sys_upload) : android.R.drawable.stat_sys_upload;
        if (smallIcon == 0) smallIcon = android.R.drawable.stat_sys_upload;

        if (stealth) {
            Bundle extras = new Bundle();
            extras.putString("android.substName", title);
            return new Notification.Builder(context, channelId)
                .setSmallIcon(smallIcon)
                .setContentTitle(title)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setLocalOnly(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .addExtras(extras)
                .build();
        }

        Notification.Builder builder = new Notification.Builder(context, channelId)
            .setSmallIcon(disguised ? smallIcon : android.R.drawable.stat_sys_upload)
            .setContentTitle(disguised ? title : "SplateVPN · Anti-DPI")
            .setContentText(UiLanguage.text(context, "Используется сохранённая авторизация. Стратегии автоматически не запускаются."))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE);
        if (disguised) {
            Bundle extras = new Bundle();
            extras.putString("android.substName", title);
            builder.addExtras(extras);
        }
        return builder.build();
    }

    static Notification.Builder buildAdbActivationBuilder(
            Context context,
            String channelId,
            String text,
            PendingIntent open,
            boolean alert
    ) {
        Bundle style = notificationStyle();
        boolean stealth = style != null && style.getBoolean("stealth", false);
        boolean disguised = style != null && style.getBoolean("disguised", false);
        boolean masked = stealth || disguised;
        String title = masked && style != null ? style.getString("title", "SplateVPN · Anti-DPI") : "SplateVPN · Anti-DPI";
        if (title == null || title.isEmpty()) title = "SplateVPN · Anti-DPI";
        int smallIcon = masked && style != null ? style.getInt("small_icon", android.R.drawable.stat_sys_upload) : android.R.drawable.stat_sys_upload;
        if (smallIcon == 0) smallIcon = android.R.drawable.stat_sys_upload;
        Notification.Builder b = new Notification.Builder(context, channelId)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(!alert)
            .setVisibility(stealth ? Notification.VISIBILITY_SECRET : Notification.VISIBILITY_PRIVATE);
        if (masked) {
            Bundle extras = new Bundle();
            extras.putString("android.substName", title);
            b.addExtras(extras);
        }
        return b;
    }

    public static AutoCloseable pickAdbConnectionPort(Context context, IntConsumer result)
            throws ReflectiveOperationException {
        if (Build.VERSION.SDK_INT < 30) throw new IllegalStateException("ADB wireless pairing requires Android 11+");
        if (!EmbeddedAdb.paired()) throw new IllegalStateException("ADB pairing is required");
        return AdbPlatformDiscovery.pickConnectionPort(context, result);
    }

    static void reportAdbEndpointFailure(String detail) {
        reportDiagnostic("ADB_ENDPOINT_TIMEOUT", detail);
    }

    static void reportDiagnostic(String tag, String detail) {
        String message = detail == null ? "" : detail;
        AppLog.line(tag, message);
        BiConsumer<String, String> listener = diagnosticListener;
        if (listener != null) {
            try {
                listener.accept(tag, message);
            } catch (RuntimeException error) {
                android.util.Log.w("IgareckAntiDPI", "Unable to forward Anti-DPI diagnostics", error);
            }
        }
    }

    public static void activate(Context context, Bundle request) throws Exception {
        if (Build.VERSION.SDK_INT < 30) {
            throw new IllegalStateException("Беспроводная отладка ADB доступна с Android 11+. Используйте Root (nfqws2) или сокетный режим.");
        }
        status(context);
        Intent intent = new Intent(context, AdbActivationService.class);
        switch (request.getString("action", "")) {
            case "search":
                intent.setAction(AdbActivationService.SEARCH);
                break;
            case "pair":
                int port = request.getInt("port");
                if (port != 0 && (port < 1024 || port > 65535)) {
                    throw new IllegalArgumentException("Invalid ADB pairing port");
                }
                intent.setAction(AdbActivationService.PAIR)
                    .putExtra(AdbActivationService.CODE, AdbBootstrap.pairingCode(request.getString("code")))
                    .putExtra("pair_port", port);
                break;
            case "reconnect":
                int connectPort = request.getInt("port");
                if (connectPort != 0 && (connectPort < 1024 || connectPort > 65535)) {
                    throw new IllegalArgumentException("Invalid ADB connection port");
                }
                // A zero port requests rediscovery. Keep a previously reviewed manual endpoint as a fallback.
                if (connectPort != 0) EmbeddedAdb.configure(0, connectPort);
                intent.setAction(AdbActivationService.ACTIVATE);
                break;
            case "usb":
                intent.setAction(AdbActivationService.USB);
                break;
            case "cancel":
                intent.setAction(AdbActivationService.CANCEL);
                break;
            case "release":
                if (ProxyService.running || ProxyService.hasRunRequest() || PacketBridge.hasPendingCleanup()) {
                    throw new IllegalStateException("Stop Anti-DPI before disconnecting the module");
                }
                intent.setAction(AdbActivationService.RELEASE);
                break;
            case "reset_pairing":
                if (ProxyService.running || ProxyService.hasRunRequest() || PacketBridge.hasPendingCleanup()) {
                    throw new IllegalStateException("Stop Anti-DPI before resetting pairing");
                }
                intent.setAction(AdbActivationService.RESET_PAIRING);
                break;
            default:
                throw new IllegalArgumentException("Unknown Anti-DPI activation action");
        }
        context.startForegroundService(intent);
    }

    public static long start(Context context, String profile) throws Exception {
        if (Build.VERSION.SDK_INT < 30) {
            throw new IllegalStateException("ADB Anti-DPI требует Android 11+; используйте Root (nfqws2) или сокетный режим");
        }
        Catalogue.load(context).get(profile);
        if (!PacketBridge.hasActiveWorker()) throw new IllegalStateException("Сначала активируйте сетевой модуль");
        long request = STARTS.incrementAndGet();
        int port = allocateEphemeralPort();
        requestedAdbPort = port;
        START_PROGRESS.set(new StartProgress(request, false, ""));
        try {
            context.startForegroundService(new Intent(context, ProxyService.class)
                .setAction(ProxyService.START).putExtra("profile", profile).putExtra("port", port)
                .putExtra(START_REQUEST, request));
        } catch (RuntimeException error) {
            requestedAdbPort = 0;
            finishStart(request, error.getClass().getSimpleName());
            throw error;
        }
        return request;
    }

    static void finishStart(long request, String failure) {
        StartProgress progress = START_PROGRESS.get();
        if (request != 0 && progress.request == request && !progress.complete) {
            START_PROGRESS.compareAndSet(progress, new StartProgress(request, true, failure));
        }
    }

    public static void stopAdbAndWait(Context context) {
        requestedAdbPort = 0;
        if (Build.VERSION.SDK_INT < 30) {
            return;
        }
        status(context);
        if (!ProxyService.running && !ProxyService.hasRunRequest() && !ProxyService.hasLiveInstance()) {
            return;
        }
        Intent intent = new Intent(context, ProxyService.class).setAction(ProxyService.STOP);
        if (ProxyService.hasLiveInstance()) {
            try {
                context.startService(intent);
            } catch (RuntimeException ignored) {
                ProxyService.stopFromBackground(context);
            }
        } else {
            try {
                context.startForegroundService(intent);
            } catch (IllegalStateException bgRestricted) {
                ProxyService.stopFromBackground(context);
            }
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
        while ((ProxyService.running || ProxyService.hasRunRequest() || ProxyService.hasLiveInstance())
                && android.os.SystemClock.elapsedRealtime() < deadline) {
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public static void stop(Context context) {
        requestedAdbPort = 0;
        RootNfqwsController.stop();
        if (Build.VERSION.SDK_INT < 30) {
            return;
        }
        status(context);
        if (!ProxyService.running && !ProxyService.hasRunRequest() && !PacketBridge.hasPendingCleanup() && !ProxyService.hasLiveInstance()) {
            return;
        }
        Intent intent = new Intent(context, ProxyService.class).setAction(ProxyService.STOP);
        if (ProxyService.hasLiveInstance()) {
            try {
                context.startService(intent);
                return;
            } catch (RuntimeException ignored) {}
        }
        try {
            context.startForegroundService(intent);
        } catch (IllegalStateException bgRestricted) {
            ProxyService.stopFromBackground(context);
        }
    }

    public static Bundle startBatch(Context context, int[] numbers) throws Exception {
        if (Build.VERSION.SDK_INT < 30) {
            throw new IllegalStateException("ADB batch scan requires Android 11+");
        }
        status(context);
        if (!PacketBridge.hasActiveWorker()) throw new IllegalStateException("Сначала активируйте сетевой модуль");
        if (ProxyService.running || ProxyService.hasRunRequest() || ProxyService.hasLiveInstance()) {
            stop(context);
            long deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
            while ((ProxyService.running || ProxyService.hasRunRequest() || ProxyService.hasLiveInstance())
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(100L);
            }
        }
        org.json.JSONObject result = PacketBridge.startYoutube(numbers);
        org.json.JSONObject ports = result.getJSONObject("youtube_ports");
        Bundle bundle = new Bundle();
        for (int n : numbers) {
            String id = "T" + n;
            bundle.putInt(id, ports.getInt(id));
        }
        return bundle;
    }

    public static void stopBatch(Context context) throws Exception {
        RootNfqwsController.stop();
        if (Build.VERSION.SDK_INT < 30) {
            return;
        }
        status(context);
        PacketBridge.stop();
    }

    private SplateIgareckBridge() {}
}
