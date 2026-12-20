package com.bsippel.thermo

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONObject

/**
 * Signs in to GE SmartHQ on GE's own page. With a saved email and password it fills them in
 * and submits by itself, and approves the app; the page shows if GE asks for anything more
 * (such as a verification code), if a step stalls, or when "Show the page" is tapped.
 * Returns the OAuth code as the "code" extra.
 */
class GeLoginActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private lateinit var cover: View
    private var autoTries = 0
    private var submittedLogin = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Problems.install(this)
        Problems.step("GE sign-in screen opened")
        Diag.init(this)
        val email = intent.getStringExtra("email").orEmpty()
        val password = intent.getStringExtra("password").orEmpty()
        val auto = email.isNotBlank() && password.isNotBlank()
        Diag.log("ge-login", "opening GE sign-in (auto-fill: $auto)")

        // A fresh sign-in every time, in GE's US region.
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().setCookie(Ge.LOGIN_URL, "abgea_region=us-east-1; path=/; secure")

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF1E1E1E.toInt())
            addView(ProgressBar(this@GeLoginActivity))
            addView(TextView(this@GeLoginActivity).apply {
                text = "Signing in to GE…"; setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; setPadding(0, 24, 0, 24)
            })
            addView(Button(this@GeLoginActivity).apply {
                text = "Show the page"
                setOnClickListener { reveal("tapped Show the page") }
            })
            visibility = if (auto) View.VISIBLE else View.GONE
        }
        setContentView(FrameLayout(this).apply { addView(web); addView(cover) })

        // Never leave the spinner up for ever.
        main.postDelayed({ if (cover.visibility == View.VISIBLE) reveal("still not signed in after 25 s") }, 25_000)

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                Diag.log("ge-login", "navigate ${clean(request.url)} (redirect=${request.isRedirect}, ${request.method})")
                return catchRedirect(request.url)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                Diag.log("ge-login", "page start ${clean(Uri.parse(url))}")
                // A redirect to the app's address can arrive here instead of above.
                if (catchRedirect(Uri.parse(url))) view.stopLoading()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                Diag.log("ge-login", "load error ${error.errorCode} ${error.description} at ${clean(request.url)} (main=${request.isForMainFrame})")
                if (request.isForMainFrame && !catchRedirect(request.url)) reveal("the page failed to load")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) Diag.log("ge-login", "HTTP ${response.statusCode} at ${clean(request.url)}")
            }

            override fun onPageFinished(view: WebView, url: String) {
                Diag.log("ge-login", "page done ${clean(Uri.parse(url))}")
                // Note what's on the page: forms and their fields (names only, never values).
                view.evaluateJavascript(
                    """(function(){var o=[];document.querySelectorAll('form').forEach(function(f){var n=[];
                       f.querySelectorAll('input,button').forEach(function(i){n.push(i.name||i.id||i.type)});
                       o.push((f.id||'(no id)')+'->'+(f.getAttribute('action')||'')+' ['+n.join(',')+']')});
                       var a=document.getElementById('alert_pane');
                       return 'title='+document.title+' forms='+o.join(' | ')+(a?' alert='+a.innerText.trim():'');})();""",
                ) { Diag.log("ge-login", "page has: ${it?.take(600)}") }

                if (!auto || cover.visibility != View.VISIBLE) return
                autoTries++
                if (autoTries > 6) { reveal("too many pages"); return }
                // Fill and submit the sign-in form; approve the app if asked; otherwise show the page.
                val js = """
                    (function(){
                      var f = document.getElementById('frmsignin');
                      var u = document.querySelector('input[name=username]');
                      var p = document.querySelector('input[name=password]');
                      var a = document.querySelector('input[name=authorized]');
                      // The page's forms have no address of their own: GE's scripts set it before
                      // submitting, so do the same (a bare submit just reloads the page).
                      if (f && a) {
                        a.value = 'yes';
                        if (!f.getAttribute('action')) f.setAttribute('action', '/oauth2/code');
                        f.submit(); return 'authorize';
                      }
                      if (f && u && p) {
                        if (${submittedLogin}) {
                          var e = document.getElementById('alert_pane');
                          return 'login-again: ' + (e ? e.innerText.trim() : '');
                        }
                        u.value = ${JSONObject.quote(email)}; p.value = ${JSONObject.quote(password)};
                        if (typeof oauthLogin === 'function') { oauthLogin(); }
                        else { f.setAttribute('action', '/oauth2/g_authenticate'); f.submit(); }
                        return 'login';
                      }
                      return 'other';
                    })();
                """.trimIndent()
                view.evaluateJavascript(js) { result ->
                    Diag.log("ge-login", "auto step: $result")
                    when {
                        result?.contains("\"login\"") == true -> submittedLogin = true
                        result?.contains("login-again") == true -> {
                            // GE refused the saved password: go back so it can be typed again in the app.
                            val why = result.substringAfter("login-again:").trim('"', ' ', '\\').substringBefore("\\n")
                                .ifBlank { "the email or password is wrong" }
                            Diag.log("ge-login", "GE refused the sign-in: $why")
                            setResult(RESULT_CANCELED, Intent().putExtra("error", why))
                            done = true
                            finish()
                        }
                        result?.contains("other") == true -> reveal("GE is asking for something")
                    }
                }
            }
        }
        web.loadUrl(Ge.authorizeUrl())
    }

    private fun reveal(why: String) {
        if (cover.visibility == View.GONE) return
        Diag.log("ge-login", "showing the page: $why")
        cover.visibility = View.GONE
    }

    /** The address without its query (which can hold codes). */
    private fun clean(uri: Uri): String = "${uri.scheme}://${uri.host}${uri.path}" + if (uri.query != null) "?…" else ""

    private var done = false

    private fun catchRedirect(uri: Uri): Boolean {
        if (!uri.toString().startsWith(Ge.REDIRECT_URI.substringBefore("://"))) return false
        if (done) return true
        done = true
        val code = uri.getQueryParameter("code")
        Diag.log("ge-login", "got the app redirect: code=${code != null} error=${uri.getQueryParameter("error")}")
        setResult(if (code != null) RESULT_OK else RESULT_CANCELED, Intent().putExtra("code", code))
        finish()
        return true
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        web.destroy()
        super.onDestroy()
    }
}
