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
        /** Logs in. [savedKey] is the key remembered last time ("" the first time); [saveKey] remembers a new one. */
        fun open(host: String, port: Int, user: String, password: String, savedKey: String, saveKey: (String) -> Unit,
                 timeoutMs: Int = 20_000): Server {
            val jsch = JSch()
            jsch.hostKeyRepository = TrustFirst(savedKey, saveKey)
            val s = jsch.getSession(user, host, port)
            s.setPassword(password)
            s.setConfig("StrictHostKeyChecking", "yes")
            s.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            s.userInfo = object : UserInfo {
                override fun getPassphrase(): String? = null
                override fun getPassword(): String = password
                override fun promptPassword(message: String?) = true
                override fun promptPassphrase(message: String?) = false
                override fun promptYesNo(message: String?) = false
                override fun showMessage(message: String?) {}
            }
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
