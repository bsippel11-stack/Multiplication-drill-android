package com.bsippel.privatedns

import android.app.Activity
import android.os.Bundle

/** Invisible launcher/widget target: jumps to the Private DNS settings and closes. */
class OpenSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DnsWatchJob.schedule(this)
        PrivateDns.openSettings(this)
        finish()
    }
}
