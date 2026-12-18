package com.bsippel.thermo

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/**
 * ThermoMaven's cloud, as its own app speaks it (worked out by the community projects
 * djiesr/ThermoMaven-ha, kingchddg901/ha-thermomaven and awgneo/thermomaven-control).
 *
 * Every request is a POST signed with md5(appKey | sorted x-headers | body).
 * Temperatures are whole tenths of a degree Fahrenheit: 1650 = 165.0 °F.
 */
object ThermoMaven {
    const val APP_ID = "ap4060eff28137181bd"
    const val APP_KEY = "bcd4596f1bb8419a92669c8017bf25e8"
    const val APP_VERSION = "1906"

    // Countries the app sends to the European servers.
    val EUROPE = setOf(
        "AT", "BE", "BG", "CH", "CZ", "DE", "DK", "ES", "FI", "FR", "HU", "IE", "IS", "IT",
        "LU", "NL", "NO", "PL", "PT", "RO", "RS", "SE", "SK", "TR", "UK",
    )

    fun baseUrl(region: String) =
        if (region in EUROPE) "https://api.iot.thermomaven.de" else "https://api.iot.thermomaven.com"

    fun broker(region: String) =
        if (region in EUROPE) "a2ubmaqm3a642j-ats.iot.eu-central-1.amazonaws.com"
        else "a2ubmaqm3a642j-ats.iot.us-west-2.amazonaws.com"

    fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** The x-sign header: md5 of the app key, the x-headers sorted by name, and the body. */
    fun sign(headers: Map<String, String>, body: String): String {
        val joined = headers.toSortedMap().entries.joinToString(";") { "${it.key}=${it.value}" }
        var s = "$APP_KEY|$joined"
        if (body.isNotBlank()) s += "|$body"
        return md5(s.replace("\n", ""))
    }

    fun newCmdId(): String = UUID.randomUUID().toString().replace("-", "")

    /** Body of a cooking:action that starts a cook, or changes a running one's target. */
    fun targetCommand(device: Device, probe: Probe, targetTenthsF: Int): JSONObject {
        val running = probe.isCooking && probe.cookUuid != null
        val startClient = if (running) probe.startClient ?: "android" else "android"
        val data = JSONObject()
            .put("probeColor", probe.color)
            .put("cookingAction", 1) // START; with the running cook's uuid it just changes the target
            .put("cookingMode", if (running) probe.cookingMode ?: "manual" else "manual")
            .put("cookUuid", if (running) probe.cookUuid else newCmdId())
            .put("startClient", startClient)
            .put("setParams", JSONArray().put(JSONObject().put("setTemperature", targetTenthsF)))
            // A cook started on the device itself carries no cooking data.
            .put("cookingData", if (startClient == "device") JSONObject.NULL else manualCook())
        return command(device, "cooking:action", data)
    }

    /** Body of a cooking:action that finishes the probe's cook. */
    fun finishCommand(device: Device, probe: Probe): JSONObject = command(
        device, "cooking:action",
        JSONObject().put("probeColor", probe.color).put("cookingAction", 5).put("cookUuid", probe.cookUuid),
    )

    private fun manualCook() = JSONObject()
        .put("dataType", "manual").put("dataId", "").put("dataName", "Manual cook").put("dataImgUrl", "")

    private fun command(device: Device, verb: String, data: JSONObject) = JSONObject()
        .put("deviceId", device.id)
        .put("deviceType", "thermometer")
        .put("cmdType", "${device.model}:$verb")
        .put("cmdId", newCmdId())
        .put("cmdData", data)
}

/** [serverCode] is set when the server itself answered and refused (not a network failure). */
class ApiException(message: String, val tokenExpired: Boolean = false, val serverCode: String? = null) : Exception(message)

/** The account or password was refused at sign-in: ask for it again rather than retrying. */
class SignInRefused(message: String) : Exception(message)

