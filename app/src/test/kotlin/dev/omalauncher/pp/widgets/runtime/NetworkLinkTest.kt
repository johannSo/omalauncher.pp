package dev.omalauncher.pp.widgets.runtime

import dev.omalauncher.pp.LanAddress
import dev.omalauncher.pp.widgets.lang.FALSE
import dev.omalauncher.pp.widgets.lang.Lst
import dev.omalauncher.pp.widgets.lang.Null
import dev.omalauncher.pp.widgets.lang.Num
import dev.omalauncher.pp.widgets.lang.Obj
import dev.omalauncher.pp.widgets.lang.Str
import dev.omalauncher.pp.widgets.lang.TRUE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class NetworkLinkTest {
    @Test fun barsFollowTheStatusBarsDefaultThresholds() {
        assertNull(NetworkLevels.wifiBars(-127))
        assertNull(NetworkLevels.wifiBars(-200))
        assertEquals(0, NetworkLevels.wifiBars(-89))
        assertEquals(1, NetworkLevels.wifiBars(-88))
        assertEquals(1, NetworkLevels.wifiBars(-78))
        assertEquals(2, NetworkLevels.wifiBars(-77))
        assertEquals(3, NetworkLevels.wifiBars(-60))
        assertEquals(4, NetworkLevels.wifiBars(-55))
        assertEquals(4, NetworkLevels.wifiBars(-30))
    }

    /** A phone with more bars than four still reads 0 to 4, like android.sim's signal. */
    @Test fun barsScaleToFour() {
        assertEquals(3, NetworkLevels.scaleBars(3, 4))
        assertEquals(0, NetworkLevels.scaleBars(0, 5))
        assertEquals(2, NetworkLevels.scaleBars(3, 6))
        assertEquals(4, NetworkLevels.scaleBars(5, 5))
        assertEquals(4, NetworkLevels.scaleBars(7, 5))
    }

    @Test fun bandsByFrequency() {
        assertEquals("2.4 GHz", NetworkLevels.band(2412))
        assertEquals("2.4 GHz", NetworkLevels.band(2484))
        assertEquals("5 GHz", NetworkLevels.band(5180))
        assertEquals("5 GHz", NetworkLevels.band(5825))
        assertEquals("6 GHz", NetworkLevels.band(5955))
        assertEquals("6 GHz", NetworkLevels.band(7115))
        assertEquals("60 GHz", NetworkLevels.band(60480))
        assertNull(NetworkLevels.band(-1))
        assertNull(NetworkLevels.band(null))
    }

    @Test fun standardsByGeneration() {
        assertEquals("Wi-Fi 4", NetworkLevels.standard(4, 2412))
        assertEquals("Wi-Fi 5", NetworkLevels.standard(5, 5180))
        assertEquals("Wi-Fi 6", NetworkLevels.standard(6, 5180))
        assertEquals("Wi-Fi 6E", NetworkLevels.standard(6, 5955))
        assertEquals("Wi-Fi 7", NetworkLevels.standard(8, 5955))
        assertNull(NetworkLevels.standard(1, 2412))
        assertNull(NetworkLevels.standard(0, 2412))
        assertNull(NetworkLevels.standard(null, null))
    }

    /** Without the precise location Android names every network "<unknown ssid>": null, never that. */
    @Test fun hiddenSsidIsNull() {
        assertNull(NetworkLevels.ssid("<unknown ssid>"))
        assertNull(NetworkLevels.ssid("\"<unknown ssid>\""))
        assertNull(NetworkLevels.ssid(""))
        assertNull(NetworkLevels.ssid(null))
        assertEquals("home", NetworkLevels.ssid("\"home\""))
    }

    @Test fun noNetworkReadsPlainly() {
        val f = NetworkLevels.fields(NetworkLink(NetworkLink.NONE, metered = true), null)
        assertEquals(FALSE, f["connected"])
        assertEquals(Str("none"), f["type"])
        assertEquals(FALSE, f["metered"])
        assertEquals(Null, f["wifi"])
        assertEquals(Null, f["cellular"])
        assertEquals(Null, f["host"])
        assertEquals(Lst(emptyList()), f["addresses"])
    }

    @Test fun wifiUnderAVpn() {
        val link =
            NetworkLink(
                type = "wifi",
                vpn = true,
                validated = true,
                downKbps = 50_000,
                wifi = WifiLink(rssi = -61, level = 3, frequency = 5955, linkMbps = 1201, standard = 6),
                addresses = listOf(LanAddress("wlan0", InetAddress.getByName("192.168.1.20")), LanAddress("tun0", InetAddress.getByName("100.64.0.2"))),
            )
        val f = NetworkLevels.fields(link, null)
        assertEquals(TRUE, f["connected"])
        assertEquals(TRUE, f["vpn"])
        assertEquals(Num(50_000.0), f["downKbps"])
        assertEquals(Null, f["upKbps"])
        assertEquals(Str("192.168.1.20"), f["host"])
        val w = (f["wifi"] as Obj).fields
        assertEquals(Num(3.0), w["level"])
        assertEquals(Num(-61.0), w["rssi"])
        assertEquals(Str("6 GHz"), w["band"])
        assertEquals(Str("Wi-Fi 6E"), w["standard"])
        assertEquals(Null, w["ssid"])
        assertEquals(Null, f["cellular"])
        val tun = ((f["addresses"] as Lst).items[1] as Obj).fields
        assertEquals(Str("tun0"), tun["iface"])
        assertEquals(FALSE, tun["ipv6"])
    }

    /** On mobile data `cellular` takes android.sim's bars and carrier. */
    @Test fun cellularFromTheSim() {
        val sim = Obj(mapOf("available" to TRUE, "present" to TRUE, "carrier" to Str("Telekom"), "signal" to Num(2.0)))
        val f = NetworkLevels.fields(NetworkLink(NetworkLink.CELLULAR, metered = true, validated = true), sim)
        val c = (f["cellular"] as Obj).fields
        assertEquals(Num(2.0), c["level"])
        assertEquals(Str("Telekom"), c["carrier"])
        assertEquals(TRUE, f["metered"])
        assertEquals(Null, f["wifi"])
        // Before android.sim's first value: the shape still, with nothing in it.
        assertEquals(Obj(mapOf("level" to Null, "carrier" to Null)), NetworkLevels.fields(NetworkLink(NetworkLink.CELLULAR), null)["cellular"])
    }
}
