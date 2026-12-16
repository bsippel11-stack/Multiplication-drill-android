package com.bsippel.netscan.scan

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Socket

/** Everything learned about one IP address. */
class Device(val ip: String) {
    val hostnames = sortedSetOf<String>()
    /** mDNS service type (e.g. "_googlecast._tcp") -> TXT keys of that service. */
    val services = sortedMapOf<String, Map<String, String>>()
    /** mDNS instance names, e.g. "Living Room TV". */
    val instanceNames = sortedSetOf<String>()
    val upnp = mutableListOf<UpnpInfo>()
    val openPorts = sortedSetOf<Int>()
    var isGateway = false
    var isThisPhone = false

    // Filled in by Classifier.
    var category = Category.UNKNOWN
    var name: String? = null
    var make: String? = null
    var model: String? = null
    var label: String? = null      // set by the user in the app
}

data class UpnpInfo(
    val friendlyName: String?,
    val manufacturer: String?,
    val modelName: String?,
    val modelDescription: String?,
    val deviceType: String?,
    val server: String?,
)

enum class Category(val title: String, val emoji: String) {
    ROUTER("Router & network", "📡"),
    TV("TVs & streaming", "📺"),
    SPEAKER("Speakers & displays", "🔊"),
    SMART_HOME("Smart home", "🏠"),
    CAMERA("Cameras & doorbells", "📷"),
    PRINTER("Printers", "🖨️"),
    COMPUTER("Computers", "💻"),
    PHONE("Phones & tablets", "📱"),
    STORAGE("Storage & servers", "🗄️"),
    GAMING("Game consoles", "🎮"),
    UNKNOWN("Not identified", "❔"),
}

class ScanResult(
    val devices: List<Device>,
    val subnet: String,
    val gateway: String?,
    val dnsServers: List<String>,
    val startedAt: Long,
    val seconds: Int,
)

/** The network the scan runs on (the Wi-Fi network on a phone). */
interface NetEnv {
    val localAddress: Inet4Address
    val prefixLength: Int
    val gateway: String?
    val dnsServers: List<String>
    fun bind(socket: DatagramSocket) {}
    fun newSocket(): Socket = Socket()
}
