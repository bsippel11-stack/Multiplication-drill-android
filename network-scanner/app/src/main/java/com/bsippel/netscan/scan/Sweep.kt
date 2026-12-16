package com.bsippel.netscan.scan

import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds devices that don't announce themselves by trying a few common ports on
 * every address. A refused connection still proves something is there.
 */
class Sweep(private val env: NetEnv) {

    companion object {
        /** Ports that hint at what a device is. */
        val PORTS = linkedMapOf(
            80 to "web", 443 to "web (https)", 8080 to "web (alt)", 8443 to "web (alt https)",
            22 to "SSH", 445 to "Windows/SMB file sharing", 548 to "Apple file sharing", 3389 to "Remote Desktop",
            5900 to "screen sharing (VNC)", 62078 to "iPhone/iPad sync", 7000 to "AirPlay",
            8008 to "Google Cast", 8009 to "Google Cast", 9100 to "printer", 631 to "printer (IPP)",
            554 to "camera stream (RTSP)", 1883 to "smart home (MQTT)", 8123 to "Home Assistant",
            5000 to "NAS/UPnP", 5001 to "NAS (https)", 32400 to "Plex", 8096 to "Jellyfin/Emby",
            53 to "DNS", 1400 to "Sonos", 55443 to "Yeelight", 6668 to "Tuya smart device",
        )
        private val QUICK = listOf(80, 443, 62078, 445, 8008, 554, 9100, 7000)

        /** All host addresses in the subnet, capped at a /22 around our own address. */
        fun hosts(local: InetAddress, prefix: Int): List<String> {
            val p = prefix.coerceIn(22, 30)
            val ip = local.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
            val mask = (0xffffffffL shl (32 - p)) and 0xffffffffL
            val net = ip and mask
            val count = 1L shl (32 - p)
            return (1 until count - 1).map { i ->
                val a = net + i
                "${(a shr 24) and 0xff}.${(a shr 16) and 0xff}.${(a shr 8) and 0xff}.${a and 0xff}"
            }
        }

        fun subnetLabel(local: InetAddress, prefix: Int): String {
            val h = hosts(local, prefix)
            val p = prefix.coerceIn(22, 30)
            val first = h.first().split('.').toMutableList().also { it[3] = (it[3].toInt() - 1).toString() }
            return first.joinToString(".") + "/$p"
        }
    }

    /** ip -> open ports. [progress] gets (done, total). */
    fun scan(progress: (Int, Int) -> Unit): Map<String, Set<Int>> {
        val hosts = hosts(env.localAddress, env.prefixLength)
        val found = java.util.concurrent.ConcurrentHashMap<String, MutableSet<Int>>()
        val done = AtomicInteger()
        val pool = Executors.newFixedThreadPool(96)

        // Pass 1: is anything there?
        for (h in hosts) pool.execute {
            val alive = QUICK.any { probe(h, it, 350) != null } ||
                runCatching { InetAddress.getByName(h).isReachable(300) }.getOrDefault(false)
            if (alive) found[h] = java.util.concurrent.ConcurrentHashMap.newKeySet()
            progress(done.incrementAndGet(), hosts.size)
        }
        pool.shutdown()
        pool.awaitTermination(90, TimeUnit.SECONDS)

        // Pass 2: which hint ports are open on the live ones?
        val pool2 = Executors.newFixedThreadPool(96)
        for (h in found.keys) for (port in PORTS.keys) pool2.execute {
            if (probe(h, port, 600) == true) found[h]?.add(port)
        }
        pool2.shutdown()
        pool2.awaitTermination(60, TimeUnit.SECONDS)
        return found
    }

    /** true = open, false = refused (host is there), null = no answer. */
    private fun probe(host: String, port: Int, timeoutMs: Int): Boolean? {
        val s = env.newSocket()
        return try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (e: ConnectException) {
            if (e.message?.contains("refused", ignoreCase = true) == true) false else null
        } catch (e: Exception) {
            null
        } finally {
            runCatching { s.close() }
        }
    }
}
