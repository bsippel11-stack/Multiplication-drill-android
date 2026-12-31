package com.bsippel.sonos

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

/** One Sonos speaker on the network. */
data class Speaker(val room: String, val model: String, val ip: String, val udn: String) {
    fun label(): String = room.ifBlank { ip }
}

/**
 * Finds Sonos speakers over SSDP and controls them through the local UPnP/SOAP API on port 1400
 * (the same one the Sonos app and SoCo/node-sonos use). All on the home Wi-Fi; no cloud, no account.
 */
object Sonos {
    const val PORT = 1400

    /** Sends an SSDP M-SEARCH, collects speakers, and reads each one's room name and model. */
    fun discover(timeoutMs: Int = 3000): List<Speaker> {
        val locations = linkedSetOf<String>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 200
                val group = InetAddress.getByName("239.255.255.250")
                fun search(st: String) {
                    val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                        "MX: 1\r\nST: $st\r\n\r\n").toByteArray()
                    repeat(2) { socket.send(DatagramPacket(msg, msg.size, group, 1900)) }
                }
                search("urn:schemas-upnp-org:device:ZonePlayer:1")
                search("ssdp:all")
                val buf = ByteArray(4096)
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        socket.receive(p)
                        val text = String(p.data, 0, p.length, Charsets.UTF_8)
                        val loc = headerValue(text, "location") ?: continue
                        if (loc.contains(":$PORT")) locations += loc
                    } catch (e: SocketTimeoutException) {
                    }
                }
            }
        }
        // Ask one speaker for the whole system's layout: that gives real room names, folds grouped
        // rooms and bonded stereo pairs into one entry each, and tells us the coordinator to talk to.
        val ips = locations.mapNotNull { runCatching { URL(it).host }.getOrNull() }.distinct()
        for (ip in ips) {
            val z = runCatching { zones(ip) }.getOrNull()
            if (!z.isNullOrEmpty()) return z
        }
        // Fallback (older systems, or topology blocked): describe each device directly.
        val seen = linkedMapOf<String, Speaker>()
        for (loc in locations) {
            val sp = runCatching { describe(loc) }.getOrNull() ?: continue
            seen.putIfAbsent(sp.udn.ifBlank { sp.ip }, sp)
        }
        return seen.values.sortedBy { it.label().lowercase() }
    }

    /** One entry per zone group — the coordinator we can actually play to. Satellites are left out. */
    private fun zones(ip: String): List<Speaker> {
        val resp = soap(ip, ZGT, "GetZoneGroupState", "")
        var blob = unescape(resp)
        if (!blob.contains("<ZoneGroupMember")) blob = unescape(blob)
        return parseTopology(blob)
    }

    /** Turns a GetZoneGroupState body into one Speaker per group (its coordinator). Pure, for testing. */
    fun parseTopology(blob: String): List<Speaker> {
        val members = HashMap<String, Speaker>()
        Regex("<ZoneGroupMember\\b([^>]*)>").findAll(blob).forEach { m ->
            val a = m.groupValues[1]
            val uuid = attr(a, "UUID") ?: return@forEach
            val loc = attr(a, "Location") ?: return@forEach
            val mip = runCatching { URL(loc).host }.getOrNull() ?: return@forEach
            members[uuid] = Speaker(attr(a, "ZoneName") ?: "", "Sonos", mip, uuid)
        }
        val coordinators = Regex("<ZoneGroup\\b[^>]*\\bCoordinator=\"([^\"]+)\"")
            .findAll(blob).map { it.groupValues[1] }.distinct().toList()
        return coordinators.mapNotNull { members[it] }.sortedBy { it.label().lowercase() }
    }

    private fun attr(attrs: String, name: String) =
        Regex("\\b$name=\"([^\"]*)\"").find(attrs)?.groupValues?.get(1)

    /** Reads a speaker's device description (room, model). Returns null if it isn't a Sonos. */
    private fun describe(location: String): Speaker? {
        val url = URL(location)
        val xml = httpGet(location, 2500)
        val room = tag(xml, "roomName") ?: ""
        val model = tag(xml, "displayName") ?: tag(xml, "modelName") ?: "Sonos"
        val manuf = tag(xml, "manufacturer") ?: ""
        val udn = (tag(xml, "UDN") ?: "").removePrefix("uuid:")
        if (!manuf.contains("Sonos", true) && !model.contains("Sonos", true) && room.isBlank()) return null
        return Speaker(room, model, url.host, udn)
    }

    // ---- control ----

    /**
     * Points the speaker at an audio URL and starts it. Sonos wants DIDL metadata alongside the URL,
     * and a never-ending stream must be flagged as radio (x-rincon-mp3radio://), or it refuses it (1023).
     */
    fun playUri(ip: String, uri: String, mime: String = "audio/wav", title: String = "SonoFinder", broadcast: Boolean = false) {
        val actual = if (broadcast) "x-rincon-mp3radio://" + uri.removePrefix("http://") else uri
        val cls = if (broadcast) "object.item.audioItem.audioBroadcast" else "object.item.audioItem.musicTrack"
        val meta = didl(actual, mime, title, cls)
        soap(ip, AV, "SetAVTransportURI",
            "<InstanceID>0</InstanceID><CurrentURI>${esc(actual)}</CurrentURI>" +
                "<CurrentURIMetaData>${esc(meta)}</CurrentURIMetaData>")
        soap(ip, AV, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
    }

    private fun didl(uri: String, mime: String, title: String, cls: String): String =
        "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">" +
            "<item id=\"sonofinder\" parentID=\"-1\" restricted=\"true\">" +
            "<dc:title>${esc(title)}</dc:title>" +
            "<upnp:class>$cls</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:*\">${esc(uri)}</res>" +
            "</item></DIDL-Lite>"

    fun stop(ip: String) { soap(ip, AV, "Stop", "<InstanceID>0</InstanceID>") }

    fun setVolume(ip: String, volume: Int) {
        soap(ip, RC, "SetVolume",
            "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>${volume.coerceIn(0, 100)}</DesiredVolume>")
    }

    /** Current Master volume 0–100, or -1 if it couldn't be read. */
    fun getVolume(ip: String): Int {
        val xml = runCatching { soap(ip, RC, "GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>") }.getOrNull() ?: return -1
        return Regex("<CurrentVolume>(\\d+)</CurrentVolume>").find(xml)?.groupValues?.get(1)?.toIntOrNull() ?: -1
    }

    private const val AV = "AVTransport"
    private const val RC = "RenderingControl"
    private const val ZGT = "ZoneGroupTopology"

    private fun path(service: String) = when (service) {
        AV -> "/MediaRenderer/AVTransport/Control"
        RC -> "/MediaRenderer/RenderingControl/Control"
        else -> "/ZoneGroupTopology/Control"
    }

    private fun urn(service: String) = "urn:schemas-upnp-org:service:$service:1"

    private fun soap(ip: String, service: String, action: String, inner: String): String {
        val body = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            "<s:Body><u:$action xmlns:u=\"${urn(service)}\">$inner</u:$action></s:Body></s:Envelope>"
        val conn = URL("http://$ip:$PORT${path(service)}").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 4000; conn.readTimeout = 4000; conn.useCaches = false
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPACTION", "\"${urn(service)}#$action\"")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            if (code !in 200..299) throw IOException("The speaker refused \"$action\" (HTTP $code${faultCode(text)?.let { " · UPnP $it" } ?: ""}).")
            return text
        } finally { conn.disconnect() }
    }

    private fun faultCode(xml: String) = tag(xml, "errorCode")

    private fun httpGet(url: String, timeout: Int): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeout; conn.readTimeout = timeout
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} from $url")
            return conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally { conn.disconnect() }
    }

    fun headerValue(response: String, name: String): String? =
        response.split("\r\n", "\n").drop(1).firstNotNullOfOrNull { line ->
            val i = line.indexOf(':')
            if (i > 0 && line.substring(0, i).trim().equals(name, true)) line.substring(i + 1).trim() else null
        }

    fun tag(xml: String, t: String): String? =
        Regex("<$t[^>]*>\\s*([^<]*?)\\s*</$t>").find(xml)?.groupValues?.get(1)?.let { unescape(it) }?.ifBlank { null }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
}
