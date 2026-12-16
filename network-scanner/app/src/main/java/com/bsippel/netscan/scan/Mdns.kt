package com.bsippel.netscan.scan

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Asks the network "what services are there?" over multicast DNS and follows
 * up until each service instance is tied to an IP address.
 */
class Mdns(private val env: NetEnv) {

    /** Service types worth asking for even if a device doesn't answer the "list all" query. */
    val wellKnown = listOf(
        "_googlecast._tcp", "_androidtvremote2._tcp", "_googlezone._tcp", "_airplay._tcp", "_raop._tcp",
        "_companion-link._tcp", "_hap._tcp", "_homekit._tcp", "_hue._tcp", "_matter._tcp", "_matterc._udp",
        "_meshcop._udp", "_ipp._tcp", "_ipps._tcp", "_printer._tcp", "_pdl-datastream._tcp", "_scanner._tcp",
        "_spotify-connect._tcp", "_sonos._tcp", "_amzn-wplay._tcp", "_smb._tcp", "_afpovertcp._tcp",
        "_ssh._tcp", "_sftp-ssh._tcp", "_workstation._tcp", "_device-info._tcp", "_http._tcp",
        "_home-assistant._tcp", "_esphomelib._tcp", "_plexmediasvr._tcp", "_nvstream._tcp", "_rdlink._tcp",
        "_sleep-proxy._udp", "_nanoleafapi._tcp", "_elg._tcp", "_lutron._tcp", "_wled._tcp", "_shelly._tcp",
    )

    class Result {
        val records = mutableListOf<Dns.Record>()
        /** ip -> (service type -> txt) */
        val servicesByIp = mutableMapOf<String, MutableMap<String, Map<String, String>>>()
        val instancesByIp = mutableMapOf<String, MutableSet<String>>()
        val hostnamesByIp = mutableMapOf<String, MutableSet<String>>()
    }

    fun scan(): Result {
        val result = Result()
        val socket = DatagramSocket()
        try {
            env.bind(socket)
            socket.soTimeout = 150
            val group = InetAddress.getByName("224.0.0.251")
            var id = 0x2000

            fun ask(questions: List<Pair<String, Int>>, listenMs: Long) {
                for (chunk in questions.chunked(12)) {
                    val q = Dns.query(id++, chunk)
                    socket.send(DatagramPacket(q, q.size, group, 5353))
                }
                listen(socket, listenMs, result)
            }

            // 1. Which service types exist, plus the well-known ones.
            ask(listOf("_services._dns-sd._udp.local" to Dns.PTR) +
                wellKnown.map { "$it.local" to Dns.PTR }, 2500)
            val types = result.records.filter { it.type == Dns.PTR && it.name == "_services._dns-sd._udp.local" }
                .map { it.data as String }.toSet() - wellKnown.map { "$it.local" }.toSet()
            if (types.isNotEmpty()) ask(types.map { it to Dns.PTR }, 2000)

            // 2. Instances whose host/port we don't know yet.
            val instances = ptrTargets(result)
            val missingSrv = instances.filter { inst -> result.records.none { it.type == Dns.SRV && it.name == inst } }
            if (missingSrv.isNotEmpty()) ask(missingSrv.flatMap { listOf(it to Dns.SRV, it to Dns.TXT) }, 1500)

            // 3. Hosts whose address we don't know yet.
            val targets = result.records.filter { it.type == Dns.SRV }.map { (it.data as Dns.Srv).target }.toSet()
            val missingA = targets.filter { t -> result.records.none { it.type == Dns.A && it.name == t } }
            if (missingA.isNotEmpty()) ask(missingA.map { it to Dns.A }, 1000)
        } catch (e: Exception) {
            // A network that blocks multicast just yields fewer results.
        } finally {
            socket.close()
        }
        assemble(result)
        return result
    }

    private fun listen(socket: DatagramSocket, ms: Long, result: Result) {
        val buf = ByteArray(9000)
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            try {
                val p = DatagramPacket(buf, buf.size)
                socket.receive(p)
                result.records += Dns.parse(p.data, p.length)
            } catch (e: SocketTimeoutException) {
                // keep listening until the deadline
            }
        }
    }

    private fun ptrTargets(r: Result) =
        r.records.filter { it.type == Dns.PTR && it.name != "_services._dns-sd._udp.local" }
            .map { it.data as String }.toSet()

    companion object {
        /** "Living Room TV._googlecast._tcp.local" -> ("Living Room TV", "_googlecast._tcp") */
        fun splitInstance(instance: String): Pair<String, String>? {
            val m = Regex("""^(.*)\.(_[^.]+\._(?:tcp|udp))\.local\.?$""").find(instance) ?: return null
            return m.groupValues[1] to m.groupValues[2]
        }

        fun assemble(r: Result) {
            val aByHost = r.records.filter { it.type == Dns.A }.groupBy({ it.name.lowercase() }, { it.data as String })
            for (rec in r.records.filter { it.type == Dns.A }) {
                r.hostnamesByIp.getOrPut(rec.data as String) { sortedSetOf() } += rec.name.removeSuffix(".local")
            }
            for (srv in r.records.filter { it.type == Dns.SRV }) {
                val (instance, type) = splitInstance(srv.name) ?: continue
                val ips = aByHost[(srv.data as Dns.Srv).target.lowercase()] ?: continue
                val txt = r.records.firstOrNull { it.type == Dns.TXT && it.name == srv.name }?.data
                @Suppress("UNCHECKED_CAST")
                val txtMap = (txt as? Map<String, String>) ?: emptyMap()
                for (ip in ips) {
                    r.servicesByIp.getOrPut(ip) { sortedMapOf() }[type] = txtMap
                    r.instancesByIp.getOrPut(ip) { sortedSetOf() } += instance
                }
            }
        }
    }
}
