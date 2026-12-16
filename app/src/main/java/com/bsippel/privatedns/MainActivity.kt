package com.bsippel.privatedns

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast

/** Setup screen: permission instructions, and which mode "on" means. */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var permissionCard: View
    private lateinit var radioAuto: RadioButton
    private lateinit var radioHost: RadioButton
    private lateinit var hostInput: EditText
    private lateinit var toggleButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        status = findViewById(R.id.status)
        permissionCard = findViewById(R.id.permission_card)
        radioAuto = findViewById(R.id.radio_auto)
        radioHost = findViewById(R.id.radio_hostname)
        hostInput = findViewById(R.id.hostname_input)
        toggleButton = findViewById(R.id.toggle_button)

        val command = PrivateDns.grantCommand(this)
        findViewById<TextView>(R.id.adb_command).text = command
        findViewById<Button>(R.id.copy_button).setOnClickListener {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("adb command", command))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }

        hostInput.setText(PrivateDns.hostname(this))
        if (PrivateDns.preferredOnMode(this) == PrivateDns.MODE_HOSTNAME) radioHost.isChecked = true
        else radioAuto.isChecked = true

        findViewById<Button>(R.id.save_button).setOnClickListener { save() }
        toggleButton.setOnClickListener {
            if (!PrivateDns.toggle(this)) toast(R.string.toast_need_permission)
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        PrivateDns.refreshUi(this)
    }

    private fun save() {
        val host = hostInput.text.toString().trim()
        if (radioHost.isChecked && host.isEmpty()) {
            hostInput.error = getString(R.string.hostname_required)
            return
        }
        val onMode = if (radioHost.isChecked) PrivateDns.MODE_HOSTNAME else PrivateDns.MODE_AUTO
        PrivateDns.setPreferredOnMode(this, onMode)
        // If DNS is currently on, apply the new choice right away; if off, keep it off.
        val newMode = if (PrivateDns.isOn(this)) onMode else PrivateDns.MODE_OFF
        val ok = PrivateDns.apply(this, newMode, host.ifEmpty { null })
        toast(if (ok) R.string.saved else R.string.toast_need_permission)
        refresh()
    }

    private fun refresh() {
        val granted = PrivateDns.hasPermission(this)
        permissionCard.visibility = if (granted) View.GONE else View.VISIBLE
        status.text = getString(R.string.current_status, PrivateDns.statusLabel(this))
        toggleButton.isEnabled = granted
        toggleButton.setText(if (PrivateDns.isOn(this)) R.string.turn_off else R.string.turn_on)
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
}
