package com.danieldk.splatevpn.vpn

import android.content.Context
import android.content.Intent
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.HybridBypassEngine
import com.danieldk.splatevpn.data.IgareckController
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.ServerRepository
import com.danieldk.splatevpn.data.SettingsManager
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

data class LanRemoteHostState(
    val running: Boolean = false,
    val port: Int = LanRemoteControlServer.DEFAULT_PORT,
    val lanIp: String = "",
    val pin: String = "",
    val lastError: String? = null
)

data class RemoteDeviceStatus(
    val state: String,
    val serverId: String,
    val serverName: String,
    val downloadSpeed: String,
    val uploadSpeed: String
)

data class RemoteServerItem(
    val id: String,
    val name: String,
    val ping: Long,
    val selected: Boolean
)

/**
 * PIN-authenticated LAN HTTP Remote Control host (#22) for controlling Android TV / PC
 * instances of SplateVPN from a smartphone over the same Wi-Fi network.
 */
@Singleton
class LanRemoteControlServer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vpnStatusManager: VpnStatusManager,
    private val serverRepository: ServerRepository,
    private val settingsManager: SettingsManager,
    private val igareckController: IgareckController
) {
    companion object {
        const val DEFAULT_PORT = 10829
        const val PIN_HEADER = "X-Splate-Pin"

        internal fun generatePin(): String {
            val rnd = SecureRandom()
            return String.format("%06d", rnd.nextInt(1_000_000))
        }

        internal fun verifyPin(expected: String, provided: String?): Boolean {
            if (expected.isBlank() || provided.isNullOrBlank()) return false
            return MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                provided.trim().toByteArray(Charsets.UTF_8)
            )
        }

        fun generatePacScript(lanHost: String, httpPort: Int, socksPort: Int): String = """
            function FindProxyForURL(url, host) {
                if (isPlainHostName(host) ||
                    shExpMatch(host, "*.local") ||
                    isInNet(host, "10.0.0.0", "255.0.0.0") ||
                    isInNet(host, "172.16.0.0", "255.240.0.0") ||
                    isInNet(host, "192.168.0.0", "255.255.0.0") ||
                    isInNet(host, "127.0.0.0", "255.0.0.0")) {
                    return "DIRECT";
                }
                return "PROXY $lanHost:$httpPort; SOCKS5 $lanHost:$socksPort; DIRECT";
            }
        """.trimIndent()

        fun buildWebRemoteHtml(): String = """
            <!doctype html>
            <html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>SplateVPN TV Remote</title>
            <style>
            body{margin:0;padding:18px;font-family:system-ui,-apple-system,sans-serif;background:#0b111c;color:#e6eef8}
            .card{background:#151f30;border:1px solid #26364f;border-radius:16px;padding:16px;margin-bottom:14px}
            h1{font-size:20px;margin:0 0 8px}h2{font-size:15px;margin:0 0 10px;color:#8cb4ff}
            input,textarea{width:100%;box-sizing:border-box;background:#0e1624;color:#fff;border:1px solid #2f4260;border-radius:10px;padding:10px;font-size:15px;margin-bottom:8px}
            button{background:#2d7ff9;color:#fff;border:0;border-radius:10px;padding:11px 14px;font-size:15px;font-weight:600;cursor:pointer;margin-right:8px;margin-top:4px}
            button.danger{background:#d93848}button.sec{background:#24344d}
            .srv{display:flex;justify-content:space-between;align-items:center;padding:10px;border-radius:10px;background:#0f1828;margin-bottom:6px;cursor:pointer}
            .srv.active{border:1px solid #38bdf8}.muted{color:#8fa3bf;font-size:13px}
            </style></head><body>
            <div class="card"><h1>SplateVPN · Веб-пульт ТВ</h1>
            <input id="pin" placeholder="6-значный PIN с экрана телевизора" inputmode="numeric">
            <button onclick="refresh()">Войти / Обновить</button>
            <div id="status" class="muted" style="margin-top:8px">Введите PIN для управления ТВ</div></div>
            <div class="card"><h2>Управление VPN</h2>
            <button onclick="act('/api/connect')">Подключить</button>
            <button class="danger" onclick="act('/api/disconnect')">Отключить</button></div>
            <div class="card"><h2>Anti-DPI на ТВ (Android 8+)</h2>
            <div id="adpiStatus" class="muted" style="margin-bottom:8px">Загрузка статуса…</div>
            <div style="margin-bottom:8px">
            <button onclick="setAdpi(true,'auto')">Авто</button>
            <button class="sec" onclick="setAdpi(true,'socket')">Без Root</button>
            <button class="sec" onclick="setAdpi(true,'root_nfqws2')">Root (su)</button>
            <button class="sec" onclick="setAdpi(true,'adb_nfqws2')">ADB</button>
            <button class="danger" onclick="setAdpi(false,'auto')">Выкл</button></div>
            <div style="display:flex;gap:8px;align-items:center">
            <input id="adbPort" value="5555" placeholder="Порт ADB (5555)" style="margin:0;max-width:140px" inputmode="numeric">
            <button class="sec" onclick="connectAdb()">ADB:5555</button>
            <button class="sec" onclick="connectRoot()">Root (su)</button></div>
            <div id="adpiRes" class="muted" style="margin-top:6px"></div></div>
            <div class="card"><h2>Добавить ссылку или подписку на ТВ</h2>
            <textarea id="imp" rows="3" placeholder="Вставьте vless://, trojan://, hy2:// или https://... подписку"></textarea>
            <button onclick="doImport()">Отправить на ТВ</button>
            <div id="impRes" class="muted" style="margin-top:6px"></div></div>
            <div class="card"><h2>Серверы</h2><div id="servers" class="muted">Нет данных</div></div>
            <script>
            const pinEl=document.getElementById('pin');
            pinEl.value=localStorage.getItem('splate_tv_pin')||'';
            function hdr(){const p=pinEl.value.trim();localStorage.setItem('splate_tv_pin',p);return {'X-Splate-Pin':p,'Content-Type':'application/json'};}
            async function act(u){await fetch(u,{method:'POST',headers:hdr()});setTimeout(refresh,600);}
            async function sel(id){await fetch('/api/select?id='+encodeURIComponent(id),{method:'POST',headers:hdr()});setTimeout(refresh,400);}
            async function setAdpi(enabled,engine){
              document.getElementById('adpiRes').textContent='Применяем…';
              const r=await fetch('/api/antidpi/config',{method:'POST',headers:hdr(),body:JSON.stringify({enabled:enabled,engine:engine})});
              const d=await r.json();
              document.getElementById('adpiRes').textContent=d.ok?'Готово':'Ошибка: '+(d.error||'');
              setTimeout(refresh,500);
            }
            async function connectRoot(){
              document.getElementById('adpiRes').textContent='Запрос Root (su)…';
              const r=await fetch('/api/antidpi/root',{method:'POST',headers:hdr()});
              const d=await r.json();
              document.getElementById('adpiRes').textContent=d.ok?'Root nfqws2 подключён':'Ошибка Root: '+(d.error||'');
              setTimeout(refresh,500);
            }
            async function connectAdb(){
              const p=parseInt(document.getElementById('adbPort').value||'5555',10)||5555;
              document.getElementById('adpiRes').textContent='Подключаемся к ADB:'+p+'…';
              const r=await fetch('/api/antidpi/adb5555',{method:'POST',headers:hdr(),body:JSON.stringify({port:p})});
              const d=await r.json();
              document.getElementById('adpiRes').textContent=d.ok?'ADB:'+p+' подключён':'Ошибка ADB: '+(d.error||'');
              setTimeout(refresh,500);
            }
            async function doImport(){
              const t=document.getElementById('imp').value.trim();if(!t)return;
              const r=await fetch('/api/import',{method:'POST',headers:hdr(),body:JSON.stringify({text:t})});
              const d=await r.json();
              document.getElementById('impRes').textContent=d.ok?'Успешно добавлено на телевизор!':'Ошибка импорта (проверьте PIN и ссылку)';
              if(d.ok){document.getElementById('imp').value='';setTimeout(refresh,800);}
            }
            async function refresh(){
              const st=await fetch('/api/status',{headers:hdr()});
              if(!st.ok){document.getElementById('status').textContent='Неверный PIN';return;}
              const s=await st.json();
              document.getElementById('status').textContent='Статус: '+s.state+' · '+(s.serverName||'—')+' · ↓'+s.down+' ↑'+s.up;
              const ad=await fetch('/api/antidpi',{headers:hdr()});
              if(ad.ok){
                const a=await ad.json();
                document.getElementById('adpiStatus').textContent=(a.enabled?'Вкл':'Выкл')+' · движок: '+a.engine+' (активен: '+(a.activeEngine||'—')+') · профиль: '+(a.profile||'—')+(a.rootSuPresent?' · su найден':'')+(a.hasPhysicalEth?' · eth':'');
              }
              const sv=await fetch('/api/servers',{headers:hdr()});
              if(sv.ok){
                const arr=await sv.json();
                const box=document.getElementById('servers');
                box.textContent='';
                arr.forEach(x=>{
                  const row=document.createElement('div');
                  row.className='srv'+(x.selected?' active':'');
                  row.addEventListener('click',()=>sel(String(x.id||'')));
                  const nameEl=document.createElement('span');
                  nameEl.textContent=String(x.name||'');
                  const pingEl=document.createElement('span');
                  pingEl.className='muted';
                  pingEl.textContent=x.ping>0?(x.ping+' ms'):'—';
                  row.appendChild(nameEl);
                  row.appendChild(pingEl);
                  box.appendChild(row);
                });
              }
            }
            if(pinEl.value)refresh();
            </script></body></html>
        """.trimIndent()

        fun detectLanIpv4(): String {
            return runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                    .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                    ?.hostAddress.orEmpty()
            }.getOrDefault("")
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    @Volatile private var activePin: String = ""

    private val _state = MutableStateFlow(LanRemoteHostState())
    val state: StateFlow<LanRemoteHostState> = _state.asStateFlow()
    private val activeClients = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
    private val clientSemaphore = kotlinx.coroutines.sync.Semaphore(16)
    private data class PinFailureTracker(val failures: Int, val lockedUntilMs: Long)
    private val pinFailuresByIp = java.util.concurrent.ConcurrentHashMap<String, PinFailureTracker>()

    @Synchronized
    fun start(port: Int = DEFAULT_PORT): Boolean {
        if (_state.value.running && serverSocket?.isClosed == false) return true
        stop()
        return try {
            val ip = detectLanIpv4()
            val bindAddr = runCatching { java.net.InetAddress.getByName(ip) }.getOrNull()
            val socket = ServerSocket().apply {
                reuseAddress = true
                if (bindAddr != null) {
                    bind(java.net.InetSocketAddress(bindAddr, port), 16)
                } else {
                    bind(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), port), 16)
                }
            }
            val pin = generatePin()
            serverSocket = socket
            activePin = pin
            pinFailuresByIp.clear()
            _state.value = LanRemoteHostState(running = true, port = port, lanIp = ip, pin = pin)
            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    if (!clientSemaphore.tryAcquire()) {
                        runCatching { client.close() }
                        continue
                    }
                    activeClients.add(client)
                    launch {
                        try {
                            handleHttpClient(client)
                        } finally {
                            activeClients.remove(client)
                            runCatching { client.close() }
                            clientSemaphore.release()
                        }
                    }
                }
            }
            true
        } catch (e: Exception) {
            _state.value = LanRemoteHostState(running = false, port = port, lastError = e.localizedMessage)
            false
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeClients.forEach { runCatching { it.close() } }
        activeClients.clear()
        pinFailuresByIp.clear()
        activePin = ""
        _state.value = _state.value.copy(running = false, pin = "")
    }

    private fun readAsciiLine(input: InputStream, maxBytes: Int = 8192): String? {
        val buf = ByteArrayOutputStream(128)
        var sawAny = false
        while (buf.size() < maxBytes) {
            val b = input.read()
            if (b < 0) return if (sawAny) buf.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r") else null
            sawAny = true
            if (b == '\n'.code) return buf.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r")
            buf.write(b)
        }
        throw IOException("HTTP header line too long")
    }

    private suspend fun handleHttpClient(client: Socket) {
        try {
            client.soTimeout = 5000
            val input = BufferedInputStream(client.getInputStream())
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            var providedPin: String? = null
            var contentLength = 0
            var headerCount = 0
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                if (++headerCount > 64) {
                    writeJsonResponse(client, 431, """{"error":"too_many_headers"}""")
                    return
                }
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val name = line.substring(0, colon).trim()
                    val value = line.substring(colon + 1).trim()
                    if (name.equals(PIN_HEADER, ignoreCase = true)) {
                        providedPin = value
                    } else if (name.equals("Content-Length", ignoreCase = true)) {
                        contentLength = value.toIntOrNull()?.coerceIn(0, 32_768) ?: 0
                    }
                }
            }

            val path = rawTarget.substringBefore('?')
            val query = rawTarget.substringAfter('?', "")

            if (method == "GET" && (path == "/" || path == "/index.html")) {
                val html = buildWebRemoteHtml().toByteArray(Charsets.UTF_8)
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${html.size}\r\n" +
                    "Connection: close\r\n\r\n"
                client.getOutputStream().use { out ->
                    out.write(header.toByteArray(Charsets.UTF_8))
                    out.write(html)
                    out.flush()
                }
                return
            }

            if (method == "GET" && path == "/proxy.pac") {
                val lanIp = detectLanIpv4()
                val pac = generatePacScript(
                    lanHost = lanIp,
                    httpPort = com.danieldk.splatevpn.SplateConstants.XRAY_LAN_HTTP_PORT,
                    socksPort = com.danieldk.splatevpn.SplateConstants.XRAY_LAN_SOCKS_PORT
                )
                val body = pac.toByteArray(Charsets.UTF_8)
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/x-ns-proxy-autoconfig; charset=utf-8\r\n" +
                    "Content-Length: ${body.size}\r\n" +
                    "Connection: close\r\n\r\n"
                client.getOutputStream().use { out ->
                    out.write(header.toByteArray(Charsets.UTF_8))
                    out.write(body)
                    out.flush()
                }
                return
            }

            val remoteIp = client.inetAddress?.hostAddress ?: "unknown"
            val nowMs = System.currentTimeMillis()
            val tracker = pinFailuresByIp[remoteIp]
            if (tracker != null && tracker.lockedUntilMs > nowMs) {
                val retryAfterSec = ((tracker.lockedUntilMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)
                writeJsonResponse(client, 429, """{"error":"too_many_attempts","retryAfterSeconds":$retryAfterSec}""")
                return
            }
            if (!verifyPin(activePin, providedPin)) {
                if (pinFailuresByIp.size >= 128) pinFailuresByIp.clear()
                val nextFailures = (tracker?.failures ?: 0) + 1
                val lockoutMs = if (nextFailures >= 5) {
                    (30_000L shl (nextFailures - 5).coerceAtMost(3))
                } else 0L
                pinFailuresByIp[remoteIp] = PinFailureTracker(nextFailures, if (lockoutMs > 0L) nowMs + lockoutMs else 0L)
                kotlinx.coroutines.delay(if (nextFailures >= 3) 400L else 100L)
                writeJsonResponse(client, 401, """{"error":"invalid_pin"}""")
                return
            }
            pinFailuresByIp.remove(remoteIp)

            when {
                method == "GET" && path == "/api/status" -> {
                    val selected = serverRepository.selectedServer.first()
                    val obj = JsonObject().apply {
                        addProperty("state", vpnStatusManager.state.value.name)
                        addProperty("serverId", selected?.id.orEmpty())
                        addProperty("serverName", selected?.name.orEmpty())
                        addProperty("down", vpnStatusManager.downloadSpeed.value)
                        addProperty("up", vpnStatusManager.uploadSpeed.value)
                    }
                    writeJsonResponse(client, 200, obj.toString())
                }
                method == "GET" && path == "/api/servers" -> {
                    val list: List<ServerNode> = serverRepository.allServers.first().take(60)
                    val selectedId = serverRepository.selectedServer.first()?.id
                    val arr = JsonArray()
                    for (srv in list) {
                        arr.add(JsonObject().apply {
                            addProperty("id", srv.id)
                            addProperty("name", srv.name)
                            addProperty("ping", srv.ping)
                            addProperty("selected", srv.id == selectedId)
                        })
                    }
                    writeJsonResponse(client, 200, arr.toString())
                }
                method == "POST" && path == "/api/connect" -> {
                    runCatching {
                        context.startForegroundService(Intent(context, SplateVpnService::class.java).apply {
                            action = "START"
                        })
                    }
                    writeJsonResponse(client, 200, """{"ok":true}""")
                }
                method == "POST" && path == "/api/disconnect" -> {
                    runCatching {
                        context.startService(Intent(context, SplateVpnService::class.java).apply {
                            action = "STOP"
                        })
                    }
                    writeJsonResponse(client, 200, """{"ok":true}""")
                }
                method == "POST" && path == "/api/select" -> {
                    val id = query.split("&")
                        .firstOrNull { it.startsWith("id=") }
                        ?.substringAfter("id=")
                        ?.let { URLDecoder.decode(it, "UTF-8") }
                        .orEmpty()
                    if (id.isNotBlank()) {
                        serverRepository.setActiveServer(id)
                        val resp = JsonObject().apply {
                            addProperty("ok", true)
                            addProperty("selected", id)
                        }
                        writeJsonResponse(client, 200, resp.toString())
                    } else {
                        writeJsonResponse(client, 400, """{"error":"missing_id"}""")
                    }
                }
                method == "GET" && path == "/api/antidpi" -> {
                    val chain = settingsManager.getChainProxyConfig()
                    val st = runCatching { IgareckRuntime.status(context) }.getOrNull()
                    val obj = JsonObject().apply {
                        addProperty("enabled", chain.mode == ChainProxyMode.IGARECK)
                        addProperty("engine", chain.engine.id)
                        addProperty("activeEngine", (st?.activeEngine ?: igareckController.effectiveEngine()).id)
                        addProperty("running", st?.anyRunning == true)
                        addProperty("profile", st?.effectiveProfile?.ifBlank { igareckController.currentSavedProfile() } ?: igareckController.currentSavedProfile())
                        addProperty("rootSuPresent", st?.rootSuPresent == true)
                        addProperty("rootActivated", st?.rootActivated == true)
                        addProperty("adbActivated", st?.activated == true)
                        addProperty("adbTapCompatible", st?.adbTapCompatible == true)
                        addProperty("hasPhysicalEth", st?.hasPhysicalEth == true)
                    }
                    writeJsonResponse(client, 200, obj.toString())
                }
                method == "POST" && path == "/api/antidpi/config" -> {
                    val rawBody = readRequestBody(input, contentLength)
                    val parsed = runCatching { JsonParser.parseString(rawBody).asJsonObject }.getOrNull()
                    val enabled = parsed?.get("enabled")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
                    val engineRaw = parsed?.get("engine")?.takeIf { !it.isJsonNull }?.asString
                    val cur = settingsManager.getChainProxyConfig()
                    val next = cur.copy(
                        mode = if (enabled) ChainProxyMode.IGARECK else ChainProxyMode.OFF,
                        engine = if (engineRaw != null) HybridBypassEngine.fromId(engineRaw) else cur.engine
                    )
                    applyLanAntiDpiConfig(cur, next)
                    writeJsonResponse(client, 200, """{"ok":true}""")
                }
                method == "POST" && path == "/api/antidpi/root" -> {
                    val result = runCatching {
                        IgareckRuntime.rootActivate(context)
                        val cur = settingsManager.getChainProxyConfig()
                        val next = cur.copy(
                            mode = ChainProxyMode.IGARECK,
                            engine = HybridBypassEngine.ROOT_NFQWS2
                        )
                        applyLanAntiDpiConfig(cur, next, forceReload = true)
                    }
                    val obj = JsonObject().apply {
                        addProperty("ok", result.isSuccess)
                        result.exceptionOrNull()?.message?.let { addProperty("error", it) }
                    }
                    writeJsonResponse(client, if (result.isSuccess) 200 else 500, obj.toString())
                }
                method == "POST" && path == "/api/antidpi/adb5555" -> {
                    val rawBody = readRequestBody(input, contentLength)
                    val port = runCatching {
                        JsonParser.parseString(rawBody).asJsonObject.get("port")?.takeIf { !it.isJsonNull }?.asInt
                    }.getOrNull()?.takeIf { it in 1024..65535 } ?: 5555
                    val result = runCatching {
                        IgareckRuntime.activatePlainAdb(context, port)
                        val cur = settingsManager.getChainProxyConfig()
                        val next = cur.copy(
                            mode = ChainProxyMode.IGARECK,
                            engine = HybridBypassEngine.ADB_NFQWS2
                        )
                        applyLanAntiDpiConfig(cur, next, forceReload = true)
                    }
                    val obj = JsonObject().apply {
                        addProperty("ok", result.isSuccess)
                        result.exceptionOrNull()?.message?.let { addProperty("error", it) }
                    }
                    writeJsonResponse(client, if (result.isSuccess) 200 else 500, obj.toString())
                }
                method == "POST" && path == "/api/import" -> {
                    val rawBody = readRequestBody(input, contentLength)
                    val text = runCatching {
                        JsonParser.parseString(rawBody).asJsonObject.get("text")?.asString
                    }.getOrNull()?.trim().orEmpty()
                    if (text.isBlank()) {
                        writeJsonResponse(client, 400, """{"error":"empty_text"}""")
                    } else if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
                        val imported = runCatching { serverRepository.importSubscription(text) }.isSuccess
                        writeJsonResponse(client, if (imported) 200 else 500, """{"ok":$imported,"kind":"subscription"}""")
                    } else {
                        val importedCount = runCatching { serverRepository.addServersFromLinks(text) }.getOrDefault(0)
                        writeJsonResponse(client, if (importedCount > 0) 200 else 400, """{"ok":${importedCount > 0},"imported":$importedCount}""")
                    }
                }
                else -> writeJsonResponse(client, 404, """{"error":"not_found"}""")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignore malformed/closed client sockets
        } finally {
            runCatching { client.close() }
        }
    }

    private fun applyLanAntiDpiConfig(
        previous: com.danieldk.splatevpn.data.ChainProxyConfig,
        next: com.danieldk.splatevpn.data.ChainProxyConfig,
        forceReload: Boolean = false
    ) {
        settingsManager.setChainProxyConfig(next)
        if (next.mode != ChainProxyMode.IGARECK ||
            (previous.mode == ChainProxyMode.IGARECK && previous.engine != next.engine)
        ) {
            runCatching { IgareckRuntime.stop(context) }
        }
        if (previous != next || forceReload) {
            serverRepository.invalidateAllServerQuality()
            val activeVpn = vpnStatusManager.state.value !in setOf(VpnState.DISCONNECTED, VpnState.FAILED)
            if (activeVpn) {
                runCatching {
                    context.startService(Intent(context, SplateVpnService::class.java).setAction("RELOAD"))
                }
            }
        }
    }

    private fun readRequestBody(input: InputStream, contentLength: Int): String {
        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read <= 0) break
            offset += read
        }
        return String(bodyBytes, 0, offset, Charsets.UTF_8).trim()
    }

    private fun writeJsonResponse(client: Socket, code: Int, json: String) {
        val body = json.toByteArray(Charsets.UTF_8)
        val status = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            500 -> "Internal Server Error"
            else -> "Not Found"
        }
        val header = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        client.getOutputStream().apply {
            write(header.toByteArray(Charsets.UTF_8))
            write(body)
            flush()
        }
    }
}

