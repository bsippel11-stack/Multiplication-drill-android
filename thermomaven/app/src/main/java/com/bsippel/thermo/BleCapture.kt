package com.bsippel.thermo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque
import java.util.UUID

/**
 * Records what the thermometer says over Bluetooth, so its format can be worked out.
 * ThermoMaven doesn't publish its Bluetooth protocol and no one has posted it, so this
 * step comes before Bluetooth readings can be shown.
 *
 * Only listens: it scans, connects, lists the services, reads what can be read and turns on
 * every notification. It never writes a command. Everything goes into the diagnostics log
 * ("ble" lines), alongside the cloud's readings every few seconds, so the bytes can be matched
 * to known temperatures. Bytes are written with spaces so the log's id masking leaves them alone.
 */
@SuppressLint("MissingPermission") // the caller checks the Bluetooth permissions first
class BleCapture(context: Context, private val cloudNow: () -> String) {

    data class Found(val device: BluetoothDevice, val name: String, val rssi: Int, val likely: Boolean)

    private val app = context.applicationContext
    private val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private var scanCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private val queue = ArrayDeque<() -> Boolean>()
    private var busy = false
    private var target: String? = null
    private var lastAdvert = 0L
    var lines = 0
        private set

    // --- read-only "talk" mode: send the BluFi handshake and decode the base's replies (never changes anything) ---
    /** Identity for the handshake. [knownDeviceId] non-null uses instant "direct" mode; null pairs (OK button on the base). */
    data class Talk(val userId: String, val knownDeviceId: String?, val onDeviceId: (String) -> Unit)
    private var talk: Talk? = null
    private var ff01: BluetoothGattCharacteristic? = null   // write
    private var ff02: BluetoothGattCharacteristic? = null   // notify
    private var reassembler = Blufi.Reassembler()
    private var txSeq = 0
    private var cmdSeq = 0
    private var handshakeStarted = false
    private var mtu = 23
    private var statusCb: ((String) -> Unit)? = null
    private val chunk get() = minOf(253, maxOf(20, mtu - 3 - 6))   // one fragment must fit one ATT write

    val available get() = adapter != null
    val enabled get() = adapter?.isEnabled == true

    private fun log(msg: String) {
        lines++
        Diag.log("ble", msg)
    }

    // ------------------------------------------------------------------ scan

    /** Scans for [seconds]; reports every named device, likely thermometers first. */
    fun scan(seconds: Int, onUpdate: (List<Found>) -> Unit, onDone: () -> Unit) {
        val scanner = adapter?.bluetoothLeScanner ?: return onDone()
        val found = LinkedHashMap<String, Found>()
        log("scan started (${seconds}s)")
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: r.device.name ?: return
                val likely = LIKELY.containsMatchIn(name)
                if (r.device.address !in found) {
                    log("seen \"$name\" rssi ${r.rssi}${if (likely) " (looks like a thermometer)" else ""} adv: ${hex(r.scanRecord?.bytes)}")
                }
                found[r.device.address] = Found(r.device, name, r.rssi, likely)
                main.post { onUpdate(found.values.sortedWith(compareBy({ !it.likely }, { -it.rssi }))) }
            }

