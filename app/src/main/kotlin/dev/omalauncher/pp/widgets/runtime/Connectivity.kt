package dev.omalauncher.pp.widgets.runtime

import android.content.Context
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import dev.omalauncher.pp.LocalNetwork
import dev.omalauncher.pp.registerNotExported
import dev.omalauncher.pp.widgets.lang.Null
import dev.omalauncher.pp.widgets.lang.Num
import dev.omalauncher.pp.widgets.lang.Obj
import dev.omalauncher.pp.widgets.lang.Value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform

/**
 * `source n = android.network`: the bytes the phone sent and received since it booted, which Omalauncher's owl 13 gave,
 * and in OmaLauncher++ the connection they go over: whether there is one, Wi-Fi, mobile data or Ethernet, through a VPN
 * or not, metered, with internet, and the Wi-Fi signal the status bar shows (upstream issue #235).
 *
 * All of it is what Android tells any app holding ACCESS_NETWORK_STATE and ACCESS_WIFI_STATE, both granted at install:
 * the Wi-Fi network's name needs the precise location, which this launcher doesn't ask for, so `ssid` is null; the
 * mobile network's type (LTE, 5G) needs the phone permission, so it's left out, as in [Sim].
 *
 * The connection is pushed: a default-network callback, one for Wi-Fi (which may be up while mobile data or a VPN is
 * the default) and Wi-Fi's RSSI broadcast, registered once however many widgets read it, while one shows. The counters
 * change with every packet, so they're read on each widget's own `every`, as they were when the whole source was polled.
 */
