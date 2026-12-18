package com.bsippel.thermo

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * GE Appliances SmartHQ, as the SmartHQ app speaks it (worked out by the community
 * gehomesdk / ha_gehome projects). Sign-in is GE's own web page; appliances are read and
 * set over a websocket as "ERD" values: hex strings at codes such as 0x5100.
 *
 * A single-oven range such as the GGF600AVSS is the "upper oven" here.
 */
object Ge {
    const val CLIENT_ID = "564c31616c4f7474434b307435412b4d2f6e7672"
    const val CLIENT_SECRET = "6476512b5246446d452f697154444941387052645938466e5671746e5847593d"
    const val REDIRECT_URI = "brillion.4e617a766474657344444e562b5935566e51324a://oauth/redirect"
    const val LOGIN_URL = "https://accounts.brillion.geappliances.com"
    const val API_URL = "https://api.brillion.geappliances.com"

    const val ERD_COOK_MODE = "0x5100"        // what the oven is doing, and at what temperature (°F)
    const val ERD_STATE = "0x5101"            // preheating, baking, ...
    const val ERD_DISPLAY_TEMP = "0x5109"     // the temperature the oven shows (°F)
    const val ERD_REMOTE_ENABLED = "0x510a"   // Remote Enable pressed on the range

    /** The page that signs in; it ends by redirecting to [REDIRECT_URI] with ?code=. */
    fun authorizeUrl() = "$LOGIN_URL/oauth2/auth?client_id=$CLIENT_ID&response_type=code" +
        "&access_type=offline&redirect_uri=" + java.net.URLEncoder.encode(REDIRECT_URI, "UTF-8")

    /** Modes the app offers. Codes are GE's cook modes (ErdOvenCookMode). */
    enum class Mode(val label: String, val code: Int, val fixedTempF: Int? = null) {
        BAKE("Bake", 1),
        CONV_BAKE("Convection bake", 18),
        AIR_FRY("Air fry", 158),
        WARM("Warm", 15, fixedTempF = 170),
    }

    /**
     * The ERD 0x5100 value that starts [modeCode] at [tempF]: mode (1 byte), temperature,
     * cook time, probe temperature, delay, second temperature, second time (2 bytes each).
     * Mode 0 at 0 °F turns the oven off.
     */
    fun cookSetting(modeCode: Int, tempF: Int): String =
        "%02x".format(modeCode) + "%04x".format(tempF) + "0000".repeat(5)

    val OFF = cookSetting(0, 0)

    /** Decodes an ERD 0x5100 value to (mode code, temperature °F). */
    fun parseCookSetting(hex: String): Pair<Int, Int>? =
        if (hex.length < 6) null
        else runCatching { hex.substring(0, 2).toInt(16) to hex.substring(2, 6).toInt(16) }.getOrNull()

    /** A plain words name for the ERD 0x5101 oven state. */
    fun stateText(hex: String?): String {
        val code = hex?.toIntOrNull(16) ?: return "Unknown"
        return when (code) {
            0 -> "Off"
            1, 2, 3, 4 -> "Preheating"
            5, 6 -> "Baking"
            7, 8, 9, 10 -> "Convection baking"
            11, 12 -> "Convection roasting"
            13, 14 -> "Broiling"
            15, 16, 17 -> "Convection broiling"
            18 -> "Keeping warm"
            19 -> "Proofing"
            20 -> "Sabbath mode"
            21, 22, 23, 24, 25, 26 -> "Cleaning"
            27 -> "Delayed start"
            in 33..59 -> "Cooking"
            90, 91 -> "Air frying"
            else -> "On"
        }
    }

    /** Builds a websocket#api request frame. */
    fun apiFrame(method: String, path: String, id: String, body: JSONObject? = null): JSONObject =
        JSONObject()
            .put("kind", "websocket#api")
            .put("action", "api")
            .put("host", API_URL.removePrefix("https://"))
            .put("method", method)
            .put("path", path)
            .put("id", id)
            .apply { if (body != null) put("body", body) }

