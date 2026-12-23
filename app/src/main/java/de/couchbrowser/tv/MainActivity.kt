package de.couchbrowser.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.window.OnBackInvokedDispatcher
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fullscreen web browser for Android TV / Google TV.
 *
 * Controls:
 *  - D-pad navigates between elements in direct mode (default) via focus, or moves a
 *    virtual pointer in pointer mode; OK activates or taps.
 *  - In page fullscreen of an embedded player, the injected bridge handles focus
 *    navigation, menu keys, and seeking in direct mode (without a permanent cursor).
 *  - Menu/Search button, red color button, or the toolbar button open the menu.
 *  - Back: exit system fullscreen, cancel address editing, close toolbar, close open
 *    player menu, exit page fullscreen, page back, exit app.
 */
class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var toolbar: LinearLayout
    private lateinit var urlInput: EditText
    private lateinit var statusText: TextView
    private lateinit var toolbarTooltip: TextView
    private lateinit var btnBack: ImageButton
    private lateinit var btnForward: ImageButton
    private lateinit var btnReload: ImageButton
    private lateinit var btnHome: ImageButton
    private lateinit var btnBookmark: ImageButton
    private lateinit var btnShield: ImageButton
    private lateinit var btnSync: ImageButton
    private lateinit var btnUpdate: ImageButton
    private lateinit var btnNav: ImageButton
    private lateinit var btnClose: ImageButton
    private lateinit var cursorView: CursorView

    private lateinit var blocker: AdBlocker
    private lateinit var bookmarks: BookmarkStore
    private lateinit var updater: AppUpdater
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cursorAutoHideRunnable: Runnable = Runnable {
        if (fullscreenVideoActive()) {
            cursorAutoHidden = true
            mainHandler.removeCallbacks(cursorAutoHideRunnable)
            syncOverlayVisibility()
        }
    }
    private val okLongPressRunnable: Runnable = Runnable {
        if (!okPressActive || okPressTimerFired) return@Runnable
        okPressTimerFired = true
        okPressAwaitingLookup = true
        val seq = okPressSeq
        val pointer = okPressPointer
        queryBookmarkTarget(pointer) { url ->
            if (seq != okPressSeq) return@queryBookmarkTarget
            okPressAwaitingLookup = false
            if (!url.isNullOrBlank()) {
                resetOkPress()
                showBookmarkMenu(url)
            } else {
                // Not a bookmark tile: behave like a normal OK activation.
                resetOkPress()
                if (pointer) clickAtCursor() else navActivate()
            }
        }
    }
    private val undoHideRunnable: Runnable = Runnable {
        undoBookmark = null
        if (localPage == LocalPage.HOME) {
            webView.evaluateJavascript(
                "(function(){try{var b=document.getElementById('undoBar');" +
                    "if(b&&b.parentNode)b.parentNode.removeChild(b);}catch(e){}})();",
                null
            )
        }
    }
    private val blockedRequests = AtomicInteger(0)
    private val filterUpdateRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var shieldDialog: AlertDialog? = null
    private var avDialog: AlertDialog? = null
    private var updateDialog: AlertDialog? = null
    private var bookmarkDialog: AlertDialog? = null
    private var updateStatusText: TextView? = null
    private var updateDetailsText: TextView? = null
    private var updateDetailsScroll: android.widget.ScrollView? = null
    private var updateActionButton: TextView? = null

    private lateinit var updateBadge: View
    private var updateCheckRunning = false
    private var updateDownloadRunning = false
    private var pendingInstallFile: File? = null
    private var toolbarVisible = false
    private var tooltipAnchor: View? = null
    private var localPage = LocalPage.NONE
    private var currentUrl = ""
    private var cursorX = 0f
    private var cursorY = 0f
    private var clickPending = false
    private var lastScrollAt = 0L
    private var cursorAutoHidden = false
    private var okPressSeq = 0
    private var okPressActive = false
    private var okPressKeyDown = false
    private var okPressPointer = false
    private var okPressTimerFired = false
    private var okPressAwaitingLookup = false
    private var undoBookmark: Bookmark? = null
    private var reorderActive = false
    private var reorderUrl: String? = null
    private var reorderSeq = 0
    private var pendingScrollRestoreUrl: String? = null
    private var pendingScrollRestoreY = 0
    private var navMode = NavMode.DIRECT
    private var navReady = false
    private var navInFlight = false
    private var navGeneration = 0
    private val navPendingTaps = java.util.ArrayDeque<String>()
    private var navPendingRepeat: String? = null
    private var navRepeatSeen = false
    private var pageFullscreen = false
    private var fsFocusState = 0
    private var urlEditing = false
    private var urlEditKeyUpPending = false
    private var urlKeyListener: android.text.method.KeyListener? = null

    private enum class LocalPage { NONE, HOME, BLOCKED, ERROR }

    private enum class NavMode { DIRECT, POINTER }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        blocker = AdBlocker(this)
        bookmarks = BookmarkStore(this)
        updater = AppUpdater(this)
        navMode = if (
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString(KEY_NAV_MODE, null) == NavMode.POINTER.name
        ) {
            NavMode.POINTER
        } else {
            NavMode.DIRECT
        }

        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root)
        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        toolbar = findViewById(R.id.toolbar)
        urlInput = findViewById(R.id.urlInput)
        statusText = findViewById(R.id.statusText)
        toolbarTooltip = findViewById(R.id.toolbarTooltip)
        btnBack = findViewById(R.id.btnBack)
        btnForward = findViewById(R.id.btnForward)
        btnReload = findViewById(R.id.btnReload)
        btnHome = findViewById(R.id.btnHome)
        btnBookmark = findViewById(R.id.btnBookmark)
        btnShield = findViewById(R.id.btnShield)
        btnSync = findViewById(R.id.btnSync)
        btnUpdate = findViewById(R.id.btnUpdate)
        updateBadge = findViewById(R.id.updateBadge)
        btnNav = findViewById(R.id.btnNav)
        btnClose = findViewById(R.id.btnClose)
        cursorView = findViewById(R.id.cursor)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()

        configureWebView()
        wireToolbar()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                handleBack()
            }
        }

        syncOverlayVisibility()

        root.post {
            cursorX = root.width / 2f
            cursorY = root.height / 2f
            positionCursor()
        }

        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val lastPage = prefs.getString(KEY_LAST_PAGE_URL, null)
        if (!lastPage.isNullOrBlank()) {
            pendingScrollRestoreUrl = lastPage
            pendingScrollRestoreY = prefs.getInt(KEY_LAST_PAGE_SCROLL, 0).coerceAtLeast(0)
            loadPage(lastPage, resetScroll = false)
        } else {
            loadHome()
        }
        maybeAutoUpdateFilters()
        showPersistedUpdateState()
        maybeAutoCheckForUpdate()
    }

    private fun maybeAutoUpdateFilters() {
        if (!blocker.enabled || !blocker.isUpdateDue()) return
        if (!filterUpdateRunning.compareAndSet(false, true)) return
        Thread {
            try {
                blocker.updateFromNetwork()
            } catch (_: Exception) {
            } finally {
                filterUpdateRunning.set(false)
            }
        }.start()
    }

    // ---------------------------------------------------------------------------------------
    // WebView configuration
    // ---------------------------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun configureWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        // Keep database storage enabled for older WebView versions (deprecated since API 35).
        settings.databaseEnabled = true
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.safeBrowsingEnabled = true
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        val isDebuggable =
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        webView.setBackgroundColor(Color.BLACK)
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.webViewClient = BrowserClient()
        webView.webChromeClient = BrowserChromeClient()
        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            startDownload(url, userAgent, contentDisposition, mimetype)
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(webView, DOCUMENT_START_JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(webView, ShieldScript.JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(webView, NavScript.JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(webView, BridgeScript.JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(webView, VideoBoostScript.JS, setOf("*"))
            } catch (_: Throwable) {
                // Without document-start script, native blocks and initialization
                // in onPageFinished still apply.
            }
        }
    }

    private inner class BrowserClient : WebViewClient() {

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url ?: return null
            val scheme = url.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = url.host ?: return null
            if (blocker.isBlocked(host)) {
                blockedRequests.incrementAndGet()
                return if (request.isForMainFrame) {
                    htmlResponse(LocalPages.renderBlocked(host))
                } else {
                    blockedSubresourceResponse(url)
                }
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            return handleUri(request.url, request.isForMainFrame)
        }

        @Deprecated("Deprecated in Java")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
            return try {
                handleUri(Uri.parse(url), true)
            } catch (_: Exception) {
                true
            }
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            val startedUrl = url ?: return
            currentUrl = startedUrl
            localPage = classify(startedUrl)
            if (localPage == LocalPage.NONE &&
                (startedUrl.startsWith("http://") || startedUrl.startsWith("https://"))
            ) {
                val restore = pendingScrollRestoreUrl
                if (restore != null && samePageUrl(startedUrl, restore)) {
                    saveLastPage(startedUrl, pendingScrollRestoreY)
                } else {
                    pendingScrollRestoreUrl = null
                    pendingScrollRestoreY = 0
                    saveLastPage(startedUrl, 0)
                }
            } else if (localPage == LocalPage.HOME) {
                clearLastPage()
            }
            navReady = false
            resetNavQueue()
            if (pageFullscreen) setPageFullscreen(false) else pageFullscreen = false
            progressBar.visibility = View.VISIBLE
            if (toolbarVisible) updateToolbar(forceUrl = false)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            progressBar.visibility = View.GONE
            // loadDataWithBaseURL reports view.url as "about:blank"; the callback
            // url carries the actual base URL for local pages.
            val viewUrl = view.url
            val finishedUrl = when {
                !url.isNullOrBlank() && !url.equals("about:blank", ignoreCase = true) -> url
                !viewUrl.isNullOrBlank() && !viewUrl.equals("about:blank", ignoreCase = true) -> viewUrl
                else -> currentUrl
            }
            currentUrl = finishedUrl
            localPage = classify(finishedUrl)
            if (localPage == LocalPage.HOME) {
                // The home page is always the anchor of the history.
                webView.clearHistory()
                val available = getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .getString(KEY_UPDATE_AVAILABLE_VERSION, null)
                if (!available.isNullOrBlank()) applyUpdateBanner(available)
            }
            syncNavModeToPage(
                autoFocus = navMode == NavMode.DIRECT && !toolbarVisible
            )
            applyAvSync()
            if (localPage == LocalPage.NONE) {
                var restoreY = 0
                val restoreUrl = pendingScrollRestoreUrl
                if (restoreUrl != null && samePageUrl(finishedUrl, restoreUrl)) {
                    restoreY = pendingScrollRestoreY
                    pendingScrollRestoreUrl = null
                    pendingScrollRestoreY = 0
                }
                if (restoreY <= 0) {
                    val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                    val savedUrl = prefs.getString(KEY_LAST_PAGE_URL, null)
                    if (!savedUrl.isNullOrBlank() && samePageUrl(finishedUrl, savedUrl)) {
                        restoreY = prefs.getInt(KEY_LAST_PAGE_SCROLL, 0).coerceAtLeast(0)
                    }
                }
                if (restoreY > 0) applyScrollRestore(restoreY)
            }
            if (toolbarVisible) updateToolbar(forceUrl = !urlInput.hasFocus())
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            // Keep current URL updated for History API navigation (SPA) as well.
            if (!url.isNullOrEmpty()) {
                val changed = !samePageUrl(url, currentUrl)
                currentUrl = url
                localPage = classify(url)
                if (localPage == LocalPage.NONE &&
                    (url.startsWith("http://") || url.startsWith("https://"))
                ) {
                    val restore = pendingScrollRestoreUrl
                    if (restore != null && samePageUrl(url, restore)) {
                        // Keep the saved scroll position while restoring the last page.
                    } else if (changed) {
                        pendingScrollRestoreUrl = null
                        pendingScrollRestoreY = 0
                        saveLastPage(url, 0)
                    }
                }
            }
            if (toolbarVisible) updateToolbar(forceUrl = !urlInput.hasFocus())
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
            if (!request.isForMainFrame) return
            // Ignore aborted navigations (e.g. through a redirect to the blocked page).
            if (error?.errorCode == -3) return
            val failed = request.url?.toString() ?: return
            if (isLocalUrl(failed)) return
            val description = error?.description?.toString()?.takeIf { it.isNotBlank() }
                ?: "Network error"
            showErrorPage(failed, description)
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError?) {
            handler.cancel()
            val failed = error?.url ?: currentUrl
            Toast.makeText(this@MainActivity, R.string.ssl_error, Toast.LENGTH_LONG).show()
            if (failed.startsWith("http://") || failed.startsWith("https://")) {
                showErrorPage(failed, getString(R.string.ssl_error))
            }
        }
    }

    private inner class BrowserChromeClient : WebChromeClient() {

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progressBar.progress = newProgress
            if (newProgress in 1..99) {
                progressBar.visibility = View.VISIBLE
            } else if (newProgress >= 100) {
                progressBar.visibility = View.GONE
            }
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) {
                callback?.onCustomViewHidden()
                return
            }
            if (fullscreenView != null) {
                callback?.onCustomViewHidden()
                return
            }
            fullscreenView = view
            fullscreenCallback = callback
            cursorAutoHidden = false
            toolbarVisible = false
            toolbar.visibility = View.GONE
            webView.visibility = View.GONE
            root.addView(
                view,
                0,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            applyImmersiveMode()
            syncOverlayVisibility()
        }

        override fun onHideCustomView() {
            exitFullscreen()
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            val message = consoleMessage?.message() ?: return false
            if (message.startsWith(FS_STATE_MARKER)) {
                setPageFullscreen(message.endsWith("1"))
                return true
            }
            if (message.startsWith(BridgeScript.FOCUS_MARKER)) {
                fsFocusState = message.substring(BridgeScript.FOCUS_MARKER.length).trim().toIntOrNull() ?: 0
                return true
            }
            if (message.startsWith(BridgeScript.NO_FOCUS_MARKER)) {
                fsFocusState = 0
                return true
            }
            if (message.startsWith(SCROLL_MARKER)) {
                val y = message.substring(SCROLL_MARKER.length).trim().toIntOrNull()
                if (y != null && localPage == LocalPage.NONE) {
                    saveScrollPosition(currentUrl, y.coerceAtLeast(0))
                }
                return true
            }
            return false
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val resources = request.resources
            val protectedMedia = resources?.filter {
                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            }.orEmpty()
            if (protectedMedia.isNotEmpty()) {
                // Allow Widevine / EME for DRM-protected streams.
                request.grant(protectedMedia.toTypedArray())
            } else {
                request.deny()
            }
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean = false

        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            // Do not show popup alerts at all, but let the script continue running.
            result?.confirm()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult?
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsBeforeUnload(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?
        ): Boolean {
            // Suppress "really leave?" dialogs and allow navigation.
            result?.confirm()
            return true
        }
    }

    // ---------------------------------------------------------------------------------------
    // Navigation
    // ---------------------------------------------------------------------------------------

    private fun isLocalUrl(url: String): Boolean =
        url.startsWith(HOME_URL) || url.startsWith(BLOCKED_URL) || url.startsWith(ERROR_URL)

    private fun classify(url: String): LocalPage {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            null
        }
        if (uri != null && uri.host.equals(LOCAL_HOST, ignoreCase = true)) {
            return when (uri.path) {
                "/home" -> LocalPage.HOME
                "/blocked" -> LocalPage.BLOCKED
                "/error" -> LocalPage.ERROR
                else -> LocalPage.NONE
            }
        }
        return if (blocker.isBlocked(uri?.host)) LocalPage.BLOCKED else LocalPage.NONE
    }

    /**
     * Decides whether a navigation in the WebView is allowed.
     * Blocks ad/tracking domains, popups, and all non-http(s) schemes
     * (intent://, market://, tel:, ...), which would otherwise open external apps.
     */
    private fun handleUri(uri: Uri, isMainFrame: Boolean): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return true

        when (scheme) {
            "tvhome" -> {
                // Only local app pages may issue tvhome:// commands; remote pages
                // must not be able to change bookmarks or trigger menu actions.
                if (isMainFrame && localPage != LocalPage.NONE) handleHomeCommand(uri)
                return true
            }
            // Internal schemes used by normal web content (e.g. player iframes).
            "about", "data", "blob", "javascript" -> return false
            "http", "https" -> Unit
            // Block intent://, market://, tel:, mailto:, whatsapp://, etc.
            else -> return true
        }

        val host = uri.host
        if (host.isNullOrEmpty()) {
            if (isMainFrame) showErrorPage(uri.toString(), getString(R.string.invalid_url))
            return true
        }
        if (localPage == LocalPage.NONE && host.equals(LOCAL_HOST, ignoreCase = true)) {
            // Remote pages must never impersonate the app's local home/error pages.
            return true
        }

        if (blocker.isBlocked(host)) {
            blockedRequests.incrementAndGet()
            if (isMainFrame) {
                toast(getString(R.string.blocked_toast, host))
                showBlockedPage(host)
            }
            return true
        }

        if (isMainFrame) {
            localPage = LocalPage.NONE
            currentUrl = uri.toString()
            if (toolbarVisible) updateToolbar(forceUrl = !urlInput.hasFocus())
        }
        return false
    }

    private fun handleHomeCommand(uri: Uri) {
        when (uri.host?.lowercase()) {
            "open" -> uri.getQueryParameter("url")?.let { loadPage(it) }
            "search" -> uri.getQueryParameter("q")?.let { loadPage(it) }
            "remove" -> uri.getQueryParameter("u")?.let { removeBookmarkByUrl(it) }
            "undo" -> undoLastRemovedBookmark()
            "home" -> loadHome()
            "back" -> if (webView.canGoBack()) webView.goBack() else loadHome()
            "retry" -> uri.getQueryParameter("url")?.let { loadPage(it) }
            "menu" -> showToolbar()
            "update" -> checkForUpdates(manual = true)
        }
    }

    private fun normalizeInput(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("http://", ignoreCase = true) ||
            text.startsWith("https://", ignoreCase = true)
        ) {
            return text
        }

        val hasWhitespace = text.any { it.isWhitespace() }
        val hostPart = text.substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        val looksLikeHost = !hasWhitespace && (
            hostPart.contains('.') ||
                hostPart.equals("localhost", ignoreCase = true) ||
                hostPart.startsWith("localhost:", ignoreCase = true) ||
                IPV4_WITH_OPTIONAL_PORT.matches(hostPart)
            )

        if (looksLikeHost) return "https://$text"
        return SEARCH_PREFIX + URLEncoder.encode(text, "UTF-8")
    }

    private fun loadPage(input: String?, resetScroll: Boolean = true) {
        if (input.isNullOrBlank()) return
        val url = normalizeInput(input) ?: return
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            showErrorPage(input, getString(R.string.invalid_url))
            return
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        if ((scheme != "http" && scheme != "https") || host.isNullOrEmpty() ||
            host.equals(LOCAL_HOST, ignoreCase = true)
        ) {
            showErrorPage(url, getString(R.string.invalid_url))
            return
        }
        if (blocker.isBlocked(host)) {
            blockedRequests.incrementAndGet()
            toast(getString(R.string.blocked_toast, host))
            showBlockedPage(host)
            return
        }

        reorderSeq++
        reorderActive = false
        reorderUrl = null
        hideToolbar()
        localPage = LocalPage.NONE
        currentUrl = url
        if (resetScroll) {
            pendingScrollRestoreUrl = null
            pendingScrollRestoreY = 0
            saveLastPage(url, 0)
        }
        webView.loadUrl(url)
    }

    private fun applyScrollRestore(restoreY: Int) {
        if (restoreY <= 0) return
        webView.evaluateJavascript(
            "(function(y){function apply(){try{window.scrollTo({top:y,left:0,behavior:'instant'});}" +
                "catch(e){try{window.scrollTo(0,y);}catch(e2){}}}" +
                "apply();setTimeout(apply,200);setTimeout(apply,600);setTimeout(apply,1200);})($restoreY);",
            null
        )
    }

    private fun samePageUrl(a: String, b: String): Boolean {
        val first = a.trim().substringBefore('#').trimEnd('/')
        val second = b.trim().substringBefore('#').trimEnd('/')
        return first.equals(second, ignoreCase = true)
    }

    private fun saveLastPage(url: String, scrollY: Int) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_PAGE_URL, url)
            .putInt(KEY_LAST_PAGE_SCROLL, scrollY.coerceAtLeast(0))
            .apply()
    }

    private fun saveScrollPosition(url: String, scrollY: Int) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!samePageUrl(prefs.getString(KEY_LAST_PAGE_URL, null) ?: "", url)) return
        prefs.edit().putInt(KEY_LAST_PAGE_SCROLL, scrollY.coerceAtLeast(0)).apply()
    }

    private fun clearLastPage() {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LAST_PAGE_URL)
            .remove(KEY_LAST_PAGE_SCROLL)
            .apply()
    }

    private fun loadHome() {
        reorderSeq++
        reorderActive = false
        reorderUrl = null
        hideToolbar()
        localPage = LocalPage.HOME
        currentUrl = HOME_URL
        pendingScrollRestoreUrl = null
        pendingScrollRestoreY = 0
        clearLastPage()
        val html = LocalPages.renderHome(
            bookmarks.all(),
            blockedRequests.get(),
            blocker.ruleCount,
            blocker.enabled,
            undoBookmark?.title
        )
        webView.loadDataWithBaseURL(HOME_URL, html, "text/html", "utf-8", null)
    }

    private fun startBookmarkReorder(url: String) {
        if (localPage != LocalPage.HOME) return
        reorderSeq++
        reorderActive = true
        reorderUrl = url
        webView.evaluateJavascript(
            "(function(){try{if(window.__tvHomeStartMove)window.__tvHomeStartMove(" +
                JSONObject.quote(url) + ");}catch(e){}})();",
            null
        )
        syncOverlayVisibility()
    }

    private fun handleBookmarkReorderKey(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.action == KeyEvent.ACTION_DOWN) moveBookmarkInReorder(-1, 0)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.action == KeyEvent.ACTION_DOWN) moveBookmarkInReorder(1, 0)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event.action == KeyEvent.ACTION_DOWN) moveBookmarkInReorder(0, -1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) moveBookmarkInReorder(0, 1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    confirmBookmarkReorder()
                }
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (event.action == KeyEvent.ACTION_UP) cancelBookmarkReorder()
                return true
            }
            else -> return false
        }
    }

    private fun moveBookmarkInReorder(dx: Int, dy: Int) {
        webView.evaluateJavascript(
            "(function(){try{if(window.__tvHomeMove)window.__tvHomeMove($dx,$dy);}catch(e){}})();",
            null
        )
    }

    private fun confirmBookmarkReorder() {
        if (!reorderActive) return
        val seq = ++reorderSeq
        webView.evaluateJavascript(
            "(function(){try{return JSON.stringify(window.__tvHomeGetOrder?window.__tvHomeGetOrder():[]);}" +
                "catch(e){return '[]';}})()"
        ) { raw ->
            if (seq != reorderSeq || isFinishing || isDestroyed) return@evaluateJavascript
            val order = ArrayList<String>()
            try {
                val value = JSONTokener(raw ?: "[]").nextValue()
                val array = when (value) {
                    is JSONArray -> value
                    is String -> JSONArray(value)
                    else -> null
                }
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val url = array.optString(i)
                        if (url.isNotBlank()) order.add(url)
                    }
                }
            } catch (_: Exception) {
            }
            reorderActive = false
            reorderUrl = null
            if (order.isNotEmpty() && bookmarks.reorder(order)) {
                toast(getString(R.string.bookmark_order_saved))
            }
            loadHome()
        }
    }

    private fun cancelBookmarkReorder() {
        if (!reorderActive) return
        reorderSeq++
        reorderActive = false
        reorderUrl = null
        loadHome()
    }

    private fun showBookmarkMenu(url: String) {
        val bookmark = bookmarks.find(url) ?: return
        if (isAnyDialogShowing()) return
        val pad = dp(22f).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f).toInt(), pad, 0)
        }
        val info = TextView(this).apply {
            text = bookmark.title
            textSize = 16f
            setTextColor(Color.parseColor("#C3D0DE"))
            setMaxLines(2)
            setPadding(0, 0, 0, dp(10f).toInt())
        }
        container.addView(info)

        var firstAction: TextView? = null
        fun addAction(label: String, enabled: Boolean, action: () -> Unit) {
            val button = makeDialogButton(label)
            button.isEnabled = enabled
            button.alpha = if (enabled) 1f else 0.4f
            button.setOnClickListener {
                if (!button.isEnabled) return@setOnClickListener
                bookmarkDialog?.dismiss()
                action()
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(50f).toInt()
            ).apply {
                bottomMargin = dp(8f).toInt()
            }
            container.addView(button, params)
            if (firstAction == null) firstAction = button
        }

        addAction(getString(R.string.bookmark_menu_open), true) { loadPage(bookmark.url) }
        addAction(getString(R.string.bookmark_menu_move), true) { startBookmarkReorder(url) }
        addAction(getString(R.string.bookmark_menu_delete), true) { removeBookmarkByUrl(url) }

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.bookmark_menu_title)
            .setView(container)
            .setNegativeButton(R.string.shield_close, null)
            .create()
        bookmarkDialog = dialog
        dialog.setOnDismissListener {
            bookmarkDialog = null
            syncOverlayVisibility()
        }
        dialog.show()
        syncOverlayVisibility()
        firstAction?.post { firstAction?.requestFocus() }
    }

    private fun removeBookmarkByUrl(url: String) {
        val removed = bookmarks.take(url) ?: return
        undoBookmark = removed
        mainHandler.removeCallbacks(undoHideRunnable)
        mainHandler.postDelayed(undoHideRunnable, UNDO_TIMEOUT_MS)
        toast(getString(R.string.bookmark_removed))
        if (localPage == LocalPage.HOME) loadHome()
    }

    private fun undoLastRemovedBookmark() {
        val bookmark = undoBookmark ?: return
        undoBookmark = null
        mainHandler.removeCallbacks(undoHideRunnable)
        bookmarks.add(bookmark)
        toast(getString(R.string.bookmark_restored))
        if (localPage == LocalPage.HOME) loadHome()
    }

    private fun showBlockedPage(host: String) {
        hideToolbar()
        localPage = LocalPage.BLOCKED
        currentUrl = BLOCKED_URL
        webView.loadDataWithBaseURL(
            BLOCKED_URL,
            LocalPages.renderBlocked(host),
            "text/html",
            "utf-8",
            null
        )
    }

    private fun showErrorPage(failedUrl: String, description: String) {
        localPage = LocalPage.ERROR
        currentUrl = ERROR_URL
        progressBar.visibility = View.GONE
        webView.loadDataWithBaseURL(
            ERROR_URL,
            LocalPages.renderError(failedUrl, description),
            "text/html",
            "utf-8",
            null
        )
    }

    private fun htmlResponse(html: String): WebResourceResponse {
        return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
        )
    }

    /** Response for blocked subresources: looks like a successful load to the page. */
    private fun blockedSubresourceResponse(url: Uri): WebResourceResponse {
        val path = url.path?.lowercase() ?: ""
        val headers = mapOf(
            "Cache-Control" to "no-store",
            "Access-Control-Allow-Origin" to "*",
            "Timing-Allow-Origin" to "*"
        )
        return when {
            path.endsWith(".js") || path.endsWith(".mjs") -> WebResourceResponse(
                "application/javascript",
                "utf-8",
                200,
                "OK",
                headers,
                ByteArrayInputStream("/* blocked */".toByteArray(Charsets.UTF_8))
            )
            path.endsWith(".css") -> WebResourceResponse(
                "text/css",
                "utf-8",
                200,
                "OK",
                headers,
                ByteArrayInputStream(ByteArray(0))
            )
            IMAGE_PATH_REGEX.containsMatchIn(path) -> WebResourceResponse(
                "image/gif",
                "utf-8",
                200,
                "OK",
                headers,
                ByteArrayInputStream(TRANSPARENT_GIF)
            )
            else -> WebResourceResponse(
                "text/plain",
                "utf-8",
                200,
                "OK",
                headers,
                ByteArrayInputStream(ByteArray(0))
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Fullscreen (video)
    // ---------------------------------------------------------------------------------------

    private fun exitFullscreen() {
        val view = fullscreenView ?: return
        fullscreenView = null
        root.removeView(view)
        webView.visibility = View.VISIBLE
        webView.isFocusable = true
        val callback = fullscreenCallback
        fullscreenCallback = null
        try {
            callback?.onCustomViewHidden()
        } catch (_: Throwable) {
        }
        applyImmersiveMode()
        syncOverlayVisibility()
        webView.requestFocus()
    }

    // ---------------------------------------------------------------------------------------
    // Toolbar
    // ---------------------------------------------------------------------------------------

    private fun reloadCurrentPage() {
        hideToolbar()
        if (localPage == LocalPage.HOME) {
            loadHome()
        } else {
            webView.reload()
        }
    }

    private fun wireToolbar() {
        btnBack.setOnClickListener {
            if (webView.canGoBack()) {
                hideToolbar()
                webView.goBack()
            } else if (localPage != LocalPage.HOME) {
                hideToolbar()
                loadHome()
            }
        }
        btnForward.setOnClickListener {
            if (webView.canGoForward()) {
                hideToolbar()
                webView.goForward()
            }
        }
        btnReload.setOnClickListener { reloadCurrentPage() }
        btnHome.setOnClickListener { loadHome() }
        btnBookmark.setOnClickListener { toggleBookmark() }
        btnShield.setOnClickListener { showShieldDialog() }
        btnSync.setOnClickListener { showAvSyncDialog() }
        btnUpdate.setOnClickListener { checkForUpdates(manual = true) }
        btnNav.setOnClickListener { toggleNavMode() }
        btnClose.setOnClickListener { hideToolbar() }

        // View mode: address field is not editable so neither keyboard nor cursor
        // appears while it is only reached with the arrow keys.
        urlKeyListener = urlInput.keyListener
        urlInput.keyListener = null
        urlInput.isCursorVisible = false
        urlInput.setOnClickListener {
            startUrlEditing()
        }
        urlInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                if (urlEditing) stopUrlEditing()
                urlInput.isCursorVisible = false
            } else if (!urlEditing) {
                urlInput.isCursorVisible = false
            }
            if (hasFocus) showToolbarTooltip(urlInput)
            else if (tooltipAnchor === urlInput) hideToolbarTooltip()
        }
        // Without active editing (OK), the address field behaves like a normal button:
        // arrow keys move to a neighboring button, only OK starts editing.
        urlInput.setOnKeyListener { _, keyCode, event ->
            val confirmKey = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                keyCode == KeyEvent.KEYCODE_BUTTON_A
            if (urlEditing) {
                if (urlEditKeyUpPending && event.action == KeyEvent.ACTION_UP && confirmKey) {
                    urlEditKeyUpPending = false
                    return@setOnKeyListener true
                }
                return@setOnKeyListener false
            }
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_BUTTON_A -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        startUrlEditing()
                        urlEditKeyUpPending = true
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        focusToolbarNeighbor(urlInput, -1)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        focusToolbarNeighbor(urlInput, 1)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN -> true
                KeyEvent.KEYCODE_BACK -> false
                else -> {
                    // Hardware keyboard: first real character starts editing and is accepted.
                    val ch = event.unicodeChar
                    if (event.action == KeyEvent.ACTION_DOWN && ch != 0 &&
                        !Character.isISOControl(ch)
                    ) {
                        startUrlEditing()
                        false
                    } else {
                        // Do not allow text editing (e.g. Del/characters) in pure view mode.
                        event.action == KeyEvent.ACTION_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
                            keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && keyCode != KeyEvent.KEYCODE_MUTE
                    }
                }
            }
        }

        urlInput.setOnEditorActionListener { _, actionId, event ->
            val enterDown = event != null &&
                (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                event.action == KeyEvent.ACTION_DOWN
            if (enterDown ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_SEND
            ) {
                navigateFromInput()
                true
            } else {
                false
            }
        }

        setupToolbarTooltips()
    }

    private fun startUrlEditing() {
        if (!toolbarVisible) return
        urlEditing = true
        urlEditKeyUpPending = false
        if (urlInput.keyListener == null && urlKeyListener != null) {
            urlInput.keyListener = urlKeyListener
        }
        urlInput.isCursorVisible = true
        urlInput.requestFocus()
        refreshToolbarTooltip()
        // Clear the old address so new input is not appended to the old text.
        urlInput.setText("")
        urlInput.selectAll()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        urlInput.post {
            if (urlEditing) {
                imm?.showSoftInput(urlInput, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun stopUrlEditing(restoreAddress: Boolean = true) {
        if (!urlEditing) return
        urlEditing = false
        hideKeyboard(urlInput)
        urlInput.isCursorVisible = false
        urlInput.keyListener = null
        try {
            urlInput.setSelection(urlInput.text.length)
        } catch (_: Exception) {
        }
        // Cancelled editing: show the actual page address again.
        if (restoreAddress) updateToolbar(forceUrl = true)
        refreshToolbarTooltip()
    }

    private fun navigateFromInput() {
        val text = urlInput.text.toString().trim()
        if (text.isEmpty()) return
        urlEditing = false
        urlInput.isCursorVisible = false
        hideKeyboard(urlInput)
        loadPage(text)
    }

    private fun showToolbar() {
        if (toolbarVisible || fullscreenView != null || isAnyDialogShowing()) return
        toolbarVisible = true
        urlEditing = false
        urlInput.keyListener = null
        urlInput.isCursorVisible = false
        webView.isFocusable = false
        syncOverlayVisibility()
        updateToolbar(forceUrl = true)
        urlInput.requestFocus()
    }

    private fun hideToolbar() {
        if (!toolbarVisible) return
        stopUrlEditing()
        hideKeyboard(urlInput)
        urlInput.isCursorVisible = false
        urlInput.clearFocus()
        toolbarVisible = false
        hideToolbarTooltip()
        webView.isFocusable = true
        syncOverlayVisibility()
        if (fullscreenView == null) {
            webView.requestFocus()
        }
    }

    private fun updateToolbar(forceUrl: Boolean) {
        val canGoBack = webView.canGoBack() || localPage != LocalPage.HOME
        val canGoForward = webView.canGoForward()
        btnBack.isEnabled = canGoBack
        btnBack.alpha = if (canGoBack) 1f else 0.35f
        btnForward.isEnabled = canGoForward
        btnForward.alpha = if (canGoForward) 1f else 0.35f

        val isWebPage = localPage == LocalPage.NONE &&
            (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))
        val marked = isWebPage && bookmarks.contains(currentUrl)

        btnBookmark.isEnabled = isWebPage
        btnBookmark.alpha = if (isWebPage) 1f else 0.35f
        btnBookmark.setImageResource(
            if (marked) R.drawable.ic_star_filled else R.drawable.ic_star_outline
        )
        btnBookmark.contentDescription =
            getString(if (marked) R.string.cd_bookmark_remove else R.string.cd_bookmark_add)

        updateNavButton()

        if (forceUrl || !urlEditing) {
            urlInput.setText(if (isWebPage) currentUrl else "")
        }

        val rules = blocker.ruleCount
        statusText.text = resources.getQuantityString(
            R.plurals.shield_status,
            rules,
            getString(if (blocker.enabled) R.string.shield_on else R.string.shield_off),
            rules,
            blockedRequests.get()
        )
        refreshToolbarTooltip()
    }

    private fun toggleBookmark() {
        val isWebPage = localPage == LocalPage.NONE &&
            (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))
        if (!isWebPage) {
            toast(getString(R.string.bookmark_not_possible))
            return
        }
        val added = bookmarks.toggle(webView.title, currentUrl)
        updateToolbar(forceUrl = false)
        toast(getString(if (added) R.string.bookmark_saved else R.string.bookmark_removed))
    }

    private fun isAnyDialogShowing(): Boolean =
        shieldDialog?.isShowing == true || avDialog?.isShowing == true ||
            updateDialog?.isShowing == true || bookmarkDialog?.isShowing == true

    private fun fullscreenVideoActive(): Boolean =
        fullscreenView != null || pageFullscreen

    private fun scheduleCursorAutoHide() {
        mainHandler.removeCallbacks(cursorAutoHideRunnable)
        if (fullscreenVideoActive() && !cursorAutoHidden) {
            mainHandler.postDelayed(cursorAutoHideRunnable, CURSOR_IDLE_HIDE_MS)
        }
    }

    /** Reveals the virtual pointer on input and restarts its inactivity timer in fullscreen. */
    private fun revealCursorOnInput() {
        if (cursorAutoHidden) {
            cursorAutoHidden = false
            syncOverlayVisibility()
        } else if (fullscreenVideoActive()) {
            scheduleCursorAutoHide()
        }
    }

    private fun syncOverlayVisibility() {
        val dialogShowing = isAnyDialogShowing()
        toolbar.visibility = if (toolbarVisible) View.VISIBLE else View.GONE
        if (!fullscreenVideoActive()) cursorAutoHidden = false

        // In fullscreen CustomView and pointer mode the pointer is visible so controls
        // are reachable. In page fullscreen of direct mode, the frame's native
        // Tab/key control is used instead (no pointer). While a video fills the
        // screen in pointer mode, the pointer hides after a short idle period and
        // reappears on the next key press.
        val pointerActive = navMode == NavMode.POINTER || fullscreenView != null
        val cursorVisible = !toolbarVisible && !dialogShowing && pointerActive &&
            !cursorAutoHidden && !reorderActive
        cursorView.visibility = if (cursorVisible) View.VISIBLE else View.GONE
        if (cursorVisible) {
            cursorView.bringToFront()
            scheduleCursorAutoHide()
        } else {
            mainHandler.removeCallbacks(cursorAutoHideRunnable)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Protection dialog
    // ---------------------------------------------------------------------------------------

    private fun showShieldDialog() {
        if (isAnyDialogShowing()) return

        val pad = dp(22f).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f).toInt(), pad, 0)
        }

        val checkBox = CheckBox(this).apply {
            text = getString(R.string.shield_block_ads)
            textSize = 18f
            setTextColor(Color.WHITE)
            isChecked = blocker.enabled
            buttonTintList = ColorStateList.valueOf(Color.parseColor("#C855E6"))
            isFocusable = true
        }
        container.addView(checkBox)

        val info = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.parseColor("#C3D0DE"))
            setLineSpacing(dp(3f), 1f)
            setPadding(0, dp(12f).toInt(), 0, dp(16f).toInt())
        }
        container.addView(info)

        val updateButton = makeDialogButton(getString(R.string.shield_update))
        container.addView(
            updateButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(52f).toInt()
            )
        )

        val source = TextView(this).apply {
            text = getString(R.string.shield_rules_source)
            textSize = 13f
            setTextColor(Color.parseColor("#7F93A8"))
            setPadding(0, dp(10f).toInt(), 0, 0)
        }
        container.addView(source)

        fun refreshInfo() {
            val rules = blocker.ruleCount
            info.text = resources.getQuantityString(
                R.plurals.shield_info,
                rules,
                rules,
                blockedRequests.get()
            )
        }
        refreshInfo()

        checkBox.setOnCheckedChangeListener { _, isChecked ->
            blocker.setEnabled(isChecked)
            refreshInfo()
        }

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.shield_title)
            .setView(container)
            .setPositiveButton(R.string.shield_close, null)
            .create()

        updateButton.setOnClickListener {
            updateButton.isEnabled = false
            updateButton.text = getString(R.string.shield_updating)
            Thread {
                val result = blocker.updateFromNetwork()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateButton.isEnabled = true
                    updateButton.text = getString(R.string.shield_update)
                    refreshInfo()
                    val message = if (result.ok) {
                        resources.getQuantityString(
                            R.plurals.shield_update_ok,
                            result.downloaded,
                            result.downloaded,
                            result.total
                        )
                    } else {
                        getString(R.string.shield_update_failed, result.error ?: "?")
                    }
                    toast(message)
                }
            }.start()
        }

        shieldDialog = dialog
        dialog.setOnDismissListener {
            shieldDialog = null
            syncOverlayVisibility()
        }
        dialog.show()
        syncOverlayVisibility()
    }

    // ---------------------------------------------------------------------------------------
    // App updates (GitHub releases)
    // ---------------------------------------------------------------------------------------

    private fun maybeAutoCheckForUpdate() {
        checkForUpdates(manual = false)
    }

    private fun showPersistedUpdateState() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val available = prefs.getString(KEY_UPDATE_AVAILABLE_VERSION, null)
        if (available.isNullOrBlank() ||
            AppUpdater.compareVersions(available, updater.currentVersionName()) <= 0
        ) {
            if (!available.isNullOrBlank()) {
                prefs.edit().remove(KEY_UPDATE_AVAILABLE_VERSION).apply()
            }
            updateBadge.visibility = View.GONE
            return
        }
        updateBadge.visibility = View.VISIBLE
        applyUpdateBanner(available)
    }

    private fun markUpdateAvailable(release: AppUpdater.Release) {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UPDATE_AVAILABLE_VERSION, release.versionName)
            .apply()
        updateBadge.visibility = View.VISIBLE
        applyUpdateBanner(release.versionName)
    }

    private fun clearUpdateAvailable() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_UPDATE_AVAILABLE_VERSION)
            .apply()
        updateBadge.visibility = View.GONE
        applyUpdateBanner(null)
    }

    private fun applyUpdateBanner(version: String?) {
        if (localPage != LocalPage.HOME) return
        val label = if (version == null) "" else getString(R.string.update_available_short, version)
        webView.evaluateJavascript(
            "(function(){try{if(window.__tvHomeSetUpdate)window.__tvHomeSetUpdate(" +
                JSONObject.quote(label) + ");}catch(e){}})();",
            null
        )
    }

    private fun checkForUpdates(manual: Boolean) {
        if (updateDownloadRunning) return
        if (updateCheckRunning) {
            if (manual) showUpdateDialog()
            return
        }
        if (manual) {
            showUpdateDialog()
            updateStatusText?.text = getString(R.string.update_checking)
            updateDetailsText?.visibility = View.GONE
            updateDetailsScroll?.visibility = View.GONE
            configureUpdateAction(null)
        }
        updateCheckRunning = true
        Thread {
            val result = updater.checkForUpdate()
            runOnUiThread {
                updateCheckRunning = false
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                if (result.ok) {
                    prefs.edit().remove(KEY_UPDATE_LAST_FAIL).apply()
                } else {
                    prefs.edit().putLong(KEY_UPDATE_LAST_FAIL, System.currentTimeMillis()).apply()
                }
                if (isFinishing || isDestroyed) return@runOnUiThread
                val release = result.release
                if (result.ok && release != null) {
                    markUpdateAvailable(release)
                    if (manual && updateDialog?.isShowing == true) {
                        bindUpdateAvailable(release)
                    }
                } else if (result.ok) {
                    clearUpdateAvailable()
                    if (manual && updateDialog?.isShowing == true) bindUpdateUpToDate()
                } else {
                    if (manual && updateDialog?.isShowing == true) {
                        bindUpdateError(result.error ?: "Unknown error")
                    }
                }
            }
        }.start()
    }

    private fun showUpdateDialog() {
        if (updateDialog?.isShowing == true) return
        val pad = dp(22f).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f).toInt(), pad, 0)
        }

        val status = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            setLineSpacing(dp(3f), 1f)
            text = getString(R.string.update_checking)
        }
        container.addView(status)

        val details = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#C3D0DE"))
            setLineSpacing(dp(3f), 1f)
            setPadding(0, dp(10f).toInt(), 0, dp(10f).toInt())
            visibility = View.GONE
            isFocusable = true
        }
        val detailsScroll = android.widget.ScrollView(this).apply {
            isFocusable = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(260f).toInt()
            ).apply {
                topMargin = dp(4f).toInt()
            }
            addView(details)
            visibility = View.GONE
        }
        val action = makeDialogButton(getString(R.string.update_check_now))
        action.visibility = View.GONE
        val actionParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(52f).toInt()
        ).apply {
            topMargin = dp(16f).toInt()
            bottomMargin = dp(8f).toInt()
            marginStart = 0
            marginEnd = 0
        }
        action.setPadding(dp(22f).toInt(), 0, dp(22f).toInt(), 0)
        action.minWidth = dp(220f).toInt()
        action.gravity = android.view.Gravity.CENTER
        container.addView(action, actionParams)
        container.addView(detailsScroll)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.update_title)
            .setView(container)
            .setNegativeButton(R.string.shield_close, null)
            .create()
        updateDialog = dialog
        updateStatusText = status
        updateDetailsText = details
        updateDetailsScroll = detailsScroll
        updateActionButton = action
        dialog.setOnDismissListener {
            updateDialog = null
            updateStatusText = null
            updateDetailsText = null
            updateDetailsScroll = null
            updateActionButton = null
            syncOverlayVisibility()
        }
        dialog.show()
        syncOverlayVisibility()
    }

    private fun configureUpdateAction(
        label: String?,
        enabled: Boolean = true,
        onClick: (() -> Unit)? = null
    ) {
        val button = updateActionButton ?: return
        if (label == null) {
            button.visibility = View.GONE
            button.setOnClickListener(null)

            return
        }
        button.visibility = View.VISIBLE
        button.text = label
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.4f
        button.setOnClickListener { if (button.isEnabled) onClick?.invoke() }

        button.post { if (button.visibility == View.VISIBLE) button.requestFocus() }
    }

    private fun bindUpdateAvailable(release: AppUpdater.Release) {
        updateStatusText?.text = getString(
            R.string.update_available,
            release.versionName,
            updater.currentVersionName()
        )
        val details = updateDetailsText
        val detailsScroll = updateDetailsScroll
        val notes = formatReleaseNotes(release.notes)
        if (details != null) {
            if (notes.isBlank()) {
                details.visibility = View.GONE
                detailsScroll?.visibility = View.GONE
            } else {
                details.text = notes
                details.visibility = View.VISIBLE
                detailsScroll?.visibility = View.VISIBLE
                detailsScroll?.scrollTo(0, 0)
            }
        }
        configureUpdateAction(getString(R.string.update_download_install)) {
            startUpdateDownload(release)
        }
    }

    private fun formatReleaseNotes(raw: String): String {
        var text = raw.replace("\r\n", "\n").trim()
        if (text.isEmpty()) return ""
        text = Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)").replace(text) { match ->
            val label = match.groupValues[1]
            val url = match.groupValues[2]
            if (label == url) label else "$label ($url)"
        }
        text = Regex("\\*\\*(.+?)\\*\\*").replace(text, "$1")
        text = Regex("__(.+?)__").replace(text, "$1")
        text = Regex("`([^`]+)`").replace(text, "$1")
        text = Regex("(?m)^#{1,6}\\s*").replace(text, "")
        text = Regex("(?m)^\\s*[*+]\\s+").replace(text, "• ")
        text = text.replace(Regex("\\n{3,}"), "\n\n")
        return text.take(1500)
    }

    private fun bindUpdateUpToDate() {
        updateStatusText?.text =
            getString(R.string.update_up_to_date, updater.currentVersionName())
        updateDetailsText?.visibility = View.GONE
        configureUpdateAction(getString(R.string.update_check_now)) {
            checkForUpdates(manual = true)
        }
    }

    private fun bindUpdateError(error: String) {
        updateStatusText?.text = getString(R.string.update_check_failed, error)
        updateDetailsText?.visibility = View.GONE
        configureUpdateAction(getString(R.string.update_check_now)) {
            checkForUpdates(manual = true)
        }
    }

    private fun startUpdateDownload(release: AppUpdater.Release) {
        if (updateDownloadRunning) return
        updateDownloadRunning = true
        updateDetailsText?.visibility = View.GONE
        updateStatusText?.text = getString(R.string.update_downloading_unknown)
        configureUpdateAction(null)
        Thread {
            val result = updater.downloadApk(release) { downloaded, total ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val status = updateStatusText ?: return@runOnUiThread
                    if (total > 0L) {
                        val percent = ((downloaded * 100L) / total).coerceIn(0L, 100L).toInt()
                        status.text = getString(R.string.update_downloading, percent)
                    } else {
                        status.text = getString(R.string.update_downloading_unknown)
                    }
                }
            }
            runOnUiThread {
                updateDownloadRunning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val file = result.file
                if (result.ok && file != null) {
                    updateStatusText?.text = getString(R.string.update_verified_opening)
                    configureUpdateAction(null)
                    installApk(file)
                } else {
                    updateStatusText?.text = getString(
                        R.string.update_download_failed,
                        result.error ?: "Unknown error"
                    )
                    configureUpdateAction(getString(R.string.update_check_now)) {
                        checkForUpdates(manual = true)
                    }
                }
            }
        }.start()
    }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            pendingInstallFile = file
            val message = getString(
                R.string.update_install_permission,
                getString(R.string.app_name)
            )
            updateStatusText?.text = message
            toast(message)
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                } catch (e: Exception) {
                    updateStatusText?.text = getString(
                        R.string.update_install_failed,
                        e.message ?: "?"
                    )
                }
            }
            return
        }
        var session: PackageInstaller.Session? = null
        var sessionId = -1
        var committed = false
        try {
            val installer = packageManager.packageInstaller
            val size = file.length()
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setSize(size)
            }
            sessionId = installer.createSession(params)
            session = installer.openSession(sessionId)
            session.openWrite("update.apk", 0L, size).use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
                session.fsync(out)
            }
            session.commit(installStatusIntent(sessionId).intentSender)
            committed = true
            updateStatusText?.text = getString(R.string.update_install_started)
            pendingInstallFile = null
            file.delete()
        } catch (e: Exception) {
            if (!committed && sessionId >= 0) {
                try {
                    packageManager.packageInstaller.abandonSession(sessionId)
                } catch (_: Exception) {
                }
            }
            pendingInstallFile = null
            updateStatusText?.text = getString(
                R.string.update_install_failed,
                e.message ?: "?"
            )
            toast(getString(R.string.update_install_failed, e.message ?: "?"))
            configureUpdateAction(getString(R.string.update_check_now)) {
                checkForUpdates(manual = true)
            }
        } finally {
            try {
                session?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun installStatusIntent(sessionId: Int): PendingIntent {
        val intent = Intent(this, InstallResultReceiver::class.java).apply {
            action = ACTION_INSTALL_STATUS
            putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
        }
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // PackageInstaller fills EXTRA_INTENT / EXTRA_STATUS into the PendingIntent.
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        return PendingIntent.getBroadcast(this, sessionId, intent, flags)
    }

    private fun maybeResumePendingInstall() {
        val file = pendingInstallFile ?: return
        if (!file.exists()) {
            pendingInstallFile = null
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) return
        installApk(file)
    }

    // ---------------------------------------------------------------------------------------
    // A/V sync (audio lead of the second audio path during fast playback)
    // ---------------------------------------------------------------------------------------

    private fun avSyncMs(): Int =
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getInt("av_sync_ms", 200)
            .coerceIn(0, 3000)

    private fun applyAvSync() {
        val seconds = avSyncMs() / 1000.0
        webView.evaluateJavascript(
            "(function(){try{if(window.__couchSetSyncLatency){window.__couchSetSyncLatency(" +
                seconds + ");}}catch(e){}})();",
            null
        )
    }

    private fun showAvSyncDialog() {
        if (isAnyDialogShowing()) return

        val pad = dp(22f).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8f).toInt(), pad, 0)
        }

        val info = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.parseColor("#C3D0DE"))
            setLineSpacing(dp(3f), 1f)
        }
        container.addView(info)

        fun refresh() {
            info.text = getString(R.string.av_sync_info, avSyncMs())
        }
        refresh()

        fun setMs(value: Int) {
            val next = value.coerceIn(0, 3000)
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putInt("av_sync_ms", next).apply()
            refresh()
            applyAvSync()
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14f).toInt(), 0, 0)
        }
        fun addStepButton(label: String, delta: Int) {
            val b = makeDialogButton(label)
            b.setOnClickListener { setMs(avSyncMs() + delta) }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(52f).toInt()
            )
            lp.marginEnd = dp(8f).toInt()
            row.addView(b, lp)
        }
        addStepButton("\u2212100", -100)
        addStepButton("\u221220", -20)
        addStepButton("+20", 20)
        addStepButton("+100", 100)
        container.addView(row)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10f).toInt(), 0, 0)
        }
        fun addStepButton2(label: String, delta: Int) {
            val b = makeDialogButton(label)
            b.setOnClickListener { setMs(avSyncMs() + delta) }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(52f).toInt()
            )
            lp.marginEnd = dp(8f).toInt()
            row2.addView(b, lp)
        }
        addStepButton2("\u2212500", -500)
        addStepButton2("+500", 500)
        val reset = makeDialogButton(getString(R.string.av_sync_reset))
        reset.setOnClickListener { setMs(200) }
        row2.addView(
            reset,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(52f).toInt()
            )
        )
        container.addView(row2)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.av_sync_title)
            .setView(container)
            .setPositiveButton(R.string.shield_close, null)
            .create()
        avDialog = dialog
        dialog.setOnDismissListener {
            avDialog = null
            syncOverlayVisibility()
        }
        dialog.show()
        syncOverlayVisibility()
    }

    // ---------------------------------------------------------------------------------------
    // Toolbar tooltips
    // ---------------------------------------------------------------------------------------

    /** Focuses the next active neighbor in the toolbar, skipping disabled
     *  buttons (e.g. bookmark on local pages). */
    private fun focusToolbarNeighbor(anchor: View, direction: Int): Boolean {
        val row = anchor.parent as? LinearLayout ?: return false
        var index = row.indexOfChild(anchor)
        if (index < 0) return false
        while (true) {
            index += direction
            if (index < 0 || index >= row.childCount) return false
            val candidate = row.getChildAt(index)
            if (candidate.visibility != View.VISIBLE || !candidate.isEnabled) continue
            val target = findFocusableView(candidate) ?: continue
            if (target.requestFocus()) return true
        }
    }

    private fun findFocusableView(view: View): View? {
        if (view.visibility != View.VISIBLE) return null
        if (view.isFocusable && view.isEnabled) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFocusableView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun setupToolbarTooltips() {
        val buttons = listOf(
            btnBack, btnForward, btnReload, btnHome, btnBookmark,
            btnShield, btnSync, btnUpdate, btnNav, btnClose
        )
        for (button in buttons) {
            button.setOnFocusChangeListener { view, hasFocus ->
                if (hasFocus) {
                    showToolbarTooltip(view)
                } else if (tooltipAnchor === view) {
                    hideToolbarTooltip()
                }
            }
        }
    }

    private fun tooltipTextFor(view: View): String {
        return when (view.id) {
            R.id.btnBack -> getString(R.string.tip_back)
            R.id.btnForward -> getString(R.string.tip_forward)
            R.id.btnReload -> getString(R.string.tip_reload)
            R.id.btnHome -> getString(R.string.tip_home)
            R.id.urlInput -> getString(if (urlEditing) R.string.tip_url_edit else R.string.tip_url)
            R.id.btnBookmark -> {
                val marked = localPage == LocalPage.NONE && bookmarks.contains(currentUrl)
                getString(if (marked) R.string.tip_bookmark_remove else R.string.tip_bookmark_add)
            }
            R.id.btnShield -> getString(R.string.tip_shield)
            R.id.btnSync -> getString(R.string.tip_sync)
            R.id.btnUpdate -> getString(R.string.tip_update)
            R.id.btnNav -> getString(
                if (navMode == NavMode.DIRECT) R.string.tip_nav_direct else R.string.tip_nav_pointer
            )
            R.id.btnClose -> getString(R.string.tip_close)
            else -> view.contentDescription?.toString().orEmpty()
        }
    }

    private fun showToolbarTooltip(anchor: View) {
        if (!toolbarVisible || fullscreenView != null) return
        tooltipAnchor = anchor
        toolbarTooltip.text = tooltipTextFor(anchor)
        toolbarTooltip.visibility = View.VISIBLE
        toolbarTooltip.bringToFront()
        toolbarTooltip.post { positionToolbarTooltip(anchor) }
    }

    private fun refreshToolbarTooltip() {
        val anchor = tooltipAnchor ?: return
        if (!toolbarVisible || toolbarTooltip.visibility != View.VISIBLE) return
        toolbarTooltip.text = tooltipTextFor(anchor)
        toolbarTooltip.post { positionToolbarTooltip(anchor) }
    }

    private fun positionToolbarTooltip(anchor: View) {
        if (!toolbarVisible || tooltipAnchor !== anchor ||
            toolbarTooltip.visibility != View.VISIBLE
        ) return
        val rootLoc = IntArray(2)
        val anchorLoc = IntArray(2)
        val toolbarLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)
        anchor.getLocationInWindow(anchorLoc)
        toolbar.getLocationInWindow(toolbarLoc)
        val margin = dp(8f).toInt()
        val maxX = (root.width - toolbarTooltip.width - margin).coerceAtLeast(margin)
        val x = (anchorLoc[0] - rootLoc[0] + anchor.width / 2 - toolbarTooltip.width / 2)
            .coerceIn(margin, maxX)
        val y = toolbarLoc[1] - rootLoc[1] + toolbar.height + dp(6f).toInt()
        toolbarTooltip.x = x.toFloat()
        toolbarTooltip.y = y.toFloat()
    }

    private fun hideToolbarTooltip() {
        tooltipAnchor = null
        toolbarTooltip.visibility = View.GONE
    }

    private fun makeDialogButton(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 17f
            gravity = android.view.Gravity.CENTER
            isFocusable = true
            isClickable = true
            setTextColor(resources.getColorStateList(R.color.tool_text_color, theme))
            setBackgroundResource(R.drawable.tool_button_bg)
            setPadding(dp(22f).toInt(), 0, dp(22f).toInt(), 0)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Key control, pointer, clicks, and scrolling
    // ---------------------------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (reorderActive && !toolbarVisible && !isAnyDialogShowing() &&
            handleBookmarkReorderKey(event)
        ) {
            return true
        }
        // Remote control color buttons:
        // Red = toolbar, Green = fullscreen, Yellow = reload (F5), Blue = direct/pointer.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_PROG_RED -> {
                    if (fullscreenView == null && !isAnyDialogShowing()) {
                        if (toolbarVisible) hideToolbar() else showToolbar()
                    }
                    return true
                }
                KeyEvent.KEYCODE_PROG_GREEN -> {
                    togglePageFullscreen()
                    return true
                }
                KeyEvent.KEYCODE_PROG_YELLOW -> {
                    if (fullscreenView == null && !isAnyDialogShowing()) {
                        reloadCurrentPage()
                    }
                    return true
                }
                KeyEvent.KEYCODE_PROG_BLUE -> {
                    if (fullscreenView == null && !isAnyDialogShowing()) {
                        toggleNavMode()
                    }
                    return true
                }
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                (event.keyCode == KeyEvent.KEYCODE_F5 || event.keyCode == KeyEvent.KEYCODE_REFRESH)
            ) {
                if (fullscreenView == null && !isAnyDialogShowing()) {
                    reloadCurrentPage()
                }
                return true
            }
        }

        // Menu/Search button always opens the toolbar.
        if (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_SEARCH) {
            if (event.action == KeyEvent.ACTION_UP) {
                if (fullscreenView == null && !isAnyDialogShowing()) {
                    if (toolbarVisible) hideToolbar() else showToolbar()
                }
            }
            return true
        }

        // In the toolbar, normal focus navigation takes over.
        if (toolbarVisible) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) handleBack()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        // Page fullscreen in direct mode: native focus/key control in the frame
        // (also works in cross-origin players). Left/Right seeks as long as
        // focus is not in the bottom control bar.
        if (fullscreenView == null && pageFullscreen && navMode == NavMode.DIRECT) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_TAB -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val step = if (event.isShiftPressed) -1 else 1
                        sendBridgeCommand("focusStep", dir = step, repeat = event.repeatCount > 0)
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        handleFullscreenPad(event.keyCode, event.repeatCount > 0)
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_BUTTON_A -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        handleFullscreenOk()
                    }
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_PAGE_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        sendBridgeCommand("seek", delta = -30, repeat = event.repeatCount > 0)
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        sendBridgeCommand("seek", delta = 30, repeat = event.repeatCount > 0)
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }

        // Direct mode outside page fullscreen: D-pad moves spatially from element
        // to element (JS navigation); Tab walks the visible elements in reading order.
        if (fullscreenView == null && navMode == NavMode.DIRECT && !pageFullscreen) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_TAB -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val step = if (event.isShiftPressed) -1 else 1
                        runNav("moveTab($step)", event.repeatCount > 0)
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val repeat = event.repeatCount > 0
                        when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> runNav("move(0,-1)", repeat)
                            KeyEvent.KEYCODE_DPAD_DOWN -> runNav("move(0,1)", repeat)
                            KeyEvent.KEYCODE_DPAD_LEFT -> runNav("move(-1,0)", repeat)
                            KeyEvent.KEYCODE_DPAD_RIGHT -> runNav("move(1,0)", repeat)
                        }
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_BUTTON_A -> {
                    handlePrimaryOkKey(event, pointer = false) { navActivate() }
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_PAGE_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        runNav("scrollPage(-1)", event.repeatCount > 0)
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        runNav("scrollPage(1)", event.repeatCount > 0)
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        clearPendingNavRepeat()
                    }
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }

        // Pointer mode (or fullscreen video): D-pad moves the virtual pointer.
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val step = dp(26f + minOf(event.repeatCount, 11) * 5f)
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> moveCursor(0f, -step)
                        KeyEvent.KEYCODE_DPAD_DOWN -> moveCursor(0f, step)
                        KeyEvent.KEYCODE_DPAD_LEFT -> moveCursor(-step, 0f)
                        KeyEvent.KEYCODE_DPAD_RIGHT -> moveCursor(step, 0f)
                    }
                }
                return true
            }

            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> {
                handlePrimaryOkKey(event, pointer = true) { clickAtCursor() }
                return true
            }
        }

        return super.dispatchKeyEvent(event)
    }

    // ---------------------------------------------------------------------------------------
    // Key control in page fullscreen (focus/menu navigation + seeking via the bridge)
    // ---------------------------------------------------------------------------------------

    /**
     * D-pad in page fullscreen:
     * - Open menu/dropdown (2): arrow keys go to the menu as a real key sequence
     *   (change entries, list scrolls automatically, Left/Right switches submenus).
     * - Focus in the bottom control bar (1): all directions move between controls
     *   with a Tab-like focus step.
     * - Focused timeline slider (4): Left/Right seeks (+/- 10 s), Up/Down changes
     *   the control.
     * - Otherwise (0 = nothing focused, 3 = other control): Left/Right seeks
     *   (+/- 10 s), Up/Down moves focus into the controls.
     */
    private fun handleFullscreenPad(keyCode: Int, repeat: Boolean) {
        when (fsFocusState) {
            2 -> {
                val key = when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
                    KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
                    KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
                    else -> "ArrowRight"
                }
                sendBridgeCommand("key", key = key, repeat = repeat)
            }
            4 -> {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> sendBridgeCommand("seek", delta = -10, repeat = repeat)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> sendBridgeCommand("seek", delta = 10, repeat = repeat)
                    KeyEvent.KEYCODE_DPAD_UP -> sendBridgeCommand("focusStep", dir = -1, repeat = repeat)
                    KeyEvent.KEYCODE_DPAD_DOWN -> sendBridgeCommand("focusStep", dir = 1, repeat = repeat)
                }
            }
            1 -> {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN ->
                        sendBridgeCommand("focusStep", dir = 1, repeat = repeat)
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP ->
                        sendBridgeCommand("focusStep", dir = -1, repeat = repeat)
                }
            }
            else -> {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> sendBridgeCommand("seek", delta = -10, repeat = repeat)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> sendBridgeCommand("seek", delta = 10, repeat = repeat)
                    KeyEvent.KEYCODE_DPAD_UP -> sendBridgeCommand("focusStep", dir = -1, repeat = repeat)
                    KeyEvent.KEYCODE_DPAD_DOWN -> sendBridgeCommand("focusStep", dir = 1, repeat = repeat)
                }
            }
        }
    }

    private fun handleFullscreenOk() {
        when (fsFocusState) {
            1, 2, 3 -> sendBridgeCommand("activate")
            else -> sendBridgeCommand("toggle")
        }
    }

    /** Sends a generic command to the bridge (focused frame or all frames). */
    private fun sendBridgeCommand(
        cmd: String,
        dir: Int = 0,
        delta: Int = 0,
        key: String = "",
        repeat: Boolean = false
    ) {
        val js = "(function(){try{window.postMessage({__couchNavCmd:'" + cmd +
            "',dir:" + dir + ",delta:" + delta + ",key:'" + key + "'},'*');}catch(e){}})()"
        enqueueNavJs(js, repeat)
    }

    // ---------------------------------------------------------------------------------------
    // Direct control (D-pad focus navigation)
    // ---------------------------------------------------------------------------------------

    private fun toggleNavMode() {
        navMode = if (navMode == NavMode.DIRECT) NavMode.POINTER else NavMode.DIRECT
        fsFocusState = 0
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_NAV_MODE, navMode.name)
            .apply()
        updateNavButton()
        hideToolbar()
        // Release old frame focus in page fullscreen so the mode switch
        // does not start with leftover focus from pointer mode.
        if (pageFullscreen) sendBridgeCommand("resetFocus")
        syncOverlayVisibility()
        syncNavModeToPage(autoFocus = navMode == NavMode.DIRECT && !toolbarVisible)
        toast(
            getString(
                if (navMode == NavMode.DIRECT) R.string.nav_mode_direct else R.string.nav_mode_pointer
            )
        )
    }

    private fun updateNavButton() {
        val direct = navMode == NavMode.DIRECT
        btnNav.setImageResource(
            if (direct) R.drawable.ic_nav_direct else R.drawable.ic_nav_pointer
        )
        btnNav.contentDescription = getString(
            if (direct) R.string.cd_nav_direct else R.string.cd_nav_pointer
        )
    }

    /** Switches JS navigation to the desired mode and marks the first element if needed. */
    private fun syncNavModeToPage(autoFocus: Boolean) {
        val mode = if (navMode == NavMode.DIRECT) "direct" else "pointer"
        val auto = if (autoFocus) "true" else "false"
        webView.evaluateJavascript(
            "(function(){try{if(!window.__tvNav){" + NavScript.JS + "}" +
                "if(window.__tvNav){window.__tvNav.setMode('" + mode + "'," + auto + ");}" +
                "}catch(e){}})();",
            null
        )
        navReady = true
    }

    /** Executes a function of window.__tvNav; re-injects the script if needed. */
    private fun runNav(call: String, repeat: Boolean = false) {
        val js = if (navReady) {
            "(function(){try{if(window.__tvNav){window.__tvNav." + call + ";}}catch(e){}})();"
        } else {
            "(function(){try{if(!window.__tvNav){" + NavScript.JS + "}" +
                "if(window.__tvNav){window.__tvNav.setMode('direct',false);window.__tvNav." + call + ";}" +
                "}catch(e){}})();"
        }
        navReady = true
        enqueueNavJs(js, repeat)
    }

    /**
     * Keeps at most one navigation command in flight in the WebView. Key-repeat
     * commands overwrite each other and are dropped on key-up, so releasing a
     * held D-pad button never replays a backlog of queued moves.
     */
    private fun enqueueNavJs(js: String, repeat: Boolean) {
        if (repeat) {
            navRepeatSeen = true
            navPendingRepeat = js
            if (navInFlight) return
            navPendingRepeat = null
            sendNavJs(js)
            return
        }
        if (navPendingTaps.size >= 3) navPendingTaps.removeFirst()
        navPendingTaps.addLast(js)
        if (!navInFlight) {
            sendNavJs(navPendingTaps.removeFirst())
        }
    }

    private fun sendNavJs(js: String) {
        navInFlight = true
        val generation = navGeneration
        webView.evaluateJavascript(js) {
            if (generation != navGeneration) return@evaluateJavascript
            navInFlight = false
            if (isFinishing || isDestroyed) {
                navPendingTaps.clear()
                navPendingRepeat = null
                return@evaluateJavascript
            }
            if (navPendingTaps.isNotEmpty()) {
                sendNavJs(navPendingTaps.removeFirst())
            } else {
                val repeat = navPendingRepeat
                navPendingRepeat = null
                if (repeat != null) sendNavJs(repeat)
            }
        }
    }

    private fun clearPendingNavRepeat() {
        navPendingRepeat = null
        // Releasing a held D-pad key also drops any press that was still
        // waiting behind an in-flight command, so movement stops immediately.
        if (navRepeatSeen) {
            navPendingTaps.clear()
            navRepeatSeen = false
        }
    }

    private fun resetNavQueue() {
        navGeneration++
        navInFlight = false
        navPendingTaps.clear()
        navPendingRepeat = null
        navRepeatSeen = false
    }

    private fun navActivate() {
        val js = if (navReady) {
            "(function(){try{return window.__tvNav ? window.__tvNav.activate() : '';}catch(e){return '';}})()"
        } else {
            "(function(){try{if(!window.__tvNav){" + NavScript.JS + "}" +
                "window.__tvNav.setMode('direct',false);return window.__tvNav.activate();" +
                "}catch(e){return '';}})()"
        }
        webView.evaluateJavascript(js) { raw ->
            navReady = true
            handleNavActivation(raw)
        }
    }

    private fun handleNavActivation(raw: String?) {
        if (raw.isNullOrEmpty() || raw == "null" || toolbarVisible || fullscreenView != null) return
        val value = try {
            JSONTokener(raw).nextValue() as? String
        } catch (_: Exception) {
            null
        } ?: return
        var action = value
        if (action.startsWith("fs:")) {
            setPageFullscreen(true)
            action = action.substring(3)
        }

        when {
            action == "menu" -> showToolbar()
            action.startsWith("tap:") -> {
                val parts = action.split(':')
                if (parts.size == 3) {
                    val fx = parts[1].toFloatOrNull() ?: return
                    val fy = parts[2].toFloatOrNull() ?: return
                    if (webView.width <= 0 || webView.height <= 0) return
                    tapWebView(fx * webView.width, fy * webView.height)
                }
            }
        }
    }

    /** Toggles page fullscreen for a focused iframe/video (green color button). */
    private fun togglePageFullscreen() {
        if (fullscreenView != null || localPage != LocalPage.NONE) return
        webView.evaluateJavascript(
            "(function(){try{if(!window.__tvNav){" + NavScript.JS + "}" +
                "return window.__tvNav ? window.__tvNav.toggleFullscreen() : 'none';" +
                "}catch(e){return 'none';}})()"
        ) { raw ->
            val value = try {
                JSONTokener(raw ?: "").nextValue() as? String
            } catch (_: Exception) {
                null
            }
            if (value == "on") setPageFullscreen(true)
            else setPageFullscreen(false)
        }
    }

    /**
     * Sets page fullscreen state (large iframe/video filling the screen) and keeps focus
     * and control in sync. In page fullscreen in direct mode, the bridge handles focus/menu
     * navigation in the frame and seeking; in pointer mode, the virtual pointer remains
     * active for the controls.
     */
    private fun setPageFullscreen(on: Boolean) {
        val changed = pageFullscreen != on
        pageFullscreen = on
        if (!on || changed) fsFocusState = 0
        if (on && changed) {
            cursorAutoHidden = false
            if (root.width > 0 && root.height > 0) {
                cursorX = root.width / 2f
                cursorY = root.height / 2f
                positionCursor()
            }
        }
        if (!on) cursorAutoHidden = false
        if (changed) sendBridgeCommand("resetFocus")
        syncOverlayVisibility()
    }

    private fun tapWebView(x: Float, y: Float) {
        if (clickPending) return
        dispatchTap(webView, x, y)
    }

    private fun positionCursor() {
        // While the pointer was invisible, the view has not been measured yet (width 0);
        // half size is fixed at 30dp so the pointer center is exactly cursorX/Y.
        val halfW = if (cursorView.width > 0) cursorView.width / 2f else dp(30f)
        val halfH = if (cursorView.height > 0) cursorView.height / 2f else dp(30f)
        cursorView.x = cursorX - halfW
        cursorView.y = cursorY - halfH
    }

    private fun moveCursor(dx: Float, dy: Float) {
        revealCursorOnInput()
        val width = root.width.toFloat()
        val height = root.height.toFloat()
        if (width <= 0f || height <= 0f) return

        val margin = dp(6f)
        val nx = (cursorX + dx).coerceIn(margin, (width - margin).coerceAtLeast(margin))
        val ny = (cursorY + dy).coerceIn(margin, (height - margin).coerceAtLeast(margin))

        // Edge scrolling only outside fullscreen: in fullscreen the player controls
        // lie exactly at the bottom edge and must remain reachable. The pointer
        // itself keeps moving all the way to the screen edges while scrolling.
        if (!pageFullscreen && fullscreenView == null) {
            val edge = dp(64f)
            if (dy < 0f && ny <= edge) {
                scrollPage(-1)
            } else if (dy > 0f && ny >= height - edge) {
                scrollPage(1)
            }
        }

        cursorX = nx
        cursorY = ny
        positionCursor()
    }

    private fun scrollPage(direction: Int) {
        if (fullscreenView != null) return
        val now = SystemClock.uptimeMillis()
        if (now - lastScrollAt < 140L) return
        lastScrollAt = now
        val delta = direction * 120
        val width = root.width.toFloat()
        val height = root.height.toFloat()
        val fx = if (width > 0f) (cursorX / width).coerceIn(0f, 1f) else 0.5f
        val fy = if (height > 0f) (cursorY / height).coerceIn(0f, 1f) else 0.5f
        webView.evaluateJavascript(
            "(function(){try{if(window.__tvNav&&window.__tvNav.scrollAtPoint){" +
                "return window.__tvNav.scrollAtPoint($fx,$fy,$direction);}" +
                "var y=window.scrollY||0;window.scrollBy(0,$delta);" +
                "if((window.scrollY||0)===y&&document.body){document.body.scrollTop+=$delta;}" +
                "}catch(e){}})();",
            null
        )
    }

    /**
     * Handles OK/Enter for activation. On the home page a long press removes the
     * bookmark under the focus ring (direct mode) or pointer (pointer mode).
     */
    private fun handlePrimaryOkKey(event: KeyEvent, pointer: Boolean, activate: () -> Unit) {
        if (localPage != LocalPage.HOME) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) activate()
            return
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount != 0) return
            resetOkPress()
            okPressActive = true
            okPressKeyDown = true
            okPressPointer = pointer
            mainHandler.removeCallbacks(okLongPressRunnable)
            mainHandler.postDelayed(okLongPressRunnable, BOOKMARK_LONG_PRESS_MS)
        } else if (event.action == KeyEvent.ACTION_UP) {
            if (!okPressActive) return
            okPressKeyDown = false
            mainHandler.removeCallbacks(okLongPressRunnable)
            if (!okPressTimerFired) {
                val ptr = okPressPointer
                resetOkPress()
                if (ptr) clickAtCursor() else activate()
            } else if (!okPressAwaitingLookup) {
                resetOkPress()
            }
        }
    }

    private fun resetOkPress() {
        okPressSeq++
        okPressActive = false
        okPressKeyDown = false
        okPressPointer = false
        okPressTimerFired = false
        okPressAwaitingLookup = false
        mainHandler.removeCallbacks(okLongPressRunnable)
    }

    private fun queryBookmarkTarget(pointer: Boolean, callback: (String?) -> Unit) {
        val js: String
        if (pointer) {
            val width = root.width.toFloat()
            val height = root.height.toFloat()
            if (width <= 0f || height <= 0f) {
                callback(null)
                return
            }
            val fx = (cursorX / width).coerceIn(0f, 1f)
            val fy = (cursorY / height).coerceIn(0f, 1f)
            js = "(function(){try{var e=document.elementFromPoint(innerWidth*$fx,innerHeight*$fy);" +
                "while(e&&e!==document.body){if(e.getAttribute&&e.getAttribute('data-bookmark-url'))" +
                "return e.getAttribute('data-bookmark-url');e=e.parentElement;}return '';}" +
                "catch(e){return '';}})()"
        } else {
            js = "(function(){try{var e=document.querySelector('.__tv_focus_ring[data-bookmark-url]');" +
                "return e?e.getAttribute('data-bookmark-url'):'';}catch(e){return '';}})()"
        }
        webView.evaluateJavascript(js) { raw ->
            if (isFinishing || isDestroyed) {
                callback(null)
                return@evaluateJavascript
            }
            val value = try {
                if (raw.isNullOrEmpty() || raw == "null") null
                else JSONTokener(raw).nextValue() as? String
            } catch (_: Exception) {
                null
            }
            callback(value)
        }
    }

    private fun clickAtCursor() {
        if (clickPending) return
        revealCursorOnInput()

        val rootLocation = IntArray(2)
        root.getLocationOnScreen(rootLocation)
        val screenX = cursorX + rootLocation[0]
        val screenY = cursorY + rootLocation[1]

        cursorView.pulse()

        val target: View = fullscreenView ?: webView
        val location = IntArray(2)
        target.getLocationOnScreen(location)
        val touchX = screenX - location[0]
        val touchY = screenY - location[1]
        dispatchTap(target, touchX, touchY)
    }

    /** Sends a real touch-down/up pair to the target view (triggers clicks, inputs, IME, etc.). */
    private fun dispatchTap(target: View, touchX: Float, touchY: Float) {
        if (clickPending) return
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime, downTime, MotionEvent.ACTION_DOWN,
            touchX, touchY, 1f, 1f, 0, 1f, 1f, 0, 0
        )
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        val handled = try {
            target.dispatchTouchEvent(down)
        } catch (_: Exception) {
            false
        } finally {
            down.recycle()
        }
        if (!handled) return

        clickPending = true
        mainHandler.postDelayed({
            clickPending = false
            val up = MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_UP,
                touchX,
                touchY,
                1f, 1f, 0, 1f, 1f, 0, 0
            )
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                target.dispatchTouchEvent(up)
            } catch (_: Exception) {
            } finally {
                up.recycle()
            }
        }, 70L)
    }

    // ---------------------------------------------------------------------------------------
    // Downloads (generic browser)
    // ---------------------------------------------------------------------------------------

    private fun sanitizeDownloadName(raw: String): String {
        val cleaned = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._() \\-]"), "_")
            .trim()
            .trim('.', ' ')
        if (cleaned.isEmpty()) return "download.bin"
        return cleaned.take(120)
    }

    private fun startDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?
    ) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        try {
            val fileName = sanitizeDownloadName(
                URLUtil.guessFileName(url, contentDisposition, mimetype)
            )
            val request = DownloadManager.Request(Uri.parse(url))
            request.setMimeType(mimetype)
            if (!userAgent.isNullOrBlank()) {
                request.addRequestHeader("User-Agent", userAgent)
            }
            CookieManager.getInstance().getCookie(url)?.let {
                request.addRequestHeader("Cookie", it)
            }
            request.setTitle(fileName)
            request.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )

            val canWritePublic = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || canWritePublic) {
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            } else {
                request.setDestinationInExternalFilesDir(
                    this,
                    Environment.DIRECTORY_DOWNLOADS,
                    fileName
                )
            }

            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            toast(getString(R.string.download_started))
        } catch (_: Exception) {
            toast(getString(R.string.download_failed))
        }
    }

    // ---------------------------------------------------------------------------------------
    // Activity lifecycle
    // ---------------------------------------------------------------------------------------

    private fun handleBack() {
        when {
            reorderActive -> cancelBookmarkReorder()
            fullscreenView != null -> exitFullscreen()
            toolbarVisible && urlEditing -> stopUrlEditing()
            toolbarVisible -> hideToolbar()
            pageFullscreen -> {
                // In direct mode, Back closes an open player menu first; only the
                // next press exits page fullscreen.
                if (navMode == NavMode.DIRECT && fsFocusState == 2) {
                    sendBridgeCommand("key", key = "Escape")
                    return
                }
                setPageFullscreen(false)
                webView.evaluateJavascript(
                    "(function(){try{if(window.__tvNav&&window.__tvNav.exitFullscreen)window.__tvNav.exitFullscreen();}catch(e){}})();",
                    null
                )
            }
            webView.canGoBack() -> webView.goBack()
            // Back from a page (including restored sessions with no history)
            // returns to the start page instead of leaving the app.
            localPage != LocalPage.HOME -> loadHome()
            else -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBack()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
        resetNavQueue()
        applyImmersiveMode()
        syncOverlayVisibility()
        maybeResumePendingInstall()
        maybeAutoCheckForUpdate()
    }

    override fun onPause() {
        if (localPage == LocalPage.NONE &&
            (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))
        ) {
            val url = currentUrl
            val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
            if (!samePageUrl(prefs.getString(KEY_LAST_PAGE_URL, null) ?: "", url)) {
                saveLastPage(url, 0)
            }
            webView.evaluateJavascript(
                "(function(){try{return Math.round(window.scrollY||window.pageYOffset||0);}catch(e){return 0;}})()"
            ) { raw ->
                val y = raw?.trim()?.toIntOrNull()
                if (y != null) saveScrollPosition(url, y)
            }
        }
        // Pause media in the main document when the app goes to the background.
        webView.evaluateJavascript(
            "(function(){try{var m=document.querySelectorAll('video,audio');" +
                "for(var i=0;i<m.length;i++){try{if(!m[i].paused)m[i].pause();}catch(e){}}}catch(e){}})();",
            null
        )
        webView.onPause()
        webView.pauseTimers()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        shieldDialog?.dismiss()
        shieldDialog = null
        avDialog?.dismiss()
        avDialog = null
        updateDialog?.dismiss()
        updateDialog = null
        bookmarkDialog?.dismiss()
        bookmarkDialog = null
        try {
            root.removeView(webView)
            webView.stopLoading()
            webView.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    private fun hideKeyboard(view: View) {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val LOCAL_HOST = "couchbrowser.local"
        private const val HOME_URL = "https://couchbrowser.local/home"
        private const val BLOCKED_URL = "https://couchbrowser.local/blocked"
        private const val ERROR_URL = "https://couchbrowser.local/error"
        private const val SEARCH_PREFIX = "https://html.duckduckgo.com/html/?q="
        private const val KEY_NAV_MODE = "nav_mode"
        private const val KEY_LAST_PAGE_URL = "last_page_url"
        private const val KEY_LAST_PAGE_SCROLL = "last_page_scroll"

        private const val CURSOR_IDLE_HIDE_MS = 2500L
        private const val BOOKMARK_LONG_PRESS_MS = 450L
        private const val UNDO_TIMEOUT_MS = 7000L
        private const val SCROLL_MARKER = "__tvScroll:"
        private const val KEY_UPDATE_AVAILABLE_VERSION = "update_available_version"
        private const val KEY_UPDATE_LAST_FAIL = "update_last_fail"

        private const val FS_STATE_MARKER = "__tvNavFs:"
        private const val ACTION_INSTALL_STATUS = "de.couchbrowser.tv.action.INSTALL_STATUS"
        private val IMAGE_PATH_REGEX =
            Regex("\\.(png|gif|jpe?g|webp|svg|ico|bmp|avif)$")
        private val TRANSPARENT_GIF: ByteArray =
            Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", Base64.DEFAULT)
        private val IPV4_WITH_OPTIONAL_PORT =
            Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?$")
        private val ACCENT_COLOR = Color.rgb(255, 179, 0)

        /**
         * Injected before every page script (if supported by the WebView version):
         *  - disable window.open (in addition to setSupportMultipleWindows(false))
         *  - redirect target="_blank" on links and forms to the same window
         *  - hide typical ad containers
         */
        private const val DOCUMENT_START_JS = """
(function () {
  try { window.open = function () { return null; }; } catch (e) {}
  try {
    document.addEventListener('click', function (e) {
      try {
        var t = e.target;
        if (!t || !t.closest) return;
        var a = t.closest('a[target]');
        if (a) a.setAttribute('target', '_self');
        var f = t.closest('form[target]');
        if (f) f.setAttribute('target', '_self');
      } catch (err) {}
    }, true);
  } catch (e) {}
  try {
    if (window.top === window) {
      var scrollTimer = 0;
      window.addEventListener('scroll', function () {
        if (scrollTimer) clearTimeout(scrollTimer);
        scrollTimer = setTimeout(function () {
          scrollTimer = 0;
          try {
            var y = Math.round(window.scrollY || window.pageYOffset || 0);
            console.log('__tvScroll:' + y);
          } catch (err) {}
        }, 150);
      }, { passive: true });
    }
  } catch (e) {}
  function addCss() {
    try {
      if (!document.head) return false;
      var s = document.createElement('style');
      s.textContent = 'ins.adsbygoogle,iframe[src*="googlesyndication.com"],iframe[src*="doubleclick.net"]{display:none!important}';
      document.head.appendChild(s);
      return true;
    } catch (e) { return true; }
  }
  if (!addCss()) {
    document.addEventListener('DOMContentLoaded', addCss, { once: true });
  }
})();
"""
    }
}
