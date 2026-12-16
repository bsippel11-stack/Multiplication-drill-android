package com.bsippel.netscan.scan

/** Turns what a device announced into a category, name, make and model. */
object Classifier {

    /** Human names for mDNS service types, used in the report. */
    val SERVICE_NAMES = mapOf(
        "_googlecast._tcp" to "Google Cast", "_androidtvremote2._tcp" to "Android TV remote",
        "_googlezone._tcp" to "Google speaker group", "_airplay._tcp" to "AirPlay", "_raop._tcp" to "AirPlay audio",
        "_companion-link._tcp" to "Apple device link", "_hap._tcp" to "HomeKit", "_homekit._tcp" to "HomeKit",
        "_hue._tcp" to "Philips Hue", "_matter._tcp" to "Matter", "_matterc._udp" to "Matter (setup mode)",
        "_meshcop._udp" to "Thread border router", "_ipp._tcp" to "printing", "_ipps._tcp" to "printing",
        "_printer._tcp" to "printing", "_pdl-datastream._tcp" to "printing", "_scanner._tcp" to "scanning",
        "_spotify-connect._tcp" to "Spotify Connect", "_sonos._tcp" to "Sonos", "_amzn-wplay._tcp" to "Amazon Fire TV",
        "_smb._tcp" to "file sharing", "_afpovertcp._tcp" to "Apple file sharing", "_ssh._tcp" to "SSH",
        "_sftp-ssh._tcp" to "SFTP", "_workstation._tcp" to "computer", "_device-info._tcp" to "device info",
        "_http._tcp" to "web page", "_home-assistant._tcp" to "Home Assistant", "_esphomelib._tcp" to "ESPHome",
        "_plexmediasvr._tcp" to "Plex server", "_nvstream._tcp" to "NVIDIA GameStream", "_rdlink._tcp" to "Remote Desktop",
        "_sleep-proxy._udp" to "Apple sleep proxy", "_nanoleafapi._tcp" to "Nanoleaf", "_elg._tcp" to "Elgato light",
        "_lutron._tcp" to "Lutron", "_wled._tcp" to "WLED lights", "_shelly._tcp" to "Shelly",
    )

    private val SMART_HOME_SERVICES = setOf(
        "_hap._tcp", "_homekit._tcp", "_hue._tcp", "_matter._tcp", "_matterc._udp", "_home-assistant._tcp",
        "_esphomelib._tcp", "_nanoleafapi._tcp", "_elg._tcp", "_lutron._tcp", "_wled._tcp", "_shelly._tcp",
    )
    private val PRINTER_SERVICES = setOf("_ipp._tcp", "_ipps._tcp", "_printer._tcp", "_pdl-datastream._tcp", "_scanner._tcp")
    private val COMPUTER_SERVICES = setOf("_smb._tcp", "_afpovertcp._tcp", "_ssh._tcp", "_sftp-ssh._tcp",
        "_workstation._tcp", "_rdlink._tcp", "_nvstream._tcp")

