package com.bsippel.yamaha.core

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class Found(val host: String, val name: String)

/**
 * Finds Yamaha receivers on the Wi-Fi: first by UPnP (SSDP), which is how the MusicCast app finds
 * them; if that finds nothing (some routers block it), by asking every address on the network.
 */
class Discovery(
    private val http: Http,
    private val bind: (DatagramSocket) -> Unit = {},
    /** Short timeouts: most addresses never answer. */
    private val sweepHttp: Http = http,
) {

    fun find(local: Inet4Address?, progress: (String) -> Unit = {}): List<Found> {
        progress("Looking for Yamaha receivers…")
        val viaSsdp = ssdp()
        if (viaSsdp.isNotEmpty() || local == null) return viaSsdp
        progress("Checking every address on your Wi-Fi…")
        return sweep(local)
    }

    fun ssdp(): List<Found> {
        val locations = linkedSetOf<String>()
        val socket = DatagramSocket()
        try {
            bind(socket)
            socket.soTimeout = 200
            val group = InetAddress.getByName("239.255.255.250")
            for (st in listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "ssdp:all")) {
                val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\nST: $st\r\n\r\n").toByteArray()
                socket.send(DatagramPacket(msg, msg.size, group, 1900))
            }
            val buf = ByteArray(4096)
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    val text = String(p.data, 0, p.length, Charsets.UTF_8)
                    Regex("(?im)^location:\\s*(\\S+)").find(text)?.let { locations += it.groupValues[1] }
                } catch (e: SocketTimeoutException) {
                }
            }
        } catch (e: Exception) {
        } finally {
            socket.close()
        }
        val out = linkedMapOf<String, Found>()
        for (loc in locations) {
            val host = runCatching { URL(loc).host }.getOrNull() ?: continue
            if (host in out) continue
            val xml = runCatching { http.get(loc) }.getOrNull() ?: continue
            if (!xml.contains("Yamaha", ignoreCase = true)) continue
            fun tag(t: String) = Regex("<$t>\\s*([^<]*?)\\s*</$t>").find(xml)?.groupValues?.get(1)?.ifBlank { null }
            val name = listOfNotNull(tag("friendlyName"), tag("modelName")?.let { "($it)" }).joinToString(" ")
            out[host] = Found(host, name.ifEmpty { "Yamaha receiver" })
        }
        return out.values.toList()
    }

    /** Asks each address on the /24 around [local] for MusicCast device info. */
    fun sweep(local: Inet4Address): List<Found> {
        val b = local.address
        val prefix = "${b[0].toInt() and 255}.${b[1].toInt() and 255}.${b[2].toInt() and 255}."
        val pool = Executors.newFixedThreadPool(48)
        val jobs = (1..254).map { i ->
            pool.submit(Callable {
                val host = prefix + i
                try {
                    val info = JSONObject(sweepHttp.get("http://$host/YamahaExtendedControl/v1/system/getDeviceInfo"))
                    if (info.optInt("response_code", -1) == 0) Found(host, info.optString("model_name", "Yamaha receiver"))
                    else null
                } catch (e: Exception) {
                    null
                }
            })
        }
        pool.shutdown()
        pool.awaitTermination(20, TimeUnit.SECONDS)
        pool.shutdownNow()
        return jobs.mapNotNull { runCatching { if (it.isDone) it.get() else null }.getOrNull() }
    }
}
