package com.bsippel.yamaha

import android.content.Context
import com.bsippel.yamaha.core.Capabilities
import com.bsippel.yamaha.core.Mode
import com.bsippel.yamaha.core.Profile
import org.json.JSONObject

/** Saved setup and the two button profiles. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("stereo", Context.MODE_PRIVATE)

    var caps: Capabilities?
        get() = prefs.getString("caps", null)?.let { runCatching { Capabilities.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = prefs.edit().putString("caps", v?.toJson()?.toString()).apply()

    fun profile(mode: Mode): Profile? =
        prefs.getString("profile_${mode.name}", null)?.let { runCatching { Profile.fromJson(JSONObject(it)) }.getOrNull() }

    fun saveProfile(mode: Mode, p: Profile) = prefs.edit().putString("profile_${mode.name}", p.toJson().toString()).apply()

    var active: Mode?
        get() = prefs.getString("active", null)?.let { runCatching { Mode.valueOf(it) }.getOrNull() }
        set(v) = prefs.edit().putString("active", v?.name).apply()
}