            override fun onScanFailed(errorCode: Int) {
                log("scan failed: error $errorCode")
            }
        }
        scanCallback = cb
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        main.postDelayed({
            if (scanCallback === cb) stopScan()
            log("scan finished: ${found.size} named devices")
            onDone()
        }, seconds * 1000L)
    }

    private fun stopScan() {
        scanCallback?.let { runCatching { adapter?.bluetoothLeScanner?.stopScan(it) } }
        scanCallback = null
    }

    // ------------------------------------------------------------------ record

    /**
     * Connects to [f] and records until [stop] (or [maxSeconds]). [onStatus] gets short progress text.
     * With [talk] set, also sends the read-only BluFi handshake and decodes the base's replies.
     */
    fun record(f: Found, maxSeconds: Int, talk: Talk? = null, onStatus: (String) -> Unit) {
        stop()
        this.talk = talk
        statusCb = onStatus
        reassembler = Blufi.Reassembler(); txSeq = 0; cmdSeq = 0; handshakeStarted = false; mtu = 23
        ff01 = null; ff02 = null
        target = f.device.address
        log("recording \"${f.name}\"${if (talk != null) " [talk]" else ""} — cloud now: ${cloudNow()}")
        onStatus("Connecting to ${f.name}…")

        // Its advertisements may carry readings too: keep listening to them while connected.
        val adv = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                if (r.device.address != target) return
                val now = System.currentTimeMillis()
                if (now - lastAdvert < 2000) return
                lastAdvert = now
                log("adv rssi ${r.rssi}: ${hex(r.scanRecord?.bytes)}")
            }
        }
        scanCallback = adv
        adapter?.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), adv)

        gatt = f.device.connectGatt(app, false, callback(onStatus), BluetoothDevice.TRANSPORT_LE)

        // Every 5 s, what the cloud says, to line the bytes up against.
        val tick = object : Runnable {
            override fun run() {
                if (target == null) return
                log("cloud: ${cloudNow()}")
                main.postDelayed(this, 5000)
            }
        }
        main.postDelayed(tick, 5000)
        main.postDelayed({ if (target == f.device.address) { stop(); onStatus("Stopped after ${maxSeconds / 60} minutes.") } },
            maxSeconds * 1000L)
    }

    fun stop() {
        if (target != null) log("recording stopped")
        target = null
        talk = null; ff01 = null; ff02 = null; handshakeStarted = false; reassembler.reset()
        stopScan()
        main.removeCallbacksAndMessages(null)
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        queue.clear()
        busy = false
    }

    private fun callback(onStatus: (String) -> Unit) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log("connection state $newState (status $status)")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    main.post { onStatus("Connected. Reading what it offers…") }
                    if (!g.requestMtu(247)) g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    main.post { onStatus("Disconnected (status $status). It may only allow one phone at a time: close the ThermoMaven app and try again.") }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            log("mtu $mtu (status $status)")
            this@BleCapture.mtu = mtu
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            log("services discovered (status $status): ${g.services.size}")
            var notifying = 0
            for (s in g.services) {
                log("service ${s.uuid}")
                for (c in s.characteristics) {
                    log("  char ${c.uuid} props=${props(c.properties)}")
                    when (short(c.uuid)) { "ff01" -> ff01 = c; "ff02" -> ff02 = c }
                    if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                        enqueue { g.readCharacteristic(c) }
                    }
                    val notify = c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
                    val indicate = c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
                    if (notify || indicate) {
                        notifying++
                        enqueue {
                            g.setCharacteristicNotification(c, true)
                            val d = c.getDescriptor(CCCD) ?: return@enqueue false
                            val value = if (notify) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, value) == 0
                            else @Suppress("DEPRECATION") run { d.value = value; g.writeDescriptor(d) }
                        }
                    }
                }
            }
            main.post { onStatus("Recording: listening to $notifying channels. Leave it running while the probes change temperature.") }
            next()
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            onRead(c, c.value, status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            onRead(c, value, status)

        private fun onRead(c: BluetoothGattCharacteristic, value: ByteArray?, status: Int) {
            log("read ${short(c.uuid)} (status $status): ${hex(value)}${text(value)}")
            busy = false
            next()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            log("listening to ${short(d.characteristic.uuid)} (status $status)")
            busy = false
            next()
            // Once we're listening on ff02, send the handshake (read-only) so the base starts answering.
            if (talk != null && short(d.characteristic.uuid) == "ff02" && !handshakeStarted) {
                handshakeStarted = true
                main.postDelayed({ startHandshake(g) }, 400)
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (short(c.uuid) == "ff01") log("wrote ff01 (status $status)")
            busy = false
            next()
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            onNotify(g, c, c.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            onNotify(g, c, value)
    }

    // ------------------------------------------------------------------ talk (read-only)

    private fun onNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
        log("notify ${short(c.uuid)}: ${hex(value)}")
        if (talk == null || short(c.uuid) != "ff02") return
        val payload = runCatching { reassembler.push(value) }.getOrNull() ?: return
        val json = Blufi.unpack(payload)
        if (json == null) { log("decode failed (${payload.size} bytes): ${hex(payload).take(64)}…"); return }
        Blufi.summarize(json)?.let { log(it) }
        handleMessage(g, json)
    }

    /** First reply handling: pairing receipts (OK button) and the Pair result's device id. */
    private fun handleMessage(g: BluetoothGatt, json: String) {
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return
        val type = o.optString("cmdType")
        val data = o.optJSONObject("cmdData")
        if (type == "device:cmd:receipt" && data != null && data.optInt("cmdError", -1) == 10) {
            main.post { statusCb?.invoke("Press OK on the base now — the Bluetooth icon is flashing (a probe must be docked).") }
        }
        if (type.equals("BT:Pair:Result", true) && data != null && data.optString("result").equals("success", true)) {
            val id = data.optString("deviceId").ifBlank { o.optString("deviceId") }
            if (id.isNotBlank()) { log("paired: deviceId $id"); talk?.onDeviceId?.invoke(id) }
            main.post { statusCb?.invoke("Paired. Reading the probes over Bluetooth…") }
        }
    }

    private fun startHandshake(g: BluetoothGatt) {
        val t = talk ?: return
        val mode = if (t.knownDeviceId != null) "direct" else "pair"
        log("handshake: BT:apply:trust mode=$mode")
        main.post { statusCb?.invoke(if (mode == "pair") "Pairing over Bluetooth — watch for the OK prompt on the base…" else "Connecting over Bluetooth…") }
        sendCommand(g, "BT:apply:trust", Blufi.trust(t.userId, mode), t.knownDeviceId ?: "")
    }

    /** Builds a command, splits it into BluFi frames and writes them to ff01, one ATT write at a time. */
    private fun sendCommand(g: BluetoothGatt, cmdType: String, cmdData: org.json.JSONObject, deviceId: String) {
        val write = ff01 ?: run { log("no ff01 to write to"); return }
        cmdSeq += 1
        val json = Blufi.command(cmdType, cmdData, randomHex32(), cmdSeq, deviceId, System.currentTimeMillis())
        val (frameList, next) = Blufi.frames(txSeq, Blufi.pack(json), chunk)
        txSeq = next
        log("send $cmdType (${frameList.size} frame${if (frameList.size == 1) "" else "s"})")
        for (fr in frameList) enqueue { writeFrame(g, write, fr) }
        next()
    }

    @Suppress("DEPRECATION")
    private fun writeFrame(g: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33)
            g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        else {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = bytes
            g.writeCharacteristic(c)
        }

    private fun randomHex32(): String {
        val b = ByteArray(16); java.security.SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    /** Bluetooth allows one operation at a time: run the next one when the last one answers. */
    private fun enqueue(op: () -> Boolean) {
        queue.addLast(op)
    }

    private fun next() {
        while (!busy && queue.isNotEmpty()) {
            val op = queue.removeFirst()
            busy = runCatching { op() }.getOrDefault(false)
        }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val LIKELY = Regex("thermo|maven|wt0|\\bg[1-4]\\b|\\btm|probe|grill|bbq", RegexOption.IGNORE_CASE)

        /** "0a 1b ff": spaced, so the log's masking of long ids doesn't hide it. */
        fun hex(b: ByteArray?): String = b?.joinToString(" ") { "%02x".format(it) } ?: "(none)"

        /** The bytes as text too, when they look like text (names, versions). */
        fun text(b: ByteArray?): String {
            if (b == null || b.isEmpty() || b.any { it < 0x20 && it != 0.toByte() || it >= 0x7f }) return ""
            return " \"${String(b, Charsets.US_ASCII).trimEnd('\u0000')}\""
        }

        fun short(u: UUID): String = u.toString().let { if (it.endsWith("-0000-1000-8000-00805f9b34fb")) it.substring(4, 8) else it }

        fun props(p: Int) = listOfNotNull(
            "read".takeIf { p and BluetoothGattCharacteristic.PROPERTY_READ != 0 },
            "write".takeIf { p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 },
            "write-nr".takeIf { p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 },
            "notify".takeIf { p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 },
            "indicate".takeIf { p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 },
        ).joinToString("|")
    }
}
