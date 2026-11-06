package dev.omalauncher.pp.widgets.runtime

import dev.omalauncher.pp.LanAddress
import dev.omalauncher.pp.widgets.lang.Lst
import dev.omalauncher.pp.widgets.lang.Null
import dev.omalauncher.pp.widgets.lang.Num
import dev.omalauncher.pp.widgets.lang.Obj
import dev.omalauncher.pp.widgets.lang.Str
import dev.omalauncher.pp.widgets.lang.Value
import dev.omalauncher.pp.widgets.lang.bool
import kotlin.math.roundToInt

/**
 * What [Connectivity] read of the phone's connection, before it's a value: plain Kotlin, so what a widget sees for a
 * given connection is tested without a phone. [type] is the default network's transport, the one apps' traffic takes:
 * `wifi`, `cellular`, `ethernet`, `other` (Bluetooth tethering, USB, a VPN that doesn't say what it runs over) or `none`.
 */
internal data class NetworkLink(
    val type: String,
    val vpn: Boolean = false,
    val metered: Boolean = false,
    val validated: Boolean = false,
    val captive: Boolean = false,
    val downKbps: Int? = null,
    val upKbps: Int? = null,
    val wifi: WifiLink? = null,
    val addresses: List<LanAddress> = emptyList(),
) {
    val connected get() = type != NONE

    companion object {
        const val NONE = "none"
        const val CELLULAR = "cellular"
    }
}

/**
 * The Wi-Fi network the phone is connected to, as Android tells any app holding ACCESS_WIFI_STATE: each null where
 * it doesn't say. [ssid] is null unless Android shows it, which it does only to apps with the precise location.
 */
internal data class WifiLink(
    val rssi: Int? = null,
    val level: Int? = null,
    val frequency: Int? = null,
    val linkMbps: Int? = null,
    val standard: Int? = null,
    val ssid: String? = null,
)

internal object NetworkLevels {
    /** WifiInfo.INVALID_RSSI: what Wi-Fi reports with no signal to measure. */
    const val INVALID_RSSI = -127

    /**
     * The status bar's Wi-Fi thresholds by default (AOSP's config_wifiRssiLevelThresholds): below -88 dBm no bar, from -55
     * all four. Android 11+ has the phone's own in WifiManager.calculateSignalLevel; this is for Android 10, whose only
     * way, the static calculateSignalLevel(rssi, 5), cuts -100 to -55 in even steps and shows fewer bars than the phone.
     */
    private val WIFI_THRESHOLDS = intArrayOf(-88, -77, -66, -55)

    /** 0 to 4 bars for [rssi] in dBm, as the status bar shows them by default; null with no signal to measure. */
    fun wifiBars(rssi: Int): Int? {
        if (rssi <= INVALID_RSSI) return null
        return WIFI_THRESHOLDS.indexOfFirst { rssi < it }.takeIf { it >= 0 } ?: WIFI_THRESHOLDS.size
    }

    /** A [level] out of the phone's [max] bars (WifiManager.getMaxSignalLevel, 4 on most phones) as 0 to 4, like android.sim's. */
    fun scaleBars(
        level: Int,
        max: Int,
    ): Int = if (max <= 0 || max == 4) level.coerceIn(0, 4) else (level * 4.0 / max).roundToInt().coerceIn(0, 4)

    /** The band a channel at [mhz] is in, as Android's Wi-Fi settings name it; null for one it doesn't name. */
    fun band(mhz: Int?): String? =
        when (mhz) {
            null -> null
            in 2400..2500 -> "2.4 GHz"
            in 4900..5899 -> "5 GHz"
            in 5925..7125 -> "6 GHz"
            in 57000..71000 -> "60 GHz"
            else -> null
        }

    /**
     * The Wi-Fi generation's name for ScanResult's WIFI_STANDARD_* [code] (Android 11+): 802.11n is Wi-Fi 4, ac 5, ax 6
     * (6E on the 6 GHz band, which only it has), be 7, ad WiGig. Null for a/b/g, which never got a number, and unknown.
     */
    fun standard(
        code: Int?,
        mhz: Int?,
    ): String? =
        when (code) {
            4 -> "Wi-Fi 4"
            5 -> "Wi-Fi 5"
            6 -> if (band(mhz) == "6 GHz") "Wi-Fi 6E" else "Wi-Fi 6"
            7 -> "WiGig"
            8 -> "Wi-Fi 7"
            else -> null
        }

    /** What WifiInfo.getSSID gives, as a widget shows it: without its quotes, null where Android hides it. */
    fun ssid(raw: String?): String? {
        val s = raw?.takeUnless { it == UNKNOWN_SSID }?.removeSurrounding("\"")
        return s?.takeIf { it.isNotBlank() && it != UNKNOWN_SSID }
    }

    /** WifiManager.UNKNOWN_SSID: what an app without the precise location gets for the network's name. */
    private const val UNKNOWN_SSID = "<unknown ssid>"

    /**
     * android.network's connection fields, besides the byte counters: [sim] is android.sim's value, which `cellular` takes
     * its bars and carrier from while the phone is on mobile data, and null otherwise.
     */
    fun fields(
        link: NetworkLink,
        sim: Value?,
    ): Map<String, Value> {
        fun num(v: Int?): Value = v?.let { Num(it.toDouble()) } ?: Null
        val wifi =
            link.wifi?.let { w ->
                Obj(
                    mapOf(
                        "level" to num(w.level),
                        "rssi" to num(w.rssi),
                        "frequency" to num(w.frequency),
                        "band" to (band(w.frequency)?.let(::Str) ?: Null),
                        "standard" to (standard(w.standard, w.frequency)?.let(::Str) ?: Null),
                        "linkMbps" to num(w.linkMbps),
                        "ssid" to (w.ssid?.let(::Str) ?: Null),
                    ),
                )
            } ?: Null
        val simFields = (sim as? Obj)?.fields
        val cellular =
            if (link.type == NetworkLink.CELLULAR) {
                Obj(mapOf("level" to (simFields?.get("signal") ?: Null), "carrier" to (simFields?.get("carrier") ?: Null)))
            } else {
                Null
            }
        val addresses =
            link.addresses.map { a ->
                Obj(mapOf("iface" to Str(a.iface), "host" to Str(a.host), "ipv6" to bool(':' in a.host)))
            }
        return mapOf(
            "connected" to bool(link.connected),
            "type" to Str(link.type),
            "vpn" to bool(link.vpn),
            // Nothing to pay for, or to validate, without a network: false rather than null, so `if n.metered` reads plainly.
            "metered" to bool(link.connected && link.metered),
            "validated" to bool(link.connected && link.validated),
            "captive" to bool(link.connected && link.captive),
            "downKbps" to num(link.downKbps),
            "upKbps" to num(link.upKbps),
            "wifi" to wifi,
            "cellular" to cellular,
            "host" to (link.addresses.firstOrNull()?.host?.let(::Str) ?: Null),
            "addresses" to Lst(addresses),
        )
    }
}
