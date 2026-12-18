package com.bsippel.thermo

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Settings and sign-ins. Secrets (passwords, tokens) are encrypted with an AES key that lives in
 * the Android Keystore and can't be copied off the phone; backups are off for the app.
 */
class Vault(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("grill", Context.MODE_PRIVATE)

    private val key: SecretKey by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }
            .generateKey()
    }

    fun putSecret(name: String, value: String?) {
        if (value == null) {
            prefs.edit().remove("s.$name").apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val out = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString("s.$name", Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    fun secret(name: String): String? = runCatching {
        val raw = Base64.decode(prefs.getString("s.$name", null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12)) }
        String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }.getOrNull()

    fun get(name: String): String? = prefs.getString(name, null)
    fun put(name: String, value: String?) = prefs.edit().putString(name, value).apply()

    // ThermoMaven
    var tmEmail by plain("tm.email")
    var tmRegion by plain("tm.region")
    var tmPasswordMd5 by secretField("tm.pw")
    var tmToken by secretField("tm.token")

    // GE SmartHQ
    var geEmail by plain("ge.email")
    var gePassword by secretField("ge.pw")
    var geRefreshToken by secretField("ge.refresh")

    /** Whether a sign-in is saved, without decrypting it. */
    val hasTmSignIn: Boolean get() = tmEmail != null && prefs.contains("s.tm.pw")
    val hasGeSignIn: Boolean get() = prefs.contains("s.ge.refresh")

    var celsius: Boolean
        get() = prefs.getBoolean("celsius", false)
        set(v) = prefs.edit().putBoolean("celsius", v).apply()

    /** A stable random id the ThermoMaven server sees as this phone. */
    val deviceSn: String
        get() = get("tm.sn") ?: java.util.UUID.randomUUID().toString().replace("-", "").also { put("tm.sn", it) }

    private fun plain(name: String) = object : kotlin.properties.ReadWriteProperty<Any?, String?> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = get(name)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String?) = put(name, value)
    }

    private fun secretField(name: String) = object : kotlin.properties.ReadWriteProperty<Any?, String?> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = secret(name)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String?) = putSecret(name, value)
    }

    companion object {
        private const val ALIAS = "grill-temps-vault"
    }
}
