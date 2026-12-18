package com.bsippel.privatedns.setup

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.android.AdbMdns
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Talks to this phone's own Wireless debugging, the same way a computer running
 * `adb pair` and `adb shell` would. Its key is kept in the app's private files, so
 * the phone remembers the pairing.
 */
class AdbClient private constructor(context: Context) : AbsAdbConnectionManager() {

    private val privateKey: PrivateKey
    private val certificate: Certificate

    init {
        api = Build.VERSION.SDK_INT
        val keyFile = File(context.filesDir, "adb.key")
        val certFile = File(context.filesDir, "adb.crt")
        if (keyFile.exists() && certFile.exists()) {
            privateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            certificate = certFile.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
        } else {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val name = X500Name("CN=Private DNS widget")
            val now = System.currentTimeMillis()
            val holder = JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(now), Date(now - 86_400_000L),
                Date(now + 20L * 365 * 86_400_000L), name, pair.public,
            ).build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
            privateKey = pair.private
            certificate = JcaX509CertificateConverter().getCertificate(holder)
            keyFile.writeBytes(privateKey.encoded)
            certFile.writeBytes(certificate.encoded)
        }
    }

    override fun getPrivateKey() = privateKey
    override fun getCertificate() = certificate
    override fun getDeviceName() = "Private DNS widget"

    /** Runs a shell command and returns what it printed. */
    fun shell(command: String): String {
        val out = ByteArrayOutputStream()
        openStream("shell:$command").use { stream ->
            val input = stream.openInputStream()
            val buf = ByteArray(4096)
            while (true) {
                // libadb reports the end of the command's output as "Stream closed" rather than -1.
                val n = try {
                    input.read(buf)
                } catch (e: IOException) {
                    if (stream.isClosed) -1 else throw e
                }
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name()).trim()
    }

    companion object {
        @Volatile private var instance: AdbClient? = null

        fun get(context: Context): AdbClient =
            instance ?: synchronized(this) {
                instance ?: AdbClient(context.applicationContext).also { instance = it }
            }

        /** Waits for this phone to announce a Wireless debugging service; returns its port. */
        fun discover(context: Context, type: String, timeoutMs: Long): Pair<InetAddress?, Int>? {
            var found: Pair<InetAddress?, Int>? = null
            val latch = CountDownLatch(1)
            val mdns = AdbMdns(context, type) { host, port ->
                if (port > 0) {
                    found = host to port
                    latch.countDown()
                }
            }
            mdns.start()
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } finally {
                mdns.stop()
            }
            return found
        }
    }
}
