package com.expiation.robotagent.core

/**
 * E10: the head unit's own Wi-Fi link, read by the app from Android's WifiManager. Signal and
 * band only: never the network's name, never a password. On 2026-11-09 the head unit read
 * -76 to -78 dBm on 5 GHz in a hallway and dropped off Wi-Fi twice (the navigation computer stayed on).
 *
 * In `GET /v1/state` and the stream as `wifi.rssi`, `wifi.mhz`, `wifi.weak`, next to the Wi-Fi
 * setup fields already in `wifi`. The phone reads exactly these names.
 */
data class HeadWifi(
    /** dBm, or null when not connected or unknown. */
    val rssi: Int? = null,
    /** The channel's frequency in MHz (2412…, 5180…), or null. */
    val mhz: Int? = null,
) {
    /** A measured weak signal. Unknown isn't weak: the phone reading this is on some network. */
    fun weak(t: Tuning): Boolean = rssi != null && rssi <= t.wifiWeakRssi

    /** For the engineering view: "-76 dBm · 5 GHz · WEAK". [weak] as the state says. */
    fun shown(weak: Boolean): String {
        val r = rssi ?: return "not connected"
        val band = when (mhz) {
            null -> null
            in 2_400..2_500 -> "2.4 GHz"
            in 4_900..5_900 -> "5 GHz"
            in 5_925..7_125 -> "6 GHz"
            else -> "$mhz MHz"
        }
        return listOfNotNull("$r dBm", band, "WEAK".takeIf { weak }).joinToString(" · ")
    }

    companion object {
        /**
         * From WifiManager's connection info: [rssi] is -127 (`INVALID_RSSI`) when not connected,
         * [mhz] -1 when unknown. Anything outside a real reading becomes null.
         */
        fun of(connected: Boolean, rssi: Int, mhz: Int): HeadWifi {
            if (!connected) return HeadWifi()
            return HeadWifi(rssi.takeIf { it in -126..-1 }, mhz.takeIf { it in 2_000..7_200 })
        }
    }
}