/** HTTP client used by the smartphone to control a remote TV/PC running [LanRemoteControlServer]. */
object LanRemoteClient {
    suspend fun fetchStatus(host: String, port: Int, pin: String): Result<RemoteDeviceStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val text = request("GET", "http://${host.trim()}:$port/api/status", pin)
            val obj = JsonParser.parseString(text).asJsonObject
            RemoteDeviceStatus(
                state = obj.get("state")?.asString ?: "UNKNOWN",
                serverId = obj.get("serverId")?.asString.orEmpty(),
                serverName = obj.get("serverName")?.asString.orEmpty(),
                downloadSpeed = obj.get("down")?.asString ?: "0 KB/s",
                uploadSpeed = obj.get("up")?.asString ?: "0 KB/s"
            )
        }
    }

    suspend fun fetchServers(host: String, port: Int, pin: String): Result<List<RemoteServerItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val text = request("GET", "http://${host.trim()}:$port/api/servers", pin)
            val arr = JsonParser.parseString(text).asJsonArray
            arr.map { el ->
                val obj = el.asJsonObject
                RemoteServerItem(
                    id = obj.get("id")?.asString.orEmpty(),
                    name = obj.get("name")?.asString.orEmpty(),
                    ping = obj.get("ping")?.asLong ?: 0L,
                    selected = obj.get("selected")?.asBoolean == true
                )
            }
        }
    }

    suspend fun sendCommand(host: String, port: Int, pin: String, command: String, serverId: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = if (serverId != null) {
                "http://${host.trim()}:$port/api/$command?id=${URLEncoder.encode(serverId, "UTF-8")}"
            } else {
                "http://${host.trim()}:$port/api/$command"
            }
            request("POST", url, pin)
            Unit
        }
    }

    internal fun isAllowedLanHost(host: String): Boolean {
        val clean = host.trim().lowercase()
        return clean == "127.0.0.1" || clean == "localhost" ||
            com.danieldk.splatevpn.data.DeviceTransferProtocol.isPrivateIpv4(clean)
    }

    private fun readAsciiLine(input: InputStream, maxBytes: Int = 8192): String? {
        val buf = ByteArrayOutputStream(128)
        var sawAny = false
        while (buf.size() < maxBytes) {
            val b = input.read()
            if (b < 0) return if (sawAny) buf.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r") else null
            sawAny = true
            if (b == '\n'.code) return buf.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r")
            buf.write(b)
        }
        throw IOException("HTTP response header too long")
    }

    private fun request(method: String, urlStr: String, pin: String): String {
        val uri = URI(urlStr)
        val host = uri.host?.takeIf { it.isNotBlank() } ?: throw IOException("Некорректный адрес устройства")
        if (!isAllowedLanHost(host)) {
            throw IOException("Управление доступно только по локальной сети (LAN)")
        }
        val port = if (uri.port > 0) uri.port else LanRemoteControlServer.DEFAULT_PORT
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            if (!uri.rawQuery.isNullOrEmpty()) {
                append('?')
                append(uri.rawQuery)
            }
        }
        val cleanPin = pin.trim().replace("\r", "").replace("\n", "")
        return Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 3500)
            socket.soTimeout = 4000
            val out = socket.getOutputStream()
            val req = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: $host:$port\r\n")
                append("${LanRemoteControlServer.PIN_HEADER}: $cleanPin\r\n")
                if (method == "POST") append("Content-Length: 0\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(req.toByteArray(Charsets.US_ASCII))
            out.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val statusLine = readAsciiLine(input) ?: throw IOException("Пустой ответ от устройства")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Некорректный HTTP-ответ")

            var contentLength = -1
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0 && line.substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) {
                    contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: -1
                }
            }

            if (code == 401) throw IOException("Неверный PIN-код")
            if (code !in 200..299) throw IOException("HTTP $code")

            val maxBodyBytes = 2 * 1024 * 1024
            val bodyBytes = if (contentLength >= 0) {
                val bounded = contentLength.coerceAtMost(maxBodyBytes)
                val buf = ByteArray(bounded)
                var offset = 0
                while (offset < bounded) {
                    val read = input.read(buf, offset, bounded - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset == bounded) buf else buf.copyOf(offset)
            } else {
                val outBuf = ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                while (outBuf.size() < maxBodyBytes) {
                    val read = input.read(chunk, 0, minOf(chunk.size, maxBodyBytes - outBuf.size()))
                    if (read <= 0) break
                    outBuf.write(chunk, 0, read)
                }
                outBuf.toByteArray()
            }
            String(bodyBytes, Charsets.UTF_8)
        }
    }
}
