package ua.phonewebsite

import android.app.*
import android.content.Intent
import android.os.IBinder
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import android.os.SystemClock
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class SiteServer(host: String, private val store: SiteStore) : NanoHTTPD(host, PORT) {
    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET && session.method != Method.HEAD) {
            return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "")
        }
        return try {
            servePath(session.uri, session.method == Method.GET)
        } catch (_: Exception) {
            runCatching { store.record("", 500) }
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Помилка сервера")
        }
    }

    private fun servePath(path: String, count: Boolean): Response {
        val publication = store.publication()
        publication.routes[path]?.let { id ->
            val html = File(File(store.builds, publication.active), "$id.html").readText()
            if (count) store.record(path, 200)
            val body = if (SiteHtml.COUNTER in html) {
                html.replace(SiteHtml.COUNTER, store.totalViews().toString())
            } else html
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", body).apply {
                addHeader("Cache-Control", "no-store")
            }
        }
        val parts = path.split('/')
        if (parts.size == 4 && parts[1] == "assets" && parts[2].isNotEmpty() &&
            parts[2] in listOf(publication.active, publication.previous) &&
            parts[3].matches(Regex("site\\.css|[a-f0-9-]+\\.png"))
        ) {
            val file = File(File(store.builds, parts[2]), parts[3])
            if (file.isFile) {
                return newFixedLengthResponse(Response.Status.OK, getMimeTypeForFile(file.name), file.inputStream(), file.length())
            }
        }
        store.record("", 404)
        return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Сторінку не знайдено")
    }

    companion object { const val PORT = 8080 }
}

data class ServerState(val address: String = "", val started: Long = 0, val error: String = "", val tunnel: TunnelState = TunnelState(), val privateAddress: String = "")

class SiteService : Service() {
    private var server: SiteServer? = null
    private var lanServer: SiteServer? = null
    private var privateServer: SiteServer? = null
    private var boundLanHost: String? = null
    private var boundPrivateHost: String? = null
    private var lanEnabled = false
    private var privateEnabled = false
    private var publicEnabled = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tunnelJob: Job? = null
    private val networkManager by lazy { getSystemService(ConnectivityManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private val refreshNetwork = Runnable {
        if (server != null) {
            updateBindings()
            restartTunnel()
        }
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        private fun refresh() {
            handler.removeCallbacks(refreshNetwork)
            handler.postDelayed(refreshNetwork, 400)
        }
    }
    private val store by lazy { SiteStore.get(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(NotificationChannel("hosting", "Хостинг сайту", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, SiteService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "hosting")
            .setContentTitle("Сайт працює")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Вимкнути", stop).build())
            .build())
        try {
            if (server == null) {
                server = SiteServer("127.0.0.1", store).apply { start() }
                networkManager.registerDefaultNetworkCallback(networkCallback)
            }
            lanEnabled = intent?.getBooleanExtra(LAN, false) == true
            privateEnabled = intent?.getBooleanExtra(PRIVATE, false) == true
            val requestedPublic = intent?.getBooleanExtra(PUBLIC, false) == true
            val reloadTunnel = requestedPublic != publicEnabled || intent?.getBooleanExtra(RELOAD_TUNNEL, false) == true
            publicEnabled = requestedPublic
            updateBindings()
            if (reloadTunnel) restartTunnel()
        } catch (_: Exception) {
            state.value = ServerState(error = "Не вдалося відкрити порт ${SiteServer.PORT}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun updateBindings() {
        val lanHost = if (lanEnabled) address { it.name.startsWith("wlan") } else null
        val privateHost = if (privateEnabled) address({ it.name.startsWith("tun") }, ::isTailnetAddress) else null
        if (lanHost != boundLanHost) {
            lanServer?.stop()
            lanServer = bind(lanHost)
            boundLanHost = lanHost.takeIf { lanServer != null }
        }
        if (privateHost != boundPrivateHost) {
            privateServer?.stop()
            privateServer = bind(privateHost)
            boundPrivateHost = privateHost.takeIf { privateServer != null }
        }
        state.update { current ->
            current.copy(
                address = url(if (lanServer != null) lanHost.orEmpty() else "127.0.0.1"),
                privateAddress = if (privateServer != null) url(privateHost.orEmpty()) else "",
                started = current.started.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
                error = when {
                    lanEnabled && lanServer == null -> "Локальна мережа недоступна"
                    privateEnabled && privateServer == null -> "Під’єднайте офіційний клієнт Tailscale"
                    else -> ""
                },
            )
        }
    }

    private fun bind(host: String?): SiteServer? =
        host?.let { runCatching { SiteServer(it, store).apply { start() } }.getOrNull() }

    private fun restartTunnel() {
        val previous = tunnelJob
        previous?.cancel()
        state.update { it.copy(tunnel = if (publicEnabled) TunnelState("Перепідключення ngrok") else TunnelState()) }
        tunnelJob = scope.launch {
            previous?.join()
            if (!publicEnabled) return@launch
            val token = withContext(Dispatchers.IO) { runCatching { TunnelToken(this@SiteService).read() }.getOrNull() }
            if (token == null) {
                state.update { it.copy(tunnel = TunnelState("Додайте токен ngrok")) }
                return@launch
            }
            val currentJob = coroutineContext.job
            runTunnel(token) { result ->
                if (currentJob.isActive) state.update { it.copy(tunnel = result) }
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshNetwork)
        runCatching { networkManager.unregisterNetworkCallback(networkCallback) }
        scope.cancel()
        privateServer?.stop()
        lanServer?.stop()
        server?.stop()
        server = null
        state.value = ServerState(error = state.value.error)
        super.onDestroy()
    }

    private fun url(host: String) = "http://$host:${SiteServer.PORT}"

    private fun isTailnetAddress(address: String): Boolean {
        val octets = address.split('.')
        return octets.firstOrNull() == "100" && (octets.getOrNull(1)?.toIntOrNull() ?: -1) in 64..127
    }

    companion object {
        private const val STOP = "ua.phonewebsite.STOP"
        const val LAN = "lan"
        const val PUBLIC = "public"
        const val PRIVATE = "private"
        const val RELOAD_TUNNEL = "reloadTunnel"
        private val state = MutableStateFlow(ServerState())
        val status = state.asStateFlow()

        private fun address(filter: (NetworkInterface) -> Boolean): String? = address(filter) { true }

        private fun address(filter: (NetworkInterface) -> Boolean, allowed: (String) -> Boolean): String? =
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && filter(it) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .firstOrNull(allowed)
    }
}