/** A signed-in ThermoMaven account. Blocking calls: run them off the main thread. */
class ThermoMavenClient(
    private val region: String,
    private val deviceSn: String,
    var token: String? = null,
) {
    private val base = ThermoMaven.baseUrl(region)

    /** Signs in; [passwordMd5] is md5 of the password, which is all the server ever sees. */
    fun login(email: String, passwordMd5: String): JSONObject {
        val data = try {
            post(
            "/app/account/login",
            JSONObject()
                .put("accountName", email)
                .put("accountPassword", passwordMd5)
                    .put("deviceInfo", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} ${android.os.Build.VERSION.RELEASE}"),
            ) as JSONObject
        } catch (e: ApiException) {
            // The server answered "no" (wrong password, unknown account): not worth retrying.
            if (e.serverCode != null) throw SignInRefused(e.message?.substringBefore(" (code") ?: "Sign-in refused")
            throw e
        }
        token = data.getString("token")
        return data
    }

    /** The certificate and topics for the live MQTT feed. */
    fun mqttCert(): JSONObject = post("/app/mqtt/cert/apply", JSONObject()) as JSONObject

    /** Lists the account's devices; also makes the broker send a fresh user:device:list. */
    fun pokeDeviceList() {
        post("/app/device/share/my/device/list", JSONObject())
        post("/app/device/share/shared/device/list", JSONObject())
    }

    fun send(command: JSONObject) {
        post("/app/command/send", command)
    }

    /** What came back, without the values: the keys of an object, or a list's length. */
    private fun describe(data: Any?): String = when (data) {
        is JSONObject -> " data keys=" + data.keys().asSequence().toList()
        is JSONArray -> " data items=${data.length()}" +
            (0 until data.length()).mapNotNull { data.optJSONObject(it) }
                .joinToString(prefix = " ", separator = ", ") { "${it.optString("deviceModel")}:${it.optString("deviceName")}" }
        null, JSONObject.NULL -> ""
        else -> " data=${data.toString().take(60)}"
    }

    private fun post(path: String, body: JSONObject): Any? {
        val bodyStr = if (body.length() == 0) "" else body.toString()
        val headers = mapOf(
            "x-appId" to ThermoMaven.APP_ID,
            "x-appVersion" to ThermoMaven.APP_VERSION,
            "x-deviceSn" to deviceSn,
            "x-lang" to "en_US",
            "x-nonce" to ThermoMaven.newCmdId(),
            "x-region" to region,
            "x-timestamp" to System.currentTimeMillis().toString(),
            "x-token" to (token ?: "none"),
        )
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.setRequestProperty("x-sign", ThermoMaven.sign(headers, bodyStr))
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "okhttp/4.12.0")
            Diag.log("tm", "POST $base$path (token: ${if (token == null) "none" else "yes"})")
            val started = System.currentTimeMillis()
            conn.outputStream.use { it.write(bodyStr.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            val ms = System.currentTimeMillis() - started
            if (code != 200) {
                Diag.log("tm", "$path -> HTTP $code in ${ms}ms: ${text.take(300)}")
                throw ApiException("ThermoMaven answered HTTP $code", tokenExpired = code == 401)
            }
            val json = JSONObject(text)
            // Never log data: it holds the token. The code and message say what went wrong.
            Diag.log("tm", "$path -> code=${json.optString("code")} msg=${json.optString("msg", json.optString("message"))} in ${ms}ms" +
                describe(json.opt("data")))
            if (json.optString("code") != "0") {
                val msg = json.optString("msg", json.optString("message", "error ${json.optString("code")}"))
                val expired = msg.contains("token", ignoreCase = true) || msg.contains("login", ignoreCase = true)
                throw ApiException("$msg (code ${json.optString("code")})", tokenExpired = expired, serverCode = json.optString("code"))
            }
            return json.opt("data")
        } finally {
            conn.disconnect()
        }
    }
}