    fun setErdFrame(userId: String, mac: String, erd: String, value: String) = apiFrame(
        "POST", "/v1/appliance/$mac/erd/$erd", "$mac-setErd-$erd",
        JSONObject()
            .put("kind", "appliance#erdListEntry")
            .put("userId", userId)
            .put("applianceId", mac)
            .put("erd", erd)
            .put("value", value)
            .put("ackTimeout", 10)
            .put("delay", 0),
    )
}

/** The oven as last reported. */
data class OvenState(
    val name: String = "Oven",
    val online: Boolean = false,
    val remoteEnabled: Boolean = false,
    val stateHex: String? = null,
    val modeCode: Int = 0,
    val targetF: Int = 0,
    val displayF: Int? = null,
) {
    val isOn: Boolean get() = modeCode != 0
}

/** GE tokens: the access token lasts about an hour, the refresh token much longer. */
class GeAuth(private val http: OkHttpClient) {
    fun exchangeCode(code: String): JSONObject = token(
        FormBody.Builder()
            .add("code", code)
            .add("client_id", Ge.CLIENT_ID)
            .add("client_secret", Ge.CLIENT_SECRET)
            .add("redirect_uri", Ge.REDIRECT_URI)
            .add("grant_type", "authorization_code")
            .build(),
    )

    fun refresh(refreshToken: String): JSONObject = token(
        FormBody.Builder()
            .add("redirect_uri", Ge.REDIRECT_URI)
            .add("client_id", Ge.CLIENT_ID)
            .add("client_secret", Ge.CLIENT_SECRET)
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .build(),
    )

    private fun token(form: FormBody): JSONObject {
        val req = Request.Builder()
            .url("${Ge.LOGIN_URL}/oauth2/token")
            .header("Authorization", okhttp3.Credentials.basic(Ge.CLIENT_ID, Ge.CLIENT_SECRET))
            .post(form)
            .build()
        Diag.log("ge", "POST /oauth2/token grant=${grantOf(form)}")
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                Diag.log("ge", "token -> HTTP ${r.code}: ${text.take(300)}")
                throw ApiException("GE sign-in answered ${r.code}", tokenExpired = r.code in 400..499)
            }
            val json = JSONObject(text)
            Diag.log("ge", "token -> HTTP ${r.code} keys=${json.keys().asSequence().toList()} expires_in=${json.opt("expires_in")}")
            if (!json.has("access_token")) throw ApiException("GE sign-in gave no token", tokenExpired = true)
            return json
        }
    }

    private fun grantOf(form: FormBody): String =
        (0 until form.size).firstOrNull { form.name(it) == "grant_type" }?.let { form.value(it) } ?: "?"

    /** The websocket address for this access token. */
    fun websocketUrl(accessToken: String): String {
        val req = Request.Builder()
            .url("${Ge.API_URL}/v1/websocket")
            .header("Authorization", "Bearer $accessToken")
            .build()
        Diag.log("ge", "GET /v1/websocket")
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                Diag.log("ge", "websocket address -> HTTP ${r.code}: ${text.take(300)}")
                throw ApiException("GE answered ${r.code}", tokenExpired = r.code == 401 || r.code == 403)
            }
            val endpoint = JSONObject(text).getString("endpoint")
            Diag.log("ge", "websocket address -> ${endpoint.substringBefore("?")}")
            return endpoint
        }
    }
}

/**
 * The live link to the oven. Finds the first oven on the account, keeps its state, and sets it.
 * Callbacks run on OkHttp's thread.
 */
