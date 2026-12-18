package com.bsippel.thermo

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONObject

/**
 * Signs in to GE SmartHQ on GE's own page. With a saved email and password it fills them in
 * and submits by itself, and approves the app; the page only shows if GE asks for something
 * more, such as a verification code. Returns the OAuth code as the "code" extra.
 */
class GeLoginActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var cover: View
    private var autoTries = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val email = intent.getStringExtra("email").orEmpty()
        val password = intent.getStringExtra("password").orEmpty()

        // A fresh sign-in every time, in GE's US region.
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().setCookie(Ge.LOGIN_URL, "abgea_region=us-east-1; path=/; secure")

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        cover = FrameLayout(this).apply {
            setBackgroundColor(0xFF1E1E1E.toInt())
            addView(ProgressBar(this@GeLoginActivity), FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
            addView(
                TextView(this@GeLoginActivity).apply { text = "Signing in to GE…"; setTextColor(0xFFFFFFFF.toInt()); textSize = 16f },
                FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER_HORIZONTAL or android.view.Gravity.BOTTOM).apply { bottomMargin = 200 },
            )
            // Nothing saved to fill in: let the person use the page.
            visibility = if (email.isBlank() || password.isBlank()) View.GONE else View.VISIBLE
        }
        setContentView(FrameLayout(this).apply { addView(web); addView(cover) })

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                catchRedirect(request.url)

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = catchRedirect(Uri.parse(url))

            override fun onPageFinished(view: WebView, url: String) {
                if (email.isBlank() || password.isBlank()) return
                autoTries++
                if (autoTries > 6) { cover.visibility = View.GONE; return }
                // Fill and submit the sign-in form; approve the app if asked; otherwise show the page.
                val js = """
                    (function(){
                      var f = document.getElementById('frmsignin');
                      var u = document.querySelector('input[name=username]');
                      var p = document.querySelector('input[name=password]');
                      if (f && u && p) { u.value = ${JSONObject.quote(email)}; p.value = ${JSONObject.quote(password)}; f.submit(); return 'login'; }
                      var a = document.querySelector('input[name=authorized]');
                      if (f && a) { a.value = 'yes'; f.submit(); return 'authorize'; }
                      return 'other';
                    })();
                """.trimIndent()
                view.evaluateJavascript(js) { result ->
                    if (result?.contains("other") == true) cover.visibility = View.GONE
                }
            }
        }
        web.loadUrl(Ge.authorizeUrl())
    }

    private fun catchRedirect(uri: Uri): Boolean {
        if (!uri.toString().startsWith(Ge.REDIRECT_URI.substringBefore("://"))) return false
        val code = uri.getQueryParameter("code")
        setResult(if (code != null) RESULT_OK else RESULT_CANCELED, Intent().putExtra("code", code))
        finish()
        return true
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