class Connectivity(
    private val context: Context,
    private val sim: Sim,
) {
    private val connectivity: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)
    private val wifiManager: WifiManager? = context.applicationContext.getSystemService(WifiManager::class.java)

    /**
     * The RSSI Wi-Fi last broadcast, while a flow listens: Wi-Fi sends it on every change, while the WifiInfo in the
     * network's capabilities may only be renewed as its other capabilities change. Null otherwise, and on losing Wi-Fi.
     */
    @Volatile private var broadcastRssi: Int? = null

    /** The whole value, read now, as Services.android gives it; widgets listen to [updates] instead. */
    fun value(): Value {
        val link = read()
        return Obj(counters() + NetworkLevels.fields(link, if (link.type == NetworkLink.CELLULAR) sim.value() else null))
    }

    /**
     * The connection's fields as they change, for every widget at once; [simUpdates] is android.sim's shared flow, which
     * `cellular` follows while the phone is on mobile data, and only then, so its listener isn't registered for nothing.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun links(simUpdates: Flow<Value>): Flow<Map<String, Value>> =
        changes()
            .conflate()
            // A network coming up calls back several times in a row (available, capabilities, link properties), and the
            // RSSI changes every few seconds: read at most once a PACE_MS, the latest.
            .transform {
                emit(read())
                delay(PACE_MS)
            }.flowOn(Dispatchers.IO)
            .distinctUntilChanged()
            .flatMapLatest { link ->
                if (link.type == NetworkLink.CELLULAR) simUpdates.map { NetworkLevels.fields(link, it) } else flowOf(NetworkLevels.fields(link, null))
            }.distinctUntilChanged()

    /**
     * What a widget reading the source every [every] seconds gets: [links] as they change, each with the counters read
     * then, and the counters again every [every] seconds. `uptime` comes with the counters, so a rate worked out from two
     * values stays right however close together a change of network put them.
     */
    fun updates(
        links: Flow<Map<String, Value>>,
        every: Double,
    ): Flow<Value> {
        val ms = (every * 1000).toLong().coerceAtLeast(MIN_EVERY_MS)
        val ticks =
            flow {
                var n = 0
                while (true) {
                    emit(n++)
                    delay(ms)
                }
            }
        return combine(links, ticks) { link, _ -> Obj(counters() + link) }
    }

    /** Each time something about the connection may have changed, and once at the start. */
    private fun changes(): Flow<Unit> =
        callbackFlow {
            val cm = connectivity
            if (cm == null) {
                trySend(Unit)
                awaitClose()
                return@callbackFlow
            }
            fun callback(onLost: () -> Unit = {}) =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        trySend(Unit)
                    }

                    override fun onLost(network: Network) {
                        onLost()
                        trySend(Unit)
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        caps: NetworkCapabilities,
                    ) {
                        trySend(Unit)
                    }

                    override fun onLinkPropertiesChanged(
                        network: Network,
                        properties: LinkProperties,
                    ) {
                        trySend(Unit)
                    }
                }
            val default = callback()
            // Wi-Fi joined while mobile data stays the default (no internet yet), or under a VPN, whose own capabilities
            // carry no WifiInfo: its signal is still the one to show. Without the internet capability, so a Wi-Fi that
            // only reaches a local device counts too.
            val wifi = callback(onLost = { broadcastRssi = null })
            val wifiRequest =
                NetworkRequest
                    .Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
            // Each on its own: Android allows an app 100 callbacks, and unregistering one that failed would throw.
            val registered =
                listOfNotNull(
                    default.takeIf { runCatching { cm.registerDefaultNetworkCallback(default) }.isSuccess },
                    wifi.takeIf { runCatching { cm.registerNetworkCallback(wifiRequest, wifi) }.isSuccess },
                )
            val rssi =
                runCatching {
                    context.registerNotExported(IntentFilter(WifiManager.RSSI_CHANGED_ACTION)) { intent ->
                        intent.getIntExtra(WifiManager.EXTRA_NEW_RSSI, NetworkLevels.INVALID_RSSI).takeIf { it > NetworkLevels.INVALID_RSSI }?.let { broadcastRssi = it }
                        trySend(Unit)
                    }
                }.getOrNull()
            trySend(Unit)
            awaitClose {
                registered.forEach { runCatching { cm.unregisterNetworkCallback(it) } }
                rssi?.let { runCatching { context.unregisterReceiver(it) } }
                // Nobody listens for it any more: a later value() would show an RSSI from whenever the last flow ended.
                broadcastRssi = null
            }
        }

    /**
     * Bytes sent and received since boot, as Android counts them for every app (no permission needed), with when they
     * were read: a widget's rate is the change in bytes over the change in [SystemClock.elapsedRealtime], whatever the
     * gap. A phone that doesn't keep a counter answers -1 for it, null here.
     */
    private fun counters(): Map<String, Value> {
        fun bytes(v: Long) = if (v == TrafficStats.UNSUPPORTED.toLong()) Null else Num(v.toDouble())
        return mapOf(
            "rx" to bytes(TrafficStats.getTotalRxBytes()),
            "tx" to bytes(TrafficStats.getTotalTxBytes()),
            "mobileRx" to bytes(TrafficStats.getMobileRxBytes()),
            "mobileTx" to bytes(TrafficStats.getMobileTxBytes()),
            "uptime" to Num(SystemClock.elapsedRealtime() / 1000.0),
        )
    }

    /** The connection as it is now. Binder calls and the interfaces' addresses: off the main thread where it can be. */
    private fun read(): NetworkLink {
        val cm = connectivity ?: return NetworkLink(NetworkLink.NONE)
        val caps = runCatching { cm.activeNetwork?.let(cm::getNetworkCapabilities) }.getOrNull() ?: return NetworkLink(NetworkLink.NONE)
        val type =
            when {
                // Under a VPN these are the networks it runs over, which Android adds to its capabilities.
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkLink.CELLULAR
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            }
        val notMetered =
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                (Build.VERSION.SDK_INT >= 30 && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED))
        return NetworkLink(
            type = type,
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            metered = !notMetered,
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            captive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            downKbps = caps.linkDownstreamBandwidthKbps.takeIf { it > 0 },
            upKbps = caps.linkUpstreamBandwidthKbps.takeIf { it > 0 },
            wifi = wifi(cm, caps),
            addresses = runCatching { LocalNetwork.lanAddresses() }.getOrDefault(emptyList()),
        )
    }

    /** The Wi-Fi network the phone is on, default or not; null without one. */
    private fun wifi(
        cm: ConnectivityManager,
        default: NetworkCapabilities,
    ): WifiLink? {
        val caps =
            default.takeIf { it.isWifi() }
                ?: runCatching {
                    // Wi-Fi under a VPN, or beside mobile data. getAllNetworks is deprecated in favour of callbacks, but a read
                    // made on its own, as value()'s, has only it to find a network that isn't the default.
                    @Suppress("DEPRECATION")
                    cm.allNetworks.firstNotNullOfOrNull { n -> cm.getNetworkCapabilities(n)?.takeIf { it.isWifi() } }
                }.getOrNull()
                ?: return null
        // Android 12+ puts the network's own WifiInfo in its capabilities, without what needs the location; before, only
        // WifiManager has it, for the one Wi-Fi network a phone then had.
        val info =
            (if (Build.VERSION.SDK_INT >= 31) caps.transportInfo as? WifiInfo else null)
                ?: runCatching {
                    @Suppress("DEPRECATION")
                    wifiManager?.connectionInfo
                }.getOrNull()
        val rssi =
            (broadcastRssi ?: info?.rssi)?.takeIf { it > NetworkLevels.INVALID_RSSI }
                ?: caps.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && it > NetworkLevels.INVALID_RSSI }
        return WifiLink(
            rssi = rssi,
            level = rssi?.let(::bars),
            frequency = info?.frequency?.takeIf { it > 0 },
            linkMbps = info?.linkSpeed?.takeIf { it > 0 },
            standard = if (Build.VERSION.SDK_INT >= 30) info?.wifiStandard?.takeIf { it > 0 } else null,
            ssid = NetworkLevels.ssid(info?.ssid),
        )
    }

    /** Wi-Fi itself, not a VPN over it: only Wi-Fi's own capabilities carry its WifiInfo and signal. */
    private fun NetworkCapabilities.isWifi() = hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !hasTransport(NetworkCapabilities.TRANSPORT_VPN)

    /** 0 to 4 bars for [rssi], as this phone's status bar draws them (its own thresholds, Android 11+). */
    private fun bars(rssi: Int): Int? {
        val wm = wifiManager
        if (Build.VERSION.SDK_INT >= 30 && wm != null) {
            runCatching { NetworkLevels.scaleBars(wm.calculateSignalLevel(rssi), wm.maxSignalLevel) }.getOrNull()?.let { return it }
        }
        return NetworkLevels.wifiBars(rssi)
    }

    private companion object {
        /** The least time between two reads of the connection, however often it calls back. */
        const val PACE_MS = 1_000L

        /** The counters' interval, as android sources are polled at most once a second. */
        const val MIN_EVERY_MS = 1_000L
    }
}
