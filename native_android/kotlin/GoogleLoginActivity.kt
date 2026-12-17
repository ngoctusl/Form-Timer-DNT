package com.dnt.autoform

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class GoogleLoginActivity : Activity() {
    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0F766E"))
            setPadding(28, 36, 20, 24)
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleTv = TextView(this).apply {
            text = "Đăng nhập Google — Form Timer - DNT"
            setTextColor(Color.WHITE)
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val doneBtn = Button(this).apply {
            text = "Xong"
            setOnClickListener {
                CookieManager.getInstance().flush()
                val logged = FormEngine.isGoogleLoggedIn()
                SystemLogger.log(
                    applicationContext,
                    if (logged) "SUCCESS" else "INFO",
                    "GoogleLogin",
                    if (logged) "Đã lưu phiên đăng nhập Google" else "Đóng trang đăng nhập Google",
                    if (logged) "Cookie phiên docs.google.com hợp lệ." else "Chưa phát hiện cookie đăng nhập."
                )
                setResult(RESULT_OK)
                finish()
            }
        }

        topBar.addView(titleTv)
        topBar.addView(doneBtn)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 14; Redmi K70) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            cm.setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    cm.flush()
                    if (FormEngine.isGoogleLoggedIn()) {
                        titleTv.text = "Đã đăng nhập ✓ — Bấm Xong"
                        view?.evaluateJavascript(
                            "(function(){var t=document.body?document.body.innerText:'';var m=t.match(/[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}/);return m?m[0]:'';})()"
                        ) { res ->
                            val clean = res?.trim('"')?.trim() ?: ""
                            if (clean.contains("@") && !clean.equals("null", true)) {
                                FormEngine.saveGoogleEmail(applicationContext, clean)
                                titleTv.text = "Đã đăng nhập ($clean) ✓"
                            }
                        }
                    }
                }
            }
        }

        root.addView(topBar)
        root.addView(webView)
        setContentView(root)

        val hintEmail = intent.getStringExtra("hint_email") ?: ""
        if (hintEmail.isNotBlank()) {
            FormEngine.saveGoogleEmail(applicationContext, hintEmail)
        }
        val startUrl = intent.getStringExtra("start_url")
            ?: "https://accounts.google.com/ServiceLogin?continue=https://docs.google.com/forms/"
        webView.loadUrl(startUrl)
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        super.onDestroy()
    }
}
