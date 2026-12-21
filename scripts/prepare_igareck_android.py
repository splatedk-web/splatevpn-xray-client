"""Stage the pinned Igareck Android engine for a SplateVPN Android builds."""

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile


REVISION = "534ee2a163824be3a1903a0c1e6cfe8385d3fb6f"
RELEASE_TAG = "v1.3"
ANDROID_VERSION = "1.1"
BACKPORT_REVISION = "77fe66514f51d19b7a0aaaa8d35aec2961790369"
APK_SHA256 = "1867d93c50fa374b9670ed4227fa1ef34073f248286063589a54f89c8666b3b2"
CONSCRYPT_VERSION = "2.10.0"
CONSCRYPT_SHA256 = "ac0f6c1b6ae6625603b8f68bb1dd5b9120115d97f2428e98679bf97c3e520551"
SCREEN_SOURCES = {
    "App.java", "MainActivity.java", "ActivationActivity.java", "UsbActivationActivity.java",
    "LogsActivity.java", "InstructionsActivity.java", "WebsiteActivity.java", "DashboardView.java",
    "ScreenUi.java", "UsbCommands.java", "StrategyText.java",
}
SETUP_INTENT = (
    'new Intent(SplateIgareckBridge.SETUP_ACTION)'
    '.setClassName(getPackageName(), getPackageName()+".MainActivity")'
    '.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)'
)


def verify(data, expected, name):
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"SHA-256 mismatch: {name}")
    return data


def replace_once(path, old, new):
    content = path.read_text(encoding="utf-8")
    if content.count(old) != 1:
        raise ValueError(f"Expected one occurrence of {old!r} in {path}")
    path.write_text(content.replace(old, new), encoding="utf-8")


def configure_tv_adb(adb_connection):
    # The TV remote user needs time to accept the RSA prompt. Only the local TV
    # client opts in. Keep the original read timeout for paired/TLS sessions.
    replace_once(adb_connection, '    private volatile boolean mSentSignature;',
                 '''    private volatile boolean mSentSignature;
    private Runnable authorizationListener;
    private int authorizationTimeout;
    private int previousReadTimeout = -1;

    public void onAuthorizationRequired(int timeoutMs, Runnable listener) {
        authorizationListener = listener;
        authorizationTimeout = timeoutMs;
    }''')
    replace_once(adb_connection, '                                // We\'ve already tried our signature, so send our public key',
                 '''                                if (authorizationListener != null && previousReadTimeout < 0) {
                                    previousReadTimeout = mSocket.getSoTimeout();
                                    mSocket.setSoTimeout(authorizationTimeout);
                                    authorizationListener.run();
                                }
                                // We've already tried our signature, so send our public key''')
    replace_once(adb_connection, '                        case AdbProtocol.A_CNXN: {',
                 '''                        case AdbProtocol.A_CNXN: {
                            if (previousReadTimeout >= 0) {
                                mSocket.setSoTimeout(previousReadTimeout);
                                previousReadTimeout = -1;
                            }''')


def configure_wifi_restore(original):
    # Android owns Wi-Fi trust. Background attempts never toggle wireless debugging.
    restore = original / "ServiceRestoration.java"
    adb = original / "EmbeddedAdb.java"
    replace_once(restore, "AutoActivation.restoreWanted(c)&&AutoActivation.established(c)",
                 "AutoActivation.restoreWanted(c)&&EmbeddedAdb.paired()")
    replace_once(restore, "return EmbeddedAdb.paired()&&EmbeddedAdb.networkReady(c);",
                 "return EmbeddedAdb.paired()&&SplateWifiRestore.ready(c);")
    replace_once(restore, '    if(!launchReady(c)){\n     state="Ожидание условий запуска";',
                 '    if(!launchReady(c))SplateWifiRestore.awaitAndroid(c,attempt);\n'
                 '    if(!attempt.wanted(c))return;\n'
                 '    if(!launchReady(c)){\n     state="Ожидание условий запуска";')
    replace_once(restore, "PacketBridge.restoreAutomatically(()->attempt.wanted(c));",
                 "PacketBridge.restoreAutomatically(()->attempt.wanted(c)&&WirelessDebugging.enabled(c)==1);")
    replace_once(original / "RestorationJobService.java",
                 "  if(!ServiceRestoration.eligible(this))return false;",
                 "  PacketBridge.init(getApplicationContext());\n"
                 "  if(!ServiceRestoration.eligible(this)){ServiceRestoration.cancelJobs(this);return false;}")
    replace_once(original / "RestorationJobService.java",
                 "if(!execution.attempt.cancelled)jobFinished(p,retry&&ServiceRestoration.eligible(this));",
                 "jobFinished(p,!execution.attempt.cancelled&&retry&&ServiceRestoration.eligible(this));")
    replace_once(adb, "  return AutoActivation.wifiConnected(c)&&(wirelessEnabled()==1||\n"
                      "   (SystemClock.elapsedRealtime()>=nextBackgroundEnable&&AutoActivation.automatic(c)&&AutoActivation.permission(c)));",
                 "  return SplateWifiRestore.ready(c);")
    replace_once(adb, "        &&(userRequested||SystemClock.elapsedRealtime()>=nextBackgroundEnable)){",
                 "        &&userRequested){")
    replace_once(adb, "cycleChecked=true;cycled=restartWireless(own,keep,userRequested);",
                 "cycleChecked=true;cycled=userRequested&&restartWireless(own,keep,true);")


def integrate_android_21(original):
    # Apply before the Splate-specific workspace lock changes. Verify both Java files
    # against v2.1, so a change of upstream or local patch cannot silently drift.
    patch = Path(__file__).with_name("igareck-android-2.1.patch").read_text(encoding="utf-8")
    subprocess.run(["git", "apply", "--no-index", "--whitespace=nowarn", "-"],
                   input=patch.encode(), cwd=original, check=True)
    for name, digest in {
        "TapSession.java": "765a6a6d8fc313f54c92d111a2f17d63994f87e013553570091c56b3aa6acd21",
        "PacketRecovery.java": "5f9a4d8f4e60e72f97c89193f1b6e92b17c482e7147ff78b38d6ccd4c57448e0",
    }.items():
        verify((original / name).read_text(encoding="utf-8").encode(), digest, name)

    # Only the worker can distinguish a missing service from an app-UID API
    # restriction. The existing authenticated descriptor carries this one bit.
    worker = original / "PacketWorker.java"
    replace_once(worker, '   String descriptor=new JSONObject().put("protocol",WorkerChannel.PROTOCOL)',
                 '   boolean ethernetUnavailable=false;\n'
                 '   if(android.os.Build.VERSION.SDK_INT>=30)try{ethernetUnavailable=context.getSystemService("ethernet")==null;}\n'
                 '   catch(RuntimeException unknown){/* Let TAP preflight report the specific error. */}\n'
                 '   String descriptor=new JSONObject().put("ethernet_unavailable",ethernetUnavailable).put("protocol",WorkerChannel.PROTOCOL)')
    transport = original / "PacketWorkerTransport.java"
    replace_once(transport, ' PacketWorkerTransport(JSONObject descriptor)throws Exception{',
                 ' final boolean ethernetUnavailable;\n'
                 ' PacketWorkerTransport(JSONObject descriptor)throws Exception{\n'
                 '  ethernetUnavailable=descriptor.optBoolean("ethernet_unavailable",false);')
    replace_once(original / "PacketBridge.java", ' public static boolean hasActiveWorker(){return live()!=null;}',
                 ' public static boolean hasActiveWorker(){return live()!=null;}\n'
                 ' static boolean ethernetUnavailable(){PacketWorkerTransport current=worker;return current!=null&&current.ethernetUnavailable;}')

    # Scope the readiness receipt to its own process even if the previous reader
    # drains late. The 1.1 binary lacks the v2.1 bind marker, so check the port
    # before TAP creation and again if the process exits during startup.
    native = original / "NativePacketService.java"
    replace_once(native, " private volatile CountDownLatch ready;\n", "")
    replace_once(native, "     ready=new CountDownLatch(1);child=",
                 "     CountDownLatch ready=new CountDownLatch(1);child=")
    replace_once(native, "()->readOutput(owned)", "()->readOutput(owned,ready)")
    replace_once(native, "void readOutput(java.lang.Process owned)",
                 "void readOutput(java.lang.Process owned,CountDownLatch ready)")
    replace_once(native, "{CountDownLatch r=ready;if(r!=null)r.countDown();}", "ready.countDown();")
    replace_once(native, "    check();lastOperation=SystemClock.elapsedRealtime();",
                 "    if(probes==null)SplatePortCheck.requireFree(chosenPort);\n"
                 "    check();lastOperation=SystemClock.elapsedRealtime();")
    for reason in ("nfqws2 завершился до подключения TAP", "nfqws2 завершился при инициализации"):
        replace_once(native, f'if(!owned.isAlive())throw new IOException("{reason}");',
                     'if(!owned.isAlive()){if(probes==null)SplatePortCheck.requireFree(chosenPort);'
                     f'throw new IOException("{reason}");}}')

    # A rejected pairing is never retried in the background. A user may explicitly
    # confirm a local connection with the saved identity. Only release the pause
    # after TLS and the worker's authenticated control channel both succeeded.
    adb = original / "EmbeddedAdb.java"
    replace_once(adb, " static boolean canActivate(){",
                 ' static boolean manualRepair(){return pairingRequired()&&configuredConnectPort()>=1024'
                 '&&preferences.getBoolean("paired",false)&&AdbIdentity.exists(context);}\n'
                 ' static boolean canActivate(){')
    replace_once(adb, "AutoActivation.restoreWanted(context)&&!busy&&networkReady(context)",
                 "AutoActivation.restoreWanted(context)&&!busy&&paired()&&networkReady(context)")
    replace_once(adb, "if(context==null||!paired())throw new UserMessage(",
                 "if(context==null||(!paired()&&!(userRequested&&manualRepair())))throw new UserMessage(")
    bridge = original / "PacketBridge.java"
    replace_once(bridge, "if(!usb&&!EmbeddedAdb.canActivate())",
                 "if(!usb&&!EmbeddedAdb.canActivate()&&!(userRequested&&EmbeddedAdb.manualRepair()))")
    replace_once(bridge, "   EmbeddedAdb.activated();return nextWorker;",
                 "   if(!usb&&userRequested)EmbeddedAdb.confirmManualRepair();\n"
                 "   EmbeddedAdb.activated();return nextWorker;")
    replace_once(adb, " static void activated(){",
                 ' static void confirmManualRepair(){if(manualRepair())preferences.edit().remove("repair_required").apply();}\n'
                 ' static void activated(){')


