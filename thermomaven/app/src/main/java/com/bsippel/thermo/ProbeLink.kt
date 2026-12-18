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
        val p12 = URL(cert.getString("p12Url")).openStream().use { it.readBytes() }
        val password = cert.getString("p12Password").toCharArray()
        val keyStore = KeyStore.getInstance("PKCS12").apply { load(p12.inputStream(), password) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, password) }
        val ssl = SSLContext.getInstance("TLSv1.2").apply { init(kmf.keyManagers, null, null) }

        val clientId = cert.getString("clientId")
        // The client id is android-<userId>-<region>-<sn>; the broker follows its region.
        val idRegion = clientId.split("-").getOrNull(2) ?: region
        topics.addAll(cert.optJSONArray("subTopics")?.strings() ?: emptyList())

        val c = MqttClient("ssl://${ThermoMaven.broker(idRegion)}:8883", clientId, MemoryPersistence())
        c.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                topics.forEach { runCatching { c.subscribe(it, 0) } }
                // Listing devices over HTTP makes the broker send user:device:list.
                Thread { runCatching { api.pokeDeviceList() } }.start()
            }

            override fun connectionLost(cause: Throwable?) {
                onError("Lost the thermometer connection; reconnecting…")
            }

            override fun messageArrived(topic: String, message: MqttMessage) {
                runCatching { handle(topic, JSONObject(String(message.payload, Charsets.UTF_8))) }
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        })
        val options = MqttConnectOptions().apply {
            isCleanSession = true
            keepAliveInterval = 30
            isAutomaticReconnect = true
            mqttVersion = MqttConnectOptions.MQTT_VERSION_3_1_1
            socketFactory = ssl.socketFactory
        }
        c.connect(options)
        client = c
    }

    private fun handle(topic: String, msg: JSONObject) {
        val type = msg.optString("cmdType")
        val data = msg.optJSONObject("cmdData") ?: return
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

    fun close() {
        runCatching { client?.disconnectForcibly(1000, 1000) }
        runCatching { client?.close() }
        client = null
    }
}