    fun classify(d: Device) {
        val txt = { type: String, key: String -> d.services[type]?.get(key)?.ifBlank { null } }
        val upnp = d.upnp.firstOrNull { it.manufacturer != null || it.modelName != null } ?: d.upnp.firstOrNull()
        val hosts = d.hostnames.joinToString(" ").lowercase()

        var cat: Category? = null
        var make: String? = null
        var model: String? = null
        var name: String? = null

        // Apple devices say what they are in their model identifier.
        val appleModel = txt("_companion-link._tcp", "rpmd") ?: txt("_device-info._tcp", "model")
            ?: txt("_airplay._tcp", "model") ?: txt("_raop._tcp", "am")
        fun appleCategory(m: String): Category? = when {
            m.startsWith("iPhone") || m.startsWith("iPad") || m.startsWith("iPod") -> Category.PHONE
            m.startsWith("AppleTV") -> Category.TV
            m.startsWith("AudioAccessory") -> Category.SPEAKER
            m.startsWith("Mac") || m.startsWith("iMac") || m.startsWith("MacBook") -> Category.COMPUTER
            else -> null
        }

        when {
            d.isThisPhone -> { cat = Category.PHONE; name = "This phone (ran the scan)" }
            d.isGateway -> cat = Category.ROUTER
        }

        // 1. What the device announced over mDNS.
        if (cat == null) {
            val castModel = txt("_googlecast._tcp", "md")
            when {
                castModel != null -> {
                    model = castModel
                    name = txt("_googlecast._tcp", "fn")
                    val m = castModel.lowercase()
                    cat = if (listOf("home", "nest mini", "nest audio", "speaker", "hub", "nest wifi", "group")
                            .any { it in m }) Category.SPEAKER else Category.TV
                    make = if ("google" in m || "chromecast" in m || "nest" in m) "Google" else null
                }
                "_androidtvremote2._tcp" in d.services || "_amzn-wplay._tcp" in d.services -> {
                    cat = Category.TV
                    if ("_amzn-wplay._tcp" in d.services) make = "Amazon"
                }
                appleModel != null && appleCategory(appleModel) != null -> {
                    cat = appleCategory(appleModel); make = "Apple"; model = appleModel
                }
                "_sonos._tcp" in d.services -> { cat = Category.SPEAKER; make = "Sonos" }
                d.services.keys.any { it in PRINTER_SERVICES } -> {
                    cat = Category.PRINTER
                    model = txt("_ipp._tcp", "ty") ?: txt("_ipps._tcp", "ty") ?: txt("_printer._tcp", "ty")
                        ?: txt("_pdl-datastream._tcp", "ty") ?: txt("_ipp._tcp", "product")?.trim('(', ')')
                }
                d.services.keys.any { it in SMART_HOME_SERVICES } -> {
                    cat = Category.SMART_HOME
                    model = txt("_hap._tcp", "md")
                }
                "_plexmediasvr._tcp" in d.services -> cat = Category.STORAGE
                d.services.keys.any { it in COMPUTER_SERVICES } -> cat = Category.COMPUTER
                "_spotify-connect._tcp" in d.services || "_raop._tcp" in d.services -> cat = Category.SPEAKER
                "_meshcop._udp" in d.services -> cat = Category.SMART_HOME
            }
        }

        // 2. UPnP descriptions.
        if (upnp != null) {
            make = make ?: upnp.manufacturer?.let(::tidyMaker)
            model = model ?: upnp.modelName
            name = name ?: upnp.friendlyName
            if (cat == null || cat == Category.ROUTER) {
                val all = listOfNotNull(upnp.manufacturer, upnp.modelName, upnp.modelDescription, upnp.deviceType,
                    upnp.server).joinToString(" ").lowercase()
                val upnpCat = when {
                    "internetgatewaydevice" in all || "wanconnection" in all -> Category.ROUTER
                    listOf("playstation", "xbox", "nintendo").any { it in all } -> Category.GAMING
                    "roku" in all || "fire tv" in all || "aft" in (upnp.modelName ?: "").lowercase().take(3) -> Category.TV
                    "sonos" in all -> Category.SPEAKER
                    listOf("synology", "qnap", "western digital", "nas", "mediaserver").any { it in all } -> Category.STORAGE
                    listOf("hue", "wemo", "lutron", "smartthings", "ecobee").any { it in all } -> Category.SMART_HOME
                    listOf("printer", "epson", "brother", "canon", "hewlett", "hp ").any { it in all } -> Category.PRINTER
                    listOf("tv", "mediarenderer", "dial", "samsung", "lg electronics", "vizio", "tcl", "hisense", "sony")
                        .any { it in all } -> Category.TV
                    else -> null
                }
                if (cat == null) cat = upnpCat
            }
        }

        // 3. Hostnames the router knows.
        if (cat == null && hosts.isNotBlank()) cat = when {
            Regex("iphone|ipad|galaxy|pixel|android|oneplus|motorola|moto-|xiaomi|redmi|phone|tablet").containsMatchIn(hosts) -> Category.PHONE
            Regex("macbook|imac|mac-?mini|desktop|laptop|-pc|pc-|windows|thinkpad|surface|chromebook").containsMatchIn(hosts) -> Category.COMPUTER
            Regex("ring|wyze|arlo|blink|eufy|camera|cam-|doorbell|reolink|tapo-?c").containsMatchIn(hosts) -> Category.CAMERA
            Regex("xbox|playstation|ps4|ps5|nintendo|switch").containsMatchIn(hosts) -> Category.GAMING
            Regex("roku|firetv|fire-tv|appletv|apple-tv|chromecast|tv").containsMatchIn(hosts) -> Category.TV
            Regex("echo|sonos|homepod|nest-?mini|nest-?audio|speaker").containsMatchIn(hosts) -> Category.SPEAKER
            Regex("printer|epson|brother|canon|hp[0-9a-f]{6}|officejet|laserjet").containsMatchIn(hosts) -> Category.PRINTER
            Regex("nest|thermostat|ecobee|hue|wled|esp|tasmota|shelly|tuya|kasa|wemo|lifx|myq|ratgdo|smartthings|plug|bulb|switch").containsMatchIn(hosts) -> Category.SMART_HOME
            Regex("nas|synology|diskstation|qnap|server|raspberrypi|pihole").containsMatchIn(hosts) -> Category.STORAGE
            else -> null
        }

        // 4. Open ports.
        if (cat == null) cat = when {
            62078 in d.openPorts -> { make = make ?: "Apple"; Category.PHONE }
            9100 in d.openPorts || 631 in d.openPorts -> Category.PRINTER
            554 in d.openPorts -> Category.CAMERA
            8008 in d.openPorts || 8009 in d.openPorts -> Category.TV
            1400 in d.openPorts -> Category.SPEAKER
            listOf(8123, 1883, 6668, 55443).any { it in d.openPorts } -> Category.SMART_HOME
            32400 in d.openPorts || 8096 in d.openPorts || 5001 in d.openPorts -> Category.STORAGE
            listOf(3389, 445, 548, 5900, 22).any { it in d.openPorts } -> Category.COMPUTER
            else -> null
        }

        d.category = cat ?: Category.UNKNOWN
        d.make = make
        d.model = model?.let(::prettyAppleModel)
        d.name = d.label ?: name ?: d.instanceNames.firstOrNull { !it.matches(Regex("[0-9A-Fa-f:-]{8,}")) }
            ?: d.hostnames.firstOrNull()
    }

    private fun tidyMaker(m: String) = m.replace(Regex(",? ?(Inc\\.?|Corp\\.?|Corporation|Co\\., ?Ltd\\.?|Ltd\\.?|LLC)$", RegexOption.IGNORE_CASE), "").trim()

    /** "iPhone15,2" -> "iPhone (iPhone15,2)": readable but keeps the exact identifier. */
    private fun prettyAppleModel(m: String): String {
        val base = Regex("^(iPhone|iPad|iPod|AppleTV|AudioAccessory|MacBookPro|MacBookAir|MacBook|Macmini|MacPro|iMac|Mac)\\d").find(m)
            ?.groupValues?.get(1) ?: return m
        val nice = mapOf("AppleTV" to "Apple TV", "AudioAccessory" to "HomePod", "MacBookPro" to "MacBook Pro",
            "MacBookAir" to "MacBook Air", "Macmini" to "Mac mini", "MacPro" to "Mac Pro")[base] ?: base
        return "$nice ($m)"
    }
}