class GeOvenLink(
    private val http: OkHttpClient,
    private val onState: (OvenState) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var socket: WebSocket? = null
    private var userId: String? = null
    private var mac: String? = null
    private var state = OvenState()
    private val erds = HashMap<String, String>()
    private val pinger = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()

    fun connect(url: String) {
        close()
        socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Diag.log("ge", "websocket open (HTTP ${response.code}); subscribing and listing appliances")
                webSocket.send(
                    JSONObject().put("kind", "websocket#subscribe").put("action", "subscribe")
                        .put("resources", JSONArray().put("/appliance/*/erd/*")).toString(),
                )
                webSocket.send(Ge.apiFrame("GET", "/v1/appliance", "List-appliances").toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                Diag.log("ge", "<- ${text.take(400)}")
                runCatching { handle(webSocket, JSONObject(text)) }.onFailure { Diag.error("ge", "reading message", it) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Diag.log("ge", "websocket closed $code $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Diag.error("ge", "websocket (HTTP ${response?.code})", t)
                state = state.copy(online = false)
                onState(state)
                onError("Lost the oven connection: ${t.message ?: "network error"}")
            }
        })
        pinger.scheduleWithFixedDelay({
            socket?.send(JSONObject().put("kind", "websocket#ping").put("id", "keepalive-ping").put("action", "ping").toString())
        }, 30, 30, TimeUnit.SECONDS)
    }

    private fun handle(ws: WebSocket, msg: JSONObject) {
        when (msg.optString("kind")) {
            "websocket#api" -> {
                val body = msg.optJSONObject("body") ?: return
                when (body.optString("kind")) {
                    "appliance#applianceList" -> {
                        userId = body.optString("userId")
                        val items = body.optJSONArray("items")?.objects() ?: emptyList()
                        // An oven, else the first appliance there is.
                        val oven = items.firstOrNull { it.optString("type").contains("OVEN", true) || it.optString("type").contains("RANGE", true) }
                            ?: items.firstOrNull() ?: run { onError("No GE appliance on this SmartHQ account"); return }
                        Diag.log("ge", "appliances: " + items.joinToString { "${it.optString("type")}/${it.optString("nickname")}/${it.optString("online")}" })
                        mac = oven.optString("applianceId").uppercase()
                        state = state.copy(
                            name = oven.optString("nickname").ifBlank { "Oven" },
                            online = oven.optString("online").equals("ONLINE", true),
                        )
                        ws.send(Ge.apiFrame("GET", "/v1/appliance/$mac/erd", "$mac-allErd").toString())
                        onState(state)
                    }
                    "appliance#erdList" -> {
                        if (!body.optString("applianceId").equals(mac, true)) return
                        body.optJSONArray("items")?.objects()?.forEach { erds[it.optString("erd").lowercase()] = it.optString("value") }
                        publish()
                    }
                }
                if (!msg.optBoolean("success", true) && msg.optString("id").contains("setErd")) {
                    onError("The oven refused that (is Remote Enable on?)")
                }
            }
            "publish#erd" -> {
                val item = msg.optJSONObject("item") ?: return
                if (!item.optString("applianceId").equals(mac, true)) return
                erds[item.optString("erd").lowercase()] = item.optString("value")
                publish()
            }
        }
    }

    private fun publish() {
        val cook = erds[Ge.ERD_COOK_MODE]?.let(Ge::parseCookSetting)
        state = state.copy(
            online = true,
            remoteEnabled = erds[Ge.ERD_REMOTE_ENABLED]?.toIntOrNull(16)?.let { it != 0 } ?: state.remoteEnabled,
            stateHex = erds[Ge.ERD_STATE] ?: state.stateHex,
            modeCode = cook?.first ?: state.modeCode,
            targetF = cook?.second ?: state.targetF,
            displayF = erds[Ge.ERD_DISPLAY_TEMP]?.toIntOrNull(16)?.takeIf { it in 1..1000 },
        )
        onState(state)
    }

    /** Starts the oven in [mode] at [tempF], or changes what it is doing. */
    fun start(mode: Ge.Mode, tempF: Int): Boolean = setCook(Ge.cookSetting(mode.code, mode.fixedTempF ?: tempF))

    fun turnOff(): Boolean = setCook(Ge.OFF)

    private fun setCook(value: String): Boolean {
        val u = userId
        val m = mac
        if (u == null || m == null) {
            Diag.log("ge", "can't set the oven yet: userId=${u != null} oven=${m != null}")
            return false
        }
        Diag.log("ge", "-> set ${Ge.ERD_COOK_MODE} = $value")
        return socket?.send(Ge.setErdFrame(u, m, Ge.ERD_COOK_MODE, value).toString()) ?: false
    }

    fun close() {
        socket?.close(1000, null)
        socket = null
    }
}
