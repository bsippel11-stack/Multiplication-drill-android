package com.bsippel.audiobooks

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SftpProgressMonitor
import com.jcraft.jsch.UserInfo
import java.io.Closeable
import java.io.File
import java.util.Base64

/**
 * The seedbox, over SFTP (SSH port 22). One [Server] is one login; [close] when done.
 * The server's key is remembered the first time ([savedKey]/[saveKey]); if it ever changes, the app
 * refuses to send the password, because then it may not be your server.
 */
class Server private constructor(private val session: Session, private val sftp: ChannelSftp) : Closeable {

    class KeyChanged : Exception("The server's identity changed since the first connection, so the app didn't send your password. " +
        "If you moved to a new server, tap \"Forget the server's key\" in Settings.")

    /** Every file under [dir], any depth (up to [depth] folders down). Links are skipped. */
    fun listAll(dir: String, depth: Int = 6): List<RemoteFile> {
        val out = mutableListOf<RemoteFile>()
        fun walk(d: String, left: Int) {
            @Suppress("UNCHECKED_CAST")
            val entries = sftp.ls(d) as java.util.Vector<ChannelSftp.LsEntry>
            for (e in entries) {
                val n = e.filename
                if (n == "." || n == "..") continue
                val a: SftpATTRS = e.attrs
                val path = "$d/$n"
                when {
                    a.isLink -> {}
                    a.isDir -> if (left > 0) walk(path, left - 1)
                    else -> out += RemoteFile(path, a.size, a.mTime.toLong())
                }
            }
        }
        walk(dir.trimEnd('/'), depth)
        return out
    }

    /**
     * Downloads [remote] to [local], carrying on from where an earlier try stopped.
     * [progress] gets the bytes of this file so far; return false from it to stop.
     */
    fun download(remote: String, size: Long, local: File, progress: (Long) -> Boolean) {
        local.parentFile?.mkdirs()
        if (local.exists() && local.length() == size) { progress(size); return }
        if (local.exists() && local.length() > size) local.delete()
        val start = if (local.exists()) local.length() else 0L
        // JSch reports the part already on the phone as its first count when it resumes.
        var done = 0L
        val monitor = object : SftpProgressMonitor {
            override fun init(op: Int, src: String?, dest: String?, max: Long) {}
            override fun count(count: Long): Boolean { done += count; return progress(done) }
            override fun end() {}
        }
        sftp.get(remote, local.absolutePath, monitor, if (start > 0) ChannelSftp.RESUME else ChannelSftp.OVERWRITE)
        if (local.length() != size) throw java.io.IOException("Download of ${Scan.name(remote)} stopped at ${local.length()} of $size bytes")
    }

    /** The login's home folder on the server, e.g. /home/brett. */
    val home: String by lazy { runCatching { sftp.home }.getOrDefault("").trimEnd('/') }

    /** [path] as the server sees it from /: relative paths start in [home]. */
    fun absolute(path: String) = if (path.startsWith("/")) path.trimEnd('/') else "$home/${path.trim('/')}"

    /** Reads [remote] from byte [skip] on. */
    fun streamFrom(remote: String, skip: Long): java.io.InputStream = sftp.get(remote, null, skip)

    /** Writes [bytes] to [remote] (a .torrent into the watch folder). */
    fun upload(bytes: ByteArray, remote: String) {
        val tmp = "$remote.part"
        sftp.put(java.io.ByteArrayInputStream(bytes), tmp, ChannelSftp.OVERWRITE)
        runCatching { sftp.rm(remote) }
        sftp.rename(tmp, remote)
    }

