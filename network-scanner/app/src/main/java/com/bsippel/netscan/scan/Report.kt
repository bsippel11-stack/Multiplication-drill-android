package com.bsippel.netscan.scan

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Builds the Markdown report that gets shared with Claude. */
object Report {

    const val PROMPT = "This is a scan of my home network from my Network Scanner app. Based on these devices, " +
        "recommend apps, smart-home routines (Google Home / Alexa / HomeKit), Claude skills, and small custom " +
        "tools that would make daily life easier for my family. Point out devices that look unused, " +
        "duplicated or worth replacing, and anything that looks like a security risk. " +
        "Ask me about our routines if you need more context."

    /** The name to show, or a neutral stand-in when names are hidden. */
    fun displayName(d: Device, hideNames: Boolean, index: Int): String {
        if (d.isThisPhone) return "This phone (ran the scan)"
        if (!hideNames) d.name?.let { return it }
        val what = listOfNotNull(d.make, d.model?.substringBefore(" (")).distinct().joinToString(" ")
            .ifBlank { d.category.title.substringBefore(" &").trimEnd('s') }
        return "$what #$index"
    }

    fun build(r: ScanResult, hideNames: Boolean): String = buildString {
        val date = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.US).format(Date(r.startedAt))
        appendLine("# Home network scan")
        appendLine()
        appendLine("> $PROMPT")
        appendLine()
        appendLine("- Scanned: $date (${r.seconds} s)")
        appendLine("- Network: ${r.subnet}, router ${r.gateway ?: "unknown"}" +
            (if (r.dnsServers.isNotEmpty()) ", DNS ${r.dnsServers.joinToString()}" else ""))
        appendLine("- Devices found: ${r.devices.size}")
        if (hideNames) appendLine("- Personal device names hidden")
        appendLine()

        var index = 0
        for ((cat, list) in r.devices.groupBy { it.category }.toSortedMap()) {
            appendLine("## ${cat.emoji} ${cat.title} (${list.size})")
            appendLine()
            for (d in list) {
                index++
                val title = displayName(d, hideNames, index)
                val what = listOfNotNull(d.make, d.model).joinToString(" ").ifBlank { null }
                append("- **").append(title).append("**")
                if (what != null && what != title) append(": ").append(what)
                append(" · ").append(d.ip)
                if (d.label != null) append(" · (labelled by me)")
                appendLine()
                details(d, hideNames).forEach { appendLine("  - $it") }
            }
            appendLine()
        }
        appendLine("_Devices that never talk on the local network (some cameras, plugs and sensors that only " +
            "use the cloud, Bluetooth or Zigbee) may be missing, and phones may be asleep._")
    }

    private fun details(d: Device, hideNames: Boolean): List<String> {
        val out = mutableListOf<String>()
        val services = d.services.keys.mapNotNull { Classifier.SERVICE_NAMES[it] }.distinct()
        if (services.isNotEmpty()) out += "Supports: " + services.joinToString(", ")
        val upnpTypes = d.upnp.mapNotNull { it.deviceType?.substringAfter(":device:")?.substringBefore(":") }.distinct()
        if (upnpTypes.isNotEmpty()) out += "UPnP: " + upnpTypes.joinToString(", ")
        d.upnp.firstNotNullOfOrNull { it.modelDescription }?.let { out += "Description: $it" }
        if (d.openPorts.isNotEmpty()) out += "Open ports: " + d.openPorts.joinToString(", ") { p ->
            Sweep.PORTS[p]?.let { "$p ($it)" } ?: p.toString()
        }
        if (!hideNames && d.hostnames.isNotEmpty()) out += "Hostname: " + d.hostnames.joinToString(", ")
        return out
    }
}
