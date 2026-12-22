package com.bsippel.audiobooks

import java.util.Base64

/** One torrent in rTorrent. [path] is where its files are on the server (a folder, or the one file). */
data class Torrent(val hash: String, val name: String, val path: String, val complete: Boolean, val size: Long, val done: Long) {
    val percent get() = if (size <= 0) 0 else (done * 100 / size).toInt().coerceIn(0, 100)
}

/** XML-RPC, the language rTorrent is controlled in, wrapped in SCGI the way its control socket expects. */
object XmlRpc {
    class Fault(msg: String) : Exception("rTorrent said: $msg")

    /** A base64 argument (a .torrent file's bytes). */
    class Raw(val bytes: ByteArray)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun value(v: Any?): String = when (v) {
        is Int, is Long -> "<value><i8>$v</i8></value>"
        is Raw -> "<value><base64>${Base64.getEncoder().encodeToString(v.bytes)}</base64></value>"
        is List<*> -> "<value><array><data>${v.joinToString("") { value(it) }}</data></array></value>"
        else -> "<value><string>${esc(v?.toString().orEmpty())}</string></value>"
    }

    fun request(method: String, vararg args: Any?): String =
        "<?xml version=\"1.0\"?><methodCall><methodName>$method</methodName><params>" +
            args.joinToString("") { "<param>${value(it)}</param>" } + "</params></methodCall>"

    /** SCGI: a netstring of headers, then the body. */
    fun scgi(body: String): ByteArray {
        val b = body.toByteArray(Charsets.UTF_8)
        val headers = "CONTENT_LENGTH\u0000${b.size}\u0000SCGI\u00001\u0000REQUEST_METHOD\u0000POST\u0000REQUEST_URI\u0000/RPC2\u0000"
        val h = headers.toByteArray(Charsets.UTF_8)
        return "${h.size}:".toByteArray() + h + ",".toByteArray() + b
    }

    /** The XML in an answer: rTorrent sends "Status: 200 OK" style headers first. */
    fun body(answer: ByteArray): String {
        val s = answer.toString(Charsets.UTF_8)
        val i = s.indexOf("<?xml").takeIf { it >= 0 } ?: s.indexOf("<methodResponse")
        if (i < 0) throw java.io.IOException("rTorrent gave an answer that isn't XML-RPC: ${s.take(120)}")
        return s.substring(i)
    }

    /** Reads a methodResponse into String / Long / Boolean / ByteArray / List / Map. */
    fun parse(xml: String): Any? {
        val p = Parser(xml)
        if (xml.contains("<fault>")) {
            val f = p.after("<fault>").let { p.value() } as? Map<*, *>
            throw Fault("${f?.get("faultString") ?: "error"} (${f?.get("faultCode")})")
        }
        p.after("<param>")
        return p.value()
    }

    private class Parser(val s: String) {
        var i = 0
        fun after(tag: String) { val j = s.indexOf(tag, i); if (j < 0) throw java.io.IOException("No $tag in rTorrent's answer"); i = j + tag.length }
        private fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun tag(): String { skipWs(); val j = s.indexOf('>', i); val t = s.substring(i + 1, j); i = j + 1; return t }
        private fun text(end: String): String { val j = s.indexOf(end, i); val t = s.substring(i, j); i = j + end.length; return t }
        private fun unesc(t: String) = t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

        fun value(): Any? {
            val open = tag()
            if (open == "value/") return ""
            check(open == "value") { "expected <value> in rTorrent's answer, got <$open>" }
            skipWs()
            if (s.startsWith("</value>", i)) { i += 8; return "" }
            if (s[i] != '<') return unesc(text("</value>"))
            val t = tag()
            val v: Any? = when (t) {
                "string" -> unesc(text("</string>"))
                "string/" -> ""
                "i4", "i8", "int" -> text("</$t>").trim().toLong()
                "boolean" -> text("</boolean>").trim() == "1"
                "double" -> text("</double>").trim().toDouble()
                "base64" -> Base64.getMimeDecoder().decode(text("</base64>").trim())
                "array" -> {
                    tag() // <data>
                    val out = mutableListOf<Any?>()
                    while (true) { skipWs(); if (s.startsWith("</data>", i)) { i += 7; break }; out += value() }
                    tag(); out // </array>
                }
                "struct" -> {
                    val out = mutableMapOf<String, Any?>()
                    while (true) {
                        skipWs(); if (s.startsWith("</struct>", i)) { i += 9; break }
                        tag(); tag(); val name = unesc(text("</name>")); out[name] = value(); tag()
                    }
                    out
                }
                else -> text("</$t>")
            }
            tag() // </value>
            return v
        }
    }
}

