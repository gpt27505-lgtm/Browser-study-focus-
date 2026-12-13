package com.focuslock.browser

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Process
import android.provider.MediaStore
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_JUST_RESET = "extra_just_reset"

        // Process-level flag: only resets when the app is killed from Recents (RAM)
        // and launched fresh again. Survives split-screen/floating-window/rotation.
        private var hasShownLaunchOverlayInProcess: Boolean = false
        private const val LAUNCH_RESET_VISIBLE_MS: Long = 3000L
        private const val LAUNCH_SETUP_VISIBLE_MS: Long = 4500L
    }

    private val targetUrl: String = BuildConfig.TARGET_URL
    private val allowedRootDomain: String = BuildConfig.TARGET_ROOT_DOMAIN.lowercase(Locale.US)

    private lateinit var progressBar: ProgressBar
    private lateinit var webViewContainer: FrameLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var launchActionsRow: LinearLayout
    private lateinit var floatingResetButton: TextView
    private lateinit var floatingSetupStatsButton: TextView
    private lateinit var statusBanner: TextView

    private var webView: WebView? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var sessionSeed: Int = PrivacyShield.generateSessionSeed()
    private var isResetting: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bannerHideRunnable: Runnable? = null
    private var overlayHideRunnable: Runnable? = null

    private var lastDownloadUrl: String? = null
    private var lastDownloadTimeMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Never expose remote WebView debugging
        WebView.setWebContentsDebuggingEnabled(false)

        setContentView(buildRootLayout())
        hideSystemBars()
        registerBackNavigation()

        // Create the initial shielded WebView and load the locked website
        attachFreshWebView(loadHome = true)

        // Silently sync recent study time to the user's linked SAF file in the background
        StudyHistoryManager.syncInBackground(applicationContext)

        val justReset = intent?.getBooleanExtra(EXTRA_JUST_RESET, false) == true
        if (justReset) {
            hasShownLaunchOverlayInProcess = true
            intent.removeExtra(EXTRA_JUST_RESET)
            showStatusBanner("All app data wiped • Fresh identity ready", isError = false)
        } else {
            maybeShowLaunchOverlay()
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onPause() {
        super.onPause()
        // Quietly merge today's session time into the linked history file when leaving
        StudyHistoryManager.syncInBackground(applicationContext)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
    }

    /**
     * Hides status bar (notification bar) and navigation/gesture bar in sticky immersive mode.
     * Swiping from the screen edge briefly reveals them and they auto-hide again.
     */
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    /**
     * Builds a pure, edge-to-edge fullscreen layout with zero permanent toolbars.
     */
    private fun buildRootLayout(): View {
        val rootFrame = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
        }

        // Apply bottom padding ONLY when the soft keyboard (IME) is open so login inputs
        // aren't hidden, while keeping 100% edge-to-edge fullscreen when keyboard is closed.
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { view, insets ->
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(0, 0, 0, imeBottom)
            insets
        }

        // Fullscreen container hosting the live WebView instance
        webViewContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Thin horizontal progress bar overlaid at the very top edge only while loading
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            val bgDrawable = ColorDrawable(Color.TRANSPARENT)
            val fillDrawable = ClipDrawable(
                ColorDrawable(Color.parseColor("#38BDF8")),
                Gravity.START,
                ClipDrawable.HORIZONTAL
            )
            progressDrawable = LayerDrawable(arrayOf(bgDrawable, fillDrawable)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(3),
                Gravity.TOP
            )
        }

        // Fullscreen overlay for HTML5 lecture videos
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Cold-launch-only floating action row (auto-hides after 3 seconds)
        launchActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            elevation = dp(10).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(36)
            }
        }

        floatingResetButton = TextView(this).apply {
            text = "↻ Reset Footprint"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#DC2626"))
                setStroke(dp(1), Color.parseColor("#FCA5A5"))
                cornerRadius = dp(24).toFloat()
            }
            setOnClickListener {
                hideLaunchOverlayImmediately()
                if (!isResetting) {
                    confirmAndResetIdentity()
                }
            }
        }

        // One-time Setup Stats pill: ONLY shown until an auto-sync history file is linked
        floatingSetupStatsButton = TextView(this).apply {
            text = "📊 Setup Stats"
            visibility = View.GONE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1D4ED8"))
                setStroke(dp(1), Color.parseColor("#93C5FD"))
                cornerRadius = dp(24).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(10)
            }
            setOnClickListener {
                hideLaunchOverlayImmediately()
                startActivity(Intent(this@MainActivity, StatsActivity::class.java))
            }
        }

        launchActionsRow.addView(floatingResetButton)
        launchActionsRow.addView(floatingSetupStatsButton)

        // Floating pill notification banner for downloads, blocked sites & reset confirmations
        statusBanner = TextView(this).apply {
            visibility = View.GONE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            elevation = dp(12).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(24)
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        }

        rootFrame.addView(webViewContainer)
        rootFrame.addView(progressBar)
        rootFrame.addView(fullscreenContainer)
        rootFrame.addView(launchActionsRow)
        rootFrame.addView(statusBanner)

        return rootFrame
    }

    /**
     * Shows the cold-launch Reset button for 3 seconds strictly once per app process launch.
     * Also shows the one-time Setup Stats pill ONLY if no auto-sync history file is linked yet.
     */
    private fun maybeShowLaunchOverlay() {
        if (hasShownLaunchOverlayInProcess) return
        hasShownLaunchOverlayInProcess = true

        val needsStatsSetup = !StudyHistoryManager.hasValidLinkedFile(this)
        floatingSetupStatsButton.visibility = if (needsStatsSetup) View.VISIBLE else View.GONE

        launchActionsRow.alpha = 1f
        launchActionsRow.visibility = View.VISIBLE

        val visibleMs = if (needsStatsSetup) LAUNCH_SETUP_VISIBLE_MS else LAUNCH_RESET_VISIBLE_MS
        val hideTask = Runnable {
            launchActionsRow.animate()
                .alpha(0f)
                .setDuration(250L)
                .withEndAction {
                    launchActionsRow.visibility = View.GONE
                    launchActionsRow.alpha = 1f
                }
                .start()
        }
        overlayHideRunnable = hideTask
        mainHandler.postDelayed(hideTask, visibleMs)
    }

    private fun hideLaunchOverlayImmediately() {
        overlayHideRunnable?.let { mainHandler.removeCallbacks(it) }
        overlayHideRunnable = null
        launchActionsRow.animate().cancel()
        launchActionsRow.visibility = View.GONE
    }

    /**
     * Handles Back gesture cleanly:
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
     * Creates a brand-new, hardened WebView instance optimized for fullscreen video playback,
     * strict domain lock, PDF downloads, and Brave-style anti-fingerprinting.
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
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val settings = freshWebView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

        // Lock down local file/content access and GPS location
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)

        // Intercept target="_blank" popups safely via WebChromeClient.onCreateWindow
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = false

        // Force standard, high-population Chrome Mobile User-Agent
        settings.userAgentString = PrivacyShield.STANDARD_USER_AGENT

        // Suppress the X-Requested-With header so websites cannot detect the app package
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            try {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            } catch (_: Throwable) {
            }
        }

        // Allow first-party cookies while blocking third-party cross-site tracking cookies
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

        // Bridge for saving JS-generated blob: PDF downloads to the tablet Downloads folder
        freshWebView.addJavascriptInterface(BlobDownloadBridge(), "FocusLockBlobSaver")

        freshWebView.webViewClient = LockedWebViewClient(shieldScript)
        freshWebView.webChromeClient = LockedWebChromeClient()

        // Handle direct PDF downloads (both on-domain and CDN-hosted PDF files)
        freshWebView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            handleDownloadRequest(url, userAgent, contentDisposition, mimetype)
        }

        webView = freshWebView
        webViewContainer.addView(freshWebView)

        if (loadHome) {
            freshWebView.loadUrl(targetUrl)
        }
    }

    /**
     * Strictly checks whether a URL belongs to the locked root domain or its subdomains.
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

    /**
     * Detects lecture PDF URLs (including CDN / S3 / CloudFront signed PDF URLs)
     * so they can be downloaded directly without navigating to external websites.
     */
    private fun isLikelyPdfUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "https" && scheme != "http") return false
            val path = (uri.path ?: "").lowercase(Locale.US)
            val query = (uri.encodedQuery ?: "").lowercase(Locale.US)
            path.endsWith(".pdf") ||
                query.contains("application%2fpdf") ||
                query.contains("application/pdf") ||
                (query.contains("response-content-disposition") && query.contains(".pdf")) ||
                (query.contains("filename") && query.contains(".pdf"))
        } catch (_: Throwable) {
            false
        }
    }

    private fun isPdfDownload(
        url: String?,
        contentDisposition: String?,
        mimetype: String?
    ): Boolean {
        if (isLikelyPdfUrl(url)) return true
        val mime = (mimetype ?: "").lowercase(Locale.US)
        if (mime == "application/pdf" || mime == "application/x-pdf") return true
        val disp = (contentDisposition ?: "").lowercase(Locale.US)
        return disp.contains(".pdf")
    }

    private fun handleDownloadRequest(
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?
    ) {
        if (url.isNullOrBlank()) return

        if (url.startsWith("blob:", ignoreCase = true)) {
            val fileName = sanitizePdfFileName(
                URLUtil.guessFileName(url, contentDisposition, mimetype ?: "application/pdf")
            )
            triggerBlobPdfDownload(url, fileName)
            return
        }

        if (isPdfDownload(url, contentDisposition, mimetype) || isUrlAllowed(url)) {
            downloadPdfFile(url, userAgent, contentDisposition, mimetype)
        } else {
            showStatusBanner("Blocked external download: ${extractHost(url)}", isError = true)
        }
    }

    /**
     * Downloads a PDF directly into the tablet's public Downloads folder using Android's
     * system DownloadManager (zero extra storage permissions needed on Android 10+).
     */
    private fun downloadPdfFile(
        url: String,
        userAgent: String? = PrivacyShield.STANDARD_USER_AGENT,
        contentDisposition: String? = null,
        mimetype: String? = "application/pdf"
    ) {
        runOnUiThread {
            val now = System.currentTimeMillis()
            if (url == lastDownloadUrl && (now - lastDownloadTimeMs) < 2500L) {
                return@runOnUiThread
            }
            lastDownloadUrl = url
            lastDownloadTimeMs = now

            try {
                val effectiveMime = mimetype?.takeIf { it.isNotBlank() } ?: "application/pdf"
                val rawName = URLUtil.guessFileName(url, contentDisposition, effectiveMime)
                val fileName = sanitizePdfFileName(rawName)

                val request = DownloadManager.Request(Uri.parse(url)).apply {
                    setTitle(fileName)
                    setDescription("Downloading lecture PDF")
                    setMimeType("application/pdf")
                    setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                    addRequestHeader(
                        "User-Agent",
                        userAgent?.takeIf { it.isNotBlank() } ?: PrivacyShield.STANDARD_USER_AGENT
                    )
                    if (isUrlAllowed(url)) {
                        val cookies = CookieManager.getInstance().getCookie(url)
                        if (!cookies.isNullOrBlank()) {
                            addRequestHeader("Cookie", cookies)
                        }
                    }
                }

                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                dm.enqueue(request)
                showStatusBanner("Downloading $fileName to Downloads", isError = false)
            } catch (_: Throwable) {
                showStatusBanner("PDF download failed — check storage permission", isError = true)
            }
        }
    }

    private fun triggerBlobPdfDownload(blobUrl: String, fileName: String) {
        val safeUrl = JSONObject.quote(blobUrl)
        val safeName = JSONObject.quote(fileName)
        val js = """
            (function() {
              try {
                fetch($safeUrl)
                  .then(function(res) { return res.blob(); })
                  .then(function(blob) {
                    var reader = new FileReader();
                    reader.onloadend = function() {
                      if (window.FocusLockBlobSaver && reader.result) {
                        window.FocusLockBlobSaver.saveBase64Pdf(reader.result, $safeName);
                      }
                    };
                    reader.readAsDataURL(blob);
                  })
                  .catch(function() {});
              } catch (_) {}
            })();
        """.trimIndent()
        runOnUiThread {
            webView?.evaluateJavascript(js, null)
        }
    }

    private inner class BlobDownloadBridge {
        @JavascriptInterface
        fun saveBase64Pdf(dataUrl: String, suggestedName: String) {
            try {
                val base64Part = dataUrl.substringAfter(",", "")
                if (base64Part.isBlank()) return
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val fileName = sanitizePdfFileName(suggestedName)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        showStatusBanner("Saved $fileName to Downloads", isError = false)
                        return
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val downloadsDir =
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    downloadsDir.mkdirs()
                    val outFile = File(downloadsDir, fileName)
                    FileOutputStream(outFile).use { it.write(bytes) }
                    showStatusBanner("Saved $fileName to Downloads", isError = false)
                    return
                }
                showStatusBanner("Could not save PDF", isError = true)
            } catch (_: Throwable) {
                showStatusBanner("Could not save PDF", isError = true)
            }
        }
    }

    private fun sanitizePdfFileName(rawName: String?): String {
        val cleaned = (rawName ?: "")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('_')
        val base = if (cleaned.isBlank() || cleaned == ".pdf") {
            "lecture_notes_${System.currentTimeMillis()}.pdf"
        } else {
            cleaned
        }
        return if (base.lowercase(Locale.US).endsWith(".pdf")) base else "$base.pdf"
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
     * Custom WebViewClient enforcing the strict domain lock, allowing PDF downloads,
     * and blocking cross-site trackers.
     */
    private inner class LockedWebViewClient(
        private val fallbackShieldScript: String
    ) : WebViewClient() {

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val url = request?.url?.toString()
            if (url != null && isLikelyPdfUrl(url)) {
                downloadPdfFile(url)
                return true
            }
            if (isUrlAllowed(url)) {
                return false
            }
            showStatusBanner("Blocked external site: ${extractHost(url)}", isError = true)
            return true
        }

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            if (request == null) return null
            val url = request.url?.toString() ?: return null

            if (request.isForMainFrame) {
                if (url == "about:blank") return null
                if (isLikelyPdfUrl(url)) {
                    downloadPdfFile(url)
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        204,
                        "No Content",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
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

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                view?.evaluateJavascript(fallbackShieldScript, null)
            }
        }
    }

    /**
     * Custom WebChromeClient optimized for fullscreen video playback, DRM lecture streams,
     * strict popup/PDF-tab handling, and privacy-safe permissions.
     */
    private inner class LockedWebChromeClient : WebChromeClient() {

        override fun getDefaultVideoPoster(): Bitmap {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            if (newProgress in 1..99) {
                progressBar.visibility = View.VISIBLE
                progressBar.progress = newProgress
            } else {
                progressBar.visibility = View.GONE
            }
        }

        @SuppressLint("SetJavaScriptEnabled")
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            if (!isUserGesture) return false

            val tempWebView = WebView(this@MainActivity)
            tempWebView.settings.javaScriptEnabled = true
            tempWebView.settings.userAgentString = PrivacyShield.STANDARD_USER_AGENT

            var destroyed = false
            fun destroyTemp() {
                if (destroyed) return
                destroyed = true
                tempWebView.post {
                    try {
                        tempWebView.stopLoading()
                        tempWebView.destroy()
                    } catch (_: Throwable) {
                    }
                }
            }

            tempWebView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                handleDownloadRequest(url, userAgent, contentDisposition, mimetype)
                destroyTemp()
            }

            tempWebView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    popupView: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString()
                    if (target == "about:blank") return false
                    if (target != null && isLikelyPdfUrl(target)) {
                        downloadPdfFile(target)
                        destroyTemp()
                        return true
                    }
                    if (isUrlAllowed(target)) {
                        webView?.loadUrl(target!!)
                    } else {
                        showStatusBanner("Blocked popup: ${extractHost(target)}", isError = true)
                    }
                    destroyTemp()
                    return true
                }

                override fun shouldInterceptRequest(
                    popupView: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    if (request == null || !request.isForMainFrame) return null
                    val target = request.url?.toString() ?: return null
                    if (target == "about:blank") return null
                    if (isLikelyPdfUrl(target)) {
                        downloadPdfFile(target)
                        destroyTemp()
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            204,
                            "No Content",
                            emptyMap(),
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }
                    if (!isUrlAllowed(target)) {
                        showStatusBanner("Blocked popup: ${extractHost(target)}", isError = true)
                        destroyTemp()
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
            }

            mainHandler.postDelayed({ destroyTemp() }, 10_000L)

            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            transport.webView = tempWebView
            resultMsg.sendToTarget()
            return true
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            callback?.invoke(origin, false, false)
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            if (request == null) return
            val allowed = request.resources.filter {
                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            }.toTypedArray()
            if (allowed.isNotEmpty()) {
                request.grant(allowed)
            } else {
                request.deny()
            }
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) return
            if (customView != null) {
                callback?.onCustomViewHidden()
                return
            }
            customView = view
            customViewCallback = callback
            progressBar.visibility = View.GONE
            fullscreenContainer.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            fullscreenContainer.visibility = View.VISIBLE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            hideSystemBars()
        }

        override fun onHideCustomView() {
            exitFullscreenVideo()
        }
    }

    private fun exitFullscreenVideo() {
        customView?.let { fullscreenContainer.removeView(it) }
        customView = null
        fullscreenContainer.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        hideSystemBars()
    }

    /**
     * Shows a confirmation dialog before performing a full disk-level app data wipe.
     */
    private fun confirmAndResetIdentity() {
        AlertDialog.Builder(this)
            .setTitle("Reset Digital Footprint?")
            .setMessage(
                "This will permanently wipe ALL browser data (cookies, login sessions, local storage, " +
                    "IndexedDB, Service Workers, HTTP cache) and relaunch with a brand-new browser " +
                    "fingerprint for $allowedRootDomain.\n\nYour downloaded PDFs and external study history file are NOT affected."
            )
            .setNegativeButton("Cancel") { _, _ -> hideSystemBars() }
            .setOnCancelListener { hideSystemBars() }
            .setPositiveButton("Reset Now") { _, _ ->
                hideSystemBars()
                performFullReset()
            }
            .show()
    }

    /**
     * Performs a true Android "Clear App Data" wipe by handing off to the isolated :wiper
     * process (ResetActivity). External PDFs and OS-level SAF auto-sync links remain intact.
     */
    private fun performFullReset() {
        isResetting = true
        destroyCurrentWebView()

        val wipeIntent = Intent(this, ResetActivity::class.java).apply {
            putExtra(ResetActivity.EXTRA_MAIN_PID, Process.myPid())
        }
        startActivity(wipeIntent)
        finish()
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
        overlayHideRunnable?.let { mainHandler.removeCallbacks(it) }
        destroyCurrentWebView()
        super.onDestroy()
    }
}
