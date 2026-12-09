package ua.phonewebsite

import android.app.*
import android.content.Intent
import android.os.IBinder
import android.net.ConnectivityManager
import android.net.Network
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.os.SystemClock
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    private val refreshBindings = Runnable { if (server != null) updateBindings() }
    private val refreshNetwork = Runnable {
        if (server != null) {
            updateBindings()
            restartTunnel()
        }
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = scheduleRebind()
        private fun refresh() {
            handler.removeCallbacks(refreshNetwork)
            handler.postDelayed(refreshNetwork, 400)
        }
    }
    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleRebind()
        override fun onLost(network: Network) = scheduleRebind()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = scheduleRebind()
    }
    private val store by lazy { SiteStore.get(this) }

    private fun scheduleRebind() {
        handler.removeCallbacks(refreshBindings)
        handler.postDelayed(refreshBindings, 400)
    }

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
                server = openServer("127.0.0.1")
                networkManager.registerDefaultNetworkCallback(networkCallback)
                networkManager.registerNetworkCallback(
                    NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                    wifiCallback,
                )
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
        val lanHost = if (lanEnabled) wifiAddress() else null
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

    private fun bind(host: String?): SiteServer? = host?.let { runCatching { openServer(it) }.getOrNull() }

    private fun openServer(host: String): SiteServer =
        SiteServer(host, store.builds, store::publication, store::record, store::totalViews).apply {
            try {
                start()
            } catch (error: Exception) {
                stop()
                throw error
            }
        }

    private fun restartTunnel() {
        tunnelJob?.cancel()
        state.update { it.copy(tunnel = if (publicEnabled) TunnelState("Перепідключення ngrok") else TunnelState()) }
        if (!publicEnabled) {
            tunnelJob = null
            return
        }
        tunnelJob = scope.launch {
            // Keep ownership until the old native session has actually closed, even across service restarts.
            tunnelMutex.withLock {
                val token = withContext(Dispatchers.IO) {
                    runCatching { TunnelToken(this@SiteService).read() }.getOrNull()
                }
                if (token == null) {
                    state.update { it.copy(tunnel = TunnelState("Додайте токен ngrok")) }
                    return@withLock
                }
                val currentJob = coroutineContext.job
                runTunnel(token) { result ->
                    if (currentJob.isActive) state.update { it.copy(tunnel = result) }
                }
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshBindings)
        handler.removeCallbacks(refreshNetwork)
        runCatching { networkManager.unregisterNetworkCallback(networkCallback) }
        runCatching { networkManager.unregisterNetworkCallback(wifiCallback) }
        scope.cancel()
        privateServer?.stop()
        lanServer?.stop()
        server?.stop()
        server = null
        state.value = ServerState(error = state.value.error)
        super.onDestroy()
    }

    private fun wifiAddress(): String? {
        val addresses = networkManager.allNetworks
            .filter { network ->
                networkManager.getNetworkCapabilities(network)
                    ?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true
            }
            .flatMap { network -> networkManager.getLinkProperties(network)?.linkAddresses.orEmpty() }
            .map { it.address }.filterIsInstance<Inet4Address>()
            .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress }
        return boundLanHost?.takeIf { it in addresses } ?: addresses.firstOrNull()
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
        private val tunnelMutex = Mutex()
        private val state = MutableStateFlow(ServerState())
        val status = state.asStateFlow()

        private fun address(filter: (NetworkInterface) -> Boolean, allowed: (String) -> Boolean): String? =
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && filter(it) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .firstOrNull(allowed)
    }
}
