package com.bsippel.thermo

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.net.URL
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * The live feed from ThermoMaven's AWS IoT broker: the account's devices, then each
 * base station's status report every few seconds. Only listens; commands go over HTTP.
 * Callbacks run on Paho's thread.
 */
class ProbeLink(
    private val api: ThermoMavenClient,
    private val region: String,
    private val onDevices: (List<Device>) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var client: MqttClient? = null
    private val devices = LinkedHashMap<String, Device>()
    private val topics = LinkedHashSet<String>()

    /** Blocking: fetches the certificate and connects. Run off the main thread. */
    fun connect() {
        val cert = api.mqttCert()
        Diag.log("mqtt", "certificate: keys=${cert.keys().asSequence().toList()} topics=${cert.optJSONArray("subTopics")}")
        val p12 = URL(cert.getString("p12Url")).openStream().use { it.readBytes() }
        Diag.log("mqtt", "downloaded certificate file: ${p12.size} bytes")
        val password = cert.getString("p12Password").toCharArray()
        val keyStore = KeyStore.getInstance("PKCS12").apply { load(p12.inputStream(), password) }
        Diag.log("mqtt", "certificate opened: entries=${keyStore.aliases().toList().size}")
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, password) }
        val ssl = SSLContext.getInstance("TLSv1.2").apply { init(kmf.keyManagers, null, null) }

        val clientId = cert.getString("clientId")
        // The client id is android-<userId>-<region>-<sn>; the broker follows its region.
        val idRegion = clientId.split("-").getOrNull(2) ?: region
        topics.addAll(cert.optJSONArray("subTopics")?.strings() ?: emptyList())

        val uri = "ssl://${ThermoMaven.broker(idRegion)}:8883"
        Diag.log("mqtt", "connecting to $uri as $clientId (region $idRegion)")
        val c = MqttClient(uri, clientId, MemoryPersistence())
        c.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                Diag.log("mqtt", "connected (reconnect=$reconnect); subscribing to ${topics.size} topics")
                topics.forEach { t ->
                    runCatching { c.subscribe(t, 0) }
                        .onSuccess { Diag.log("mqtt", "subscribed $t") }
                        .onFailure { Diag.error("mqtt", "subscribe $t", it) }
                }
                // Listing devices over HTTP makes the broker send user:device:list.
                Thread {
                    runCatching { api.pokeDeviceList() }.onFailure { Diag.error("tm", "device list", it) }
                }.start()
            }

            override fun connectionLost(cause: Throwable?) {
                cause?.let { Diag.error("mqtt", "connection lost", it) } ?: Diag.log("mqtt", "connection lost")
                onError("Lost the thermometer connection; reconnecting…")
            }

            override fun messageArrived(topic: String, message: MqttMessage) {
                runCatching { handle(topic, JSONObject(String(message.payload, Charsets.UTF_8))) }
                    .onFailure { Diag.error("mqtt", "reading message on $topic", it) }
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        })
        val options = MqttConnectOptions().apply {
            isCleanSession = true
            keepAliveInterval = 30
            connectionTimeout = 20
            isAutomaticReconnect = true
            mqttVersion = MqttConnectOptions.MQTT_VERSION_3_1_1
            socketFactory = ssl.socketFactory
        }
        c.connect(options)
        Diag.log("mqtt", "connect() returned")
        client = c
    }

    private fun handle(topic: String, msg: JSONObject) {
        val type = msg.optString("cmdType")
        val data = msg.optJSONObject("cmdData")
        Diag.log("mqtt", "message $type on $topic" + summary(type, data))
        if (data == null) return
        when {
            type == "user:device:list" -> {
                for ((device, deviceTopics) in Device.parseList(data)) {
                    devices[device.id] = devices[device.id]?.let { old ->
                        // Keep the live readings; take the new name and model.
                        old.copy(name = device.name, model = device.model)
                    } ?: device
                    for (t in deviceTopics) if (topics.add(t)) runCatching { client?.subscribe(t, 0) }
                }
                onDevices(devices.values.toList())
            }
            type.endsWith(":status:report") -> {
                // Topic: device/<model>/<deviceId>/pub
                val id = msg.optString("deviceId").ifBlank { topic.split("/").getOrNull(2) ?: return }
                val model = msg.optString("deviceModel").ifBlank { type.substringBefore(":") }
                val base = devices[id] ?: Device(id, model, "Thermometer", true, null, emptyList())
                devices[id] = base.withStatus(data)
                onDevices(devices.values.toList())
            }
            type == "device:cmd:receipt" -> {
                if (data.optString("executeResult") == "failure" || data.optInt("cmdError", 0) != 0) {
                    onError("The thermometer refused that (error ${data.optInt("cmdError")}). Is the probe out of the dock?")
                }
            }
        }
    }

    private fun summary(type: String, data: JSONObject?): String = when {
        data == null -> " (no cmdData)"
        type == "user:device:list" -> " devices=" + (data.optJSONArray("devices")?.objects()
            ?.joinToString { "${it.optString("deviceModel")}/${it.optString("deviceName")} id=${it.optString("deviceId").isNotBlank()}" } ?: "none")
        type.endsWith(":status:report") -> " ${data.optString("globalStatus")} probes=" + (data.optJSONArray("probes")?.objects()
            ?.joinToString { "${it.optString("probeColor")}:${it.optString("cookingState")}:${it.opt("curTemperature")}" } ?: "none")
        else -> " " + data.toString().take(200)
    }

    fun close() {
        Diag.log("mqtt", "closing")
        runCatching { client?.disconnectForcibly(1000, 1000) }
        runCatching { client?.close() }
        client = null
    }
}
