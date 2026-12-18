package com.bsippel.privatedns

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Invisible widget/tile target used before setup: jumps to the Private DNS settings and closes. */
class OpenSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DnsWatchJob.schedule(this)
        if (PrivateDns.canWrite(this)) {
            // Set up, but no DNS server saved yet: the app's own screen asks for one.
            startActivity(Intent(this, MainActivity::class.java))
        } else {
            PrivateDns.openSettings(this)
        }
        finish()
    }
}