    /** Runs a shell command on the server; returns what it printed. [input] goes to its stdin. */
    fun exec(cmd: String, input: ByteArray? = null, timeoutMs: Long = 20_000): String {
        val ch = session.openChannel("exec") as com.jcraft.jsch.ChannelExec
        ch.setCommand(cmd)
        val err = java.io.ByteArrayOutputStream()
        ch.setErrStream(err)
        val out = java.io.ByteArrayOutputStream()
        val ins = ch.inputStream
        val os = ch.outputStream
        ch.connect(timeoutMs.toInt())
        try {
            input?.let { os.write(it); os.flush() }
            os.close()
            val buf = ByteArray(16384)
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                while (ins.available() > 0) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                if (ch.isClosed) { if (ins.available() > 0) continue; break }
                if (System.currentTimeMillis() > end) throw java.io.IOException("The server command didn't finish in time")
                Thread.sleep(50)
            }
        } finally { ch.disconnect() }
        return out.toString(Charsets.UTF_8.name())
    }

    /** One request over a Unix socket on the server (rTorrent's control socket), through the SSH login. */
    fun socketCall(socketPath: String, request: ByteArray, timeoutMs: Int = 20_000): ByteArray {
        val ch = session.openChannel("direct-streamlocal@openssh.com") as com.jcraft.jsch.ChannelDirectStreamLocal
        ch.socketPath = socketPath
        return channelCall(ch, request, timeoutMs)
    }

    /** One request to host:port as seen from the server (rTorrent listening on 127.0.0.1:5000, say). */
    fun tcpCall(host: String, port: Int, request: ByteArray, timeoutMs: Int = 20_000): ByteArray {
        val ch = session.openChannel("direct-tcpip") as com.jcraft.jsch.ChannelDirectTCPIP
        ch.setHost(host); ch.setPort(port)
        return channelCall(ch, request, timeoutMs)
    }

    private fun channelCall(ch: com.jcraft.jsch.Channel, request: ByteArray, timeoutMs: Int): ByteArray {
        val ins = ch.inputStream
        val os = ch.outputStream
        ch.connect(timeoutMs)
        try {
            os.write(request); os.flush()
            return ins.readBytes()
        } finally { ch.disconnect() }
    }

    /** Makes folder [path] and any missing folders above it. */
    fun mkdirs(path: String) {
        val abs = absolute(path)
        var cur = ""
        for (part in abs.split('/').filter { it.isNotEmpty() }) {
            cur += "/$part"
            if (!exists(cur)) runCatching { sftp.mkdir(cur) }
        }
    }

    fun exists(path: String): Boolean = try { sftp.lstat(path); true } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) false else throw e
    }

    /** Deletes a file, or a folder and everything in it. Missing is fine (already gone). */
    fun delete(path: String) {
        val a = try { sftp.lstat(path) } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return else throw e
        }
        if (a.isDir && !a.isLink) {
            @Suppress("UNCHECKED_CAST")
            val entries = sftp.ls(path) as java.util.Vector<ChannelSftp.LsEntry>
            for (e in entries) if (e.filename != "." && e.filename != "..") delete("$path/${e.filename}")
            sftp.rmdir(path)
        } else sftp.rm(path)
    }

    override fun close() {
        runCatching { sftp.disconnect() }
        runCatching { session.disconnect() }
    }

    companion object {
        /** Files smaller than this come down over one connection. */
        var PARALLEL_FROM = 16L * 1024 * 1024

        /** The connection counts the speed test tries. Not higher: each is a real SSH login and the seedbox caps how many it allows at once. */
        val SPEED_TEST_COUNTS = listOf(1, 2, 4, 8, 12, 16)

        /**
         * Reads [bytes] of [remote] starting at [start], split across [parts] separate logins, throwing the data away.
         * Returns the speed in MB/s (0 if it couldn't be measured). Used by the speed test, not for real downloads.
         */
        fun sampleSpeed(first: Server, open: () -> Server, remote: String, start: Long, bytes: Long, parts: Int): Double {
            val slice = (bytes / parts).coerceAtLeast(1)
            val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
            val t0 = System.nanoTime()
            val threads = (0 until parts).map { i ->
                Thread {
                    var own: Server? = null
                    try {
                        val srv = if (i == 0) first else open().also { own = it }
                        val from = start + i * slice
                        val len = if (i == parts - 1) bytes - i * slice else slice
                        srv.streamFrom(remote, from).use { ins ->
                            val buf = ByteArray(64 * 1024); var got = 0L
                            while (got < len && failed.get() == null) {
                                val r = ins.read(buf, 0, minOf(buf.size.toLong(), len - got).toInt())
                                if (r < 0) break; got += r
                            }
                        }
                    } catch (e: Throwable) { failed.compareAndSet(null, e) } finally { runCatching { own?.close() } }
                }.apply { name = "speedtest-$i"; start() }
            }
            threads.forEach { it.join() }
            failed.get()?.let { throw it }
            val secs = (System.nanoTime() - t0) / 1e9
            return if (secs <= 0) 0.0 else bytes / 1024.0 / 1024.0 / secs
        }

        /** Times each of [counts] on a real file ([remote], [size] bytes) and returns the MB/s each reached. A count that fails is left out. */
        fun benchmark(first: Server, open: () -> Server, remote: String, size: Long, counts: List<Int> = SPEED_TEST_COUNTS, note: (String) -> Unit = {}): Map<Int, Double> {
            // A sample big enough to reach full speed, small enough that a region per trial still fits the file.
            val sample = minOf(16L * 1024 * 1024, (size / (counts.size + 1))).coerceAtLeast(256 * 1024)
            val out = linkedMapOf<Int, Double>()
            counts.forEachIndexed { idx, c ->
                val start = (idx.toLong() * sample).coerceAtMost((size - sample).coerceAtLeast(0))
                val sp = runCatching { sampleSpeed(first, open, remote, start, sample, c.coerceAtMost(16)) }
                    .getOrElse { note("${c}: failed (${it.javaClass.simpleName})"); return@forEachIndexed }
                out[c] = sp
                note("${c} at once: ${"%.1f".format(sp)} MB/s")
            }
            return out
        }

        /** The fewest connections that still reaches (within 10% of) the top speed — fewer is steadier and kinder to the seedbox. */
        fun bestCount(speeds: Map<Int, Double>, default: Int = 4): Int {
            val top = speeds.values.maxOrNull() ?: return default
            if (top <= 0) return default
            return speeds.entries.filter { it.value >= top * 0.9 }.minOf { it.key }
        }

        /**
         * Downloads [remote] in [parts] pieces at once, each over its own login from [open], which is usually
         * several times faster from a seedbox than one connection. Carries on after an interruption: how far each
         * piece got is kept in `<file>.parts` next to it. [progress] gets the bytes so far.
         */
        fun downloadParallel(first: Server, open: () -> Server, remote: String, size: Long, local: File, parts: Int,
                             progress: (Long) -> Unit) {
            val marks = File(local.path + ".parts")
            if (parts <= 1 || size < PARALLEL_FROM || (!marks.exists() && local.exists() && local.length() in 1 until size)) {
                // Small file, one connection chosen, or an earlier one-connection download to finish.
                first.download(remote, size, local) { progress(it); true }; return
            }
            if (!marks.exists() && local.exists() && local.length() == size) { progress(size); return }
            local.parentFile?.mkdirs()
            // Each piece: start, how far it got, end.
            val n = parts.coerceIn(2, 16)
            val saved = runCatching {
                marks.readLines().filter { it.isNotBlank() }.map { l -> l.trim().split(' ').map { it.toLong() } }
                    .takeIf { it.isNotEmpty() && it.all { r -> r.size == 3 } && it.last()[2] == size }
            }.getOrNull()
            val starts = saved?.map { it[0] } ?: (0 until n).map { size * it / n }
            val ends = saved?.map { it[2] } ?: (1..n).map { size * it / n }
            val done = java.util.concurrent.atomic.AtomicLongArray(starts.size).also { a ->
                saved?.forEachIndexed { i, r -> a.set(i, r[1] - r[0]) }
            }
            java.io.RandomAccessFile(local, "rw").use { if (it.length() != size) it.setLength(size) }
            fun save() = synchronized(marks) {
                marks.writeText(starts.indices.joinToString("\n") { "${starts[it]} ${starts[it] + done.get(it)} ${ends[it]}" })
            }
            save()
            fun total() = (0 until done.length()).sumOf { done.get(it) }
            val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
            val threads = starts.indices.map { i ->
                Thread {
                    var own: Server? = null
                    try {
                        if (starts[i] + done.get(i) >= ends[i]) return@Thread
                        val srv = if (i == 0) first else open().also { own = it }
                        java.io.RandomAccessFile(local, "rw").use { raf ->
                            var pos = starts[i] + done.get(i)
                            raf.seek(pos)
                            srv.streamFrom(remote, pos).use { ins ->
                                val buf = ByteArray(64 * 1024)
                                while (pos < ends[i] && failed.get() == null) {
                                    val want = minOf(buf.size.toLong(), ends[i] - pos).toInt()
                                    val r = ins.read(buf, 0, want)
                                    if (r < 0) throw java.io.IOException("The server ended ${Scan.name(remote)} early")
                                    raf.write(buf, 0, r); pos += r; done.addAndGet(i, r.toLong())
                                }
                            }
                        }
                    } catch (e: Throwable) {
                        failed.compareAndSet(null, e)
                    } finally { runCatching { own?.close() } }
                }.apply { name = "download-$i"; start() }
            }
            var lastSave = System.currentTimeMillis()
            while (threads.any { it.isAlive }) {
                Thread.sleep(250)
                progress(total())
                if (System.currentTimeMillis() - lastSave > 2000) { save(); lastSave = System.currentTimeMillis() }
            }
            save()
            failed.get()?.let { throw it }
            if (total() != size) throw java.io.IOException("Download of ${Scan.name(remote)} stopped at ${total()} of $size bytes")
            marks.delete()
            progress(size)
        }

        /** Logs in. [savedKey] is the key remembered last time ("" the first time); [saveKey] remembers a new one. */
        fun open(host: String, port: Int, user: String, password: String, savedKey: String, saveKey: (String) -> Unit,
                 timeoutMs: Int = 20_000): Server {
            val jsch = JSch()
            jsch.hostKeyRepository = TrustFirst(savedKey, saveKey)
            val s = jsch.getSession(user, host, port)
            s.setPassword(password)
            s.setConfig("StrictHostKeyChecking", "yes")
            s.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            // No UserInfo: JSch then tries the password once. With one, it re-asked for the same password after a
            // refusal until the server hung up ("Too many authentication failures", v1.0).
            s.serverAliveInterval = 15_000
            try {
                s.connect(timeoutMs)
            } catch (e: com.jcraft.jsch.JSchException) {
                if ((e.message ?: "").contains("HostKey", true) && savedKey.isNotEmpty()) throw KeyChanged()
                throw e
            }
            val ch = s.openChannel("sftp") as ChannelSftp
            ch.connect(timeoutMs)
            return Server(s, ch)
        }
    }

    /** Trusts the server's key the first time, and only that key after. */
    private class TrustFirst(private var saved: String, private val save: (String) -> Unit) : HostKeyRepository {
        override fun check(host: String?, key: ByteArray?): Int {
            val k = Base64.getEncoder().encodeToString(key ?: return HostKeyRepository.NOT_INCLUDED)
            if (saved.isEmpty()) { saved = k; save(k); return HostKeyRepository.OK }
            return if (saved == k) HostKeyRepository.OK else HostKeyRepository.CHANGED
        }
        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID() = "audiobooks"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }
}
