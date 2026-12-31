package com.bsippel.sonos

import android.content.ContentResolver
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A tiny HTTP server on the phone that the Sonos pulls audio from. It serves three things the app
 * points the speaker at: /tone.wav (a locating beep), /file (a chosen audio file), and /live.wav
 * (the phone's live sound, while mirroring). Plain HTTP on the home network only.
 */
class WebServer(private val resolver: ContentResolver) {
    @Volatile private var server: ServerSocket? = null
    var port: Int = 0; private set

    private val tone: ByteArray = Tone.wav()

    @Volatile private var fileUri: Uri? = null
    @Volatile private var fileType: String = "audio/*"
    @Volatile private var fileLen: Long = -1

    fun start() {
        if (server != null) return
        val s = ServerSocket(0, 50, InetAddress.getByName("0.0.0.0"))
        server = s
        port = s.localPort
        thread(isDaemon = true, name = "sonofinder-http") { accept(s) }
    }

    fun stop() {
        LiveAudio.stop()
        runCatching { server?.close() }
        server = null
    }

    fun setFile(uri: Uri, type: String, len: Long) {
        fileUri = uri; fileType = type.ifBlank { "audio/*" }; fileLen = len
    }

    /** URL a Sonos should fetch for a path on this phone, e.g. http://192.168.1.5:43987/tone.wav */
    fun url(path: String): String = "http://${localIp()}:$port$path"

    private fun accept(s: ServerSocket) {
        while (!s.isClosed) {
            val sock = runCatching { s.accept() }.getOrNull() ?: break
            thread(isDaemon = true) {
                runCatching { handle(sock) }
                runCatching { sock.close() }
            }
        }
    }

    private fun handle(sock: Socket) {
        sock.soTimeout = 20000
        val input = sock.getInputStream().bufferedReader()
        val requestLine = input.readLine() ?: return
        val bits = requestLine.split(" ")
        if (bits.size < 2) return
        val method = bits[0].uppercase()
        val path = bits[1].substringBefore('?')
        var rangeFrom = 0L
        var hasRange = false
        var line = input.readLine()
        while (!line.isNullOrBlank()) {
            if (line.startsWith("Range:", true)) {
                Regex("bytes=(\\d+)-").find(line)?.groupValues?.get(1)?.toLongOrNull()?.let { rangeFrom = it; hasRange = true }
            }
            line = input.readLine()
        }
        val out = BufferedOutputStream(sock.getOutputStream())
        when (path) {
            "/tone.wav" -> serveBytes(out, method, tone, "audio/wav", if (hasRange) rangeFrom else 0L)
            "/live.wav" -> serveLive(out, method)
            "/file" -> serveFile(out, method, if (hasRange) rangeFrom else 0L)
            else -> { status(out, 404, "Not Found"); out.flush() }
        }
    }

    // ---- fixed bytes (the tone) ----
    private fun serveBytes(out: OutputStream, method: String, bytes: ByteArray, type: String, from: Long) {
        val start = from.coerceIn(0, bytes.size.toLong())
        val len = bytes.size - start
        val partial = start > 0
        val head = StringBuilder()
        head.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        head.append("Content-Type: $type\r\n")
        head.append("Accept-Ranges: bytes\r\n")
        head.append("Content-Length: $len\r\n")
        if (partial) head.append("Content-Range: bytes $start-${bytes.size - 1}/${bytes.size}\r\n")
        head.append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.US_ASCII))
        if (method != "HEAD") out.write(bytes, start.toInt(), len.toInt())
        out.flush()
    }

    // ---- a chosen audio file ----
    private fun serveFile(out: OutputStream, method: String, from: Long) {
        val uri = fileUri
        if (uri == null) { status(out, 404, "No file set"); out.flush(); return }
        val head = StringBuilder()
        head.append(if (from > 0) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        head.append("Content-Type: $fileType\r\n")
        head.append("Accept-Ranges: bytes\r\n")
        if (fileLen >= 0) {
            val len = (fileLen - from).coerceAtLeast(0)
            head.append("Content-Length: $len\r\n")
            if (from > 0) head.append("Content-Range: bytes $from-${fileLen - 1}/$fileLen\r\n")
        }
        head.append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.US_ASCII))
        if (method == "HEAD") { out.flush(); return }
        resolver.openInputStream(uri)?.use { ins ->
            if (from > 0) ins.skip(from)
            val buf = ByteArray(64 * 1024); var r: Int
            while (ins.read(buf).also { r = it } >= 0) out.write(buf, 0, r)
        }
        out.flush()
    }

    // ---- live phone audio ----
    private fun serveLive(out: OutputStream, method: String) {
        val head = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.US_ASCII))
        if (method == "HEAD") { out.flush(); return }
        out.write(Tone.streamingHeader(LiveAudio.RATE, LiveAudio.CHANNELS, LiveAudio.BITS))
        out.flush()
        // Keep feeding the speaker until mirroring stops or it disconnects.
        var quiet = 0
        while (LiveAudio.active) {
            val chunk = LiveAudio.take(200)
            if (chunk == null) {
                if (++quiet > 50) break         // ~10s with nothing: give up
                continue
            }
            quiet = 0
            out.write(chunk)
            out.flush()
        }
    }

    private fun status(out: OutputStream, code: Int, msg: String) {
        out.write("HTTP/1.1 $code $msg\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
    }

    companion object {
        /** The phone's Wi-Fi IPv4 address (so the Sonos can reach back to us). */
        fun localIp(): String {
            runCatching {
                for (nif in NetworkInterface.getNetworkInterfaces()) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (addr in nif.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            return addr.hostAddress ?: continue
                        }
                    }
                }
            }
            return "127.0.0.1"
        }
    }
}
