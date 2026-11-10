package com.expiation.robotagent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.SystemClock
import android.provider.Settings
import com.expiation.robotagent.core.HeadWifi
import com.expiation.robotagent.core.WifiSetup

/** Current head-unit connection, kept locally for the robot screen rather than sent to phones. */
internal data class WifiConnection(val enabled:Boolean?=null,val connected:Boolean=false,val ssid:String?=null,val ip:String?=null) {
    val status:String get()=when {enabled==null->"Checking Wi-Fi…";connected->"Connected";enabled==false->"Wi-Fi off";else->"Not connected"}
    val network:String get()=if(connected) ssid ?: "Network name unavailable" else "No Wi-Fi network"
    val hint:String? get()=when {
        connected && ssid==null->"Android is hiding the network name. Open Manage Wi-Fi to check access."
        enabled==false->"Open Manage Wi-Fi to connect the robot."
        enabled==true && !connected->"Open Manage Wi-Fi and choose a network."
        else->null
    }
}

/**
 * R15, the head unit's side: list networks, join one, read back what it joined. Never logs a
 * network name or password.
 *
 * Android 11 lets an ordinary app add a network only by asking: [addLegacy] works for a device
 * owner or system app and returns -1 for us otherwise, and then [askIntent] opens Android's
 * own "save this network?" dialog for the person at the screen. Both are runbook row AC4.
 */
class WifiHead(context: Context) {
    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(WifiManager::class.java)

    /** Without it, Android hides network names: no list, and joins can't be checked by name. */
    fun canReadNames() = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    val wifiOn: Boolean get() = wm.isWifiEnabled

    /** Networks in range, strongest first. Empty without the location permission. */
    @Suppress("DEPRECATION")
    fun scan(): List<String> {
        if (!canReadNames()) return emptyList()
        runCatching { wm.startScan() } // throttled by Android; the last results still come back
        return wm.scanResults.orEmpty().filter { it.SSID.isNotBlank() }.sortedByDescending { it.level }.map { it.SSID }.distinct()
    }

    /** The network the head unit is on now: (name or null if hidden from us, address or null). */
    @Suppress("DEPRECATION")
    fun current(): Pair<String?, String?> {
        val info = wm.connectionInfo ?: return null to null
        val ssid = info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != WifiManager.UNKNOWN_SSID && it != "<unknown ssid>" }
        val ip = info.ipAddress.takeIf { it != 0 }?.let { "%d.%d.%d.%d".format(it and 0xff, it shr 8 and 0xff, it shr 16 and 0xff, it shr 24 and 0xff) }
        return ssid to ip
    }

    /** Read association and an assigned address, without requiring internet validation. */
    @Suppress("DEPRECATION")
    internal fun connection():WifiConnection = try {
        val enabled=wm.isWifiEnabled
        val info=if(enabled) wm.connectionInfo else null
        val name=info?.ssid?.removeSurrounding("\"")?.takeIf {it.isNotBlank() && it!=WifiManager.UNKNOWN_SSID && it!="<unknown ssid>"}
        val ip=info?.ipAddress?.takeIf {it!=0}?.let { "%d.%d.%d.%d".format(it and 0xff,it shr 8 and 0xff,it shr 16 and 0xff,it shr 24 and 0xff) }
        val connected=info?.supplicantState==SupplicantState.COMPLETED && ip!=null
        WifiConnection(enabled,connected,name.takeIf {connected},ip.takeIf {connected})
    } catch (_:Exception) { WifiConnection() }

    /** Android's actual address prefix, including wider guest networks such as /22. */
    internal fun prefixLength(ip:String?):Int? = try {
        val cm=ctx.getSystemService(ConnectivityManager::class.java)
        cm.allNetworks.asSequence().filter {cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true}
            .mapNotNull {cm.getLinkProperties(it)}.flatMap {it.linkAddresses.asSequence()}
            .firstOrNull {it.address.hostAddress==ip}?.prefixLength
    } catch (_:Exception) {null}

    /** E10: this head unit's signal and band, for the state. Reads no network name. Never throws. */
    @Suppress("DEPRECATION")
    fun signal(): HeadWifi = try {
        val info = if (wm.isWifiEnabled) wm.connectionInfo else null
        if (info == null) HeadWifi()
        else HeadWifi.of(connected = info.supplicantState == SupplicantState.COMPLETED, rssi = info.rssi, mhz = info.frequency)
    } catch (_: Throwable) { HeadWifi() }

    /** The old way: works for a device owner or system app on Android 11, otherwise -1. */
    @Suppress("DEPRECATION")
    fun addLegacy(ssid: String, password: String): Int {
        val conf = WifiConfiguration().apply { SSID = "\"$ssid\""; preSharedKey = "\"$password\"" }
        val id = runCatching { wm.addNetwork(conf) }.getOrDefault(-1)
        if (id != -1) { wm.disconnect(); wm.enableNetwork(id, true); wm.reconnect() }
        return id
    }

    /** Android 11's dialog asking the person at the screen to save and join the network. */
    fun askIntent(ssid: String, password: String): Intent {
        val s = WifiNetworkSuggestion.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
        return Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(s))
    }

    fun canAsk(i: Intent) = i.resolveActivity(ctx.packageManager) != null

    /** Blocks (call off the main thread) until joined to [ssid] with an address, or [timeoutMs]. */
    @Suppress("DEPRECATION")
    fun waitFor(ssid: String, netId: Int?, timeoutMs: Long = 30_000): WifiSetup.Head {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            val (name, ip) = current()
            val onIt = name == ssid || (netId != null && wm.connectionInfo?.networkId == netId)
            if (onIt && ip != null) return WifiSetup.Head(true, "Joined", ssid = name ?: ssid.takeIf { netId != null }, ip = ip)
            SystemClock.sleep(500)
        }
        val (name, ip) = current()
        return when {
            name == null && ip != null && !canReadNames() ->
                WifiSetup.Head(true, "On a network, but its name is hidden without the location permission", ssid = null, ip = ip)
            else -> WifiSetup.Head(false, "Didn't join within ${timeoutMs / 1000} s. Check the password")
        }
    }
}
