package com.seif.wassel

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/* ================= Link layer: hotspot host + programmatic join ================= */

/** What the QR carries from the receiving (hosting) phone to the sender. */
data class LinkPayload(val ssid: String, val pass: String, val ip: String, val port: Int, val name: String) {
    fun encode(): String = JSONObject().put("v", 1).put("ssid", ssid).put("pass", pass).put("ip", ip).put("port", port).put("name", name).toString()
    companion object {
        fun decode(s: String): LinkPayload? = try {
            val o = JSONObject(s.trim())
            if (!o.has("ssid")) null else LinkPayload(o.getString("ssid"), o.optString("pass", ""), o.optString("ip", ""), o.getInt("port"), o.optString("name", ""))
        } catch (e: Throwable) { null }
    }
}

class LinkFail(val stage: String, detail: String = "") : Exception("$stage: $detail")

object Link {

    fun locationOn(ctx: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            lm.isLocationEnabled
        } else Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.LOCATION_MODE) != Settings.Secure.LOCATION_MODE_OFF
    } catch (e: Throwable) { true }

    fun locationSettingsIntent() = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)

    /** First site-local IPv4 of a Wi-Fi-ish interface, preferring AP/p2p/wlan interfaces. */
    fun localIp(): String? {
        val out = ArrayList<Pair<String, String>>() // ifname to ip
        try {
            val ifs = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in ifs) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) out.add(ni.name to a.hostAddress!!)
                }
            }
        } catch (e: Throwable) { return null }
        return (out.firstOrNull { it.first.startsWith("ap") || it.first.startsWith("p2p") || it.first.startsWith("wlan") || it.first.startsWith("swlan") } ?: out.firstOrNull())?.second
    }

    /* ---------------- host side: LocalOnlyHotspot ---------------- */

    class Host(private val ctx: Context) {
        private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
        private var closed = false

        /** Blocks the calling thread until the hotspot is up; returns ssid/pass. */
        fun start(timeoutMs: Long = 25_000): Pair<String, String> {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val q = ArrayBlockingQueue<Any>(1)
            try {
                wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) { reservation = res; q.offer(res) }
                    override fun onStopped() { if (!closed) q.offer(LinkFail("hotspot", "stopped")) }
                    override fun onFailed(reason: Int) { q.offer(LinkFail("hotspot", "reason=$reason")) }
                }, Handler(Looper.getMainLooper()))
            } catch (se: SecurityException) {
                throw LinkFail("hotspot_perm", se.message ?: "")
            } catch (e: Throwable) {
                throw LinkFail("hotspot", e.message ?: e.javaClass.simpleName)
            }
            val r = q.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: run { close(); throw LinkFail("hotspot_timeout") }
            if (r is LinkFail) throw r
            val res = r as WifiManager.LocalOnlyHotspotReservation
            val ssid: String
            val pass: String
            if (Build.VERSION.SDK_INT >= 30) {
                val c = res.softApConfiguration ?: throw LinkFail("hotspot", "no config")
                ssid = c.ssid ?: throw LinkFail("hotspot", "no ssid")
                pass = c.passphrase ?: ""
            } else {
                @Suppress("DEPRECATION") val c = res.wifiConfiguration ?: throw LinkFail("hotspot", "no config")
                ssid = c.SSID?.removeSurrounding("\"") ?: throw LinkFail("hotspot", "no ssid")
                pass = c.preSharedKey?.removeSurrounding("\"") ?: ""
            }
            return ssid to pass
        }

        fun close() {
            closed = true
            try { reservation?.close() } catch (e: Throwable) {}
        }
    }

    /* ---------------- joiner side ---------------- */

    class Join(private val ctx: Context) {
        private var cm: ConnectivityManager? = null
        private var cb: ConnectivityManager.NetworkCallback? = null
        private var legacyNetId = -1
        var network: Network? = null
            private set

        /** Blocks until joined (or fails). Returns the Network to build sockets from. */
        fun join(p: LinkPayload, timeoutMs: Long = 40_000): Network {
            cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            return if (Build.VERSION.SDK_INT >= 29) joinSpecifier(p, timeoutMs) else joinLegacy(p, timeoutMs)
        }

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
        private fun joinSpecifier(p: LinkPayload, timeoutMs: Long): Network {
            val spec = WifiNetworkSpecifier.Builder().setSsid(p.ssid).apply { if (p.pass.isNotEmpty()) setWpa2Passphrase(p.pass) }.build()
            val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
            val q = ArrayBlockingQueue<Any>(1)
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) { network = n; q.offer(n) }
                override fun onUnavailable() { q.offer(LinkFail("join", "unavailable")) }
                override fun onLost(n: Network) { q.offer(LinkFail("join", "lost")) }
            }
            cb = callback
            try {
                cm!!.requestNetwork(req, callback, timeoutMs.toInt())
            } catch (se: SecurityException) { throw LinkFail("join_perm", se.message ?: "") }
            val r = q.poll(timeoutMs + 5_000, TimeUnit.MILLISECONDS) ?: throw LinkFail("join_timeout")
            if (r is LinkFail) throw r
            return r as Network
        }

        @Suppress("DEPRECATION")
        private fun joinLegacy(p: LinkPayload, timeoutMs: Long): Network {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled) wm.isWifiEnabled = true
            val conf = WifiConfiguration()
            conf.SSID = "\"" + p.ssid + "\""
            if (p.pass.isNotEmpty()) {
                conf.preSharedKey = "\"" + p.pass + "\""
                conf.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
            } else conf.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
            try {
                legacyNetId = wm.addNetwork(conf)
                if (legacyNetId < 0) throw LinkFail("join", "addNetwork failed")
                wm.disconnect()
                if (!wm.enableNetwork(legacyNetId, true)) throw LinkFail("join", "enableNetwork failed")
                wm.reconnect()
            } catch (se: SecurityException) { throw LinkFail("join_perm", se.message ?: "") }
            val cm = cm!!
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val n = cm.allNetworks.firstOrNull {
                    val c = cm.getNetworkCapabilities(it)
                    c?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                }
                if (n != null) {
                    val info = wm.connectionInfo
                    if (info != null && info.networkId == legacyNetId && info.ipAddress != 0) {
                        network = n
                        cm.bindProcessToNetwork(n)
                        return n
                    }
                }
                Thread.sleep(400)
            }
            throw LinkFail("join_timeout")
        }

        /** Socket routed over the joined Wi-Fi network (never mobile data). */
        fun socket(): Socket {
            val n = network ?: return Socket()
            return try {
                n.socketFactory.createSocket() as Socket
            } catch (e: Throwable) { Socket() }
        }

        fun release() {
            try { cb?.let { cm?.unregisterNetworkCallback(it) } } catch (e: Throwable) {}
            if (legacyNetId >= 0 && Build.VERSION.SDK_INT < 29) {
                try {
                    @Suppress("DEPRECATION") val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    wm.removeNetwork(legacyNetId)
                    @Suppress("DEPRECATION") wm.reconnect()
                } catch (e: Throwable) {}
            }
            try { if (Build.VERSION.SDK_INT < 29) cm?.bindProcessToNetwork(null) } catch (e: Throwable) {}
        }
    }
}
