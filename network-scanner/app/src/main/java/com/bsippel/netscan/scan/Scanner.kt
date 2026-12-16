package com.bsippel.netscan.scan

import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs mDNS, SSDP and the address sweep together and merges what they find. */
class Scanner(private val env: NetEnv, private val labels: Map<String, String> = emptyMap()) {

    fun run(progress: (message: String, percent: Int) -> Unit): ScanResult {
        val started = System.currentTimeMillis()
        val bg = Executors.newFixedThreadPool(2)
        progress("Asking devices to introduce themselves…", 2)
        val mdns = bg.submit<Mdns.Result> { Mdns(env).scan() }
        val ssdp = bg.submit<Map<String, List<UpnpInfo>>> { Ssdp(env).scan() }

        val ports = Sweep(env).scan { done, total ->
            if (done % 8 == 0 || done == total) progress("Checking every address… $done of $total", 5 + 80 * done / total)
        }
        progress("Collecting answers…", 87)
        val mdnsResult = runCatching { mdns.get(20, TimeUnit.SECONDS) }.getOrNull()
        val ssdpResult = runCatching { ssdp.get(20, TimeUnit.SECONDS) }.getOrNull()
        bg.shutdownNow()

        val devices = sortedMapOf<String, Device>(compareBy { ipKey(it) })
        fun dev(ip: String) = devices.getOrPut(ip) { Device(ip) }
        ports.forEach { (ip, open) -> dev(ip).openPorts += open }
        mdnsResult?.servicesByIp?.forEach { (ip, s) -> dev(ip).services += s }
        mdnsResult?.instancesByIp?.forEach { (ip, s) -> dev(ip).instanceNames += s }
        mdnsResult?.hostnamesByIp?.forEach { (ip, s) -> dev(ip).hostnames += s }
        ssdpResult?.forEach { (ip, infos) -> dev(ip).upnp += infos }
        env.gateway?.let { dev(it).isGateway = true }
        dev(env.localAddress.hostAddress!!).isThisPhone = true

        // Names from the router's DNS (often "Galaxy-S23.lan" and the like).
        progress("Looking up device names…", 92)
        val pool = Executors.newFixedThreadPool(32)
        for (d in devices.values) if (d.hostnames.isEmpty()) pool.execute {
            val h = runCatching { InetAddress.getByName(d.ip).canonicalHostName }.getOrNull()
            if (h != null && h != d.ip) synchronized(d) { d.hostnames += h.removeSuffix(".") }
        }
        pool.shutdown()
        pool.awaitTermination(6, TimeUnit.SECONDS)

        for (d in devices.values) {
            d.label = labels[d.ip]
            Classifier.classify(d)
        }
        progress("Done", 100)
        return ScanResult(
            devices = devices.values.sortedWith(compareBy<Device> { it.category.ordinal }.thenBy { ipKey(it.ip) }),
            subnet = Sweep.subnetLabel(env.localAddress, env.prefixLength),
            gateway = env.gateway,
            dnsServers = env.dnsServers,
            startedAt = started,
            seconds = ((System.currentTimeMillis() - started) / 1000).toInt(),
        )
    }

    private fun ipKey(ip: String) = ip.split('.').fold(0L) { acc, p -> acc * 256 + (p.toLongOrNull() ?: 0) }
}