def prepare(source, apk, conscrypt_aar, output):
    head = subprocess.check_output(["git", "-C", str(source), "rev-parse", "HEAD"], text=True).strip()
    status = subprocess.check_output(["git", "-C", str(source), "status", "--porcelain", "--", "android"], text=True)
    if head != REVISION or status.strip():
        raise ValueError(f"Expected a clean Igareck source checkout at {REVISION}")

    android = source / "android"
    main = android / "app/src/main"
    archive = verify(apk.read_bytes(), APK_SHA256, apk.name)
    conscrypt = verify(conscrypt_aar.read_bytes(), CONSCRYPT_SHA256, conscrypt_aar.name)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="igareck-", dir=output.parent) as scratch:
        staged = Path(scratch) / "module"
        staged.mkdir()
        shutil.copytree(main / "java", staged / "java", ignore=lambda _, files: SCREEN_SOURCES.intersection(files))
        shutil.copytree(main / "aidl", staged / "aidl")
        shutil.copytree(main / "assets", staged / "assets",
                        ignore=shutil.ignore_patterns("dashboard", "guides", "README_ANDROID_RU.txt"))
        (staged / "res/drawable").mkdir(parents=True)
        shutil.copy2(main / "res/drawable/ic_stat_proxy.xml", staged / "res/drawable/ic_stat_proxy.xml")
        shutil.copytree(android / "vendor/libadb-android/libadb/src/main/java", staged / "java", dirs_exist_ok=True)

        original = staged / "java/com/igareck/antidpi"
        # ADB's generic "protocol error" can also mean a stale port or a failed TLS exchange.
        # Preserve transport errors and classify only peer alerts about the client certificate.
        adb_connection = staged / "java/io/github/muntashirakon/adb/AdbConnection.java"
        configure_tv_adb(adb_connection)
        replace_once(adb_connection,
            '                        if (connectionException instanceof javax.net.ssl.SSLProtocolException) {\n'
            '                            String message = connectionException.getMessage();\n'
            '                            if (message != null && message.contains("protocol error")) {',
            '                        if (connectionException instanceof javax.net.ssl.SSLException) {\n'
            '                            String message = connectionException.getMessage();\n'
            '                            if (message != null && (message.contains("SSLV3_ALERT_BAD_CERTIFICATE")\n'
            '                                    || message.contains("SSLV3_ALERT_CERTIFICATE_UNKNOWN")\n'
            '                                    || message.contains("TLSV1_ALERT_UNKNOWN_CA")\n'
            '                                    || message.contains("TLSV13_ALERT_CERTIFICATE_REQUIRED"))) {')
        replace_once(adb_connection, 'throw new IOException("Connection failed");',
                     'throw new IOException("Connection failed", connectionException);')
        replace_once(original / "AppIdentity.java", '"com.igareck.antidpi"', '"com.danieldk.splatevpn"')
        # StopVerifier runs inside app_process with Splate's applicationId, while Igareck classes remain in com.igareck.antidpi.
        stop_verifier = original / "StopVerifier.java"
        replace_once(stop_verifier, 'AppIdentity.PACKAGE_NAME+".PacketWorker"', 'PacketWorker.class.getName()')
        replace_once(
            stop_verifier,
            'AppIdentity.PACKAGE_NAME+"/"+AppIdentity.PACKAGE_NAME+".WorkerBootstrapReceiver"',
            'AppIdentity.PACKAGE_NAME+"/"+WorkerBootstrapReceiver.class.getName()',
        )
        replace_once(original / "PacketWorker.java", "   ActivationPermission.grantToOwnApp(context,appUid);\n", "")
        proxy_service = original / "ProxyService.java"
        replace_once(proxy_service, "NOTICE=1;", "NOTICE=9403;\n    private volatile int activeNoticeId=NOTICE;")
        # Use the user's existing VPN category for the persistent Anti-DPI notification.
        replace_once(proxy_service,
                     '    private static final String CHANNEL="local_proxy";',
                     '    private String notificationChannelId;')
        replace_once(proxy_service, "new Notification.Builder(this,CHANNEL)",
                     "new Notification.Builder(this,notificationChannelId)")
        replace_once(proxy_service,
                     "        manager.createNotificationChannel(new NotificationChannel(CHANNEL,\n"
                     "            UiLanguage.text(this,\"Локальный AntiDPI-прокси\"),NotificationManager.IMPORTANCE_LOW));\n",
                     "        notificationChannelId=SplateIgareckBridge.proxyNotificationChannel();\n"
                     "        for(String obsolete:new String[]{\"local_proxy\",\"splate_antidpi_proxy\"}){\n"
                     "            if(manager.getNotificationChannel(obsolete)!=null)manager.deleteNotificationChannel(obsolete);\n"
                     "        }\n")
        replace_once(proxy_service, "new Intent(this,MainActivity.class)",
                     "getPackageManager().getLaunchIntentForPackage(getPackageName())")
        replace_once(proxy_service, "    private volatile long generation;\n",
                     "    private volatile long generation;\n"
                     "    private volatile SplateStart splateStart;\n"
                     "    private static final class SplateStart {\n"
                     "        final long generation, request;\n"
                     "        SplateStart(long generation,long request){this.generation=generation;this.request=request;}\n"
                     "    }\n"
                     "    private void reportSplateStart(long token,String error){\n"
                     "        SplateStart start=splateStart;\n"
                     "        if(start!=null&&start.generation==token&&wanted(token))\n"
                     "            SplateIgareckBridge.finishStart(start.request,error);\n"
                     "    }\n")
        replace_once(proxy_service, "        if(stopping){\n",
                     "        if(stopping){\n"
                     "            SplateStart interrupted=splateStart;splateStart=null;\n"
                     "            if(interrupted!=null)SplateIgareckBridge.finishStart(interrupted.request,\"Запуск Anti-DPI отменён\");\n")
        replace_once(proxy_service, "            runRequested=true;stopRequested=false;state=\"Запускается\";failure=\"\";\n",
                     "            runRequested=true;stopRequested=false;state=\"Запускается\";failure=\"\";\n"
                     "            splateStart=new SplateStart(token,intent.getLongExtra(SplateIgareckBridge.START_REQUEST,0));\n")
        replace_once(proxy_service,
                     "                if(packetOwned&&running){state=\"Работает\";failure=\"Для смены стратегии активируй сетевой модуль. Текущий движок можно остановить.\";watchPacket(token,activeInstance,startId);return;}\n",
                     "                if(packetOwned&&running){state=\"Работает\";failure=\"Для смены стратегии активируй сетевой модуль. Текущий движок можно остановить.\";reportSplateStart(token,failure);watchPacket(token,activeInstance,startId);return;}\n")
        replace_once(proxy_service, "            Diagnostics.settingsApplied(activeInstance);running=true;failure=\"\";state=\"Работает\";\n",
                     "            Diagnostics.settingsApplied(activeInstance);running=true;failure=\"\";state=\"Работает\";\n"
                     "            reportSplateStart(token,\"\");\n")
        replace_once(proxy_service, "            else if(!replacing&&packetOwned&&running){state=\"Работает\";failure=e.getMessage();watchPacket(token,activeInstance,startId);}\n"
                                    "            else fail(e.getMessage(),e,startId);\n",
                     "            else if(!replacing&&packetOwned&&running){state=\"Работает\";failure=e.getMessage()==null||e.getMessage().isEmpty()?e.getClass().getSimpleName():e.getMessage();reportSplateStart(token,failure);watchPacket(token,activeInstance,startId);}\n"
                     "            else {reportSplateStart(token,e.getMessage()==null||e.getMessage().isEmpty()?e.getClass().getSimpleName():e.getMessage());fail(e.getMessage(),e,startId);}\n")
        replace_once(original / "AutoActivation.java",
                     'getBoolean("restore_enabled",true)', 'getBoolean("restore_enabled",false)')
        replace_once(
            original / "AutoActivation.java",
            " static boolean wifiNetworkPresent(Context c){try{\n"
            "  ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);\n"
            "  if(cm!=null)for(Network n:cm.getAllNetworks()){NetworkCapabilities caps=cm.getNetworkCapabilities(n);if(caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))return true;}\n"
            " }catch(Exception ignored){}return false;}\n"
            " static boolean wifiConnected(Context c){return SupplicantState.COMPLETED.name().equals(wifiStationState(c))&&wifiNetworkPresent(c);}",
            " static boolean wifiNetworkPresent(Context c){try{\n"
            "  ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);\n"
            "  if(cm!=null)for(Network n:cm.getAllNetworks()){\n"
            "   NetworkCapabilities caps=cm.getNetworkCapabilities(n);\n"
            "   if(caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)){\n"
            "    LinkProperties lp=cm.getLinkProperties(n);\n"
            "    boolean hasIp=false;\n"
            "    if(lp!=null)for(LinkAddress la:lp.getLinkAddresses()){java.net.InetAddress a=la.getAddress();if(a!=null&&!a.isLoopbackAddress()&&!a.isLinkLocalAddress()){hasIp=true;break;}}\n"
            "    if(hasIp&&(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)||SupplicantState.COMPLETED.name().equals(wifiStationState(c))))return true;\n"
            "   }\n"
            "  }\n"
            " }catch(Exception ignored){}return false;}\n"
            " static boolean wifiConnected(Context c){return !\"RADIO_OFF\".equals(wifiStationState(c))&&wifiNetworkPresent(c);}",
        )
        for name in ("AdbActivationService.java", "RestorationService.java"):
            replace_once(original / name, "new Intent(this,ActivationActivity.class)", SETUP_INTENT)
        replace_once(original / "AdbActivationService.java",
                     'setContentTitle("Igareck · "+UiLanguage.text(this,EmbeddedAdb.status()))',
                     'setContentTitle("SplateVPN · Anti-DPI")')
        replace_once(
            original / "AdbActivationService.java",
            '  Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("SplateVPN · Anti-DPI").setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(!alert).setVisibility(Notification.VISIBILITY_PRIVATE);',
            '  Notification.Builder b=SplateIgareckBridge.buildAdbActivationBuilder(this,CHANNEL,text,open,alert);',
        )
        replace_once(
            original / "RestorationService.java",
            ' private final Runnable timeout=()->{if(attempt!=null)attempt.cancel();ServiceRestoration.scheduleRetry(this,ServiceRestoration.RETRY_DELAY);stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();};\n'
            ' @Override public int onStartCommand(Intent i,int flags,int startId){\n'
            '  latest=startId;\n'
            '  NotificationManager nm=getSystemService(NotificationManager.class);\n'
            '  nm.createNotificationChannel(new NotificationChannel(CHANNEL,UiLanguage.text(this,"Восстановление сетевого модуля"),NotificationManager.IMPORTANCE_LOW));\n'
            '  PendingIntent open=PendingIntent.getActivity(this,95,' + SETUP_INTENT + ',PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);\n'
            '  Notification n=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle(UiLanguage.text(this,"Igareck · восстановление сетевого модуля")).setContentText(UiLanguage.text(this,"Используется сохранённая авторизация. Стратегии автоматически не запускаются.")).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build();\n'
            '  startForeground(NOTICE,n);\n'
            '  if(attempt!=null)return START_NOT_STICKY;\n'
            '  main.postDelayed(timeout,ServiceRestoration.ATTEMPT_LIMIT);\n'
            '  attempt=ServiceRestoration.begin(this,i==null?"service_restart":i.getStringExtra("origin"),retry->main.post(()->{\n'
            '   if(retry)ServiceRestoration.scheduleRetry(this,ServiceRestoration.RETRY_DELAY);\n'
            '   main.removeCallbacks(timeout);stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(latest);\n'
            '  }));\n'
            '  if(attempt==null){main.removeCallbacks(timeout);stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(latest);}\n'
            '  return START_NOT_STICKY;\n'
            ' }\n'
            ' @Override public IBinder onBind(Intent i){return null;}\n'
            ' @Override public void onDestroy(){if(attempt!=null)attempt.cancel();main.removeCallbacks(timeout);super.onDestroy();}',
            ' private final Runnable timeout=()->{if(attempt!=null)attempt.cancel();ServiceRestoration.scheduleRetry(this,ServiceRestoration.RETRY_DELAY);stopForeground(SplateIgareckBridge.releaseForegroundOwner("restoration"));stopSelf();};\n'
            ' @Override public int onStartCommand(Intent i,int flags,int startId){\n'
            '  latest=startId;\n'
            '  NotificationManager nm=getSystemService(NotificationManager.class);\n'
            '  nm.createNotificationChannel(new NotificationChannel(CHANNEL,UiLanguage.text(this,"Восстановление сетевого модуля"),NotificationManager.IMPORTANCE_LOW));\n'
            '  PendingIntent open=PendingIntent.getActivity(this,95,' + SETUP_INTENT + ',PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);\n'
            '  Notification n=SplateIgareckBridge.buildRestorationNotification(this,CHANNEL,open);\n'
            '  int noticeId=SplateIgareckBridge.resolveForegroundNoticeId(NOTICE);\n'
            '  startForeground(noticeId,n);\n'
            '  SplateIgareckBridge.recordForegroundOwner("restoration",noticeId);\n'
            '  if(attempt!=null)return START_NOT_STICKY;\n'
            '  main.postDelayed(timeout,ServiceRestoration.ATTEMPT_LIMIT);\n'
            '  attempt=ServiceRestoration.begin(this,i==null?"service_restart":i.getStringExtra("origin"),retry->main.post(()->{\n'
            '   if(retry)ServiceRestoration.scheduleRetry(this,ServiceRestoration.RETRY_DELAY);\n'
            '   main.removeCallbacks(timeout);stopForeground(SplateIgareckBridge.releaseForegroundOwner("restoration"));stopSelfResult(latest);\n'
            '  }));\n'
            '  if(attempt==null){main.removeCallbacks(timeout);stopForeground(SplateIgareckBridge.releaseForegroundOwner("restoration"));stopSelfResult(latest);}\n'
            '  return START_NOT_STICKY;\n'
            ' }\n'
            ' @Override public IBinder onBind(Intent i){return null;}\n'
            ' @Override public void onDestroy(){if(attempt!=null)attempt.cancel();main.removeCallbacks(timeout);SplateIgareckBridge.releaseForegroundOwner("restoration");super.onDestroy();}',
        )
        replace_once(proxy_service, "        if(scanStart||scanStop){\n"
                                    "            WebTarget target=scanTarget(intent);\n"
                                    "            if(target==null){if(!running&&!TcpStrategyScan.busy())stopSelfResult(startId);return START_NOT_STICKY;}\n"
                                    "            TcpStrategyScan scan=TcpStrategyScan.forTarget(target);\n"
                                    "            if(scanStop){scan.cancelWithTransport(PacketBridge::cancelPending);return START_NOT_STICKY;}\n"
                                    "            if(TcpStrategyScan.busy())return START_NOT_STICKY;\n"
                                    "            final int[] numbers;final int parallel=intent.getIntExtra(\"parallel\",3);\n"
                                    "            try{numbers=TcpIds.range(intent.getStringExtra(\"range\"));if(parallel<1||parallel>5)throw new IllegalArgumentException(\"Параллельность: 1–5\");}\n"
                                    "            catch(Exception e){failure=e.getMessage();if(!running)stopSelfResult(startId);return START_NOT_STICKY;}\n"
                                    "            final boolean resume=runRequested&&!stopRequested;\n"
                                    "            final String priorId=activeId,priorQuic=activeQuicId,priorDiscord=activeDiscordId;\n"
                                    "            final int priorPort=activePort;final boolean priorUdp=activeUdp,priorVerbose=activeVerbose;\n"
                                    "            if(!scan.reserve())return START_NOT_STICKY;\n"
                                    "            ServiceRestoration.manual(this);\n"
                                    "            final long token=++generation;runRequested=false;stopRequested=false;state=\"Проверяется \"+scan.target.label;failure=\"\";\n"
                                    "            startForeground(NOTICE,notification(\"Проверка TCP-стратегий для \"+scan.target.label));\n"
                                    "            WORKER.execute(()->scanWebsite(scan,numbers,parallel,token,startId,resume,priorId,priorPort,priorVerbose,priorUdp,priorQuic,priorDiscord));\n"
                                    "            return START_NOT_STICKY;\n"
                                    "        }\n"
                                    "        if(TcpStrategyScan.busy()&&!STOP.equals(action))return START_NOT_STICKY;\n"
                                    "        boolean stopping=STOP.equals(action);\n"
                                    "        if(!stopping&&!START.equals(action)){if(!running)stopSelfResult(startId);return START_NOT_STICKY;}\n"
                                    "        // Repeated Stop acknowledges the same intent; do not spawn another retry\n"
                                    "        // loop or replace the generation while cleanup is already being checked.\n"
                                    "        if(stopping&&stopRequested)return START_NOT_STICKY;\n",
                     "        // Any startForegroundService() caller requires startForeground() before early returns.\n"
                     "        String initialNotice=STOP.equals(action)?\"Остановка собственного движка…\":lastNoticeText.isEmpty()?state:lastNoticeText;\n"
                     "        startForeground(NOTICE,notification(initialNotice));\n"
                     "        if(scanStart||scanStop){\n"
                     "            WebTarget target=scanTarget(intent);\n"
                     "            if(target==null){if(!running&&!runRequested&&!TcpStrategyScan.busy()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(startId);}return START_NOT_STICKY;}\n"
                     "            TcpStrategyScan scan=TcpStrategyScan.forTarget(target);\n"
                     "            if(scanStop){scan.cancelWithTransport(PacketBridge::cancelPending);if(!running&&!runRequested&&!TcpStrategyScan.busy()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(startId);}return START_NOT_STICKY;}\n"
                     "            if(TcpStrategyScan.busy())return START_NOT_STICKY;\n"
                     "            final int[] numbers;final int parallel=intent.getIntExtra(\"parallel\",3);\n"
                     "            try{numbers=TcpIds.range(intent.getStringExtra(\"range\"));if(parallel<1||parallel>5)throw new IllegalArgumentException(\"Параллельность: 1–5\");}\n"
                     "            catch(Exception e){failure=e.getMessage();if(!running&&!runRequested&&!TcpStrategyScan.busy()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(startId);}return START_NOT_STICKY;}\n"
                     "            final boolean resume=runRequested&&!stopRequested;\n"
                     "            final String priorId=activeId,priorQuic=activeQuicId,priorDiscord=activeDiscordId;\n"
                     "            final int priorPort=activePort;final boolean priorUdp=activeUdp,priorVerbose=activeVerbose;\n"
                     "            if(!scan.reserve())return START_NOT_STICKY;\n"
                     "            ServiceRestoration.manual(this);\n"
                     "            final long token=++generation;runRequested=false;stopRequested=false;state=\"Проверяется \"+scan.target.label;failure=\"\";\n"
                     "            startForeground(NOTICE,notification(\"Проверка TCP-стратегий для \"+scan.target.label));\n"
                     "            WORKER.execute(()->scanWebsite(scan,numbers,parallel,token,startId,resume,priorId,priorPort,priorVerbose,priorUdp,priorQuic,priorDiscord));\n"
                     "            return START_NOT_STICKY;\n"
                     "        }\n"
                     "        if(TcpStrategyScan.busy()&&!STOP.equals(action))return START_NOT_STICKY;\n"
                     "        boolean stopping=STOP.equals(action);\n"
                     "        if(!stopping&&!START.equals(action)){if(!running&&!runRequested&&!TcpStrategyScan.busy()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(startId);}return START_NOT_STICKY;}\n"
                     "        // Repeated Stop acknowledges the same intent; do not spawn another retry\n"
                     "        // loop or replace the generation while cleanup is already being checked.\n"
                     "        if(stopping&&stopRequested)return START_NOT_STICKY;\n")
        replace_once(proxy_service,
                     "    public static boolean hasRunRequest(){ProxyService service=instance;return service!=null&&service.owns()&&service.runRequested&&!service.stopRequested;}\n",
                     "    public static boolean hasRunRequest(){ProxyService service=instance;return service!=null&&service.owns()&&service.runRequested&&!service.stopRequested;}\n"
                     "    static boolean hasLiveInstance(){ProxyService service=instance;return service!=null&&service.owns();}\n"
                     "    static void stopFromBackground(Context context){\n"
                     "        ProxyService service=instance;\n"
                     "        if(service!=null&&service.owns()){\n"
                     "            try{context.startService(new Intent(context,ProxyService.class).setAction(STOP));return;}\n"
                     "            catch(RuntimeException ignored){}\n"
                     "        }\n"
                     "        PacketBridge.cancelPending();\n"
                     "        WORKER.execute(()->{\n"
                     "            try{PacketBridge.stop();running=false;failure=\"\";state=\"Остановлен\";}\n"
                     "            catch(Exception e){AppLog.line(\"PACKET_STOP_WAIT\",e.getMessage());}\n"
                     "        });\n"
                     "    }\n")
        replace_once(proxy_service,
                     "    private void notifyState(String text){((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTICE,notification(text));}\n",
                     "    private void promoteForeground(String text){\n"
                     "        int targetId=SplateIgareckBridge.resolveForegroundNoticeId(NOTICE);\n"
                     "        int prevId=activeNoticeId;\n"
                     "        Notification built=notification(text);\n"
                     "        startForeground(targetId,built);\n"
                     "        activeNoticeId=targetId;\n"
                     "        SplateIgareckBridge.recordForegroundOwner(\"anti_dpi\",targetId);\n"
                     "        if(prevId!=targetId&&SplateIgareckBridge.canCancelNoticeId(\"anti_dpi\",prevId)){\n"
                     "            NotificationManager manager=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);\n"
                     "            if(manager!=null)manager.cancel(prevId);\n"
                     "        }\n"
                     "    }\n"
                     "    private void stopForegroundCoordinated(){\n"
                     "        int flag=SplateIgareckBridge.releaseForegroundOwner(\"anti_dpi\");\n"
                     "        stopForeground(flag);\n"
                     "    }\n"
                     "    private void notifyState(String text){\n"
                     "        try{\n"
                     "            int targetId=SplateIgareckBridge.resolveForegroundNoticeId(NOTICE);\n"
                     "            if(targetId!=activeNoticeId){\n"
                     "                promoteForeground(text);\n"
                     "                return;\n"
                     "            }\n"
                     "            NotificationManager manager=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);\n"
                     "            if(manager!=null)manager.notify(activeNoticeId,notification(text));\n"
                     "        }catch(RuntimeException ignored){}\n"
                     "    }\n")
        proxy_text = proxy_service.read_text(encoding="utf-8")
        proxy_text = re.sub(r"startForeground\(NOTICE,notification\(([^;\n]+)\)\);", r"promoteForeground(\1);", proxy_text)
        proxy_text = proxy_text.replace("stopForeground(STOP_FOREGROUND_REMOVE);", "stopForegroundCoordinated();")
        proxy_service.write_text(proxy_text, encoding="utf-8")
        replace_once(
            proxy_service,
            '        if(connectivity!=null&&networkCallback!=null)try{connectivity.unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}\n'
            '        AppLog.line("SERVICE","Foreground service stopped; owner="+owner);super.onDestroy();',
            '        if(connectivity!=null&&networkCallback!=null)try{connectivity.unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}\n'
            '        SplateIgareckBridge.releaseForegroundOwner("anti_dpi");\n'
            '        AppLog.line("SERVICE","Foreground service stopped; owner="+owner);super.onDestroy();',
        )
        replace_once(proxy_service, 'setContentTitle("Igareck AntiDPI")',
                     'setContentTitle("SplateVPN · Anti-DPI")')
        replace_once(
            proxy_service,
            '    static void refreshNotificationLanguage(){\n'
            '        ProxyService proxy=instance;\n'
            '        if(proxy==null||!proxy.owns())return;\n'
            '        NotificationManager manager=(NotificationManager)proxy.getSystemService(NOTIFICATION_SERVICE);\n'
            '        proxy.ensureChannel(manager);\n'
            '        for(android.service.notification.StatusBarNotification notice:manager.getActiveNotifications()){\n'
            '            if(notice.getId()==NOTICE){proxy.notifyState(proxy.lastNoticeText);return;}\n'
            '        }\n'
            '    }\n'
            '    private Notification notification(String text){\n'
            '        lastNoticeText=text;\n'
            '        PendingIntent open=PendingIntent.getActivity(this,0,getPackageManager().getLaunchIntentForPackage(getPackageName()),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);\n'
            '        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,ProxyService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);\n'
            '        return new Notification.Builder(this,notificationChannelId).setSmallIcon(R.drawable.ic_stat_proxy).setContentTitle("SplateVPN · Anti-DPI").setContentText(UiLanguage.text(this,text)).setContentIntent(open).setOngoing(true)\n'
            '            .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE).addAction(new Notification.Action.Builder(null,UiLanguage.text(this,"Остановить"),stop).build()).build();\n'
            '    }',
            '    static void refreshNotificationLanguage(){\n'
            '        ProxyService proxy=instance;\n'
            '        if(proxy==null||!proxy.owns())return;\n'
            '        NotificationManager manager=(NotificationManager)proxy.getSystemService(NOTIFICATION_SERVICE);\n'
            '        if(manager==null)return;\n'
            '        proxy.ensureChannel(manager);\n'
            '        try{\n'
            '            proxy.promoteForeground(proxy.lastNoticeText);\n'
            '            return;\n'
            '        }catch(RuntimeException ignored){}\n'
            '        int targetId=SplateIgareckBridge.resolveForegroundNoticeId(NOTICE);\n'
            '        Notification rebuilt=proxy.notification(proxy.lastNoticeText);\n'
            '        manager.notify(targetId,rebuilt);\n'
            '    }\n'
            '    private Notification notification(String text){\n'
            '        lastNoticeText=text;\n'
            '        Intent launch=getPackageManager().getLaunchIntentForPackage(getPackageName());\n'
            '        if(launch==null)launch=new Intent().setClassName(getPackageName(),getPackageName()+".MainActivity");\n'
            '        PendingIntent open=PendingIntent.getActivity(this,0,launch,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);\n'
            '        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,ProxyService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);\n'
            '        return SplateIgareckBridge.buildProxyNotification(this,notificationChannelId,text,open,stop);\n'
            '    }',
        )
        # Release steady-state WakeLock while idle and retry transient native exits cleanly in watchPacket.
        replace_once(
            proxy_service,
            "    private static final long MONITOR_INTERVAL_MS=700,OFFLINE_MONITOR_INTERVAL_MS=5000;\n",
            "    private static final long MONITOR_INTERVAL_MS=700,STEADY_MONITOR_INTERVAL_MS=8000,OFFLINE_MONITOR_INTERVAL_MS=5000,TRANSITION_WAKELOCK_MS=25000,SCAN_WAKELOCK_MS=90000;\n"
            "    private static final int MAX_ERROR_RESTORES=8;\n",
        )
        replace_once(
            proxy_service,
            '            @Override public void onAvailable(Network n){AppLog.line("NETWORK","Default network available: "+n);}\n',
            '            @Override public void onAvailable(Network n){errorRestores=0;AppLog.line("NETWORK","Default network available: "+n);}\n',
        )
        replace_once(
            proxy_service,
            "                    if(SystemClock.elapsedRealtime()-unavailableSince<3500)continue;\n"
            "                    boolean needsActivation=activationNeedsWifiOrUsb();\n",
            "                    if(SystemClock.elapsedRealtime()-unavailableSince<10000)continue;\n"
            "                    if(!PacketBridge.hasActiveWorker()&&PacketBridge.reattachOnly()){unavailableSince=-1;continue;}\n"
            "                    boolean needsActivation=activationNeedsWifiOrUsb();\n",
        )
        replace_once(
            proxy_service,
            "    private volatile int latestStartId;\n    private PowerManager.WakeLock wakeLock;\n",
            "    private volatile int latestStartId,errorRestores;\n    private PowerManager.WakeLock wakeLock;\n"
            "    private void holdWakeLockBriefly(long millis){try{if(wakeLock!=null)wakeLock.acquire(millis);}catch(RuntimeException ignored){}}\n"
            "    private void releaseWakeLock(){try{if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();}catch(RuntimeException ignored){}}\n",
        )
        replace_once(
            proxy_service,
            "            runRequested=true;stopRequested=false;state=\"Запускается\";failure=\"\";\n",
            "            runRequested=true;stopRequested=false;errorRestores=0;state=\"Запускается\";failure=\"\";\n",
        )
        replace_once(
            proxy_service,
            "            if(!wakeLock.isHeld())wakeLock.acquire();\n",
            "            releaseWakeLock();\n",
        )
        replace_once(
            proxy_service,
            "                    packetOwned=true;if(!wakeLock.isHeld())wakeLock.acquire();\n",
            "                    packetOwned=true;holdWakeLockBriefly(SCAN_WAKELOCK_MS);\n",
        )
        replace_once(
            proxy_service,
            "        boolean replacing=false;\n        try{\n",
            "        boolean replacing=false;\n        holdWakeLockBriefly(TRANSITION_WAKELOCK_MS);\n        try{\n",
        )
        replace_once(
            proxy_service,
            "            if(!wakeLock.isHeld())wakeLock.acquire();notifyState(activeId+\" · 127.0.0.1:\"+port);\n",
            "            releaseWakeLock();notifyState(activeId+\" · 127.0.0.1:\"+port);\n",
        )
        replace_once(
            proxy_service,
            "            String previous=\"\";\n"
            "            long unavailableSince=-1,interval=MONITOR_INTERVAL_MS;\n"
            "            Boolean waitingForActivation=null;\n"
            "            while(watchesPacket(token,owned)){\n"
            "                try{\n"
            "                    Thread.sleep(interval);if(!watchesPacket(token,owned))return;\n"
            "                    boolean prolonged=unavailableSince>=0&&SystemClock.elapsedRealtime()-unavailableSince>=6000;\n"
            "                    JSONObject remote=PacketBridge.refresh(prolonged,()->watchesPacket(token,owned));if(!watchesPacket(token,owned))return;\n"
            "                    unavailableSince=-1;interval=MONITOR_INTERVAL_MS;waitingForActivation=null;\n"
            "                    // A new empty helper has no old native child. Verify the\n"
            "                    // previous resource journal before restoring the user's\n"
            "                    // still-active request; a new Binder alone proves nothing.\n"
            "                    if(\"STOPPED\".equals(remote.optString(\"state\"))&&!remote.optBoolean(\"native_alive\")\n"
            "                        &&(remote.optString(\"instance\").isEmpty()||owned.equals(remote.optString(\"instance\")))){\n"
            "                        WORKER.execute(()->{if(watchesPacket(token,owned))restorePacket(token,owned,startId);});return;\n"
            "                    }\n"
            "                    if(!owned.equals(remote.optString(\"instance\"))||!\"RUNNING\".equals(remote.optString(\"state\"))||!remote.optBoolean(\"native_alive\")){\n"
            "                        WORKER.execute(()->{if(watchesPacket(token,owned))fail(remote.optString(\"error\",\"Пакетный движок завершился\"),null,startId);});return;\n"
            "                    }\n"
            "                    if(!running||!failure.isEmpty())WORKER.execute(()->{\n"
            "                        if(watchesPacket(token,owned)){running=true;state=\"Работает\";failure=\"\";notifyState(activeId+\" · 127.0.0.1:\"+activePort);}\n"
            "                    });\n"
            "                    previous=\"\";\n"
            "                }catch(InterruptedException e){Thread.currentThread().interrupt();return;}\n"
            "                catch(Exception e){\n"
            "                    if(!watchesPacket(token,owned))return;\n",
            "            String previous=\"\";\n"
            "            long unavailableSince=-1,interval=MONITOR_INTERVAL_MS;\n"
            "            int healthyPolls=0;\n"
            "            Boolean waitingForActivation=null;\n"
            "            while(watchesPacket(token,owned)){\n"
            "                try{\n"
            "                    Thread.sleep(interval);if(!watchesPacket(token,owned))return;\n"
            "                    boolean prolonged=unavailableSince>=0&&SystemClock.elapsedRealtime()-unavailableSince>=6000;\n"
            "                    JSONObject remote=PacketBridge.refresh(prolonged,()->watchesPacket(token,owned));if(!watchesPacket(token,owned))return;\n"
            "                    unavailableSince=-1;healthyPolls=Math.min(5,healthyPolls+1);\n"
            "                    interval=healthyPolls>=5?STEADY_MONITOR_INTERVAL_MS:MONITOR_INTERVAL_MS;\n"
            "                    waitingForActivation=null;\n"
            "                    if(healthyPolls>=5)errorRestores=0;\n"
            "                    String remoteState=remote.optString(\"state\");\n"
            "                    String remoteInstance=remote.optString(\"instance\");\n"
            "                    boolean remoteAlive=remote.optBoolean(\"native_alive\");\n"
            "                    // A new empty helper has no old native child. Verify the\n"
            "                    // previous resource journal before restoring the user's\n"
            "                    // still-active request; a new Binder alone proves nothing.\n"
            "                    if(!remoteAlive&&(remoteInstance.isEmpty()||owned.equals(remoteInstance))\n"
            "                        &&(\"STOPPED\".equals(remoteState)||(\"ERROR\".equals(remoteState)&&errorRestores<MAX_ERROR_RESTORES))){\n"
            "                        if(\"ERROR\".equals(remoteState)){\n"
            "                            errorRestores++;\n"
            "                            AppLog.line(\"PACKET_RESTORE\",\"Unexpected native exit during background run (attempt \"+errorRestores+\"/\"+MAX_ERROR_RESTORES+\"); restoring: \"+remote.optString(\"error\"));\n"
            "                        }\n"
            "                        WORKER.execute(()->{if(watchesPacket(token,owned))restorePacket(token,owned,startId);});return;\n"
            "                    }\n"
            "                    if(!owned.equals(remoteInstance)||!\"RUNNING\".equals(remoteState)||!remoteAlive){\n"
            "                        WORKER.execute(()->{if(watchesPacket(token,owned))fail(remote.optString(\"error\",\"Пакетный движок завершился\"),null,startId);});return;\n"
            "                    }\n"
            "                    if(!running||!failure.isEmpty())WORKER.execute(()->{\n"
            "                        if(watchesPacket(token,owned)){running=true;state=\"Работает\";failure=\"\";releaseWakeLock();notifyState(activeId+\" · 127.0.0.1:\"+activePort);}\n"
            "                    });\n"
            "                    previous=\"\";\n"
            "                }catch(InterruptedException e){Thread.currentThread().interrupt();return;}\n"
            "                catch(Exception e){\n"
            "                    if(!watchesPacket(token,owned))return;\n"
            "                    healthyPolls=0;\n",
        )
        replace_once(
            proxy_service,
            "                    Future<Boolean> attempt=WORKER.submit(()->{\n"
            "                        if(!restoreWanted(token))return true;\n"
            "                        boolean needsActivation=activationNeedsWifiOrUsb();\n"
            "                        if(!PacketBridge.permitted()||needsActivation){\n",
            "                    Future<Boolean> attempt=WORKER.submit(()->{\n"
            "                        if(!restoreWanted(token))return true;\n"
            "                        holdWakeLockBriefly(TRANSITION_WAKELOCK_MS);\n"
            "                        boolean needsActivation=activationNeedsWifiOrUsb();\n"
            "                        if(!PacketBridge.permitted()||needsActivation){\n"
            "                            releaseWakeLock();\n",
        )
        replace_once(
            proxy_service,
            "        if(currentOwner==owner)running=false;\n"
            "        if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();\n",
            "        if(currentOwner==owner)running=false;\n"
            "        releaseWakeLock();\n",
        )
        replace_once(
            proxy_service,
            "            AppLog.line(\"PACKET_STOP_WAIT\",e.getMessage());notifyState(\"Остановка запрошена; ожидается подтверждение очистки\");\n"
            "            if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();\n",
            "            SplateIgareckBridge.reportDiagnostic(\"PACKET_STOP_WAIT\",e.getMessage());\n"
            "            notifyState(\"Остановка запрошена; ожидается подтверждение очистки\");\n"
            "            releaseWakeLock();\n",
        )
        replace_once(
            proxy_service,
            "            }finally{\n"
            "                if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();\n"
            "            }\n",
            "            }finally{\n"
            "                releaseWakeLock();\n"
            "            }\n",
        )
        replace_once(
            proxy_service,
            "            if(restoring&&restoreWanted(token)&&(!PacketBridge.permitted()||needsActivation)){\n"
            "                running=false;state=\"Восстановление ожидает активации\";\n"
            "                failure=needsActivation?HANDOFF_ACTIVATION_HINT:\"Связь снова потеряна. Запрос работы сохранён; Стоп отменит его.\";\n"
            "                AppLog.line(\"PACKET_RESTORE_WAIT\",\"Broker lost during restore start; resource ownership retained: \"+e.getClass().getSimpleName());\n"
            "            }\n",
            "            if(restoring&&restoreWanted(token)&&(!PacketBridge.permitted()||needsActivation)){\n"
            "                running=false;state=\"Восстановление ожидает активации\";\n"
            "                failure=needsActivation?HANDOFF_ACTIVATION_HINT:\"Связь снова потеряна. Запрос работы сохранён; Стоп отменит его.\";\n"
            "                reportSplateStart(token,failure);\n"
            "                AppLog.line(\"PACKET_RESTORE_WAIT\",\"Broker lost during restore start; resource ownership retained: \"+e.getClass().getSimpleName());\n"
            "            }\n",
        )
        replace_once(
            proxy_service,
            "                            failure=needsActivation?HANDOFF_ACTIVATION_HINT:\"Запрос работы сохранён. Стоп отменит восстановление.\";\n"
            "                            state=\"Восстановление ожидает активации\";\n"
            "                            if(needsActivation&&!HANDOFF_NOTIFICATION.equals(lastNoticeText))notifyState(HANDOFF_NOTIFICATION);\n"
            "                            return false;\n"
            "                        }\n"
            "                        try{stopChild();}\n"
            "                        catch(RuntimeException error){\n"
            "                            if(restoreWanted(token)){state=\"Восстановление ожидает очистки\";failure=\"Прежние ресурсы ещё не освобождены. Повторная проверка выполняется автоматически.\";}\n"
            "                            throw error;\n"
            "                        }\n"
            "                        if(!restoreWanted(token))return true;\n"
            "                        if(!PacketBridge.permitted()||activationNeedsWifiOrUsb()){\n"
            "                            state=\"Восстановление ожидает активации\";failure=\"Очистка подтверждена. Ожидается активация для нового запуска; Стоп отменит его.\";return false;\n"
            "                        }\n",
            "                            failure=needsActivation?HANDOFF_ACTIVATION_HINT:\"Запрос работы сохранён. Стоп отменит восстановление.\";\n"
            "                            state=\"Восстановление ожидает активации\";\n"
            "                            reportSplateStart(token,failure);\n"
            "                            if(needsActivation&&!HANDOFF_NOTIFICATION.equals(lastNoticeText))notifyState(HANDOFF_NOTIFICATION);\n"
            "                            return false;\n"
            "                        }\n"
            "                        try{stopChild();}\n"
            "                        catch(RuntimeException error){\n"
            "                            if(restoreWanted(token)){state=\"Восстановление ожидает очистки\";failure=\"Прежние ресурсы ещё не освобождены. Повторная проверка выполняется автоматически.\";}\n"
            "                            throw error;\n"
            "                        }\n"
            "                        if(!restoreWanted(token))return true;\n"
            "                        if(!PacketBridge.permitted()||activationNeedsWifiOrUsb()){\n"
            "                            state=\"Восстановление ожидает активации\";failure=\"Очистка подтверждена. Ожидается активация для нового запуска; Стоп отменит его.\";reportSplateStart(token,failure);return false;\n"
            "                        }\n",
        )
        replace_once(original / "EmbeddedAdb.java", " static boolean busy(){return busy;}",
                     " static boolean busy(){return busy;}\n"
                     " static boolean activationFailed(){return !lastError.isEmpty();}\n"
                     " static boolean waitingForUsb(){Pending p=pending;return p!=null&&p.external&&!p.cancelled&&p.descriptor==null;}")
        replace_once(original / "EmbeddedAdb.java", "Код можно ввести в уведомлении Igareck.",
                     "Код можно ввести в уведомлении SplateVPN.")
        replace_once(
            original / "AdbDiscovery.java",
            " private int foundCount,lostCount,rejectedCount,failedCount,timedOut;",
            " private int foundCount,connectFoundCount,lostCount,rejectedCount,failedCount,timedOut,startFailedCount,resolveFallbackCount;\n"
            " private final Map<String,String> startErrors=new LinkedHashMap<>();\n"
            " private volatile boolean unscopedConnectStartFailed,localNetworkDenied;",
        )
        replace_once(original / "AdbDiscovery.java", '.put("found",foundCount)',
                     '.put("found",foundCount).put("connect_found",connectFoundCount)'
                     '.put("start_failed",startFailedCount).put("start_errors",new JSONObject(startErrors))'
                     '.put("resolve_fallback",resolveFallbackCount)')
        replace_once(original / "AdbDiscovery.java", " String snapshot(){return diagnostic;}",
                     " String snapshot(){return diagnostic;}\n"
                     " boolean unscopedConnectStartFailed(){return unscopedConnectStartFailed;}\n"
                     " boolean localNetworkDenied(){return localNetworkDenied;}")
        replace_once(original / "AdbDiscovery.java", " AdbDiscovery(Context context){manager=",
                     " private final Context appContext;\n AdbDiscovery(Context context){appContext=context.getApplicationContext();manager=")
        replace_once(original / "AdbDiscovery.java", " private static boolean own(NsdServiceInfo info)",
                     " static boolean own(NsdServiceInfo info)")
        replace_once(original / "AdbDiscovery.java", "  pairingPort=state.port(true);connectPort=state.port(false);",
                     "  pairingPort=state.port(true);connectPort=state.port(false);\n"
                     "  if(connectPort!=0)localNetworkDenied=false;")
        replace_once(original / "EmbeddedAdb.java", " static int connectPort(){return discovery==null?0:discovery.connectPort;}",
                     " static int connectPort(){return discovery==null?0:discovery.connectPort;}\n"
                     " static boolean localDiscoveryPermissionDenied(){return discovery!=null&&discovery.localNetworkDenied();}")
        replace_once(
            original / "AdbDiscovery.java",
            " private static final class Job {\n"
            "  final NsdServiceInfo info;final AdbDiscoveryState.Ticket ticket;NsdManager.ResolveListener listener;Runnable timeout;\n"
            "  Job(NsdServiceInfo info,AdbDiscoveryState.Ticket ticket){this.info=info;this.ticket=ticket;}\n"
            " }",
            " private static final class Job {\n"
            "  final NsdServiceInfo info;final AdbDiscoveryState.Ticket ticket;NsdManager.ResolveListener listener;Object infoCallback;Runnable timeout;\n"
            "  Job(NsdServiceInfo info,AdbDiscoveryState.Ticket ticket){this.info=info;this.ticket=ticket;}\n"
            " }\n"
            " private Runnable pendingRefresh;",
        )
        replace_once(
            original / "AdbDiscovery.java",
            " void start(){start(false);}\n"
            " void refresh(){stop();start(true);}\n"
            " void start(boolean fallback){main.post(()->{\n"
            "  if(running)return;running=true;unscoped=fallback;final long own=++session;publish();\n"
            "  for(boolean isPairing:new boolean[]{true,false}){\n"
            "   final boolean pairing=isPairing;String type=pairing?\"_adb-tls-pairing._tcp.\":\"_adb-tls-connect._tcp.\";\n"
            "   NsdManager.DiscoveryListener listener=new NsdManager.DiscoveryListener(){\n"
            "    public void onDiscoveryStarted(String s){AppLog.line(\"ADB_DISCOVERY\",\"Started role=\"+(pairing?\"pairing\":\"connect\"));}\n"
            "    public void onDiscoveryStopped(String s){}\n"
            "    public void onStartDiscoveryFailed(String s,int code){AppLog.line(\"ADB_DISCOVERY\",\"Start failed role=\"+(pairing?\"pairing\":\"connect\")+\" code=\"+code);}\n"
            "    public void onStopDiscoveryFailed(String s,int code){}\n"
            "    public void onServiceFound(NsdServiceInfo info){main.post(()->{\n"
            "     if(!running||session!=own||pending.size()>=32)return;\n"
            "     AdbDiscoveryState.Ticket ticket=state.found(pairing,info.getServiceName(),network(info));if(ticket==null)return;\n"
            "     foundCount++;pending.addLast(new Job(info,ticket));publish();resolveNext();\n"
            "    });}\n"
            "    public void onServiceLost(NsdServiceInfo info){main.post(()->{\n"
            "     if(!running||session!=own)return;\n"
            "     state.lost(pairing,info.getServiceName(),network(info));lostCount++;publish();\n"
            "     AppLog.line(\"ADB_DISCOVERY\",\"Lost role=\"+(pairing?\"pairing\":\"connect\")+\"; connect_port=\"+connectPort);\n"
            "    });}\n"
            "   };\n"
            "   listeners.add(listener);try{\n"
            "    if(Build.VERSION.SDK_INT>=33&&!fallback){\n"
            "     NetworkRequest physical=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();\n"
            "     manager.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,physical,executor,listener);\n"
            "    }else manager.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,listener);\n"
            "   }catch(Exception e){AppLog.line(\"ADB_DISCOVERY\",\"Automatic discovery unavailable; manual ports remain available\");}\n"
            "  }\n"
            " });}\n"
            " private void finish(Job job){if(resolving!=job)return;main.removeCallbacks(job.timeout);resolving=null;publish();resolveNext();}\n"
            " private void resolveNext(){\n"
            "  if(!running||resolving!=null)return;\n"
            "  while(!pending.isEmpty()&&!state.current(pending.peekFirst().ticket))pending.removeFirst();\n"
            "  if(pending.isEmpty())return;\n"
            "  final long own=session;final Job job=pending.removeFirst();resolving=job;\n"
            "  job.listener=new NsdManager.ResolveListener(){\n"
            "   public void onResolveFailed(NsdServiceInfo info,int code){main.post(()->{\n"
            "    if(session!=own||resolving!=job)return;failedCount++;AppLog.line(\"ADB_DISCOVERY\",\"Resolve failed role=\"+(job.ticket.pairing?\"pairing\":\"connect\")+\" code=\"+code);finish(job);\n"
            "   });}\n"
            "   public void onServiceResolved(NsdServiceInfo info){main.post(()->{\n"
            "    if(session!=own||resolving!=job)return;\n"
            "    if(running&&state.current(job.ticket)){\n"
            "     if(state.resolved(job.ticket,info.getPort(),own(info)))AppLog.line(\"ADB_DISCOVERY\",\"Resolved role=\"+(job.ticket.pairing?\"pairing\":\"connect\")+\" port=\"+info.getPort());\n"
            "     else rejectedCount++;\n"
            "    }finish(job);\n"
            "   });}\n"
            "  };\n"
            "  job.timeout=()->{if(session!=own||resolving!=job)return;timedOut++;cancelResolution(job);AppLog.line(\"ADB_DISCOVERY\",\"Resolve timeout; advancing discovery queue\");finish(job);};\n"
            "  main.postDelayed(job.timeout,5000);\n"
            "  try{manager.resolveService(job.info,job.listener);}catch(Exception e){failedCount++;finish(job);}\n"
            " }\n"
            " private void cancelResolution(Job job){if(Build.VERSION.SDK_INT>=34)try{manager.stopServiceResolution(job.listener);}catch(Exception ignored){}}\n"
            " void stop(){main.post(()->{\n"
            "  running=false;session++;Job job=resolving;resolving=null;if(job!=null){main.removeCallbacks(job.timeout);cancelResolution(job);}\n"
            "  pending.clear();state.clear();for(NsdManager.DiscoveryListener l:listeners)try{manager.stopServiceDiscovery(l);}catch(Exception ignored){}listeners.clear();publish();\n"
            " });}\n"
            "}",
            " void start(){start(false);}\n"
            " void refresh(){main.post(()->{\n"
            "  stopLocked();\n"
            "  pendingRefresh=()->{pendingRefresh=null;startLocked(true);};\n"
            "  main.postDelayed(pendingRefresh,250);\n"
            " });}\n"
            " void start(boolean fallback){main.post(()->startLocked(fallback));}\n"
            " private void startFailed(boolean pairing,String scope,String reason){\n"
            "  startFailedCount++;\n"
            "  String role=pairing?\"pairing\":\"connect\";\n"
            "  startErrors.put(scope+\"_\"+role,reason);\n"
            "  if(!pairing&&scope.equals(\"all\"))unscopedConnectStartFailed=true;\n"
            "  publish();\n"
            "  AppLog.line(\"ADB_DISCOVERY\",\"Start failed scope=\"+scope+\" role=\"+role+\" reason=\"+reason);\n"
            " }\n"
            " private void startLocked(boolean fallback){\n"
            "  if(pendingRefresh!=null){main.removeCallbacks(pendingRefresh);pendingRefresh=null;}\n"
            "  if(running)return;running=true;unscoped=fallback;final long own=++session;\n"
            "  final boolean wifiScoped=Build.VERSION.SDK_INT>=33&&!fallback;\n"
            "  final String scope=wifiScoped?\"wifi\":\"all\";\n"
            "  startErrors.remove(scope+\"_pairing\");startErrors.remove(scope+\"_connect\");\n"
            "  startErrors.remove(\"approved_connect\");\n"
            "  unscopedConnectStartFailed=false;publish();\n"
            "  startRole(own,true,wifiScoped,false);\n"
            "  startRole(own,false,wifiScoped,false);\n"
            " }\n"
            " private void startRole(long own,boolean pairing,boolean wifiScoped,boolean approvedOnly){\n"
            "   final String scope=approvedOnly?\"approved\":wifiScoped?\"wifi\":\"all\";\n"
            "   String type=pairing?\"_adb-tls-pairing._tcp.\":\"_adb-tls-connect._tcp.\";\n"
            "   NsdManager.DiscoveryListener listener=new NsdManager.DiscoveryListener(){\n"
            "    public void onDiscoveryStarted(String s){AppLog.line(\"ADB_DISCOVERY\",\"Started role=\"+(pairing?\"pairing\":\"connect\"));}\n"
            "    public void onDiscoveryStopped(String s){}\n"
            "    public void onStartDiscoveryFailed(String s,int code){main.post(()->{\n"
            "     if(!running||session!=own)return;\n"
            "     boolean denied=!pairing&&code==AdbPlatformDiscovery.PERMISSION_DENIED;\n"
            "     if(denied)localNetworkDenied=true;\n"
            "     startFailed(pairing,scope,\"callback:\"+code);\n"
            "     if(denied&&!approvedOnly&&AdbPlatformDiscovery.isAvailable())startRole(own,false,false,true);\n"
            "    });}\n"
            "    public void onStopDiscoveryFailed(String s,int code){}\n"
            "    public void onServiceFound(NsdServiceInfo info){main.post(()->{\n"
            "     if(!running||session!=own||pending.size()>=32)return;\n"
            "     AdbDiscoveryState.Ticket ticket=state.found(pairing,info.getServiceName(),network(info));if(ticket==null)return;\n"
            "     foundCount++;\n"
            "     if(!pairing){\n"
            "      connectFoundCount++;\n"
            "      unscopedConnectStartFailed=false;\n"
            "     }\n"
            "     pending.addLast(new Job(info,ticket));publish();resolveNext();\n"
            "    });}\n"
            "    public void onServiceLost(NsdServiceInfo info){main.post(()->{\n"
            "     if(!running||session!=own)return;\n"
            "     state.lost(pairing,info.getServiceName(),network(info));lostCount++;publish();\n"
            "     AppLog.line(\"ADB_DISCOVERY\",\"Lost role=\"+(pairing?\"pairing\":\"connect\")+\"; connect_port=\"+connectPort);\n"
            "    });}\n"
            "   };\n"
            "   listeners.add(listener);try{\n"
            "    if(approvedOnly){\n"
            "     AdbPlatformDiscovery.discoverApproved(manager,executor,listener);\n"
            "    }else if(wifiScoped){\n"
            "     NetworkRequest wifi=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();\n"
            "     manager.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,wifi,executor,listener);\n"
            "    }else manager.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,listener);\n"
            "   }catch(RuntimeException|ReflectiveOperationException e){\n"
            "    listeners.remove(listener);\n"
            "    boolean denied=!pairing&&(e instanceof SecurityException||e.getCause() instanceof SecurityException);\n"
            "    if(denied)localNetworkDenied=true;\n"
            "    startFailed(pairing,scope,\"exception:\"+e.getClass().getSimpleName());\n"
            "    if(denied&&!approvedOnly&&AdbPlatformDiscovery.isAvailable())startRole(own,false,false,true);\n"
            "   }\n"
            " }\n"
            " private void finish(Job job){if(resolving!=job)return;main.removeCallbacks(job.timeout);resolving=null;publish();resolveNext();}\n"
            " private void resolveNext(){\n"
            "  if(!running||resolving!=null)return;\n"
            "  while(!pending.isEmpty()&&!state.current(pending.peekFirst().ticket))pending.removeFirst();\n"
            "  if(pending.isEmpty())return;\n"
            "  final long own=session;final Job job=pending.removeFirst();resolving=job;\n"
            "  if(Build.VERSION.SDK_INT>=34){\n"
            "   job.timeout=()->{if(session==own&&resolving==job){timedOut++;retryResolve(own,job);}};\n"
            "   main.postDelayed(job.timeout,2000);\n"
            "   try{\n"
            "    job.infoCallback=Api34.register(manager,job.info,executor,new Api34.Sink(){\n"
            "     @Override public void onUpdated(NsdServiceInfo info){main.post(()->{\n"
            "      if(session!=own||resolving!=job||job.infoCallback==null)return;\n"
            "      if(info.getPort()<1024||info.getHostAddresses().isEmpty())return;\n"
            "      cancelResolution(job);\n"
            "      if(running&&state.current(job.ticket)){\n"
            "       if(state.resolved(job.ticket,info.getPort(),AdbPlatformDiscovery.isOwnService(appContext,info)))AppLog.line(\"ADB_DISCOVERY\",\"Resolved role=\"+(job.ticket.pairing?\"pairing\":\"connect\")+\" port=\"+info.getPort());\n"
            "       else rejectedCount++;\n"
            "      }finish(job);\n"
            "     });}\n"
            "     @Override public void onFailed(int code){main.post(()->{\n"
            "      if(session!=own||resolving!=job||job.infoCallback==null)return;\n"
            "      failedCount++;AppLog.line(\"ADB_DISCOVERY\",\"Service info callback registration failed code=\"+code);retryResolve(own,job);\n"
            "     });}\n"
            "     @Override public void onLost(){main.post(()->{\n"
            "      if(session!=own||resolving!=job||job.infoCallback==null)return;cancelResolution(job);finish(job);\n"
            "     });}\n"
            "    });\n"
            "    return;\n"
            "   }catch(RuntimeException e){failedCount++;retryResolve(own,job);return;}\n"
            "  }\n"
            "  resolveOnce(own,job,5000);\n"
            " }\n"
            " private void retryResolve(long own,Job job){\n"
            "  main.removeCallbacks(job.timeout);cancelResolution(job);\n"
            "  if(!state.current(job.ticket)){finish(job);return;}\n"
            "  resolveFallbackCount++;publish();\n"
            "  AppLog.line(\"ADB_DISCOVERY\",\"Trying one-shot resolve role=\"+(job.ticket.pairing?\"pairing\":\"connect\"));\n"
            "  resolveOnce(own,job,3000);\n"
            " }\n"
            " private void resolveOnce(long own,Job job,long timeoutMillis){\n"
            "  job.timeout=()->{if(session!=own||resolving!=job)return;timedOut++;cancelResolution(job);AppLog.line(\"ADB_DISCOVERY\",\"Resolve timeout; advancing discovery queue\");finish(job);};\n"
            "  main.postDelayed(job.timeout,timeoutMillis);\n"
            "  job.listener=new NsdManager.ResolveListener(){\n"
            "   public void onResolveFailed(NsdServiceInfo info,int code){main.post(()->{\n"
            "    if(session!=own||resolving!=job)return;failedCount++;AppLog.line(\"ADB_DISCOVERY\",\"Resolve failed role=\"+(job.ticket.pairing?\"pairing\":\"connect\")+\" code=\"+code);finish(job);\n"
            "   });}\n"
            "   public void onServiceResolved(NsdServiceInfo info){main.post(()->{\n"
            "    if(session!=own||resolving!=job)return;\n"
            "    if(running&&state.current(job.ticket)){\n"
            "     if(state.resolved(job.ticket,info.getPort(),AdbPlatformDiscovery.isOwnService(appContext,info)))AppLog.line(\"ADB_DISCOVERY\",\"Resolved role=\"+(job.ticket.pairing?\"pairing\":\"connect\")+\" port=\"+info.getPort());\n"
            "     else rejectedCount++;\n"
            "    }finish(job);\n"
            "   });}\n"
            "  };\n"
            "  try{manager.resolveService(job.info,job.listener);}catch(Exception e){failedCount++;finish(job);}\n"
            " }\n"
            " private void cancelResolution(Job job){\n"
            "  if(Build.VERSION.SDK_INT>=34){\n"
            "   if(job.infoCallback!=null){Api34.unregister(manager,job.infoCallback);job.infoCallback=null;}\n"
            "   if(job.listener!=null)try{manager.stopServiceResolution(job.listener);}catch(Exception ignored){}\n"
            "  }\n"
            " }\n"
            " private void stopLocked(){\n"
            "  if(pendingRefresh!=null){main.removeCallbacks(pendingRefresh);pendingRefresh=null;}\n"
            "  running=false;unscopedConnectStartFailed=false;session++;Job job=resolving;resolving=null;if(job!=null){main.removeCallbacks(job.timeout);cancelResolution(job);}\n"
            "  pending.clear();state.clear();for(NsdManager.DiscoveryListener l:listeners)try{manager.stopServiceDiscovery(l);}catch(Exception ignored){}listeners.clear();publish();\n"
            " }\n"
            " void stop(){main.post(this::stopLocked);}\n"
            " private static final class Api34 {\n"
            "  interface Sink {void onUpdated(NsdServiceInfo info);void onFailed(int code);void onLost();}\n"
            "  static Object register(NsdManager manager,NsdServiceInfo info,java.util.concurrent.Executor executor,Sink sink){\n"
            "   NsdManager.ServiceInfoCallback cb=new NsdManager.ServiceInfoCallback(){\n"
            "    @Override public void onServiceInfoCallbackRegistrationFailed(int code){sink.onFailed(code);}\n"
            "    @Override public void onServiceUpdated(NsdServiceInfo serviceInfo){sink.onUpdated(serviceInfo);}\n"
            "    @Override public void onServiceLost(){sink.onLost();}\n"
            "    @Override public void onServiceInfoCallbackUnregistered(){}\n"
            "   };\n"
            "   manager.registerServiceInfoCallback(info,executor,cb);\n"
            "   return cb;\n"
            "  }\n"
            "  static void unregister(NsdManager manager,Object callback){\n"
            "   try{manager.unregisterServiceInfoCallback((NsdManager.ServiceInfoCallback)callback);}catch(Exception ignored){}\n"
            "  }\n"
            " }\n"
            "}",
        )
        replace_once(
            original / "AdbIdentity.java",
            " static boolean exists(Context context){File base=new File(context.getFilesDir(),\"adb_identity.enc\");return base.isFile()||new File(base.getPath()+\".bak\").isFile();}",
            " static boolean exists(Context context){File base=new File(context.getFilesDir(),\"adb_identity.enc\");return base.isFile()||new File(base.getPath()+\".bak\").isFile();}\n"
            " static synchronized void clear(Context context){\n"
            "  if(context==null)return;\n"
            "  File base=new File(context.getFilesDir(),\"adb_identity.enc\");\n"
            "  File bak=new File(base.getPath()+\".bak\");\n"
            "  base.delete();bak.delete();\n"
            "  try{KeyStore store=KeyStore.getInstance(\"AndroidKeyStore\");store.load(null);if(store.containsAlias(ALIAS))store.deleteEntry(ALIAS);}catch(Exception ignored){}\n"
            " }",
        )
        replace_once(
            original / "AdbClient.java",
            "package com.igareck.antidpi;\n"
            "import android.content.Context;\n"
            "import android.os.Build;\n"
            "import java.security.PrivateKey;\n"
            "import java.security.cert.Certificate;\n"
            "import java.util.concurrent.TimeUnit;\n"
            "import io.github.muntashirakon.adb.AbsAdbConnectionManager;\n\n"
            "/** ADB is used only on this device and only for the fixed service bootstrap. */\n"
            "final class AdbClient extends AbsAdbConnectionManager {\n"
            " private final AdbIdentity identity;\n"
            " AdbClient(Context context,boolean createIdentity)throws Exception{this(AdbIdentity.load(context,createIdentity));}\n"
            " AdbClient(AdbIdentity supplied){identity=supplied;setApi(Build.VERSION.SDK_INT);setHostAddress(\"127.0.0.1\");setTimeout(12,TimeUnit.SECONDS);setThrowOnUnauthorised(true);}\n"
            " @Override protected PrivateKey getPrivateKey(){return identity.privateKey;}\n"
            " @Override protected Certificate getCertificate(){return identity.certificate;}\n"
            " @Override protected String getDeviceName(){return \"Igareck_AntiDPI\";}\n"
            " boolean connectLocal(int port)throws Exception{\n"
            "  boolean connected=connect(\"127.0.0.1\",port);\n"
            "  if(connected&&!getAdbConnection().isTlsConnection()){disconnect();throw new java.io.IOException(\"Нужно TLS-подключение беспроводной отладки Android 11+\");}\n"
            "  return connected;\n"
            " }\n"
            "}",
            "package com.igareck.antidpi;\n"
            "import android.content.Context;\n"
            "import android.net.ConnectivityManager;\n"
            "import android.net.LinkAddress;\n"
            "import android.net.LinkProperties;\n"
            "import android.net.Network;\n"
            "import android.net.NetworkCapabilities;\n"
            "import android.os.Build;\n"
            "import java.net.ConnectException;\n"
            "import java.net.Inet4Address;\n"
            "import java.net.InetAddress;\n"
            "import java.security.PrivateKey;\n"
            "import java.security.cert.Certificate;\n"
            "import java.util.ArrayList;\n"
            "import java.util.List;\n"
            "import java.util.concurrent.TimeUnit;\n"
            "import io.github.muntashirakon.adb.AbsAdbConnectionManager;\n\n"
            "/** ADB is used only on this device and only for the fixed service bootstrap. */\n"
            "final class AdbClient extends AbsAdbConnectionManager {\n"
            " private final AdbIdentity identity;\n"
            " private final Context appContext;\n"
            " AdbClient(Context context,boolean createIdentity)throws Exception{this(AdbIdentity.load(context,createIdentity),context);}\n"
            " AdbClient(AdbIdentity supplied){this(supplied,null);}\n"
            " private AdbClient(AdbIdentity supplied,Context context){identity=supplied;appContext=context==null?null:context.getApplicationContext();setApi(Build.VERSION.SDK_INT);setHostAddress(\"127.0.0.1\");setTimeout(12,TimeUnit.SECONDS);setThrowOnUnauthorised(true);}\n"
            " @Override protected PrivateKey getPrivateKey(){return identity.privateKey;}\n"
            " @Override protected Certificate getCertificate(){return identity.certificate;}\n"
            " @Override protected String getDeviceName(){return \"Igareck_AntiDPI\";}\n"
            " private static List<String> localHosts(Context context){\n"
            "  ArrayList<String> hosts=new ArrayList<>();\n"
            "  hosts.add(\"127.0.0.1\");\n"
            "  hosts.add(\"::1\");\n"
            "  for(InetAddress addr:AdbPlatformDiscovery.wifiAddresses(context)){\n"
            "   String ip=addr.getHostAddress();\n"
            "   if(ip!=null&&!hosts.contains(ip))hosts.add(ip);\n"
            "  }\n"
            "  return hosts;\n"
            " }\n"
            " private static boolean isConnectionRefused(Throwable error){\n"
            "  for(Throwable cur=error;cur!=null;cur=cur.getCause()){\n"
            "   if(cur instanceof ConnectException)return true;\n"
            "  }\n"
            "  return false;\n"
            " }\n"
            " boolean pairLocal(int port,String code)throws Exception{\n"
            "  List<String> hosts=localHosts(appContext);\n"
            "  Exception lastRefused=null;\n"
            "  for(int i=0;i<hosts.size();i++){\n"
            "   String host=hosts.get(i);\n"
            "   try{\n"
            "    return pair(host,port,code);\n"
            "   }catch(Exception e){\n"
            "    if(isConnectionRefused(e)&&i+1<hosts.size()){lastRefused=e;continue;}\n"
            "    throw e;\n"
            "   }\n"
            "  }\n"
            "  if(lastRefused!=null)throw lastRefused;\n"
            "  return false;\n"
            " }\n"
            " boolean connectLocal(int port)throws Exception{\n"
            "  List<String> hosts=localHosts(appContext);\n"
            "  Exception lastRefused=null;\n"
            "  for(int i=0;i<hosts.size();i++){\n"
            "   String host=hosts.get(i);\n"
            "   try{\n"
            "    boolean connected=connect(host,port);\n"
            "    if(connected&&!getAdbConnection().isTlsConnection()){disconnect();throw new java.io.IOException(\"Нужно TLS-подключение беспроводной отладки Android 11+\");}\n"
            "    return connected;\n"
            "   }catch(Exception e){\n"
            "    try{disconnect();}catch(Exception ignored){}\n"
            "    if(isConnectionRefused(e)&&i+1<hosts.size()){lastRefused=e;continue;}\n"
            "    throw e;\n"
            "   }\n"
            "  }\n"
            "  if(lastRefused!=null)throw lastRefused;\n"
            "  return false;\n"
            " }\n"
            "}",
        )
        replace_once(
            original / "EmbeddedAdb.java",
            "   try(AdbClient client=new AdbClient(context,true)){active=client;if(!client.pair(\"127.0.0.1\",port,code))throw new IOException(\"Pairing rejected\");wanted(own);\n"
            "    if(!preferences.edit().putBoolean(\"paired\",true).commit())throw new IOException(\"Cannot save pairing state\");\n"
            "    stage(\"Сопряжение сохранено\",\"Можно активировать сетевой модуль. Код повторно вводить не требуется.\");\n"
            "   }finally{active=null;busy=false;code=\"\";}\n"
            "  }\n"
            " }",
            "   try(AdbClient client=new AdbClient(context,true)){active=client;if(!client.pairLocal(port,code))throw new IOException(\"Pairing rejected\");wanted(own);\n"
            "    if(!preferences.edit().putBoolean(\"paired\",true).remove(\"repair_required\").remove(\"connect_port\").remove(\"last_connect_port\").commit())throw new IOException(\"Cannot save pairing state\");\n"
            "    stage(\"Сопряжение сохранено\",\"Можно активировать сетевой модуль. Код повторно вводить не требуется.\");\n"
            "   }finally{active=null;busy=false;code=\"\";}\n"
            "  }\n"
            " }\n"
            " static void resetPairing(){\n"
            "  cancel();\n"
            "  synchronized(LAUNCH){\n"
            "   if(context!=null)AdbIdentity.clear(context);\n"
            "   if(preferences!=null)preferences.edit().putBoolean(\"paired\",false).remove(\"repair_required\").remove(\"connect_port\").remove(\"last_connect_port\").commit();\n"
            "   manualPairPort=0;lastError=\"\";failureStage=\"\";workerFailure=\"\";\n"
            "   state=\"Модуль не активирован\";\n"
            "   detail=\"Сопряжение сброшено. Выполните сопряжение по коду заново.\";\n"
            "   AppLog.line(\"ADB_ACTIVATION\",\"Pairing state and local ADB identity reset by user\");\n"
            "  }\n"
            " }\n"
            " private static boolean isAuthRejection(Throwable error){\n"
            "  for(Throwable cur=error;cur!=null;cur=cur.getCause()){\n"
            "   if(cur instanceof io.github.muntashirakon.adb.AdbPairingRequiredException)return true;\n"
            "  }\n"
            "  return false;\n"
            " }",
        )
        replace_once(original / "EmbeddedAdb.java",
            ' static boolean paired(){return preferences!=null&&preferences.getBoolean("paired",false)&&AdbIdentity.exists(context);}',
            ' static boolean pairingRequired(){return preferences!=null&&preferences.getBoolean("repair_required",false);}\n'
            ' static boolean paired(){return preferences!=null&&preferences.getBoolean("paired",false)&&!pairingRequired()&&AdbIdentity.exists(context);}')
        replace_once(
            original / "EmbeddedAdb.java",
            "    long noCandidateSince=began,nextPropertyRead=0;\n"
            "    boolean connected=false,refreshed=false,cycleChecked=false,cycled=false;\n"
            "    int attempts=0,systemPort=0;\n"
            "    java.util.HashSet<Integer> tried=new java.util.HashSet<>();\n"
            "    while(attempts<8&&SystemClock.elapsedRealtime()<candidateDeadline){\n"
            "     wanted(own,keep);\n"
            "     if(!wifiConnected())throw new ActivationRequiredException();\n"
            "     long now=SystemClock.elapsedRealtime();\n"
            "     if(now>=nextPropertyRead){systemPort=AdbPorts.systemPort();nextPropertyRead=now+1000;}\n"
            "     int port=0,manual=configuredConnectPort(),resolved=connectPort();\n"
            "     int cached=now>=preferFreshUntil||manual!=0||resolved!=0||systemPort!=0?preferences.getInt(\"last_connect_port\",0):0;\n"
            "     for(int candidate:AdbPorts.candidates(manual,resolved,systemPort,cached))if(!tried.contains(candidate)){port=candidate;break;}\n"
            "     if(port==0){\n"
            "      if(!refreshed&&now>=preferFreshUntil&&(shortWait||now-noCandidateSince>=1500)){\n"
            "       refreshed=true;noCandidateSince=now;\n"
            "       AppLog.line(\"ADB_DISCOVERY\",\"Refreshing connection discovery without a network filter\");\n"
            "       discovery.refresh();continue;\n"
            "      }\n"
            "      if(refreshed&&!cycleChecked&&now-noCandidateSince>=resetDelay\n"
            "         &&(userRequested||canTryUsbRecovery(usbAdbLoss.get(),now))){\n"
            "       cycleChecked=true;cycled=restartWireless(own,keep,userRequested);\n"
            "       if(cycled){\n"
            "        preferences.edit().putInt(\"last_connect_port\",0).apply();tried.clear();\n"
            "        noCandidateSince=SystemClock.elapsedRealtime();continue;\n"
            "       }\n"
            "      }\n"
            "      Thread.sleep(100);continue;\n"
            "     }\n"
            "     tried.add(port);attempts++;noCandidateSince=SystemClock.elapsedRealtime();\n"
            "     wanted(own,keep);client=new AdbClient(context,false);client.setTimeout(3,TimeUnit.SECONDS);active=client;\n"
            "     UsbAdbLoss connectingLoss=usbAdbLoss.get();\n"
            "     String source=port==manual?\"manual\":port==resolved?\"discovery\":port==systemPort?\"system_property\":\"last_success\";\n"
            "     AppLog.line(\"ADB_CONNECT\",\"Trying local TLS port=\"+port+\" source=\"+source);\n"
            "     try{if(!client.connectLocal(port))throw new IOException(\"ADB connect not acknowledged\");wanted(own,keep);preferences.edit().putInt(\"last_connect_port\",port).apply();usbAdbLoss.compareAndSet(connectingLoss,null);connected=true;AppLog.line(\"ADB_CONNECT\",\"Verified local TLS port=\"+port+\" source=\"+source);break;}\n"
            "     catch(Exception e){try{client.close();}catch(Exception ignored){}active=null;client=null;wanted(own);if(!keep.getAsBoolean())throw new CancellationException();AppLog.line(\"ADB_CONNECT_RETRY\",\"Local candidate failed: \"+e.getClass().getSimpleName()+\" port=\"+port+\" source=\"+source);}\n"
            "    }\n"
            "    if(!connected){\n"
            "     AppLog.line(\"ADB_ENDPOINT_TIMEOUT\",\"wireless_setting=\"+wirelessEnabled()+\"; discovered_port=\"+connectPort()+\"; system_port=\"+systemPort+\"; attempts=\"+attempts+\"; discovery_refresh=\"+refreshed+\"; wireless_cycle=\"+cycled);\n"
            "     throw new UserMessage(\"Доступный TLS-порт ADB не обнаружен. Сопряжение сохранено. Если на главном экране «Отладка по Wi-Fi» видна строка «IP-адрес и порт», введи этот порт вручную. Иначе проверь разрешение для сети, перезапусти отладку или используй USB.\");\n"
            "    }",
            "    long noCandidateSince=began,nextPropertyRead=0,manualFailedAt=0;\n"
            "    boolean connected=false,refreshed=false,cycleChecked=false,cycled=false,authRejected=false,manualTried=false;\n"
            "    int attempts=0,systemPort=0,manualPortTried=0;\n"
            "    String lastPortSource=\"none\";\n"
            "    java.util.HashSet<Integer> tried=new java.util.HashSet<>(),triedVerified=new java.util.HashSet<>();\n"
            "    while(attempts<8&&SystemClock.elapsedRealtime()<candidateDeadline){\n"
            "     wanted(own,keep);\n"
            "     if(!wifiConnected())throw new ActivationRequiredException();\n"
            "     long now=SystemClock.elapsedRealtime();\n"
            "     if(now>=nextPropertyRead){systemPort=AdbPorts.systemPort();nextPropertyRead=now+1000;}\n"
            "     int port=0,manual=configuredConnectPort(),resolved=connectPort();\n"
            "     int cached=now>=preferFreshUntil||manual!=0||resolved!=0||systemPort!=0?preferences.getInt(\"last_connect_port\",0):0;\n"
            "     for(int candidate:AdbPorts.candidates(manual,resolved,systemPort,cached)){\n"
            "      boolean verified=candidate==resolved||candidate==systemPort;\n"
            "      if(!triedVerified.contains(candidate)&&(verified||!tried.contains(candidate))){port=candidate;break;}\n"
            "     }\n"
            "     if(port==0){\n"
            "      if(!refreshed&&((manualTried&&now-manualFailedAt>=1500)||(now>=preferFreshUntil&&(shortWait||now-noCandidateSince>=1500)))){\n"
            "       refreshed=true;noCandidateSince=now;\n"
            "       AppLog.line(\"ADB_DISCOVERY\",\"Refreshing connection discovery without a network filter\");\n"
            "       discovery.refresh();continue;\n"
            "      }\n"
            "      if(authRejected||(manualTried&&refreshed&&resolved==0&&systemPort==0&&now-manualFailedAt>=6000)){\n"
            "       break;\n"
            "      }\n"
            "      if(refreshed&&!cycleChecked&&now-noCandidateSince>=resetDelay\n"
            "         &&(userRequested||canTryUsbRecovery(usbAdbLoss.get(),now))){\n"
            "       cycleChecked=true;cycled=restartWireless(own,keep,userRequested);\n"
            "       if(cycled){\n"
            "        preferences.edit().remove(\"last_connect_port\").apply();tried.clear();triedVerified.clear();\n"
            "        noCandidateSince=SystemClock.elapsedRealtime();continue;\n"
            "       }\n"
            "      }\n"
            "      if(refreshed&&now-noCandidateSince>=resetDelay&&discovery.unscopedConnectStartFailed())break;\n"
            "      Thread.sleep(100);continue;\n"
            "     }\n"
            "     boolean verified=port==resolved||port==systemPort;\n"
            "     tried.add(port);if(verified)triedVerified.add(port);attempts++;noCandidateSince=SystemClock.elapsedRealtime();\n"
            "     wanted(own,keep);client=new AdbClient(context,false);client.setTimeout(3,TimeUnit.SECONDS);active=client;\n"
            "     UsbAdbLoss connectingLoss=usbAdbLoss.get();\n"
            "     String source=port==manual?\"manual\":port==resolved?\"discovery\":port==systemPort?\"system_property\":\"last_success\";\n"
            "     lastPortSource=source;\n"
            "     AppLog.line(\"ADB_CONNECT\",\"Trying local TLS port=\"+port+\" source=\"+source);\n"
            "     try{if(!client.connectLocal(port))throw new IOException(\"ADB connect not acknowledged\");wanted(own,keep);preferences.edit().putInt(\"last_connect_port\",port).apply();usbAdbLoss.compareAndSet(connectingLoss,null);connected=true;AppLog.line(\"ADB_CONNECT\",\"Verified local TLS port=\"+port+\" source=\"+source);break;}\n"
            "     catch(Exception e){\n"
            "      try{client.close();}catch(Exception ignored){}active=null;client=null;wanted(own);if(!keep.getAsBoolean())throw new CancellationException();\n"
            "      String errMsg=e.getMessage();\n"
            "      AppLog.line(\"ADB_CONNECT_RETRY\",\"Local candidate failed: \"+e.getClass().getSimpleName()+(errMsg!=null&&!errMsg.isEmpty()?\": \"+errMsg:\"\")+\" port=\"+port+\" source=\"+source);\n"
            "      if(port==manual&&manual!=0){manualTried=true;manualPortTried=manual;manualFailedAt=SystemClock.elapsedRealtime();}\n"
            "      if(verified&&isAuthRejection(e))authRejected=true;\n"
            "     }\n"
            "    }\n"
            "    if(!connected){\n"
            "     wanted(own,keep);\n"
            "     SplateIgareckBridge.reportAdbEndpointFailure(\"wireless_setting=\"+wirelessEnabled()+\"; discovered_port=\"+connectPort()+\"; system_port=\"+systemPort+\"; attempts=\"+attempts+\"; last_port_source=\"+lastPortSource+\"; discovery_refresh=\"+refreshed+\"; wireless_cycle=\"+cycled+\"; auth_rejected=\"+authRejected+\"; manual_tried=\"+manualPortTried+\"; discovery=\"+discovery.snapshot());\n"
            "     if(authRejected){\n"
            "      preferences.edit().putBoolean(\"repair_required\",true).remove(\"connect_port\").remove(\"last_connect_port\").apply();\n"
            "      throw new UserMessage(\"Android больше не принимает сохранённое сопряжение. Откройте настройку Anti-DPI и выполните сопряжение по новому коду.\");\n"
            "     }\n"
            "     if(manualTried&&manualPortTried!=0){\n"
            "      throw new UserMessage(\"Не удалось подключиться к порту \"+manualPortTried+\". Введите текущий порт с главного экрана «Отладка по Wi-Fi» или повторите сопряжение по новому коду.\");\n"
            "     }\n"
            "     throw new UserMessage(\"Доступный TLS-порт ADB не обнаружен. Сопряжение сохранено. Если на главном экране «Отладка по Wi-Fi» видна строка «IP-адрес и порт», введи этот порт вручную. Иначе проверь разрешение для сети, перезапусти отладку или используй USB.\");\n"
            "    }",
        )
        replace_once(
            original / "AdbActivationService.java",
            " static final String SEARCH=\"adb.search\",PAIR=\"adb.pair\",ACTIVATE=\"adb.activate\",USB=\"adb.usb\",RELEASE=\"adb.release\",CANCEL=\"adb.cancel\",CODE=\"pairing_code\";",
            " static final String SEARCH=\"adb.search\",PAIR=\"adb.pair\",ACTIVATE=\"adb.activate\",USB=\"adb.usb\",RELEASE=\"adb.release\",RESET_PAIRING=\"adb.reset_pairing\",CANCEL=\"adb.cancel\",CODE=\"pairing_code\";",
        )
        replace_once(original / "AdbActivationService.java",
            '  text=UiLanguage.text(this,text);',
            '  boolean repair=EmbeddedAdb.pairingRequired()&&!pairingRequested&&!busy;\n'
            '  text=repair?UiLanguage.choose(this,"Android больше не принимает сохранённое сопряжение. Используйте новый код.",\n'
            '      "Android no longer accepts the saved pairing. Pair with a new code."):UiLanguage.text(this,text);')
        replace_once(original / "AdbActivationService.java",
            '  if(EmbeddedAdb.paired()&&!busy)b.addAction(',
            '  if(repair)b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_manage,\n'
            '      UiLanguage.choose(this,"Восстановить сопряжение","Pair again"),open).build());\n'
            '  if(EmbeddedAdb.paired()&&!busy&&!pairingRequested)b.addAction(')
        replace_once(
            original / "AdbActivationService.java",
            "  if(CANCEL.equals(action)){revision++;pairingRequested=false;EmbeddedAdb.cancel();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY;}",
            "  if(CANCEL.equals(action)){revision++;pairingRequested=false;EmbeddedAdb.cancel();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY;}\n"
            "  if(RESET_PAIRING.equals(action)){\n"
            "   final long own=++revision;pairingRequested=false;ServiceRestoration.cancelCurrent();EmbeddedAdb.cancel();\n"
            "   work.execute(()->{\n"
            "    EmbeddedAdb.resetPairing();\n"
            "    main.post(()->{if(own==revision&&stopSelfResult(latestStartId))stopForeground(STOP_FOREGROUND_REMOVE);});\n"
            "   });\n"
            "   return START_NOT_STICKY;\n"
            "  }",
        )
        replace_once(
            original / "NativePacketService.java",
            "    if(child==null&&tap==null&&work==null&&SystemClock.elapsedRealtime()-lastOperation>60000){synchronized(operation){\n"
            "     if(child==null&&tap==null&&work==null&&!state.equals(\"STARTING\")&&SystemClock.elapsedRealtime()-lastOperation>60000)System.exit(0);\n"
            "    }}",
            "    if(child==null&&tap==null&&work==null&&SystemClock.elapsedRealtime()-lastOperation>60000){boolean exitNow=false;synchronized(operation){\n"
            "     if(child==null&&tap==null&&work==null&&!state.equals(\"STARTING\")&&SystemClock.elapsedRealtime()-lastOperation>60000)exitNow=true;\n"
            "    }if(exitNow)System.exit(0);}",
        )
        replace_once(
            original / "NativePacketService.java",
            "  new Thread(()->{synchronized(operation){\n"
            "   if(!instance.equals(expected)||ownerToken!=expectedOwner)return;\n"
            "   stopOwned();if(child==null&&tap==null&&work==null)System.exit(0);\n"
            "  }},\"packet-owner-death\").start();",
            "  new Thread(()->{boolean exitNow=false;synchronized(operation){\n"
            "   if(!instance.equals(expected)||ownerToken!=expectedOwner)return;\n"
            "   stopOwned();exitNow=child==null&&tap==null&&work==null;\n"
            "  }if(exitNow)System.exit(0);},\"packet-owner-death\").start();",
        )
        replace_once(
            original / "NativePacketService.java",
            " @Override public void destroy(){enforce();ownerGone=true;cancelled=true;TapSession t=tap;cancelOwnedTap(t);new Thread(()->{synchronized(operation){stopOwned();if(child==null&&tap==null&&work==null)System.exit(0);}},\"packet-service-destroy\").start();}\n}",
            " @Override public void destroy(){enforce();ownerGone=true;cancelled=true;TapSession t=tap;cancelOwnedTap(t);new Thread(()->{boolean exitNow=false;synchronized(operation){stopOwned();exitNow=child==null&&tap==null&&work==null;}if(exitNow)System.exit(0);},\"packet-service-destroy\").start();}\n"
            " void destroySync(){ownerGone=true;cancelled=true;TapSession t=tap;cancelOwnedTap(t);synchronized(operation){stopOwned();}}\n}",
        )
        replace_once(
            original / "PacketWorker.java",
            "   int appUid=input.getInt(\"app_uid\");phase=\"context\";Context context=context(appUid);if(AppIdentity.resolve(context).uid!=appUid)throw new SecurityException(\"Worker app UID mismatch\");\n"
            "   phase=\"engine\";",
            "   int appUid=input.getInt(\"app_uid\");phase=\"context\";Context context=context(appUid);if(AppIdentity.resolve(context).uid!=appUid)throw new SecurityException(\"Worker app UID mismatch\");\n"
            "   phase=\"cleanup_stale\";PacketRecovery.terminateStaleWorkers(appUid);\n"
            "   phase=\"engine\";",
        )
        replace_once(
            original / "PacketWorker.java",
            "   final NativePacketService service=new NativePacketService(context,true,capability);final IBinder owner=new Binder();",
            "   final NativePacketService service=new NativePacketService(context,true,capability);final IBinder owner=new Binder();\n"
            "   final java.util.concurrent.atomic.AtomicReference<WorkerChannel.Server> serverRef=new java.util.concurrent.atomic.AtomicReference<>();\n"
            "   Runtime.getRuntime().addShutdownHook(new Thread(()->{WorkerChannel.Server s=serverRef.get();if(s!=null)try{s.close();}catch(Throwable ignored){}try{service.destroySync();}catch(Throwable ignored){}},\"packet-sigterm-cleanup\"));",
        )
        replace_once(
            original / "PacketWorker.java",
            "      case \"shutdown\":new Thread(()->{try{Thread.sleep(300);}catch(InterruptedException ignored){}service.destroy();},\"packet-user-shutdown\").start();return \"{}\";",
            "      case \"shutdown\":new Thread(()->{try{Thread.sleep(300);}catch(InterruptedException ignored){}WorkerChannel.Server s=serverRef.get();if(s!=null)try{s.close();}catch(Throwable ignored){}service.destroy();},\"packet-user-shutdown\").start();return \"{}\";",
        )
        replace_once(
            original / "PacketWorker.java",
            "   },WorkerChannel.LEASE_MS,true);\n"
            "   // Retention never crosses uninstall/update or a change of package ownership.",
            "   },WorkerChannel.LEASE_MS,true);\n"
            "   serverRef.set(server);\n"
            "   // Retention never crosses uninstall/update or a change of package ownership.",
        )
        replace_once(
            original / "PacketWorkerTransport.java",
            " private static final long STALE_NS=TimeUnit.SECONDS.toNanos(6);",
            " private static final long STALE_NS=TimeUnit.SECONDS.toNanos(30);",
        )
        replace_once(
            original / "PacketWorker.java",
            '   Thread packageWatch=new Thread(()->{for(;;){try{Thread.sleep(30000);android.content.pm.ApplicationInfo now=context.getPackageManager().getApplicationInfo(AppIdentity.PACKAGE_NAME,0);if(now.uid!=appUid||!now.enabled||(now.flags&android.content.pm.ApplicationInfo.FLAG_STOPPED)!=0||!installed.sourceDir.equals(now.sourceDir)){service.destroy();return;}}catch(InterruptedException e){return;}catch(Exception removed){service.destroy();return;}}},"packet-package-watch");packageWatch.setDaemon(true);packageWatch.start();',
            '   Thread packageWatch=new Thread(()->{for(;;){try{Thread.sleep(15000);android.content.pm.ApplicationInfo now=context.getPackageManager().getApplicationInfo(AppIdentity.PACKAGE_NAME,0);if(now.uid!=appUid||!now.enabled||(now.flags&android.content.pm.ApplicationInfo.FLAG_STOPPED)!=0||!installed.sourceDir.equals(now.sourceDir)){try{server.close();}catch(Throwable ignored){}service.destroy();return;}}catch(InterruptedException e){return;}catch(android.content.pm.PackageManager.NameNotFoundException removed){try{server.close();}catch(Throwable ignored){}service.destroy();return;}catch(Exception transientFailure){/* Ignore transient PMS/Binder errors during Doze or offline transitions */}}},"packet-package-watch");packageWatch.setDaemon(true);packageWatch.start();',
        )
        integrate_android_21(original)
        replace_once(
            original / "PacketRecovery.java",
            " private void locked()throws IOException {\n"
            "  if(lock!=null&&lock.isValid())return;\n"
            "  File file=new File(root,\"igareck-antidpi-\"+uid+\".lock\");\n"
            "  FileChannel channel=FileChannel.open(file.toPath(),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);\n"
            "  FileLock candidate;\n"
            "  try{candidate=channel.tryLock();}catch(OverlappingFileLockException e){candidate=null;}\n"
            "  catch(IOException e){channel.close();throw e;}\n"
            "  if(candidate==null){channel.close();throw new IOException(\"Предыдущий сетевой модуль ещё работает; повтори после её остановки.\");}\n"
            "  lockChannel=channel;lock=candidate;\n"
            " }",
            " private static boolean isProcessAlive(int pid){\n"
            "  try{\n"
            "   File f=new File(\"/proc/\"+pid+\"/stat\");\n"
            "   if(!f.exists())return false;\n"
            "   String line=new String(read(f,8192),StandardCharsets.US_ASCII);\n"
            "   int close=line.lastIndexOf(')');\n"
            "   if(close<0||close+2>=line.length())return false;\n"
            "   String[] fields=line.substring(close+2).split(\" +\");\n"
            "   return fields.length>=20&&!fields[0].equals(\"Z\");\n"
            "  }catch(Exception e){return false;}\n"
            " }\n"
            " private static String processStartTicks(int pid){\n"
            "  try{\n"
            "   File f=new File(\"/proc/\"+pid+\"/stat\");\n"
            "   if(!f.exists())return \"\";\n"
            "   String line=new String(read(f,8192),StandardCharsets.US_ASCII);\n"
            "   int close=line.lastIndexOf(')');\n"
            "   if(close<0||close+2>=line.length())return \"\";\n"
            "   String[] fields=line.substring(close+2).split(\" +\");\n"
            "   return fields.length>=20&&!fields[0].equals(\"Z\")?fields[19]:\"\";\n"
            "  }catch(Exception e){return \"\";}\n"
            " }\n"
            " static void terminateStaleWorkers(int appUid){\n"
            "  terminateStaleWorkers(new File(\"/data/local/tmp\"),appUid);\n"
            " }\n"
            " static String terminateStaleWorkers(File rootDir,int appUid){\n"
            "  if(Process.myUid()!=2000)return \"\";\n"
            "  int myPid=Process.myPid();\n"
            "  String lockPath=new File(rootDir,\"igareck-antidpi-\"+appUid+\".lock\").getAbsolutePath();\n"
            "  String workerNiceName=AppIdentity.PACKAGE_NAME+\":packet_worker\";\n"
            "  String workspacePrefix=\"igareck-antidpi-\"+appUid+\"-\";\n"
            "  Set<Integer> staleWorkerPids=new LinkedHashSet<>();\n"
            "  Set<String> staleInstances=new LinkedHashSet<>();\n"
            "  try{\n"
            "   File[] wsFiles=rootDir.listFiles();\n"
            "   if(wsFiles!=null){\n"
            "    for(File f:wsFiles){\n"
            "     if(!f.isDirectory()||!f.getName().startsWith(workspacePrefix))continue;\n"
            "     String inst=f.getName().substring(workspacePrefix.length());\n"
            "     staleInstances.add(inst);\n"
            "     File ownerFile=new File(f,\"owner.json\");\n"
            "     if(ownerFile.isFile()){\n"
            "      try{\n"
            "       JSONObject owner=new JSONObject(new String(read(ownerFile,16384),StandardCharsets.UTF_8));\n"
            "       int pid=owner.optInt(\"service_pid\",-1);\n"
            "       String ticks=owner.optString(\"start_ticks\",\"\");\n"
            "       if(pid>0&&pid!=myPid&&!ticks.isEmpty()&&ticks.equals(processStartTicks(pid))){\n"
            "        staleWorkerPids.add(pid);\n"
            "       }\n"
            "      }catch(Exception ignored){}\n"
            "     }\n"
            "    }\n"
            "   }\n"
            "  }catch(Exception ignored){}\n"
            "  File[] processes=new File(\"/proc\").listFiles();\n"
            "  if(processes!=null){\n"
            "   for(File proc:processes){\n"
            "    String name=proc.getName();\n"
            "    if(!name.matches(\"[1-9][0-9]*\"))continue;\n"
            "    int pid=Integer.parseInt(name);\n"
            "    if(pid==myPid)continue;\n"
            "    try{if(Os.stat(proc.getPath()).st_uid!=2000)continue;}\n"
            "    catch(Exception e){continue;}\n"
            "    boolean matched=false;\n"
            "    try{\n"
            "     File fdDir=new File(proc,\"fd\");\n"
            "     File[] fds=fdDir.listFiles();\n"
            "     if(fds!=null){\n"
            "      for(File fd:fds){\n"
            "       try{\n"
            "        String target=Os.readlink(fd.getPath());\n"
            "        if(lockPath.equals(target)){matched=true;break;}\n"
            "       }catch(Exception ignored){}\n"
            "      }\n"
            "     }\n"
            "    }catch(Exception ignored){}\n"
            "    if(!matched){\n"
            "     try{\n"
            "      byte[] raw=read(new File(proc,\"cmdline\"),65536);\n"
            "      String full=new String(raw,StandardCharsets.UTF_8);\n"
            "      if(full.contains(workerNiceName)||(full.contains(AppIdentity.PACKAGE_NAME)&&full.contains(PacketWorker.class.getName()))){\n"
            "       matched=true;\n"
            "      }\n"
            "     }catch(Exception ignored){}\n"
            "    }\n"
            "    if(matched&&isProcessAlive(pid))staleWorkerPids.add(pid);\n"
            "   }\n"
            "  }\n"
            "  if(!staleWorkerPids.isEmpty()){\n"
            "   for(int pid:staleWorkerPids){\n"
            "    try{Os.kill(pid,OsConstants.SIGTERM);}catch(Exception ignored){}\n"
            "   }\n"
            "   long termDeadline=SystemClock.elapsedRealtime()+2000;\n"
            "   while(SystemClock.elapsedRealtime()<termDeadline){\n"
            "    boolean anyAlive=false;\n"
            "    for(int pid:staleWorkerPids)if(isProcessAlive(pid)){anyAlive=true;break;}\n"
            "    if(!anyAlive)break;\n"
            "    try{Thread.sleep(100);}catch(InterruptedException e){Thread.currentThread().interrupt();break;}\n"
            "   }\n"
            "   boolean forceKilled=false;\n"
            "   for(int pid:staleWorkerPids){\n"
            "    if(isProcessAlive(pid)){\n"
            "     try{Os.kill(pid,OsConstants.SIGKILL);forceKilled=true;}catch(Exception ignored){}\n"
            "    }\n"
            "   }\n"
            "   if(forceKilled){\n"
            "    long killDeadline=SystemClock.elapsedRealtime()+1500;\n"
            "    while(SystemClock.elapsedRealtime()<killDeadline){\n"
            "     boolean anyAlive=false;\n"
            "     for(int pid:staleWorkerPids)if(isProcessAlive(pid)){anyAlive=true;break;}\n"
            "     if(!anyAlive)break;\n"
            "     try{Thread.sleep(100);}catch(InterruptedException e){Thread.currentThread().interrupt();break;}\n"
            "    }\n"
            "   }\n"
            "  }\n"
            "  if(!staleInstances.isEmpty()&&processes!=null){\n"
            "   for(File proc:processes){\n"
            "    String name=proc.getName();\n"
            "    if(!name.matches(\"[1-9][0-9]*\"))continue;\n"
            "    int pid=Integer.parseInt(name);\n"
            "    if(pid==myPid)continue;\n"
            "    try{if(Os.stat(proc.getPath()).st_uid!=2000)continue;}\n"
            "    catch(Exception e){continue;}\n"
            "    try{\n"
            "     byte[] raw=read(new File(proc,\"cmdline\"),65536);\n"
            "     String[] args=new String(raw,StandardCharsets.UTF_8).split(\"\\u0000\");\n"
            "     if(args.length==0||!args[0].endsWith(\"/libnfqws2.so\"))continue;\n"
            "     List<String> values=Arrays.asList(args);\n"
            "     for(String inst:staleInstances){\n"
            "      if(values.contains(\"--igareck-instance=\"+inst)){\n"
            "       try{Os.kill(pid,OsConstants.SIGKILL);}catch(Exception ignored){}\n"
            "       break;\n"
            "      }\n"
            "     }\n"
            "    }catch(Exception ignored){}\n"
            "   }\n"
            "  }\n"
            "  return staleWorkerPids.isEmpty()?\"\":\"cleaned_pids=\"+staleWorkerPids;\n"
            " }\n"
            " private void locked()throws IOException {\n"
            "  if(lock!=null&&lock.isValid())return;\n"
            "  File file=new File(root,\"igareck-antidpi-\"+uid+\".lock\");\n"
            "  FileChannel channel=FileChannel.open(file.toPath(),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);\n"
            "  FileLock candidate=null;\n"
            "  boolean overlapped=false;\n"
            "  String cleanupInfo=\"\";\n"
            "  try{\n"
            "   try{candidate=channel.tryLock();}catch(OverlappingFileLockException e){overlapped=true;candidate=null;}\n"
            "   if(candidate==null&&!overlapped){\n"
            "    cleanupInfo=terminateStaleWorkers(root,uid);\n"
            "    long deadline=SystemClock.elapsedRealtime()+3000;\n"
            "    for(;;){\n"
            "     try{candidate=channel.tryLock();}catch(OverlappingFileLockException e){overlapped=true;candidate=null;}\n"
            "     if(candidate!=null||overlapped)break;\n"
            "     if(SystemClock.elapsedRealtime()>=deadline)break;\n"
            "     try{Thread.sleep(150);}catch(InterruptedException e){Thread.currentThread().interrupt();break;}\n"
            "    }\n"
            "   }\n"
            "  }catch(IOException e){channel.close();throw e;}\n"
            "  if(candidate==null){\n"
            "   channel.close();\n"
            "   String extra=overlapped?\" [same-jvm-overlap]\":(cleanupInfo.isEmpty()?\"\":\" [\"+cleanupInfo+\"]\");\n"
            "   throw new IOException(\"Предыдущий сетевой модуль ещё работает; повтори после её остановки.\"+extra);\n"
            "  }\n"
            "  lockChannel=channel;lock=candidate;\n"
            " }",
        )
        replace_once(original / "UsbActivationProvider.java", "в Igareck; одноразовая команда",
                     "в SplateVPN; одноразовая команда")

        configure_wifi_restore(original)
        deps = staged / "deps"
        deps.mkdir()
        for dependency in json.loads((android / "DEPENDENCIES.json").read_text(encoding="utf-8")):
            filename = dependency["file"]
            if "source_artifact" in dependency or filename.startswith("conscrypt-"):
                continue
            data = verify((android / "deps" / filename).read_bytes(), dependency["sha256"], filename)
            if filename.endswith(".aar"):
                with ZipFile(io.BytesIO(data)) as aar:
                    (deps / Path(filename).with_suffix(".jar")).write_bytes(aar.read("classes.jar"))
            else:
                (deps / filename).write_bytes(data)

        provenance = json.loads((android / "BUILD_PROVENANCE.json").read_text(encoding="utf-8"))
        abis = set()
        with ZipFile(io.BytesIO(archive)) as upstream:
            for name, digest in provenance["native_libraries_sha256"].items():
                abi, library = name.split("/")[1:]
                if library == "libconscrypt_jni.so":
                    continue
                abis.add(abi)
                path = staged / "jniLibs" / abi / library
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(verify(upstream.read(name), digest, name))
        with ZipFile(io.BytesIO(conscrypt)) as aar:
            (deps / f"conscrypt-android-{CONSCRYPT_VERSION}.jar").write_bytes(aar.read("classes.jar"))
            for abi in sorted(abis):
                (staged / "jniLibs" / abi / "libconscrypt_jni.so").write_bytes(
                    aar.read(f"jni/{abi}/libconscrypt_jni.so")
                )
        shutil.copy2(android / "LICENSE", staged / "assets/licenses/Igareck-Android-GPL-3.0-or-later.txt")
        notice = staged / "assets/THIRD_PARTY_NOTICES.md"
        notice.write_text(
            notice.read_text(encoding="utf-8")
            + f"\n## SplateVPN integration\n\n"
              f"SplateVPN uses [Igareck AntiDPI for Android {ANDROID_VERSION} sources]"
              f"(https://github.com/igareck/anti-dpi-for-russia/tree/{REVISION}/android), "
              "copyright © 2026 Igor Krauch (igareck), under GPL-3.0-or-later.\n\n"
              "SplateVPN integration changes (2026-11-29) embed the engine using a staging script "
              "and adapt app identity, permission defaults, and startup reporting through the SplateVPN bridge.\n\n"
              "The SplateVPN build replaces the bundled Conscrypt with "
              f"[Conscrypt Android {CONSCRYPT_VERSION}](https://github.com/google/conscrypt) "
              "under Apache-2.0 for 16 KiB page alignment. The original nfqws2 binaries and strategy assets are unchanged.\n",
            encoding="utf-8",
        )
        with notice.open("a", encoding="utf-8") as attribution:
            attribution.write(f"\nEthernet/TAP and recovery backports from [Igareck Android 2.1]"
                              f"(https://github.com/igareck/anti-dpi-for-russia/tree/{BACKPORT_REVISION}/android), "
                              "GPL-3.0-or-later. SplateVPN adapts ADB recovery and startup diagnostics.\n")
        (staged / "backport-revision").write_text(BACKPORT_REVISION + "\n", encoding="ascii")
        (staged / "upstream-revision").write_text(REVISION + "\n", encoding="ascii")
        staged.rename(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Igareck repository checkout")
    parser.add_argument("apk", type=Path,
                        help=f"Official signed Igareck Android {ANDROID_VERSION} APK from release {RELEASE_TAG}")
    parser.add_argument("output", type=Path, help="New directory used by the Gradle splateIgareckDir property")
    parser.add_argument("--conscrypt-aar", type=Path, required=True,
                        help=f"Conscrypt Android {CONSCRYPT_VERSION} AAR from Maven Central")
    args = parser.parse_args()
    prepare(args.source.resolve(), args.apk.resolve(), args.conscrypt_aar.resolve(), args.output.resolve())
