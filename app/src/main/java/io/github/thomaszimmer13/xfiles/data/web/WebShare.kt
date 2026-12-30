package io.github.thomaszimmer13.xfiles.data.web

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.data.prefs.PreferencesRepository
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import io.github.thomaszimmer13.xfiles.data.volumes.VolumeRepository
import io.github.thomaszimmer13.xfiles.domain.SortOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

data class WebShareState(
    val running: Boolean = false,
    /** « http://192.168.1.36:8080 ». */
    val address: String = "",
    val code: String = "",
    val clients: Int = 0,
    /** L'ordinateur peut ajouter, renommer et mettre à la corbeille. */
    val canWrite: Boolean = true,
    /** Pourquoi le partage n'a pas démarré, ou s'est arrêté tout seul. */
    val notice: Int? = null,
)

/**
 * « Accès depuis un ordinateur » : allumé et éteint à la main, seulement sur le Wi-Fi, un câble ou le partage de
 * connexion. S'arrête tout seul après une demi-heure sans visite, ou si le réseau change.
 */
class WebShare(
    private val app: Application,
    private val volumes: VolumeRepository,
    private val preferences: PreferencesRepository,
    private val transfer: LocalTransfer,
    private val trash: LocalTrash,
    private val findAddress: () -> InetAddress? = { localAddress(app) },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(WebShareState())
    val state: StateFlow<WebShareState> = _state.asStateFlow()

    private var server: WebServer? = null
    private var watch: Job? = null
    private var network: ConnectivityManager.NetworkCallback? = null
    @Volatile private var sort = SortOptions()

    init {
        scope.launch { preferences.sortOptions.collect { sort = it } }
        scope.launch { preferences.webCanWrite.collect { v -> _state.update { it.copy(canWrite = v) } } }
    }

    fun setCanWrite(value: Boolean) {
        scope.launch { preferences.setWebCanWrite(value) }
    }

    fun start() {
        scope.launch { startNow() }
    }

    @Synchronized
    private fun startNow() {
        if (server != null) return
        val address = findAddress()
        if (address == null) {
            _state.update { it.copy(notice = R.string.web_no_network) }
            return
        }
        val files = WebFiles({ volumes.volumeRoots() }, { sort.showHidden })
        val created = WebServer(
            address = address,
            code = WebServer.newCode(),
            files = files,
            page = WebPage({ id, args -> app.getString(id, *args) }, { sort }),
            transfer = transfer,
            trash = trash,
            canWrite = { _state.value.canWrite },
            onChange = { server?.let { s -> _state.update { it.copy(clients = s.clients) } } },
        )
        try {
            created.start()
        } catch (_: java.io.IOException) {
            _state.update { it.copy(notice = R.string.web_cannot_start) }
            return
        }
        server = created
        _state.update { it.copy(running = true, address = "http://${address.hostAddress}:${created.port}", code = created.code, clients = 0, notice = null) }
        WebShareService.start(app)
        followNetwork(address)
        watch = scope.launch {
            while (true) {
                delay(CHECK_MS)
                if (!created.isBusy && System.currentTimeMillis() - created.lastActivity > IDLE_MS) {
                    stop(R.string.web_stopped_idle)
                    return@launch
                }
            }
        }
    }

    @Synchronized
    fun stop(notice: Int? = null) {
        val running = server ?: return
        server = null
        watch?.cancel()
        network?.let { callback -> runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) } }
        network = null
        _state.update { it.copy(running = false, address = "", code = "", clients = 0, notice = notice) }
        scope.launch { running.stop() }
    }

    /** Nouvelle adresse ou Wi-Fi coupé : l'adresse annoncée ne répondrait plus. */
    private fun followNetwork(address: InetAddress) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) = check()
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = check()

            private fun check() {
                scope.launch {
                    // Un changement de borne coupe un instant : on ne s'arrête que si l'adresse a vraiment disparu.
                    delay(3_000)
                    val still = runCatching { NetworkInterface.getByInetAddress(address) != null }.getOrDefault(false)
                    if (!still) stop(R.string.web_stopped_network)
                }
            }
        }
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback)
            network = callback
        }
    }

    suspend fun awaitStopped() = state.first { !it.running }

    companion object {
        private const val CHECK_MS = 30_000L
        private const val IDLE_MS = 30 * 60_000L

        /** Adresse du téléphone sur le Wi-Fi ou le câble, sinon sur son propre partage de connexion ; jamais le réseau mobile ni un VPN. */
        fun localAddress(app: Application): InetAddress? {
            val manager = app.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            val networks = runCatching { manager.allNetworks.toList() }.getOrDefault(emptyList())
            for (network in networks) {
                val capabilities = manager.getNetworkCapabilities(network) ?: continue
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
                manager.getLinkProperties(network)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.let { return it }
            }
            return runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && Regex("^(ap|swlan|softap|wlan|rndis|usb)\\d*.*").matches(it.name) }
                    .flatMap { it.inetAddresses.toList() }
                    .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            }.getOrNull()
        }
    }
}