/**
 * rTorrent on the seedbox, reached through the app's SSH login: its control socket (a Unix socket or a local
 * port, read from rtorrent.rc), or, if the server doesn't pass those through, a tiny python3 relay run on the server.
 */
class RTorrent(private val server: Server?, val where: String, private val note: (String) -> Unit,
               private val webUser: String = "", private val webPassword: String = "") {

    private var useRelay = false

    /** Ultra.cc and others offer rTorrent's control at a web address (https://you.server/RPC2), behind a login. */
    val isWeb get() = where.startsWith("http://") || where.startsWith("https://")

    fun call(method: String, vararg args: Any?): Any? {
        if (isWeb) return XmlRpc.parse(XmlRpc.body(web(XmlRpc.request(method, *args))))
        server ?: throw IllegalStateException("No server login")
        val req = XmlRpc.scgi(XmlRpc.request(method, *args))
        val answer = if (useRelay) relay(req) else try { direct(req) } catch (e: Exception) {
            note("rTorrent: direct socket refused (${e.message}); trying the relay")
            useRelay = true
            relay(req)
        }
        return XmlRpc.parse(XmlRpc.body(answer))
    }

    private fun web(body: String): ByteArray {
        val c = java.net.URL(where).openConnection() as java.net.HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        c.setRequestProperty("Content-Type", "text/xml")
        c.setRequestProperty("User-Agent", "Audiobooks")
        if (webUser.isNotBlank()) c.setRequestProperty("Authorization", "Basic " +
            Base64.getEncoder().encodeToString("$webUser:$webPassword".toByteArray(Charsets.UTF_8)))
        try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code == 401 || code == 403) throw WebLoginRefused(code)
            if (code != 200) throw java.io.IOException("rTorrent's web address answered HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    class WebLoginRefused(code: Int) : java.io.IOException("rTorrent's web address refused the login (HTTP $code). Enter the " +
        "ruTorrent username and password from your seedbox's control panel in Settings › rTorrent.")

    private fun direct(req: ByteArray): ByteArray {
        val server = server!!
        val (host, port) = tcp(where) ?: return server.socketCall(where, req)
        return server.tcpCall(host, port, req)
    }

    private fun relay(req: ByteArray): ByteArray {
        val server = server!!
        val tcp = tcp(where)
        val connect = if (tcp != null) "s=socket.create_connection((${py(tcp.first)},${tcp.second}))"
            else "s=socket.socket(socket.AF_UNIX);s.connect(${py(where)})"
        val script = "import socket,sys\n$connect\ns.sendall(sys.stdin.buffer.read())\ns.shutdown(1)\no=sys.stdout.buffer\n" +
            "while True:\n d=s.recv(65536)\n if not d: break\n o.write(d)\no.flush()\n"
        val b64 = Base64.getEncoder().encodeToString(script.toByteArray())
        val out = server.exec("python3 -c \"import base64;exec(base64.b64decode('$b64'))\"", req)
        if (out.isBlank()) throw java.io.IOException("rTorrent didn't answer at $where")
        return out.toByteArray(Charsets.UTF_8)
    }

    /** Every torrent. */
    fun list(): List<Torrent> {
        @Suppress("UNCHECKED_CAST")
        val rows = call("d.multicall2", "", "main", "d.hash=", "d.name=", "d.directory=", "d.is_multi_file=",
            "d.complete=", "d.size_bytes=", "d.completed_bytes=") as List<List<Any?>>
        return rows.map { r ->
            val dir = r[2].toString().trimEnd('/')
            val multi = (r[3] as? Long ?: 0L) == 1L
            val name = r[1].toString()
            Torrent(r[0].toString(), name, if (multi || dir.endsWith("/$name")) dir else "$dir/$name",
                (r[4] as? Long ?: 0L) == 1L, r[5] as? Long ?: 0L, r[6] as? Long ?: 0L)
        }
    }

    /** Starts a magnet link; into folder [dir] on the server if given, else rTorrent's usual folder. */
    fun addMagnet(uri: String, dir: String = "") {
        if (dir.isBlank()) call("load.start", "", uri) else call("load.start", "", uri, setDir(dir))
    }
    fun addTorrent(bytes: ByteArray, dir: String = "") {
        if (dir.isBlank()) call("load.raw_start", "", XmlRpc.Raw(bytes)) else call("load.raw_start", "", XmlRpc.Raw(bytes), setDir(dir))
    }
    /** Takes the torrent out of rTorrent (the files stay; the app deletes those itself). */
    fun remove(hash: String) { call("d.erase", hash) }

    companion object {
        /** rTorrent command that sets where a new torrent's files go. */
        fun setDir(dir: String) = "d.directory.set=\"" + dir.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        private fun py(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"

        /** "127.0.0.1:5000" / "localhost:5000" → host and port; a path → null. */
        fun tcp(where: String): Pair<String, Int>? {
            if (where.startsWith("/")) return null
            val m = Regex("""^([\w.\-]+):(\d+)$""").find(where.trim()) ?: return null
            return m.groupValues[1] to m.groupValues[2].toInt()
        }

        /** The shell command that shows the rTorrent config and the sockets in the home folder. */
        const val LOOK = "echo \"HOME=\$HOME\"; for f in ~/.rtorrent.rc ~/.config/rtorrent/rtorrent.rc ~/.config/rtorrent/rtorrent.conf " +
            "~/.config/rtorrent/config.rc; do [ -f \"\$f\" ] && echo \"FILE=\$f\" && grep -iE 'scgi|watch|directory|session' \"\$f\"; done; " +
            "find ~ -maxdepth 4 -type s 2>/dev/null | sed 's/^/SOCKET=/'"

        /** What [LOOK] printed → (control socket or host:port, watch folder), either "" if not found. */
        fun discover(out: String): Pair<String, String> {
            val home = Regex("""HOME=(\S+)""").find(out)?.groupValues?.get(1)?.trimEnd('/') ?: ""
            fun expand(p: String) = p.trim().trim('"', '\'').replace(Regex("""^~"""), home).replace("\$HOME", home)
                .replace(Regex("""^\(cat,"?([^",)]+)"?\)$"""), "$1")
            val lines = out.lines().map { it.trim() }.filter { !it.startsWith("#") }
            var socket = ""
            for (l in lines) {
                val m = Regex("""^(?:network\.scgi\.open_local|scgi_local)\s*=\s*(.+)$""").find(l) ?: continue
                val p = expand(m.groupValues[1])
                if (p.startsWith("/") && !p.contains('(')) { socket = p; break }
            }
            if (socket.isEmpty()) for (l in lines) {
                val m = Regex("""^(?:network\.scgi\.open_port|scgi_port)\s*=\s*"?([\w.\-]*:\d+)"?""").find(l) ?: continue
                socket = m.groupValues[1].let { if (it.startsWith(":")) "127.0.0.1$it" else it }; break
            }
            if (socket.isEmpty()) {
                val socks = lines.filter { it.startsWith("SOCKET=") }.map { it.removePrefix("SOCKET=") }
                socket = socks.firstOrNull { Regex("rtorrent|rpc|scgi", RegexOption.IGNORE_CASE).containsMatchIn(it) }.orEmpty()
            }
            var watch = ""
            for (l in lines) {
                // schedule2 = watch_directory,5,5,load.start=~/watch/*.torrent   or   directory.watch.added = "~/watch/", load.start
                val a = Regex("""load\.(?:start|normal|start_verbose|normal_verbose)\s*=\s*"?([^",]+?)/\*\.torrent""").find(l)
                val b = Regex("""^directory\.watch\.added\s*=\s*"?([^",]+)"?\s*,""").find(l)
                val p = a?.groupValues?.get(1) ?: b?.groupValues?.get(1) ?: continue
                watch = expand(p).trimEnd('/'); break
            }
            return socket to watch
        }

        /** Ultra.cc's rTorrent web address for a login: user bsippel11 on lw903.usbx.me → https://bsippel11.lw903.usbx.me/RPC2. */
        fun ultraRpc(host: String, user: String): String? =
            if (host.trim().lowercase().endsWith(".usbx.me") && user.isNotBlank()) "https://${user.trim()}.${host.trim().lowercase()}/RPC2" else null

        /** Finds rTorrent through [server] (Settings can also name it by hand) and remembers where. */
        fun connect(server: Server, s: Settings, note: (String) -> Unit): RTorrent? {
            // Ultra.cc: its web address is the simplest way in.
            if (s.rtSocket.isBlank()) ultraRpc(s.host, s.user)?.let { s.rtSocket = it; note("rTorrent: using Ultra.cc's web address $it") }
            if (s.rtSocket.isBlank() || s.rtWatch.isBlank()) {
                val out = runCatching { server.exec(LOOK) }.getOrElse { note("rTorrent: couldn't look on the server: ${it.message}"); "" }
                val (sock, watch) = discover(out)
                note("rTorrent: found control ${sock.ifBlank { "(none)" }}, watch folder ${watch.ifBlank { "(none)" }}")
                if (s.rtSocket.isBlank() && sock.isNotBlank()) s.rtSocket = sock
                if (s.rtWatch.isBlank() && watch.isNotBlank()) s.rtWatch = watch
            }
            if (s.rtSocket.isBlank()) { note("rTorrent: no control socket found"); return null }
            val user = s.rtUser.ifBlank { s.user }
            val pass = s.rtPassword.ifBlank { s.password }
            if (s.rtSocket.startsWith("http")) note("rTorrent: web login $user, password ${pass.length} characters" +
                if (s.rtPassword.isBlank()) " (the server password)" else "")
            return RTorrent(server, s.rtSocket, note, user, pass)
        }
    }
}

/** Magnet links and .torrent files. */
object Magnet {
    fun isMagnet(s: String) = s.trim().startsWith("magnet:?", ignoreCase = true)

    /** The first magnet link in some text (a share from a browser can add words around it). */
    fun find(text: String): String? = Regex("""magnet:\?\S+""", RegexOption.IGNORE_CASE).find(text)?.value

    /** The name in the link (dn=), or its hash. */
    fun name(uri: String): String {
        val q = uri.substringAfter('?').split('&').associate { it.substringBefore('=').lowercase() to it.substringAfter('=', "") }
        q["dn"]?.takeIf { it.isNotBlank() }?.let { return java.net.URLDecoder.decode(it, "UTF-8") }
        return q["xt"]?.substringAfterLast(':')?.take(12) ?: "magnet link"
    }

    /** A file rTorrent's watch folder loads as the magnet link (bencoded { "magnet-uri": uri }). */
    fun asTorrentFile(uri: String): ByteArray {
        val u = uri.trim().toByteArray(Charsets.UTF_8)
        return "d10:magnet-uri${u.size}:".toByteArray() + u + "e".toByteArray()
    }

    /** A .torrent's name (its info.name), for the file name in the watch folder. */
    fun torrentName(bytes: ByteArray): String? {
        val key = "4:name".toByteArray()
        val i = indexOf(bytes, key).takeIf { it >= 0 } ?: return null
        var j = i + key.size
        var len = 0
        while (j < bytes.size && bytes[j] in '0'.code.toByte()..'9'.code.toByte()) { len = len * 10 + (bytes[j] - '0'.code.toByte()); j++ }
        if (j >= bytes.size || bytes[j] != ':'.code.toByte() || j + 1 + len > bytes.size) return null
        return String(bytes, j + 1, len, Charsets.UTF_8)
    }

    fun looksLikeTorrent(bytes: ByteArray) = bytes.size > 20 && bytes[0] == 'd'.code.toByte() && indexOf(bytes, "4:info".toByteArray()) > 0

    private fun indexOf(a: ByteArray, b: ByteArray): Int {
        outer@ for (i in 0..a.size - b.size) { for (k in b.indices) if (a[i + k] != b[k]) continue@outer; return i }
        return -1
    }

    fun safeFile(name: String) = name.replace(Regex("""[^\w .()\-\[\]]"""), "_").trim().take(100).ifBlank { "added" }
}
