package com.bsippel.netscan.scan

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * UPnP discovery: TVs, Sonos, routers, game consoles and media servers answer
 * an SSDP "M-SEARCH" and link to an XML description with make and model.
 */
class Ssdp(private val env: NetEnv) {

    fun scan(): Map<String, List<UpnpInfo>> {
        val locations = linkedMapOf<String, String?>()  // location URL -> SERVER header
        val socket = DatagramSocket()
        try {
            env.bind(socket)
            socket.soTimeout = 150
            val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\nST: ssdp:all\r\n\r\n").toByteArray()
            val group = InetAddress.getByName("239.255.255.250")
            repeat(2) { socket.send(DatagramPacket(msg, msg.size, group, 1900)) }
            val buf = ByteArray(4096)
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    val headers = parseHeaders(String(p.data, 0, p.length, Charsets.UTF_8))
                    headers["location"]?.let { locations.putIfAbsent(it, headers["server"]) }
                } catch (e: SocketTimeoutException) {
                }
            }
        } catch (e: Exception) {
        } finally {
            socket.close()
        }

        val out = mutableMapOf<String, MutableList<UpnpInfo>>()
        val pool = Executors.newFixedThreadPool(8)
        val futures = locations.map { (loc, server) -> pool.submit<Pair<String, UpnpInfo>?> { fetch(loc, server) } }
        pool.shutdown()
        pool.awaitTermination(8, TimeUnit.SECONDS)
        for (f in futures) {
            val r = runCatching { if (f.isDone) f.get() else null }.getOrNull() ?: continue
            val list = out.getOrPut(r.first) { mutableListOf() }
            if (list.none { it.friendlyName == r.second.friendlyName && it.modelName == r.second.modelName }) list += r.second
        }
        return out
    }

    private fun fetch(location: String, server: String?): Pair<String, UpnpInfo>? = try {
        val url = URL(location)
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 2000
        conn.readTimeout = 2000
        val xml = conn.inputStream.use { it.readBytes().take(200_000).toByteArray().toString(Charsets.UTF_8) }
        url.host to parseDescription(xml, server)
    } catch (e: Exception) {
        null
    }

    companion object {
        fun parseHeaders(response: String): Map<String, String> =
            response.split("\r\n", "\n").drop(1).mapNotNull { line ->
                val i = line.indexOf(':')
                if (i <= 0) null else line.substring(0, i).trim().lowercase() to line.substring(i + 1).trim()
            }.toMap()

        /** Pulls the root device's fields out of a UPnP description (simple and tolerant on purpose). */
        fun parseDescription(xml: String, server: String?): UpnpInfo {
            val device = Regex("<device>(.*)", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: xml
            fun tag(t: String) = Regex("<$t>\\s*([^<]*?)\\s*</$t>").find(device)?.groupValues?.get(1)
                ?.let { unescape(it) }?.ifBlank { null }
            return UpnpInfo(tag("friendlyName"), tag("manufacturer"), tag("modelName"),
                tag("modelDescription"), tag("deviceType"), server)
        }

        private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
    }
}
