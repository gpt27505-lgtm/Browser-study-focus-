package com.focuslock.browser

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val targetUrl: String = BuildConfig.TARGET_URL
    private val allowedRootDomain: String = BuildConfig.TARGET_ROOT_DOMAIN.lowercase(Locale.US)

    private lateinit var toolbar: LinearLayout
    private lateinit var backButton: TextView
    private lateinit var forwardButton: TextView
    private lateinit var reloadButton: TextView
    private lateinit var resetButton: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webViewContainer: FrameLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var statusBanner: TextView

    private var webView: WebView? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var sessionSeed: Int = PrivacyShield.generateSessionSeed()
    private var isResetting: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bannerHideRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Never expose remote WebView debugging
        WebView.setWebContentsDebuggingEnabled(false)

        setContentView(buildRootLayout())
        registerBackNavigation()

        // Create the initial shielded WebView and load the locked website
        attachFreshWebView(loadHome = true)
    }

    /**
     * Builds the minimal, distraction-free browser UI programmatically
     * (no editable URL bar, prominent Reset button, sleek progress indicator).
     */
    private fun buildRootLayout(): View {
        val rootFrame = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Top Control Bar
        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            )
        }

        backButton = createNavIconButton("‹") {
            if (webView?.canGoBack() == true) webView?.goBack()
        }
        forwardButton = createNavIconButton("›") {
            if (webView?.canGoForward() == true) webView?.goForward()
        }
        reloadButton = createNavIconButton("↻") {
            webView?.reload()
        }

        // Read-only locked domain badge
        val domainBadge = TextView(this).apply {
            text = "\uD83D\uDD12 $allowedRootDomain"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(18).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                dp(34),
                1f
            ).apply {
                marginStart = dp(6)
                marginEnd = dp(8)
            }
            // Tapping the domain badge returns to the locked homepage
            setOnClickListener {
                webView?.loadUrl(targetUrl)
            }
        }

        // Prominent Reset Footprint Button
        resetButton = TextView(this).apply {
            text = "Reset"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#DC2626"))
                cornerRadius = dp(18).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(34)
            )
            setOnClickListener {
                if (!isResetting) {
                    confirmAndResetIdentity()
                }
            }
        }

        toolbar.addView(backButton)
        toolbar.addView(forwardButton)
        toolbar.addView(reloadButton)
        toolbar.addView(domainBadge)
        toolbar.addView(resetButton)

        // Thin horizontal loading progress bar
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            val bgDrawable = ColorDrawable(Color.parseColor("#1E293B"))
            val fillDrawable = ClipDrawable(
                ColorDrawable(Color.parseColor("#38BDF8")),
                Gravity.START,
                ClipDrawable.HORIZONTAL
            )
            progressDrawable = LayerDrawable(arrayOf(bgDrawable, fillDrawable)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(3)
            )
        }

        // Container hosting the live WebView instance (swapped cleanly on every Reset)
        webViewContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        mainColumn.addView(toolbar)
        mainColumn.addView(progressBar)
        mainColumn.addView(webViewContainer)

        // Fullscreen overlay for embedded educational videos
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Floating pill notification banner for blocked sites & reset confirmations
        statusBanner = TextView(this).apply {
            visibility = View.GONE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            elevation = dp(8).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(22)
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        }

        rootFrame.addView(mainColumn)
        rootFrame.addView(fullscreenContainer)
        rootFrame.addView(statusBanner)

        return rootFrame
    }

    private fun createNavIconButton(symbol: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = symbol
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(18).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    /**
     * Handles hardware/gesture Back press cleanly:
     * 1. Exits fullscreen video if active.
     * 2. Navigates back inside WebView history if possible.
     * 3. Stays inside the locked browser if already at the start page.
     */
    private fun registerBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    exitFullscreenVideo()
                    return
                }
                val current = webView
                if (current != null && current.canGoBack()) {
                    current.goBack()
                } else {
                    showStatusBanner("Locked to $allowedRootDomain", isError = false)
                }
            }
        })
    }

    /**
     * Creates a brand-new, hardened WebView instance with:
     * - Standard mobile Chrome User-Agent
     * - Stripped X-Requested-With app header
     * - Document-Start anti-fingerprinting JavaScript shield
     * - Strict domain lock & popup blocker
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun attachFreshWebView(loadHome: Boolean) {
        destroyCurrentWebView()

        val freshWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true
        }

        val settings = freshWebView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

        // Lock down local file/content access and location
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)

        // Intercept target="_blank" popups safely via WebChromeClient.onCreateWindow
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = false

        // Force standard, high-population Chrome Mobile User-Agent
        settings.userAgentString = PrivacyShield.STANDARD_USER_AGENT

        // Suppress the X-Requested-With header so websites cannot see the app package name
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            try {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            } catch (_: Throwable) {
            }
        }

        // Allow first-party cookies (needed for logins/tests on the target site)
        // while blocking third-party cross-site tracking cookies
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(freshWebView, false)

        // Inject the Brave-style privacy & anti-fingerprinting shield BEFORE page scripts run
        val shieldScript = PrivacyShield.buildDocumentStartScript(sessionSeed)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(freshWebView, shieldScript, setOf("*"))
            } catch (_: Throwable) {
            }
        }

        freshWebView.webViewClient = LockedWebViewClient(shieldScript)
        freshWebView.webChromeClient = LockedWebChromeClient()

        // Block external download links cleanly
        freshWebView.setDownloadListener { url, _, _, _, _ ->
            if (!isUrlAllowed(url)) {
                showStatusBanner("Blocked external download: ${extractHost(url)}", isError = true)
            } else {
                showStatusBanner("Open files directly inside $allowedRootDomain", isError = false)
            }
        }

        webView = freshWebView
        webViewContainer.addView(freshWebView)
        updateNavigationButtons()

        if (loadHome) {
            freshWebView.loadUrl(targetUrl)
        }
    }

    /**
     * Strictly checks whether a URL belongs to the locked root domain or its subdomains.
     * Blocks all other websites, intents, tel:, mailto:, market:, file:, etc.
     */
    private fun isUrlAllowed(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "https" && scheme != "http") return false
            val host = uri.host?.lowercase(Locale.US) ?: return false
            host == allowedRootDomain || host.endsWith(".$allowedRootDomain")
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractHost(url: String?): String {
        if (url.isNullOrBlank()) return "external link"
        return try {
            Uri.parse(url).host?.takeIf { it.isNotBlank() } ?: "external link"
        } catch (_: Throwable) {
            "external link"
        }
    }

    /**
     * Custom WebViewClient enforcing the strict domain lock and blocking trackers.
     */
    private inner class LockedWebViewClient(
        private val fallbackShieldScript: String
    ) : WebViewClient() {

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val url = request?.url?.toString()
            if (isUrlAllowed(url)) {
                return false // Allow navigation inside the locked WebView
            }
            showStatusBanner("Blocked external site: ${extractHost(url)}", isError = true)
            return true // Hard block external sites and app intents
        }

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            if (request == null) return null
            val url = request.url?.toString() ?: return null

            // Hard-block any main-frame request (including HTTP 301/302 redirects) outside the locked domain
            if (request.isForMainFrame) {
                if (url == "about:blank") return null
                if (!isUrlAllowed(url)) {
                    showStatusBanner("Blocked external redirect: ${extractHost(url)}", isError = true)
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        403,
                        "Forbidden",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return null
            }

            // For sub-resources (CSS/fonts/images/scripts), allow site assets so pages render
            // cleanly, while silently blocking known cross-site analytics & fingerprinting trackers
            val host = request.url?.host
            if (PrivacyShield.isTrackerHost(host, allowedRootDomain)) {
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    ByteArrayInputStream(ByteArray(0))
                )
            }

            return null
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            super.onPageStarted(view, url, favicon)
            // Fallback shield injection for older WebView engines without DOCUMENT_START_SCRIPT
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                view?.evaluateJavascript(fallbackShieldScript, null)
            }
            updateNavigationButtons()
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            updateNavigationButtons()
        }
    }

    /**
     * Custom WebChromeClient handling progress updates, fullscreen video,
     * permission denials, and strict popup interception.
     */
    private inner class LockedWebChromeClient : WebChromeClient() {

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            if (newProgress in 1..99) {
                progressBar.visibility = View.VISIBLE
                progressBar.progress = newProgress
            } else {
                progressBar.visibility = View.GONE
            }
        }

        /**
         * Intercepts target="_blank" popups:
         * - If the popup targets the allowed website, load it inside the main WebView.
         * - If it targets any external website, block it immediately.
         */
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            if (!isUserGesture) return false

            val tempWebView = WebView(this@MainActivity)
            tempWebView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    popupView: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString()
                    if (isUrlAllowed(target)) {
                        webView?.loadUrl(target!!)
                    } else {
                        showStatusBanner("Blocked popup: ${extractHost(target)}", isError = true)
                    }
                    popupView?.post { popupView.destroy() }
                    return true
                }
            }

            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            transport.webView = tempWebView
            resultMsg.sendToTarget()
            return true
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            // Never leak physical GPS location
            callback?.invoke(origin, false, false)
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            // Block camera/microphone/device probes
            request?.deny()
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) return
            if (customView != null) {
                callback?.onCustomViewHidden()
                return
            }
            customView = view
            customViewCallback = callback
            toolbar.visibility = View.GONE
            progressBar.visibility = View.GONE
            fullscreenContainer.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            fullscreenContainer.visibility = View.VISIBLE
        }

        override fun onHideCustomView() {
            exitFullscreenVideo()
        }
    }

    private fun exitFullscreenVideo() {
        customView?.let { fullscreenContainer.removeView(it) }
        customView = null
        fullscreenContainer.visibility = View.GONE
        toolbar.visibility = View.VISIBLE
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
    }

    /**
     * Shows a confirmation dialog before wiping all identity & session data.
     */
    private fun confirmAndResetIdentity() {
        AlertDialog.Builder(this)
            .setTitle("Reset Digital Footprint?")
            .setMessage(
                "This will permanently wipe all cookies, login sessions, local storage, " +
                    "IndexedDB, cache, and generate a brand-new browser fingerprint for $allowedRootDomain."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Reset Now") { _, _ ->
                performFullReset()
            }
            .show()
    }

    /**
     * Full Brave-style wipe:
     * 1. Clears in-page localStorage, sessionStorage, Cache API, and Service Workers.
     * 2. Destroys the active WebView and clears disk/RAM caches.
     * 3. Deletes all WebStorage (IndexedDB/WebSQL/Origin Storage) and all Cookies.
     * 4. Generates a brand-new random session seed for Canvas/Audio farbling.
     * 5. Spins up a completely fresh WebView instance without exiting Screen Pinning.
     */
    private fun performFullReset() {
        isResetting = true
        resetButton.alpha = 0.5f
        showStatusBanner("Wiping footprint & cookies...", isError = false)

        // Step 1: Ask the active page context to clear JS storage, Cache Storage & Service Workers
        val cleanupJs = """
            (function() {
              try { localStorage.clear(); } catch (_) {}
              try { sessionStorage.clear(); } catch (_) {}
              try { window.name = ''; } catch (_) {}
              try {
                if ('caches' in window) {
                  caches.keys().then(function(keys) {
                    keys.forEach(function(k) { caches.delete(k); });
                  });
                }
              } catch (_) {}
              try {
                if (navigator.serviceWorker && navigator.serviceWorker.getRegistrations) {
                  navigator.serviceWorker.getRegistrations().then(function(regs) {
                    regs.forEach(function(r) { r.unregister(); });
                  });
                }
              } catch (_) {}
            })();
        """.trimIndent()

        try {
            webView?.evaluateJavascript(cleanupJs, null)
        } catch (_: Throwable) {
        }

        // Step 2: Tear down WebView and wipe all native Chromium storage layers
        mainHandler.postDelayed({
            try {
                destroyCurrentWebView()

                WebStorage.getInstance().deleteAllData()
                WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword()

                // Safely clear app cache directories
                try {
                    cacheDir?.listFiles()?.forEach { it.deleteRecursively() }
                    codeCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
                } catch (_: Throwable) {
                }

                val cookieManager = CookieManager.getInstance()
                cookieManager.removeSessionCookies(null)
                cookieManager.removeAllCookies {
                    cookieManager.flush()
                    runOnUiThread {
                        // Step 3: Generate a brand-new anti-fingerprint seed and launch fresh WebView
                        sessionSeed = PrivacyShield.generateSessionSeed()
                        attachFreshWebView(loadHome = true)
                        isResetting = false
                        resetButton.alpha = 1.0f
                        showStatusBanner("Footprint wiped • Fresh identity ready", isError = false)
                    }
                }
            } catch (_: Throwable) {
                sessionSeed = PrivacyShield.generateSessionSeed()
                attachFreshWebView(loadHome = true)
                isResetting = false
                resetButton.alpha = 1.0f
                showStatusBanner("Session reset complete", isError = false)
            }
        }, 180L)
    }

    private fun destroyCurrentWebView() {
        val old = webView ?: return
        webView = null
        try {
            old.stopLoading()
            old.loadUrl("about:blank")
            old.clearHistory()
            old.clearFormData()
            old.clearSslPreferences()
            old.clearCache(true)
            webViewContainer.removeView(old)
            old.removeAllViews()
            old.destroy()
        } catch (_: Throwable) {
        }
    }

    private fun updateNavigationButtons() {
        runOnUiThread {
            val canBack = webView?.canGoBack() == true
            val canForward = webView?.canGoForward() == true
            backButton.alpha = if (canBack) 1.0f else 0.35f
            forwardButton.alpha = if (canForward) 1.0f else 0.35f
        }
    }

    private fun showStatusBanner(message: String, isError: Boolean) {
        runOnUiThread {
            bannerHideRunnable?.let { mainHandler.removeCallbacks(it) }
            statusBanner.text = message
            statusBanner.background = GradientDrawable().apply {
                setColor(Color.parseColor(if (isError) "#B91C1C" else "#0F766E"))
                cornerRadius = dp(20).toFloat()
            }
            statusBanner.visibility = View.VISIBLE

            val hideTask = Runnable {
                statusBanner.visibility = View.GONE
            }
            bannerHideRunnable = hideTask
            mainHandler.postDelayed(hideTask, 2800L)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    override fun onDestroy() {
        bannerHideRunnable?.let { mainHandler.removeCallbacks(it) }
        destroyCurrentWebView()
        super.onDestroy()
    }
}
