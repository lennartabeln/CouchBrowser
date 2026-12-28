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
import android.text.Editable
import android.text.TextWatcher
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
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fullscreen web browser for Android TV / Google TV.
 *
 * Controls:
 *  - D-pad navigates between elements in direct mode (default) via focus, or moves a
 *    virtual pointer in pointer mode; OK activates or taps.
 *  - In page fullscreen of an embedded player, the injected bridge handles focus
 *    navigation, menu keys, and seeking in direct mode (without a permanent cursor).
 *  - Holding Back or the red color button opens the browser menu.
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
    private lateinit var btnHistory: ImageButton
    private lateinit var btnShield: ImageButton
    private lateinit var btnNativePlayer: ImageButton
    private lateinit var btnUpdate: ImageButton
    private lateinit var btnNav: ImageButton
    private lateinit var cursorView: CursorView
    private lateinit var playerView: PlayerView
    private lateinit var playerControls: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var playerLiveBadge: TextView
    private lateinit var playerTime: TextView
    private lateinit var playerDuration: TextView
    private lateinit var playerSeekRow: LinearLayout
    private lateinit var playerSeek: SeekBar
    private lateinit var playerBuffering: ProgressBar
    private lateinit var playerErrorPanel: LinearLayout
    private lateinit var btnPlayerRetry: Button
    private lateinit var btnPlayerErrorClose: Button
    private lateinit var btnPlayerPlay: Button
    private lateinit var btnPlayerSpeed: Button
    private lateinit var btnPlayerAudio: Button
    private lateinit var btnPlayerSubtitles: Button

    private var player: ExoPlayer? = null
    private var nativePlayerOpening = false
    private var nativeAutoOpenGeneration = 0
    private var lastNativeSeekAt = 0L
    private var lastNativeSeekDir = 0
    private var nativeSeekStreak = 0
    private var playerTrackDialog: AlertDialog? = null
    private var currentTracks: Tracks? = null
    private val capturedMedia = java.util.concurrent.CopyOnWriteArrayList<CapturedMedia>()
    private val lastMediaRequestAt = java.util.concurrent.atomic.AtomicLong(0L)
    private var nativeOpenGeneration = 0
    private var nativePageWasPlaying = false
    private var nativePageStartMs = 0L
    private var nativeTimeQueryPending = false
    private var nativeLiveSpeedApplied = false
    private var nativeIsLive = false
    private var nativePlayerErrorShowing = false
    private var lastFocusedPlayerButton: Button? = null
    // Set when a pending time query (which pauses the page) was canceled by onPause;
    // BridgeScript no-ops undoTimePause if no playing video was actually paused.
    private var undoTimePauseOnResume = false
    private var activityResumed = false

    private lateinit var blocker: AdBlocker
    private lateinit var bookmarks: BookmarkStore
    private lateinit var historyStore: HistoryStore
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
    private val blockedLock = Any()
    private val filterUpdateRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val filterUpdateRetryAttempts = AtomicInteger(0)
    private val filterUpdateRetryRunnable = Runnable { maybeAutoUpdateFilters() }

    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var updateDialog: AlertDialog? = null
    private var bookmarkDialog: AlertDialog? = null
    private var historyDialog: AlertDialog? = null
    private var mediaPickerDialog: AlertDialog? = null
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
    @Volatile
    private var pageUrlForRequests = ""
    private var adblockRuntimeJs = ""
    @Volatile
    private var adblockBridgeName = ""
    @Volatile
    private var adblockBridgeToken = ""
    private val siteScripts: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val siteScriptHandlers = ConcurrentHashMap<String, ScriptHandler>()
    private var popupBlockScriptHandler: ScriptHandler? = null
    private var shieldScriptHandler: ScriptHandler? = null
    private var adHideScriptHandler: ScriptHandler? = null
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
    private var backLongPressFired = false
    private var backLongPressTracking = false
    private fun canLongPressOpenToolbar(): Boolean =
        !toolbarVisible && fullscreenView == null && !urlEditing &&
            !isAnyDialogShowing() && !reorderActive && player == null

    private val backLongPressRunnable = Runnable {
        if (canLongPressOpenToolbar()) {
            backLongPressFired = true
            showToolbar()
        }
    }

    private enum class LocalPage { NONE, HOME, BLOCKED, ERROR }

    private enum class NavMode { DIRECT, POINTER }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        blocker = AdBlocker(this)
        blockedRequests.set(
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getInt(KEY_BLOCKED_REQUESTS, 0).coerceAtLeast(0)
        )
        bookmarks = BookmarkStore(this)
        historyStore = HistoryStore(this)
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
        btnHistory = findViewById(R.id.btnHistory)
        btnShield = findViewById(R.id.btnShield)
        btnNativePlayer = findViewById(R.id.btnNative)
        btnUpdate = findViewById(R.id.btnUpdate)
        updateBadge = findViewById(R.id.updateBadge)
        btnNav = findViewById(R.id.btnNav)
        cursorView = findViewById(R.id.cursor)
        playerView = findViewById(R.id.playerView)
        playerControls = findViewById(R.id.playerControls)
        playerTitle = findViewById(R.id.playerTitle)
        playerLiveBadge = findViewById(R.id.playerLiveBadge)
        playerTime = findViewById(R.id.playerTime)
        playerDuration = findViewById(R.id.playerDuration)
        playerSeekRow = findViewById(R.id.playerSeekRow)
        playerSeek = findViewById(R.id.playerSeek)
        playerBuffering = findViewById(R.id.playerBuffering)
        playerErrorPanel = findViewById(R.id.playerErrorPanel)
        btnPlayerRetry = findViewById(R.id.btnPlayerRetry)
        btnPlayerErrorClose = findViewById(R.id.btnPlayerErrorClose)
        btnPlayerPlay = findViewById(R.id.btnPlayerPlay)
        btnPlayerSpeed = findViewById(R.id.btnPlayerSpeed)
        btnPlayerAudio = findViewById(R.id.btnPlayerAudio)
        btnPlayerSubtitles = findViewById(R.id.btnPlayerSubtitles)
        wireNativePlayerControls()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()

        configureWebView()
        wireToolbar()
        blocker.start {
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                applyHomeStats()
                if (toolbarVisible) updateToolbar(forceUrl = false)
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
        if (isFinishing || isDestroyed) return
        if (!blocker.needsUpdate()) return
        if (!filterUpdateRunning.compareAndSet(false, true)) return
        Thread {
            var succeeded = false
            try {
                blocker.awaitInitialLoadComplete()
                if (Thread.currentThread().isInterrupted || !blocker.enabled) return@Thread
                val result = blocker.updateFromNetwork()
                succeeded = result.ok
                if (succeeded) {
                    filterUpdateRetryAttempts.set(0)
                    mainHandler.removeCallbacks(filterUpdateRetryRunnable)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        clearSiteScripts()
                        applyHomeStats()
                        if (toolbarVisible) updateToolbar(forceUrl = false)
                    }
                }
            } catch (_: Exception) {
            } finally {
                filterUpdateRunning.set(false)
                if (!succeeded && !Thread.currentThread().isInterrupted) {
                    scheduleFilterUpdateRetry()
                }
            }
        }.apply {
            name = "adblock-auto-update"
            isDaemon = true
        }.start()
    }

    /** Retries a failed automatic filter update with increasing delays while the app runs. */
    private fun scheduleFilterUpdateRetry() {
        val attempt = filterUpdateRetryAttempts.incrementAndGet()
        if (attempt > FILTER_UPDATE_RETRY_MAX) return
        if (isFinishing || isDestroyed) return
        mainHandler.removeCallbacks(filterUpdateRetryRunnable)
        mainHandler.postDelayed(
            filterUpdateRetryRunnable,
            FILTER_UPDATE_RETRY_BASE_MS * attempt
        )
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
        settings.javaScriptCanOpenWindowsAutomatically = !blocker.enabled
        settings.setSupportMultipleWindows(!blocker.enabled)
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

        adblockRuntimeJs = try {
            assets.open("adblock_runtime.js").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            ""
        }
        val nonce = UUID.randomUUID().toString().replace("-", "")
        adblockBridgeName = "__couchAdblockBridge_$nonce"
        adblockBridgeToken = UUID.randomUUID().toString().replace("-", "")
        try {
            webView.addJavascriptInterface(
                AdblockBridge(blocker, adblockBridgeToken),
                adblockBridgeName
            )
        } catch (_: Throwable) {
            adblockBridgeToken = ""
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(webView, DOCUMENT_START_JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(webView, NavScript.JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(webView, BridgeScript.JS, setOf("*"))
            } catch (_: Throwable) {
                // Without document-start script, native blocks and initialization
                // in onPageFinished still apply.
            }
        }
        syncBlockerDocumentScripts()
    }

    /** Registers or removes the adblock/popup/stealth scripts when toggled. */
    private fun syncBlockerDocumentScripts() {
        val enabled = blocker.enabled
        webView.settings.javaScriptCanOpenWindowsAutomatically = !enabled
        webView.settings.setSupportMultipleWindows(!enabled)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        if (enabled) {
            // Registered before ShieldScript so ShieldScript's disguised window.open
            // remains the page-facing function.
            if (popupBlockScriptHandler == null) {
                popupBlockScriptHandler = try {
                    WebViewCompat.addDocumentStartJavaScript(webView, POPUP_BLOCK_JS, setOf("*"))
                } catch (_: Throwable) {
                    null
                }
            }
            if (shieldScriptHandler == null) {
                shieldScriptHandler = try {
                    WebViewCompat.addDocumentStartJavaScript(webView, ShieldScript.JS, setOf("*"))
                } catch (_: Throwable) {
                    null
                }
            }
            if (adHideScriptHandler == null) {
                adHideScriptHandler = try {
                    WebViewCompat.addDocumentStartJavaScript(webView, AD_HIDE_JS, setOf("*"))
                } catch (_: Throwable) {
                    null
                }
            }
        } else {
            try {
                popupBlockScriptHandler?.remove()
            } catch (_: Throwable) {
            }
            popupBlockScriptHandler = null
            try {
                shieldScriptHandler?.remove()
            } catch (_: Throwable) {
            }
            shieldScriptHandler = null
            try {
                adHideScriptHandler?.remove()
            } catch (_: Throwable) {
            }
            adHideScriptHandler = null
        }
    }

    /** Toggles the complete ad/popup blocker directly from the toolbar shield button. */
    private fun toggleAdblocker() {
        val enabled = !blocker.enabled
        blocker.setEnabled(enabled)
        syncBlockerDocumentScripts()
        clearSiteScripts()
        if (enabled) maybeAutoUpdateFilters()
        updateShieldButton()
        applyHomeStats()
        if (toolbarVisible) updateToolbar(forceUrl = false)
        toast(getString(if (enabled) R.string.adblock_on_toast else R.string.adblock_off_toast))
        if (localPage == LocalPage.NONE &&
            (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))
        ) {
            webView.reload()
        }
    }

    private fun updateShieldButton() {
        val enabled = blocker.enabled
        btnShield.alpha = 1f
        btnShield.setImageResource(if (enabled) R.drawable.ic_shield else R.drawable.ic_shield_off)
        btnShield.contentDescription =
            getString(if (enabled) R.string.cd_shield_on else R.string.cd_shield_off)
    }

    /** Removes per-host cosmetic/scriptlet scripts so they use current filters or stop. */
    private fun clearSiteScripts() {
        siteScripts.clear()
        val handlers = siteScriptHandlers.values.toList()
        siteScriptHandlers.clear()
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        for (handler in handlers) {
            try {
                handler.remove()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Registers the adblock-rust cosmetic/scriptlet runtime for one host before
     * its document starts. Called from WebView's request thread, so the actual
     * WebView registration is marshalled to the UI thread.
     */
    private fun maybeAddSiteScript(pageUrl: String) {
        if (!blocker.enabled || !blocker.engineReady) return
        if (adblockRuntimeJs.isBlank() || adblockBridgeName.isBlank()) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val host = try {
            Uri.parse(pageUrl).host?.lowercase()
        } catch (_: Exception) {
            null
        }
        if (host.isNullOrBlank() || host.equals(LOCAL_HOST, ignoreCase = true)) return
        if (host in siteScripts) return
        val cosmetic = try {
            blocker.cosmeticForUrl(pageUrl)
        } catch (_: Throwable) {
            ""
        }
        if (cosmetic.isBlank()) return
        val script = try {
            AdblockScript.build(
                adblockRuntimeJs,
                cosmetic,
                adblockBridgeName,
                adblockBridgeToken
            )
        } catch (_: Throwable) {
            ""
        }
        if (script.isBlank()) return
        if (!siteScripts.add(host)) return

        val latch = CountDownLatch(1)
        val outcome = AtomicInteger(0)
        runOnUiThread {
            try {
                if (!isFinishing && !isDestroyed && blocker.enabled) {
                    val handler = WebViewCompat.addDocumentStartJavaScript(
                        webView,
                        script,
                        setOf("https://$host", "http://$host")
                    )
                    siteScriptHandlers[host] = handler
                    outcome.set(1)
                }
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        var completed = false
        try {
            completed = latch.await(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (completed && outcome.get() == 0) siteScripts.remove(host)
    }

    private inner class BrowserClient : WebViewClient() {

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url ?: return null
            val scheme = url.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = url.host ?: return null
            val urlString = url.toString()
            val isMainFrame = request.isForMainFrame
            val headers = request.requestHeaders.orEmpty()
            val requestType = if (isMainFrame) {
                "document"
            } else {
                RequestTypes.classify(false, urlString, headers)
            }
            val isDocument = isMainFrame || requestType == "sub_frame"
            if (isDocument) blocker.awaitInitialLoad()

            val method = request.method?.takeIf { it.isNotBlank() } ?: "GET"
            val sourceUrl = if (isMainFrame) {
                urlString
            } else {
                sourceUrlFor(headers, urlString)
            }
            val decision = blocker.checkRequest(urlString, sourceUrl, requestType, method)
            if (decision.isNotEmpty()) {
                recordBlockedRequest()
                if (decision.startsWith("R")) {
                    val payload = DataUrl.decode(decision.substring(1))
                    if (payload != null) return dataResponse(payload)
                }
                return if (isMainFrame) {
                    htmlResponse(LocalPages.renderBlocked(host))
                } else {
                    blockedSubresourceResponse(url)
                }
            }
            if (isDocument) maybeAddSiteScript(urlString)
            if (isDirectMediaRequest(url, request)) {
                val now = SystemClock.elapsedRealtime()
                lastMediaRequestAt.set(now)
                val mediaUrl = urlString
                if (!isMediaSegmentUrl(url) && mediaCandidateScore(mediaUrl) < 50) {
                    rememberMediaUrl(mediaUrl, now, sourceUrl)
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
            pageUrlForRequests = startedUrl
            localPage = classify(startedUrl)
            if (localPage == LocalPage.NONE) {
                cancelPendingNativeOpen()
                synchronized(capturedMedia) { capturedMedia.clear() }
                lastMediaRequestAt.set(0L)
            }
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
            if (localPage == LocalPage.NONE &&
                (finishedUrl.startsWith("http://") || finishedUrl.startsWith("https://"))
            ) {
                historyStore.record(view.title, finishedUrl)
            }
            if (localPage == LocalPage.HOME) {
                // The home page is always the anchor of the history.
                webView.clearHistory()
                val available = getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .getString(KEY_UPDATE_AVAILABLE_VERSION, null)
                if (!available.isNullOrBlank()) applyUpdateBanner(available)
                applyHomeStats()
            }
            syncNavModeToPage(
                autoFocus = navMode == NavMode.DIRECT && !toolbarVisible
            )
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
                pageUrlForRequests = url
                localPage = classify(url)
                if (localPage == LocalPage.NONE &&
                    (url.startsWith("http://") || url.startsWith("https://"))
                ) {
                    historyStore.record(view.title, url)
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
        ): Boolean {
            if (blocker.enabled) return false
            return openPopupInMainWindow(resultMsg)
        }

        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            if (!blocker.enabled) return false
            // Do not show popup alerts at all, but let the script continue running.
            result?.confirm()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            if (!blocker.enabled) return false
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
            if (!blocker.enabled) return false
            result?.cancel()
            return true
        }

        override fun onJsBeforeUnload(
            view: WebView?,
            url: String?,
            message: String?,
            result: JsResult?
        ): Boolean {
            if (!blocker.enabled) return false
            // Suppress "really leave?" dialogs and allow navigation.
            result?.confirm()
            return true
        }
    }

    /**
     * With the blocker disabled, popups are allowed again. The app has a single
     * WebView, so the popup's target URL is opened in the main window instead.
     */
    private fun openPopupInMainWindow(resultMsg: Message?): Boolean {
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val popup = WebView(this)
        // The popup WebView only extracts the target URL and is never displayed,
        // so it runs without JavaScript and with the same restrictions as the
        // main WebView.
        popup.settings.javaScriptEnabled = false
        popup.settings.javaScriptCanOpenWindowsAutomatically = false
        popup.settings.setSupportMultipleWindows(false)
        popup.settings.allowFileAccess = false
        popup.settings.allowContentAccess = false
        popup.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        popup.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            popup.settings.safeBrowsingEnabled = true
        }
        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                openPopupTarget(view, request.url?.toString())

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                openPopupTarget(view, url)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                openPopupTarget(view, url)
            }
        }
        mainHandler.postDelayed({ dismissPopupWindow(popup) }, POPUP_WINDOW_TIMEOUT_MS)
        transport.webView = popup
        resultMsg.sendToTarget()
        return true
    }

    private fun openPopupTarget(popup: WebView, raw: String?): Boolean {
        val target = raw?.trim().orEmpty()
        if (target.isEmpty() || target.equals("about:blank", ignoreCase = true)) {
            return false
        }
        if (target.startsWith("http://") || target.startsWith("https://")) {
            loadPage(target)
        }
        mainHandler.post { dismissPopupWindow(popup) }
        return true
    }

    private fun dismissPopupWindow(popup: WebView) {
        try {
            popup.stopLoading()
            popup.destroy()
        } catch (_: Throwable) {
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
        val scheme = uri?.scheme?.lowercase()
        return if ((scheme == "http" || scheme == "https") && blocker.blocksNavigation(url)) {
            LocalPage.BLOCKED
        } else {
            LocalPage.NONE
        }
    }

    private fun sourceUrlFor(headers: Map<String, String>, fallback: String): String {
        for ((key, value) in headers) {
            if (key.equals("Referer", ignoreCase = true) &&
                (value.startsWith("http://") || value.startsWith("https://"))
            ) {
                return value
            }
        }
        val page = pageUrlForRequests
        return if (page.startsWith("http://") || page.startsWith("https://")) page else fallback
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

        if (blocker.blocksNavigation(uri.toString())) {
            recordBlockedRequest()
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
        if (blocker.blocksNavigation(url)) {
            recordBlockedRequest()
            toast(getString(R.string.blocked_toast, host))
            showBlockedPage(host)
            return
        }

        cancelPendingNativeOpen()
        reorderSeq++
        reorderActive = false
        reorderUrl = null
        hideToolbar()
        localPage = LocalPage.NONE
        currentUrl = url
        pageUrlForRequests = url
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
        cancelPendingNativeOpen()
        reorderSeq++
        reorderActive = false
        reorderUrl = null
        hideToolbar()
        localPage = LocalPage.HOME
        currentUrl = HOME_URL
        pageUrlForRequests = HOME_URL
        pendingScrollRestoreUrl = null
        pendingScrollRestoreY = 0
        clearLastPage()
        val html = LocalPages.renderHome(
            bookmarks.all(),
            blockerStatusText(),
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

        val dialog = AlertDialog.Builder(this, R.style.AppDialogTheme)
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
        val focusTarget = firstAction
        focusTarget?.post { focusTarget.requestFocus() }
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
        pageUrlForRequests = BLOCKED_URL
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
        pageUrlForRequests = ERROR_URL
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

    /** Response for `$redirect` resources (data: URLs from adblock-rust). */
    private fun dataResponse(payload: DataUrlPayload): WebResourceResponse {
        return WebResourceResponse(
            payload.mimeType,
            payload.charset ?: "utf-8",
            200,
            "OK",
            mapOf(
                "Cache-Control" to "no-store",
                "Access-Control-Allow-Origin" to "*",
                "Timing-Allow-Origin" to "*"
            ),
            ByteArrayInputStream(payload.bytes)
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
        cancelPendingNativeOpen()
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
        btnHistory.setOnClickListener { showHistoryDialog() }
        btnShield.setOnClickListener { toggleAdblocker() }
        btnNativePlayer.setOnClickListener { openNativePlayer() }
        btnUpdate.setOnClickListener { checkForUpdates(manual = true) }
        btnNav.setOnClickListener { toggleNavMode() }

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
        updateShieldButton()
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
        btnBack.isEnabled = canGoBack
        btnBack.alpha = if (canGoBack) 1f else 0.35f
        val canGoForward = webView.canGoForward()
        btnForward.isEnabled = canGoForward
        btnForward.alpha = if (canGoForward) 1f else 0.35f
        val hasHistory = !historyStore.isEmpty()
        btnHistory.isEnabled = hasHistory
        btnHistory.alpha = if (hasHistory) 1f else 0.35f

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
        updateShieldButton()

        if (forceUrl || !urlEditing) {
            urlInput.setText(if (isWebPage) currentUrl else "")
        }

        statusText.text = blockerStatusText()
        refreshToolbarTooltip()
    }

    private fun recordBlockedRequest() {
        synchronized(blockedLock) {
            val total = blockedRequests.incrementAndGet()
            getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putInt(KEY_BLOCKED_REQUESTS, total).apply()
        }
        mainHandler.post {
            if (isFinishing || isDestroyed) return@post
            applyHomeStats()
            if (toolbarVisible) updateToolbar(forceUrl = false)
        }
    }

    private fun applyHomeStats() {
        if (localPage != LocalPage.HOME) return
        webView.evaluateJavascript(
            "(function(){try{if(window.__tvHomeSetStats)window.__tvHomeSetStats(" +
                JSONObject.quote(blockerStatusText()) + ");}catch(e){}})();",
            null
        )
    }

    private fun blockerStatusText(): String {
        val rules = blocker.ruleCount
        return resources.getQuantityString(
            R.plurals.shield_status,
            rules,
            getString(if (blocker.enabled) R.string.shield_on else R.string.shield_off),
            rules,
            blockedRequests.get()
        )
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
        updateDialog?.isShowing == true ||
            bookmarkDialog?.isShowing == true ||
            historyDialog?.isShowing == true ||
            mediaPickerDialog?.isShowing == true

    private fun fullscreenVideoActive(): Boolean =
        fullscreenView != null || pageFullscreen || player != null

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
        val cursorVisible = player == null && !toolbarVisible && !dialogShowing &&
            pointerActive && !cursorAutoHidden && !reorderActive
        cursorView.visibility = if (cursorVisible) View.VISIBLE else View.GONE
        if (cursorVisible) {
            cursorView.bringToFront()
            scheduleCursorAutoHide()
        } else {
            mainHandler.removeCallbacks(cursorAutoHideRunnable)
        }
    }

    // ---------------------------------------------------------------------------------------
    // History, bookmarks and update dialogs
    // ---------------------------------------------------------------------------------------

    private fun showHistoryDialog() {
        val entries = historyStore.all()
        if (entries.isEmpty()) {
            toast(getString(R.string.history_empty))
            return
        }
        val pad = dp(16f).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(4f).toInt(), pad, 0)
        }
        val searchInput = EditText(this).apply {
            hint = getString(R.string.history_search_hint)
            textSize = 18f
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8A9AAE"))
            setBackgroundResource(R.drawable.tool_input_bg)
            setPadding(dp(16f).toInt(), 0, dp(16f).toInt(), 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(listContainer)
        }
        container.addView(searchInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52f).toInt()
        ).apply { bottomMargin = dp(10f).toInt() })
        container.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(280f).toInt()
        ))

        var firstRow: TextView? = null
        fun renderRows(query: String) {
            listContainer.removeAllViews()
            firstRow = null
            val q = query.trim().lowercase()
            val filtered = HistoryPolicy.filter(entries, q)
            if (filtered.isEmpty()) {
                val empty = TextView(this).apply {
                    text = getString(R.string.history_no_results)
                    textSize = 16f
                    setTextColor(Color.parseColor("#9FB0C3"))
                    setPadding(dp(8f).toInt(), dp(12f).toInt(), dp(8f).toInt(), dp(12f).toInt())
                }
                listContainer.addView(empty, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ))
                return
            }
            for (entry in filtered) {
                val row = TextView(this).apply {
                    text = HistoryPolicy.label(entry, currentUrl)
                    textSize = 17f
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    isFocusable = true
                    isClickable = true
                    setTextColor(resources.getColorStateList(R.color.tool_text_color, theme))
                    setBackgroundResource(R.drawable.tool_button_bg)
                    setPadding(dp(16f).toInt(), dp(10f).toInt(), dp(16f).toInt(), dp(10f).toInt())
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setOnClickListener {
                        historyDialog?.dismiss()
                        hideToolbar()
                        loadPage(entry.url)
                    }
                }
                listContainer.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f).toInt() })
                if (firstRow == null) firstRow = row
            }
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                renderRows(s?.toString().orEmpty())
            }
        })
        renderRows("")
        val dialog = AlertDialog.Builder(this, R.style.AppDialogTheme)
            .setTitle(R.string.history_title)
            .setView(container)
            .setNeutralButton(R.string.history_clear) { _, _ ->
                historyStore.clear()
                updateToolbar(forceUrl = false)
                toast(getString(R.string.history_cleared))
            }
            .setNegativeButton(R.string.shield_close, null)
            .create()
        historyDialog = dialog
        dialog.setOnDismissListener { historyDialog = null }
        dialog.setOnShowListener {
            dialog.window?.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            )
            firstRow?.requestFocus()
        }
        dialog.show()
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

        val dialog = AlertDialog.Builder(this, R.style.AppDialogTheme)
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
        text = Regex("(?m)^\\s*[*+-]\\s+").replace(text, "• ")
        text = text.replace(Regex("\\n{3,}"), "\n\n")
        return if (text.length > 8000) text.take(8000).trimEnd() + "…" else text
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
    // Built-in native player (Media3/ExoPlayer)
    // ---------------------------------------------------------------------------------------

    private fun isDirectMediaRequest(url: Uri, request: WebResourceRequest): Boolean {
        val path = (url.path ?: "").lowercase()
        val ext = path.substringAfterLast('.', "")
        if (ext in setOf(
                "m3u8", "m3u", "mpd", "mp4", "m4v", "webm", "mkv", "mov",
                "flv", "avi", "3gp", "ogv", "ts"
            )
        ) return true
        val headers = request.requestHeaders ?: return false
        for ((key, value) in headers) {
            if (key.equals("Accept", ignoreCase = true)) {
                val v = value.lowercase()
                if (v.contains("mpegurl") || v.contains("dash+xml") ||
                    v.startsWith("video/") || v.contains("video/")
                ) return true
            }
        }
        return false
    }

    private fun isMediaSegmentUrl(url: Uri): Boolean {
        val path = (url.path ?: "").lowercase()
        val name = path.substringAfterLast('/')
        val ext = path.substringAfterLast('.', "")
        if (ext == "ts" || ext == "m4s") return true
        if (name.startsWith("init") || path.contains("init-") ||
            path.contains("segment") || path.contains("frag")
        ) return true
        return false
    }

    private fun rememberMediaUrl(url: String, at: Long, sourceUrl: String = "") {
        if (url.isBlank()) return
        synchronized(capturedMedia) {
            capturedMedia.removeAll { it.url == url }
            capturedMedia.add(CapturedMedia(url, at, sourceUrl))
            while (capturedMedia.size > 32) {
                var removeIndex = 0
                for (i in capturedMedia.indices) {
                    if (mediaCandidateScore(capturedMedia[i].url) > 1) {
                        removeIndex = i
                        break
                    }
                }
                capturedMedia.removeAt(removeIndex)
            }
        }
    }

    private fun hasPlayableCapturedMedia(): Boolean {
        return synchronized(capturedMedia) {
            capturedMedia.any { isPlayableMediaUrl(it.url) }
        }
    }

    private fun sendUndoTimePause() {
        webView.evaluateJavascript(
            "(function(){try{window.postMessage({__couchNavCmd:'undoTimePause'},'*');}catch(e){}})();",
            null
        )
    }

    private fun cancelPendingNativeOpen(restorePage: Boolean = false) {
        val restore = restorePage && nativeTimeQueryPending
        nativeOpenGeneration++
        nativeAutoOpenGeneration++
        nativePlayerOpening = false
        nativeTimeQueryPending = false
        undoTimePauseOnResume = false
        val picker = mediaPickerDialog
        mediaPickerDialog = null
        if (picker != null) {
            try {
                picker.dismiss()
            } catch (_: Exception) {
            }
        }
        if (restore) sendUndoTimePause()
    }

    private fun mediaCandidateScore(url: String): Int = MediaSelection.mediaCandidateScore(url)

    private fun isPlayableMediaUrl(url: String): Boolean = MediaSelection.isPlayableMediaUrl(url)

    private fun mediaTitle(url: String): String {
        return try {
            val path = Uri.parse(url).path ?: ""
            val name = path.substringAfterLast('/')
            if (name.isNotBlank() && !name.contains("m3u8") && !name.contains("mpd")) name
            else webView.title ?: getString(R.string.app_name)
        } catch (_: Exception) {
            getString(R.string.app_name)
        }
    }

    private fun queryMediaCandidates(onResult: (MediaQuerySnapshot) -> Unit) {
        val reqId = "m" + System.currentTimeMillis()
        val startJs = "(function(){try{window.__couchMediaReplies=window.__couchMediaReplies||{};" +
            "window.__couchMediaSelected=window.__couchMediaSelected||{};" +
            "var id='" + reqId + "';window.__couchMediaReplies[id]=[];" +
            "window.__couchMediaSelected[id]=null;" +
            "window.postMessage({__couchMediaQuery:id},'*');return id;}catch(e){return '';}})()"
        webView.evaluateJavascript(startJs) { _ ->
            mainHandler.postDelayed({
                if (isFinishing || isDestroyed) {
                    onResult(MediaQuerySnapshot())
                    return@postDelayed
                }
                val readJs = "(function(){try{return JSON.stringify({" +
                    "selected:window.__couchMediaSelected&&window.__couchMediaSelected['" + reqId + "']," +
                    "items:(window.__couchMediaReplies&&window.__couchMediaReplies['" + reqId + "'])||[]" +
                    "});}catch(e){return '{}';}})()"
                webView.evaluateJavascript(readJs) { raw ->
                    onResult(MediaSelection.parseMediaQuery(raw))
                }
            }, 280L)
        }
    }

    private fun mediaOptionDisplay(url: String): String {
        return try {
            val uri = Uri.parse(url)
            val host = uri.host ?: ""
            val name = (uri.path ?: "").substringAfterLast('/')
            val display = when {
                host.isNotBlank() && name.isNotBlank() -> "$host/$name"
                host.isNotBlank() -> host
                name.isNotBlank() -> name
                else -> url
            }
            if (display.length > 90) display.take(87) + "…" else display
        } catch (_: Exception) {
            if (url.length > 90) url.take(87) + "…" else url
        }
    }

    private fun mediaOptionLabel(option: MediaOption, index: Int): String {
        val tags = ArrayList<String>()
        if (index == 0) tags.add(getString(R.string.media_picker_recommended))
        if (option.inSelectedFrame) tags.add(getString(R.string.media_picker_selected_iframe))
        if (option.isLive) tags.add(getString(R.string.media_picker_live))
        if (option.fromDom && (option.hasError ||
                (option.readyState <= 0 && option.durationSec <= 0.0 && !option.isLive))
        ) {
            tags.add(getString(R.string.media_picker_not_loaded))
        }
        if (MediaSelection.isShortClip(option)) {
            tags.add(getString(R.string.media_picker_short_clip))
        }
        val meta = ArrayList<String>()
        if (option.durationSec > 0.0) {
            meta.add(formatPlayerTime((option.durationSec * 1000.0).toLong()))
        }
        if (option.videoWidth > 0 && option.videoHeight > 0) {
            meta.add("${option.videoWidth}×${option.videoHeight}")
        }
        val display = mediaOptionDisplay(option.url)
        val secondLine = if (meta.isEmpty()) display else meta.joinToString(" · ") + " · " + display
        val title = mediaTitle(option.url).trim()
        val lines = ArrayList<String>()
        if (tags.isNotEmpty()) lines.add(tags.joinToString(" · "))
        if (title.isNotBlank() && !display.endsWith(title, ignoreCase = true)) {
            lines.add(title)
        }
        lines.add(secondLine)
        return lines.joinToString("\n")
    }

    private fun showMediaPicker(options: List<MediaOption>) {
        if (isFinishing || isDestroyed) {
            nativePlayerOpening = false
            return
        }
        val pad = dp(16f).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(4f).toInt(), pad, 0)
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(listContainer)
        }
        var picked = false
        var firstRow: TextView? = null
        var dialogRef: AlertDialog? = null
        for ((index, option) in options.withIndex()) {
            val row = TextView(this).apply {
                text = mediaOptionLabel(option, index)
                textSize = 16f
                gravity = android.view.Gravity.CENTER_VERTICAL
                isFocusable = true
                isClickable = true
                setTextColor(resources.getColorStateList(R.color.tool_text_color, theme))
                setBackgroundResource(R.drawable.tool_button_bg)
                setPadding(dp(16f).toInt(), dp(10f).toInt(), dp(16f).toInt(), dp(10f).toInt())
                maxLines = 5
                ellipsize = android.text.TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.05f)
                setOnClickListener {
                    if (picked) return@setOnClickListener
                    picked = true
                    mediaPickerDialog = null
                    dialogRef?.dismiss()
                    if (nativePlayerOpening) {
                        requestStreamStartTime(option.url)
                    }
                }
            }
            listContainer.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6f).toInt() })
            if (firstRow == null) firstRow = row
        }
        container.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(340f).toInt()
        ))
        val dialog = AlertDialog.Builder(this, R.style.AppDialogTheme)
            .setTitle(R.string.media_picker_title)
            .setView(container)
            .setNegativeButton(R.string.shield_close, null)
            .create()
        dialogRef = dialog
        mediaPickerDialog = dialog
        dialog.setOnDismissListener {
            if (mediaPickerDialog === dialog) {
                mediaPickerDialog = null
                if (nativePlayerOpening && !picked && player == null) {
                    cancelPendingNativeOpen()
                }
            }
            syncOverlayVisibility()
        }
        dialog.show()
        syncOverlayVisibility()
        val focusRow = firstRow
        focusRow?.post {
            if (dialog.isShowing) focusRow.requestFocus()
        }
    }

    private fun openNativePlayer() {
        if (player != null || nativePlayerOpening) return
        if (localPage != LocalPage.NONE) {
            toast(getString(R.string.native_player_not_found))
            return
        }
        nativePlayerOpening = true
        val openGeneration = nativeOpenGeneration
        queryMediaCandidates { snapshot ->
            if (openGeneration != nativeOpenGeneration || isFinishing || isDestroyed) {
                if (openGeneration == nativeOpenGeneration) nativePlayerOpening = false
                return@queryMediaCandidates
            }
            val captured = synchronized(capturedMedia) {
                capturedMedia.toList()
            }
            val options = MediaSelection.rankMediaOptions(
                snapshot,
                captured,
                SystemClock.elapsedRealtime()
            )
            if (options.isEmpty()) {
                nativePlayerOpening = false
                toast(getString(R.string.native_player_not_found))
            } else if (options.size == 1) {
                requestStreamStartTime(options[0].url)
            } else {
                showMediaPicker(options)
            }
        }
    }

    private fun requestStreamStartTime(chosenUrl: String) {
        val generation = nativeOpenGeneration
        nativeTimeQueryPending = true
        val reqId = "t" + System.currentTimeMillis()
        val startJs = "(function(){try{window.__couchStreamTimes=window.__couchStreamTimes||{};" +
            "var id='" + reqId + "';window.__couchStreamTimes[id]=[];" +
            "window.postMessage({__couchTimeQuery:id,pause:true},'*');return id;}catch(e){return '';}})()"
        webView.evaluateJavascript(startJs) { _ ->
            mainHandler.postDelayed({
                if (generation != nativeOpenGeneration || player != null ||
                    isFinishing || isDestroyed
                ) {
                    if (generation == nativeOpenGeneration) {
                        nativePlayerOpening = false
                        nativeTimeQueryPending = false
                    }
                    return@postDelayed
                }
                val readJs = "(function(){try{var a=window.__couchStreamTimes&&window.__couchStreamTimes['" +
                    reqId + "'];return JSON.stringify(a||[]);}catch(e){return '[]';}})()"
                webView.evaluateJavascript(readJs) { raw ->
                    if (generation != nativeOpenGeneration || isFinishing || isDestroyed) {
                        if (generation == nativeOpenGeneration) {
                            nativePlayerOpening = false
                            nativeTimeQueryPending = false
                        }
                        return@evaluateJavascript
                    }
                    val pageState = parsePageVideoState(raw, chosenUrl)
                    val startMs = pageState?.let {
                        (it.t * 1000.0).toLong().coerceAtLeast(0L)
                    } ?: 0L
                    nativePageStartMs = startMs
                    nativePageWasPlaying = pageState != null && !pageState.paused
                    nativePlayerOpening = false
                    nativeTimeQueryPending = false
                    if (player == null) startNativePlayer(chosenUrl, startMs)
                }
            }, 280L)
        }
    }

    private fun playerButtons(): List<Button> = listOf(
        btnPlayerPlay, btnPlayerSpeed, btnPlayerAudio, btnPlayerSubtitles
    )

    private fun wireNativePlayerControls() {
        btnPlayerPlay.setOnClickListener { toggleNativePlayback() }
        btnPlayerSpeed.setOnClickListener { showSpeedDialog() }
        btnPlayerAudio.setOnClickListener { showTrackDialog(C.TRACK_TYPE_AUDIO) }
        btnPlayerSubtitles.setOnClickListener { showTrackDialog(C.TRACK_TYPE_TEXT) }
        btnPlayerRetry.setOnClickListener { retryNativePlayback() }
        btnPlayerErrorClose.setOnClickListener {
            closeNativePlayer(syncTime = false, restorePagePlayback = true)
        }
        for (button in playerButtons()) {
            button.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    lastFocusedPlayerButton = button
                    if (player != null) resetPlayerControlsTimer()
                }
            }
        }
        playerSeek.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && player != null) resetPlayerControlsTimer()
        }
        playerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (nativeIsLive) return
                val exo = player ?: return
                val duration = exo.duration
                if (duration > 0) {
                    val target = (duration * progress / 1000L).coerceIn(0L, duration)
                    exo.seekTo(target)
                    updateNativePlayerProgress()
                    resetPlayerControlsTimer()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                playerSeekTracking = true
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                playerSeekTracking = false
                updateNativePlayerProgress()
                resetPlayerControlsTimer()
            }
        })
    }

    private var playerSeekTracking = false

    private val playerProgressRunnable = object : Runnable {
        override fun run() {
            if (player == null) return
            updateNativePlayerProgress()
            mainHandler.postDelayed(this, 500L)
        }
    }

    private fun formatPlayerTime(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L)) / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val sec = totalSec % 60L
        return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(java.util.Locale.US, "%d:%02d", m, sec)
    }

    private fun updateNativePlayerProgress() {
        val exo = player ?: return
        val pos = try { exo.currentPosition.coerceAtLeast(0L) } catch (_: Exception) { 0L }
        val dur = try { exo.duration } catch (_: Exception) { 0L }
        if (!playerSeekTracking) {
            val max = playerSeek.max.coerceAtLeast(1)
            if (dur > 0L) {
                val p = ((pos.toDouble() / dur.toDouble()) * max).toInt().coerceIn(0, max)
                playerSeek.progress = p
            } else {
                playerSeek.progress = 0
            }
        }
        playerTime.text = formatPlayerTime(pos)
        playerDuration.text = if (dur > 0L) formatPlayerTime(dur) else "--:--"
    }

    private fun visibleEnabledPlayerButtons(): List<Button> =
        playerButtons().filter { it.visibility == View.VISIBLE && it.isEnabled }

    private fun focusPlayerButton(preferred: Button? = null): Boolean {
        val visible = visibleEnabledPlayerButtons()
        val target = (preferred ?: lastFocusedPlayerButton)
            ?.takeIf { candidate -> visible.any { it === candidate } }
            ?: visible.firstOrNull()
        return target?.requestFocus() == true
    }

    private fun hasSeekControls(): Boolean =
        playerSeekRow.visibility == View.VISIBLE &&
            playerSeek.visibility == View.VISIBLE &&
            playerSeek.isEnabled

    private fun hidePlayerControls() {
        if (player == null) return
        playerControls.removeCallbacks(playerControlsHideRunnable)
        val focused = currentFocus
        if (focused === playerSeek || playerButtons().any { it === focused }) {
            try { focused?.clearFocus() } catch (_: Exception) {}
        }
        playerControls.visibility = View.GONE
    }

    private val playerControlsHideRunnable = object : Runnable {
        override fun run() {
            if (player == null) return
            if (playerTrackDialog?.isShowing == true) {
                playerControls.postDelayed(this, 1000)
                return
            }
            hidePlayerControls()
        }
    }

    private fun resetPlayerControlsTimer() {
        if (player == null || nativePlayerErrorShowing) return
        playerControls.removeCallbacks(playerControlsHideRunnable)
        if (playerTrackDialog?.isShowing != true) {
            playerControls.postDelayed(playerControlsHideRunnable, 5000)
        }
    }

    private fun showPlayerControls(focusPlay: Boolean) {
        if (player == null || nativePlayerErrorShowing) return
        playerControls.visibility = View.VISIBLE
        playerControls.bringToFront()
        val focused = currentFocus
        val visible = visibleEnabledPlayerButtons()
        val focusedControl = visible.any { it === focused } ||
            (hasSeekControls() && focused === playerSeek)
        if (focusPlay || !focusedControl) {
            focusPlayerButton(if (focusPlay) btnPlayerPlay else null)
        }
        updateNativePlayerProgress()
        resetPlayerControlsTimer()
    }

    private fun showPlayerSeekControls() {
        if (player == null || nativePlayerErrorShowing) return
        if (!hasSeekControls()) {
            showPlayerControls(false)
            return
        }
        playerControls.visibility = View.VISIBLE
        playerControls.bringToFront()
        playerSeek.requestFocus()
        updateNativePlayerProgress()
        resetPlayerControlsTimer()
    }

    private fun setPlayerButtonVisual(
        button: Button,
        iconRes: Int,
        label: String,
        contentDesc: String
    ) {
        val size = dp(22f).toInt()
        val icon = getDrawable(iconRes)?.mutate()
        if (icon != null) {
            icon.setTint(Color.WHITE)
            icon.setBounds(0, 0, size, size)
        }
        button.setCompoundDrawablesRelative(icon, null, null, null)
        button.compoundDrawablePadding = if (label.isNotEmpty()) dp(6f).toInt() else 0
        button.text = label
        button.contentDescription = contentDesc
        button.gravity = android.view.Gravity.CENTER
    }

    private fun selectedTrackBadge(type: Int): String {
        val exo = player ?: return if (type == C.TRACK_TYPE_TEXT) "OFF" else "AUTO"
        if (type == C.TRACK_TYPE_TEXT &&
            exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        ) {
            return "OFF"
        }
        val tracks = exo.currentTracks
        for (group in tracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSelected(i)) continue
                val format = group.getTrackFormat(i)
                val lang = format.language?.trim()?.lowercase()
                if (!lang.isNullOrBlank() && lang != "und") return lang.uppercase().take(3)
                val label = format.label?.trim()
                if (!label.isNullOrBlank()) return label.uppercase().take(3)
                return if (type == C.TRACK_TYPE_TEXT) "ON" else "AUDIO"
            }
        }
        return if (type == C.TRACK_TYPE_TEXT) "OFF" else "AUTO"
    }

    private fun updateNativePlayerButtons() {
        val exo = player ?: return
        if (exo.playWhenReady) {
            setPlayerButtonVisual(
                btnPlayerPlay, R.drawable.ic_player_pause, "",
                getString(R.string.player_pause)
            )
        } else {
            setPlayerButtonVisual(
                btnPlayerPlay, R.drawable.ic_player_play, "",
                getString(R.string.player_play)
            )
        }
        val speed = exo.playbackParameters.speed
        val speedLabel = if (kotlin.math.abs(speed - Math.round(speed)) < 0.01f) {
            "${speed.toInt()}×"
        } else {
            "${speed}×"
        }
        setPlayerButtonVisual(
            btnPlayerSpeed, R.drawable.ic_player_speed, speedLabel,
            getString(R.string.player_speed) + " " + speedLabel
        )
        val audioBadge = selectedTrackBadge(C.TRACK_TYPE_AUDIO)
        setPlayerButtonVisual(
            btnPlayerAudio, R.drawable.ic_player_language, audioBadge,
            getString(R.string.player_audio_title) + ": " + audioBadge
        )
        val subtitleBadge = selectedTrackBadge(C.TRACK_TYPE_TEXT)
        setPlayerButtonVisual(
            btnPlayerSubtitles, R.drawable.ic_player_subtitles, subtitleBadge,
            getString(R.string.player_subtitles_title) + ": " + subtitleBadge
        )
        val tracks = currentTracks
        val hasAudioTracks = tracks?.groups?.any { it.type == C.TRACK_TYPE_AUDIO } == true
        val hasTextTracks = tracks?.groups?.any { it.type == C.TRACK_TYPE_TEXT } == true
        btnPlayerAudio.isEnabled = hasAudioTracks
        btnPlayerSubtitles.isEnabled = hasTextTracks
        btnPlayerAudio.alpha = if (hasAudioTracks) 1f else DISABLED_CONTROL_ALPHA
        btnPlayerSubtitles.alpha = if (hasTextTracks) 1f else DISABLED_CONTROL_ALPHA
    }

    private fun applyLiveUi() {
        playerLiveBadge.visibility = if (nativeIsLive) View.VISIBLE else View.GONE
        playerSeekRow.visibility = if (nativeIsLive) View.GONE else View.VISIBLE
        if (playerControls.visibility == View.VISIBLE && currentFocus === playerSeek) {
            focusPlayerButton()
        }
    }

    private fun showNativePlayerError() {
        if (player == null) return
        nativePlayerErrorShowing = true
        playerBuffering.visibility = View.GONE
        playerControls.removeCallbacks(playerControlsHideRunnable)
        playerControls.visibility = View.GONE
        playerErrorPanel.visibility = View.VISIBLE
        playerErrorPanel.bringToFront()
        btnPlayerRetry.requestFocus()
    }

    private fun retryNativePlayback() {
        val exo = player ?: return
        nativePlayerErrorShowing = false
        playerErrorPanel.visibility = View.GONE
        playerBuffering.visibility = View.VISIBLE
        try {
            exo.prepare()
            exo.playWhenReady = true
        } catch (_: Exception) {
            showNativePlayerError()
            return
        }
        updateNativePlayerButtons()
        showPlayerControls(false)
    }

    private fun savedPlayerSpeed(): Float {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val speed = prefs.getFloat(KEY_PLAYER_SPEED, 1f)
        val allowed = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        return if (allowed.any { kotlin.math.abs(it - speed) < 0.001f }) speed else 1f
    }

    private fun savePlayerSpeed(speed: Float) {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putFloat(KEY_PLAYER_SPEED, speed).apply()
    }

    // Livestreams start at normal speed instead of inheriting the saved VOD speed
    // preference, and show a reduced live UI without seeking controls.
    private fun refreshLiveState(exo: ExoPlayer) {
        if (player !== exo) return
        val live = try {
            exo.isCurrentMediaItemLive
        } catch (_: Exception) {
            false
        }
        if (live != nativeIsLive) {
            nativeIsLive = live
            applyLiveUi()
        }
        if (!live || nativeLiveSpeedApplied) return
        nativeLiveSpeedApplied = true
        if (kotlin.math.abs(exo.playbackParameters.speed - 1f) > 0.001f) {
            exo.setPlaybackSpeed(1f)
            updateNativePlayerButtons()
        }
    }

    private fun showSpeedDialog() {
        val exo = player ?: return
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val labels = speeds.map { speed ->
            if (kotlin.math.abs(speed - Math.round(speed)) < 0.01f) "${speed.toInt()}×" else "${speed}×"
        }.toTypedArray()
        val current = exo.playbackParameters.speed
        val selected = speeds.indices.minByOrNull { kotlin.math.abs(speeds[it] - current) } ?: 2
        val dialog = AlertDialog.Builder(this, R.style.AppDialogTheme)
            .setTitle(R.string.player_speed_title)
            .setSingleChoiceItems(labels, selected) { d, which ->
                savePlayerSpeed(speeds[which])
                player?.setPlaybackSpeed(speeds[which])
                updateNativePlayerButtons()
                d.dismiss()
            }
            .setNegativeButton(R.string.shield_close, null)
            .create()
        playerTrackDialog = dialog
        dialog.setOnDismissListener {
            playerTrackDialog = null
            showPlayerControls(false)
        }
        resetPlayerControlsTimer()
        dialog.show()
    }

    @OptIn(UnstableApi::class)
    private fun showTrackDialog(type: Int) {
        val exo = player ?: return
        val tracks = exo.currentTracks
        val labels = ArrayList<String>()
        val actions = ArrayList<Pair<Tracks.Group, Int>?>()
        labels.add(if (type == C.TRACK_TYPE_AUDIO) "Auto" else "Off")
        actions.add(null)
        var selected = 0
        for (group in tracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val parts = ArrayList<String>()
                val lang = format.language
                val trackLabel = format.label
                if (!lang.isNullOrBlank() && lang != "und") parts.add(lang)
                if (!trackLabel.isNullOrBlank()) parts.add(trackLabel)
                if (parts.isEmpty()) parts.add("Track " + labels.size)
                labels.add(parts.distinct().joinToString(" / "))
                actions.add(group to i)
                if (group.isTrackSelected(i)) selected = labels.size - 1
            }
        }
        if (labels.size <= 1) {
            toast(getString(R.string.native_player_no_tracks))
            return
        }
        val titleRes = if (type == C.TRACK_TYPE_AUDIO) R.string.player_audio_title
            else R.string.player_subtitles_title
        val dialog = AlertDialog.Builder(this, R.style.AppDialogTheme)
            .setTitle(titleRes)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { d, which ->
                val exoNow = player
                if (exoNow != null) {
                    val action = actions[which]
                    var builder = exoNow.trackSelectionParameters.buildUpon()
                    if (which == 0) {
                        builder = builder.clearOverridesOfType(type)
                        builder = if (type == C.TRACK_TYPE_AUDIO) {
                            builder.setTrackTypeDisabled(type, false)
                        } else {
                            builder.setTrackTypeDisabled(type, true)
                        }
                    } else if (action != null) {
                        builder = builder.setTrackTypeDisabled(type, false)
                        builder = builder.setOverrideForType(
                            TrackSelectionOverride(action.first.mediaTrackGroup, action.second)
                        )
                    }
                    exoNow.trackSelectionParameters = builder.build()
                    updateNativePlayerButtons()
                }
                d.dismiss()
            }
            .setNegativeButton(R.string.shield_close, null)
            .create()
        playerTrackDialog = dialog
        dialog.setOnDismissListener {
            playerTrackDialog = null
            showPlayerControls(false)
        }
        resetPlayerControlsTimer()
        dialog.show()
    }

    @OptIn(UnstableApi::class)
    private fun startNativePlayer(url: String, startPositionMs: Long = 0L) {
        hideToolbar()
        try {
            // Stop playback inside the page before taking over natively.
            webView.evaluateJavascript(
                "(function(){try{var m=document.querySelectorAll('video,audio');" +
                    "for(var i=0;i<m.length;i++){try{if(!m[i].paused)m[i].pause();}catch(e){}}}catch(e){}})();",
                null
            )
            webView.onPause()
            webView.pauseTimers()

            val headers = mutableMapOf(
                "User-Agent" to webView.settings.userAgentString
            )
            if (currentUrl.startsWith("http://") || currentUrl.startsWith("https://")) {
                headers["Referer"] = currentUrl
            }
            val cookie = CookieManager.getInstance().getCookie(url)
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie
            val httpFactory = DefaultHttpDataSource.Factory()
                .setDefaultRequestProperties(headers)
                .setAllowCrossProtocolRedirects(true)
            val mediaSourceFactory = DefaultMediaSourceFactory(httpFactory)
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            val exo = ExoPlayer.Builder(this, mediaSourceFactory)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
            exo.setPlaybackSpeed(savedPlayerSpeed())
            player = exo
            currentTracks = null
            nativeLiveSpeedApplied = false
            nativeIsLive = false
            nativePlayerErrorShowing = false
            lastFocusedPlayerButton = null
            lastNativeSeekAt = 0L
            lastNativeSeekDir = 0
            nativeSeekStreak = 0
            playerView.player = exo
            val title = mediaTitle(url)
            playerTitle.text = title
            playerControls.visibility = View.VISIBLE
            playerView.visibility = View.VISIBLE
            playerBuffering.visibility = View.VISIBLE
            playerErrorPanel.visibility = View.GONE
            playerView.bringToFront()
            playerBuffering.bringToFront()
            playerErrorPanel.bringToFront()
            playerControls.bringToFront()
            applyLiveUi()
            cursorView.visibility = View.GONE
            applyImmersiveMode()
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (player === exo) showNativePlayerError()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (player !== exo) return
                    refreshLiveState(exo)
                    playerBuffering.visibility =
                        if (playbackState == Player.STATE_BUFFERING && !nativePlayerErrorShowing) {
                            View.VISIBLE
                        } else {
                            View.GONE
                        }
                    updateNativePlayerButtons()
                    updateNativePlayerProgress()
                    if (playbackState == Player.STATE_ENDED) {
                        closeNativePlayer()
                    }
                }
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    refreshLiveState(exo)
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    refreshLiveState(exo)
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateNativePlayerButtons()
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    updateNativePlayerButtons()
                }
                override fun onTracksChanged(tracks: Tracks) {
                    if (player !== exo) return
                    currentTracks = tracks
                    refreshLiveState(exo)
                    updateNativePlayerButtons()
                    updateNativePlayerProgress()
                }
            })
            val item = MediaItem.Builder()
                .setUri(url)
                .setMediaMetadata(
                    MediaMetadata.Builder().setTitle(title).build()
                )
                .build()
            if (startPositionMs > 0L) {
                exo.setMediaItem(item, startPositionMs)
            } else {
                exo.setMediaItem(item)
            }
            exo.prepare()
            exo.playWhenReady = true
            updateNativePlayerButtons()
            showPlayerControls(true)
            mainHandler.removeCallbacks(playerProgressRunnable)
            mainHandler.post(playerProgressRunnable)
        } catch (_: Exception) {
            toast(getString(R.string.native_player_error))
            closeNativePlayer(syncTime = false, restorePagePlayback = true)
        }
    }

    private fun closeNativePlayer(
        syncTime: Boolean = true,
        restorePagePlayback: Boolean = false
    ) {
        val exo = player
        val syncPositionMs = exo?.let { e ->
            try { e.currentPosition.coerceAtLeast(0L) } catch (_: Exception) { 0L }
        } ?: 0L
        val syncPlaying = exo?.let { e ->
            try { e.playWhenReady && e.playbackState != Player.STATE_ENDED } catch (_: Exception) { false }
        } ?: false
        val restorePlayback = restorePagePlayback && nativePageWasPlaying
        val restorePositionMs = if (syncPositionMs > 0L) syncPositionMs else nativePageStartMs
        player = null
        nativeOpenGeneration++
        nativeAutoOpenGeneration++
        nativePlayerOpening = false
        nativeTimeQueryPending = false
        nativeLiveSpeedApplied = false
        nativeIsLive = false
        nativePlayerErrorShowing = false
        lastFocusedPlayerButton = null
        currentTracks = null
        try {
            playerTrackDialog?.dismiss()
        } catch (_: Exception) {}
        playerTrackDialog = null
        try {
            playerControls.removeCallbacks(playerControlsHideRunnable)
            mainHandler.removeCallbacks(playerProgressRunnable)
            playerSeekTracking = false
            playerSeek.progress = 0
            playerTime.text = getString(R.string.player_time_initial)
            playerDuration.text = getString(R.string.player_time_initial)
            exo?.release()
        } catch (_: Exception) {}
        try {
            playerView.player = null
        } catch (_: Exception) {}
        playerView.visibility = View.GONE
        playerBuffering.visibility = View.GONE
        playerErrorPanel.visibility = View.GONE
        playerLiveBadge.visibility = View.GONE
        playerSeekRow.visibility = View.VISIBLE
        playerControls.visibility = View.GONE
        try {
            if (activityResumed) {
                webView.onResume()
                webView.resumeTimers()
                if (syncTime && exo != null) {
                    val seconds = syncPositionMs / 1000.0
                    val js = "(function(){try{window.postMessage({__couchNavCmd:'setTime',time:" +
                        seconds + ",play:" + syncPlaying + "},'*');}catch(e){}})();"
                    webView.evaluateJavascript(js, null)
                } else if (restorePlayback) {
                    val seconds = restorePositionMs / 1000.0
                    val js = "(function(){try{window.postMessage({__couchNavCmd:'setTime',time:" +
                        seconds + ",play:true},'*');}catch(e){}})();"
                    webView.evaluateJavascript(js, null)
                }
                webView.requestFocus()
            } else if (restorePlayback) {
                undoTimePauseOnResume = true
            }
        } catch (_: Exception) {}
        nativePageWasPlaying = false
        nativePageStartMs = 0L
        syncOverlayVisibility()
        applyImmersiveMode()
    }

    private fun toggleNativePlayback() {
        val exo = player ?: return
        if (exo.playWhenReady) exo.pause() else exo.play()
        updateNativePlayerButtons()
        resetPlayerControlsTimer()
    }

    private fun nativeSeekDirectional(direction: Int, baseMs: Long, repeat: Boolean) {
        if (nativeIsLive) return
        val now = SystemClock.elapsedRealtime()
        val windowMs = if (repeat) 1000L else 700L
        if (direction == lastNativeSeekDir && now - lastNativeSeekAt <= windowMs) {
            nativeSeekStreak = (nativeSeekStreak + 1).coerceAtMost(6)
        } else {
            nativeSeekStreak = 1
        }
        lastNativeSeekAt = now
        lastNativeSeekDir = direction
        val shift = (nativeSeekStreak - 1).coerceAtMost(4)
        var step = baseMs shl shift
        if (step > 120000L) step = 120000L
        nativeSeekBy(direction.toLong() * step)
    }

    private fun nativeSeekBy(deltaMs: Long) {
        if (nativeIsLive) return
        val exo = player ?: return
        val duration = exo.duration
        val target = exo.currentPosition + deltaMs
        exo.seekTo(if (duration > 0) target.coerceIn(0L, duration) else target.coerceAtLeast(0L))
        updateNativePlayerProgress()
        if (playerControls.visibility == View.VISIBLE) resetPlayerControlsTimer()
    }

    private fun handleNativePlayerKey(event: KeyEvent): Boolean {
        if (player == null) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        val primaryOk = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_BUTTON_A
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (down && event.repeatCount == 0) {
                    if (nativePlayerErrorShowing) {
                        closeNativePlayer(syncTime = false, restorePagePlayback = true)
                    } else {
                        closeNativePlayer()
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_PROG_BLUE -> {
                if (down && event.repeatCount == 0) {
                    if (nativePlayerErrorShowing) {
                        closeNativePlayer(syncTime = false, restorePagePlayback = true)
                    } else {
                        closeNativePlayer()
                    }
                }
                return true
            }
        }
        if (nativePlayerErrorShowing) {
            when {
                event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down && event.repeatCount == 0) {
                        if (currentFocus === btnPlayerErrorClose) btnPlayerRetry.requestFocus()
                        else btnPlayerErrorClose.requestFocus()
                    }
                    return true
                }
                primaryOk -> {
                    if (down && event.repeatCount == 0) {
                        if (currentFocus === btnPlayerErrorClose) {
                            closeNativePlayer(syncTime = false, restorePagePlayback = true)
                        } else {
                            retryNativePlayback()
                        }
                    }
                    return true
                }
                else -> return true
            }
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                if (down && event.repeatCount == 0) toggleNativePlayback()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (down) player?.play()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down) player?.pause()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (down) {
                    if (nativeIsLive) {
                        showPlayerControls(false)
                    } else {
                        nativeSeekDirectional(-1, 10000L, event.repeatCount > 0)
                        showPlayerSeekControls()
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) {
                    if (nativeIsLive) {
                        showPlayerControls(false)
                    } else {
                        nativeSeekDirectional(1, 10000L, event.repeatCount > 0)
                        showPlayerSeekControls()
                    }
                }
                return true
            }
        }
        val enabledButtons = visibleEnabledPlayerButtons()
        val controlsVisible = playerControls.visibility == View.VISIBLE
        val seekFocused = controlsVisible && currentFocus === playerSeek && hasSeekControls()
        val controlsFocused = controlsVisible &&
            (seekFocused || enabledButtons.any { it === currentFocus })
        if (seekFocused) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down) nativeSeekDirectional(-1, 5000L, event.repeatCount > 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down) nativeSeekDirectional(1, 5000L, event.repeatCount > 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (down && event.repeatCount == 0) hidePlayerControls()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (down && event.repeatCount == 0) focusPlayerButton()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> return true
            }
        } else if (controlsFocused) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down) {
                        val idx = enabledButtons.indexOfFirst { it === currentFocus }
                        if (idx >= 0 && enabledButtons.isNotEmpty()) {
                            val next = (idx - 1 + enabledButtons.size) % enabledButtons.size
                            enabledButtons[next].requestFocus()
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down) {
                        val idx = enabledButtons.indexOfFirst { it === currentFocus }
                        if (idx >= 0 && enabledButtons.isNotEmpty()) {
                            val next = (idx + 1) % enabledButtons.size
                            enabledButtons[next].requestFocus()
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (down && event.repeatCount == 0) {
                        if (hasSeekControls()) playerSeek.requestFocus()
                        else hidePlayerControls()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (down && event.repeatCount == 0) hidePlayerControls()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> return false
            }
        } else if (controlsVisible) {
            when {
                event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (down && event.repeatCount == 0) {
                        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && !hasSeekControls()) {
                            hidePlayerControls()
                        } else if (hasSeekControls()) {
                            playerSeek.requestFocus()
                        } else {
                            focusPlayerButton()
                        }
                    }
                    return true
                }
                primaryOk -> {
                    if (down && event.repeatCount == 0) showPlayerControls(true)
                    return true
                }
            }
        } else {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                    if (down && event.repeatCount == 0) showPlayerControls(true)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down) {
                        if (nativeIsLive) {
                            showPlayerControls(false)
                        } else {
                            nativeSeekDirectional(-1, 5000L, event.repeatCount > 0)
                            showPlayerSeekControls()
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down) {
                        if (nativeIsLive) {
                            showPlayerControls(false)
                        } else {
                            nativeSeekDirectional(1, 5000L, event.repeatCount > 0)
                            showPlayerSeekControls()
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (down && event.repeatCount == 0) showPlayerControls(true)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (down && event.repeatCount == 0) showPlayerSeekControls()
                    return true
                }
            }
        }
        return true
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
            btnBack, btnForward, btnHistory, btnReload, btnHome, btnBookmark,
            btnShield, btnNativePlayer, btnUpdate, btnNav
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
            R.id.btnHistory -> getString(R.string.tip_history)
            R.id.btnBookmark -> {
                val marked = localPage == LocalPage.NONE && bookmarks.contains(currentUrl)
                getString(if (marked) R.string.tip_bookmark_remove else R.string.tip_bookmark_add)
            }
            R.id.btnShield -> getString(
                if (blocker.enabled) R.string.tip_shield_on else R.string.tip_shield_off
            )
            R.id.btnNative -> getString(R.string.tip_native_player)
            R.id.btnUpdate -> getString(R.string.tip_update)
            R.id.btnNav -> getString(
                if (navMode == NavMode.DIRECT) R.string.tip_nav_direct else R.string.tip_nav_pointer
            )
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
        if (player != null) {
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
                event.keyCode == KeyEvent.KEYCODE_POWER ||
                event.keyCode == KeyEvent.KEYCODE_HOME
            ) {
                return super.dispatchKeyEvent(event)
            }
            if (handleNativePlayerKey(event)) return true
            return super.dispatchKeyEvent(event)
        }
        if (reorderActive && !toolbarVisible && !isAnyDialogShowing() &&
            handleBookmarkReorderKey(event)
        ) {
            return true
        }
        // Remote control color buttons:
        // Red = toolbar, Green = reload (F5), Yellow = direct/pointer, Blue = native player.
        InputMapping.colorAction(event.keyCode)?.let { action ->
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (fullscreenView == null && !isAnyDialogShowing()) {
                    when (action) {
                        ColorAction.MENU -> if (toolbarVisible) hideToolbar() else showToolbar()
                        ColorAction.RELOAD -> reloadCurrentPage()
                        ColorAction.NAV_MODE -> toggleNavMode()
                        ColorAction.PLAYER -> if (player != null) closeNativePlayer() else openNativePlayer()
                    }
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

        // Every Android TV remote has Back: holding it opens the toolbar.
        // A short press still performs the normal Back action.
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0 && canLongPressOpenToolbar()) {
                    backLongPressTracking = true
                    backLongPressFired = false
                    mainHandler.removeCallbacks(backLongPressRunnable)
                    mainHandler.postDelayed(backLongPressRunnable, BACK_LONG_PRESS_MS)
                    return true
                }
                if (backLongPressTracking) return true
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (backLongPressTracking) {
                    mainHandler.removeCallbacks(backLongPressRunnable)
                    val wasLong = backLongPressFired
                    backLongPressTracking = false
                    backLongPressFired = false
                    if (wasLong) {
                        if (!toolbarVisible) showToolbar()
                    } else {
                        handleBack()
                    }
                    return true
                }
            } else if (backLongPressTracking) {
                mainHandler.removeCallbacks(backLongPressRunnable)
                backLongPressTracking = false
                backLongPressFired = false
                return true
            }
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
        refreshToolbarTooltip()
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
        var playerTarget = false
        if (action.startsWith("player:")) {
            playerTarget = true
            action = action.substring(7)
        }
        if (playerTarget) {
            val now = SystemClock.elapsedRealtime()
            if (hasPlayableCapturedMedia()) {
                val generation = nativeOpenGeneration
                checkPageVideoState { state ->
                    if (generation != nativeOpenGeneration || player != null ||
                        nativePlayerOpening || isFinishing || isDestroyed
                    ) return@checkPageVideoState
                    if (isPageVideoReady(state)) {
                        openNativePlayer()
                    } else {
                        scheduleAutoOpenNativePlayer(now)
                        performNavActivationAction(action, true)
                    }
                }
                return
            }
            scheduleAutoOpenNativePlayer(now)
        }
        performNavActivationAction(action, playerTarget)
    }

    private fun performNavActivationAction(action: String, playerTarget: Boolean) {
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
            action.startsWith("clicked") && playerTarget -> {
                // The page click was executed in JS; wait for the stream request.
            }
        }
    }

    private fun isPageVideoReady(state: PageVideoState?): Boolean =
        MediaSelection.isPageVideoReady(state)

    private fun parsePageVideoState(raw: String?, preferredUrl: String? = null): PageVideoState? =
        MediaSelection.parsePageVideoState(raw, preferredUrl)

    private fun checkPageVideoState(onResult: (PageVideoState?) -> Unit) {
        val reqId = "v" + System.currentTimeMillis()
        val startJs = "(function(){try{window.__couchStreamTimes=window.__couchStreamTimes||{};" +
            "var id='" + reqId + "';window.__couchStreamTimes[id]=[];" +
            "window.postMessage({__couchTimeQuery:id,pause:false},'*');return id;}catch(e){return '';}})()"
        webView.evaluateJavascript(startJs) { _ ->
            mainHandler.postDelayed({
                if (isFinishing || isDestroyed) {
                    onResult(null)
                    return@postDelayed
                }
                val readJs = "(function(){try{var a=window.__couchStreamTimes&&window.__couchStreamTimes['" +
                    reqId + "'];return JSON.stringify(a||[]);}catch(e){return '[]';}})()"
                webView.evaluateJavascript(readJs) { raw ->
                    onResult(parsePageVideoState(raw))
                }
            }, 140L)
        }
    }

    private fun scheduleAutoOpenNativePlayer(startedAt: Long = SystemClock.elapsedRealtime()) {
        val generation = ++nativeAutoOpenGeneration
        var mediaWaitAttempts = 0
        var videoWaitAttempts = 0
        var checkInFlight = false
        val check = object : Runnable {
            override fun run() {
                if (generation != nativeAutoOpenGeneration) return
                if (player != null || nativePlayerOpening) return
                val mediaRequested = lastMediaRequestAt.get() >= startedAt &&
                    hasPlayableCapturedMedia()
                if (!mediaRequested) {
                    mediaWaitAttempts++
                    if (mediaWaitAttempts < 60) {
                        mainHandler.postDelayed(this, 250L)
                    }
                    return
                }
                if (checkInFlight) return
                checkInFlight = true
                checkPageVideoState { state ->
                    checkInFlight = false
                    if (generation != nativeAutoOpenGeneration || player != null ||
                        nativePlayerOpening || isFinishing || isDestroyed
                    ) return@checkPageVideoState
                    // Wait until the page player has actually started and restored its
                    // resume position; opening on the first manifest request loses the
                    // site's saved timestamp and starts at 0:00.
                    if (isPageVideoReady(state)) {
                        openNativePlayer()
                    } else {
                        videoWaitAttempts++
                        if (videoWaitAttempts < 60) {
                            mainHandler.postDelayed(this, 250L)
                        }
                    }
                }
            }
        }
        mainHandler.postDelayed(check, 500L)
    }

    /** Toggles page fullscreen for a focused iframe/video (green color button). */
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
        if (player == null) cancelPendingNativeOpen(restorePage = true)
        when {
            player != null -> closeNativePlayer()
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
        activityResumed = true
        if (player == null) {
            webView.onResume()
            webView.resumeTimers()
            if (undoTimePauseOnResume) {
                undoTimePauseOnResume = false
                sendUndoTimePause()
            }
        } else {
            undoTimePauseOnResume = false
        }
        resetNavQueue()
        applyImmersiveMode()
        syncOverlayVisibility()
        maybeResumePendingInstall()
        maybeAutoCheckForUpdate()
        maybeAutoUpdateFilters()
    }

    override fun onPause() {
        activityResumed = false
        mainHandler.removeCallbacks(backLongPressRunnable)
        backLongPressFired = false
        backLongPressTracking = false
        player?.pause()
        if (player == null) {
            val pendingQueryPausedPage = nativeTimeQueryPending
            cancelPendingNativeOpen()
            if (pendingQueryPausedPage) undoTimePauseOnResume = true
        } else {
            undoTimePauseOnResume = false
        }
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
        nativeOpenGeneration++
        nativeAutoOpenGeneration++
        undoTimePauseOnResume = false
        mainHandler.removeCallbacksAndMessages(null)
        playerControls.removeCallbacks(playerControlsHideRunnable)
        mainHandler.removeCallbacks(playerProgressRunnable)
        val exo = player
        player = null
        try {
            playerTrackDialog?.dismiss()
        } catch (_: Exception) {}
        playerTrackDialog = null
        try {
            mediaPickerDialog?.dismiss()
        } catch (_: Exception) {}
        mediaPickerDialog = null
        try {
            exo?.release()
        } catch (_: Exception) {}
        updateDialog?.dismiss()
        updateDialog = null
        bookmarkDialog?.dismiss()
        bookmarkDialog = null
        historyDialog?.dismiss()
        historyDialog = null
        mediaPickerDialog?.dismiss()
        mediaPickerDialog = null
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
        private const val KEY_PLAYER_SPEED = "player_speed"
        private const val KEY_LAST_PAGE_SCROLL = "last_page_scroll"

        private const val CURSOR_IDLE_HIDE_MS = 2500L
        private const val DISABLED_CONTROL_ALPHA = 0.35f
        private const val BOOKMARK_LONG_PRESS_MS = 450L
        private const val BACK_LONG_PRESS_MS = 350L
        private const val UNDO_TIMEOUT_MS = 7000L
        private const val SCROLL_MARKER = "__tvScroll:"
        private const val KEY_UPDATE_AVAILABLE_VERSION = "update_available_version"
        private const val KEY_UPDATE_LAST_FAIL = "update_last_fail"
        private const val KEY_BLOCKED_REQUESTS = "blocked_requests_total"
        private const val FILTER_UPDATE_RETRY_BASE_MS = 10 * 60 * 1000L
        private const val FILTER_UPDATE_RETRY_MAX = 6
        private const val POPUP_WINDOW_TIMEOUT_MS = 60 * 1000L

        private const val FS_STATE_MARKER = "__tvNavFs:"
        private const val ACTION_INSTALL_STATUS = "de.couchbrowser.tv.action.INSTALL_STATUS"
        private val IMAGE_PATH_REGEX =
            Regex("\\.(png|gif|jpe?g|webp|svg|ico|bmp|avif)$")
        private val TRANSPARENT_GIF: ByteArray =
            Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", Base64.DEFAULT)
        private val IPV4_WITH_OPTIONAL_PORT =
            Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?$")
        private val ACCENT_COLOR = Color.rgb(200, 85, 230)

        /** Always injected before page scripts: report scroll for restoration. */
        private const val DOCUMENT_START_JS = """
(function () {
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
})();
"""

        /** Only active while the adblocker is enabled. */
        private const val POPUP_BLOCK_JS = """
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
})();
"""

        /** Only active while the adblocker is enabled. */
        private const val AD_HIDE_JS = """
(function () {
  function addCss() {
    try {
      if (!document.head) return false;
      if (document.getElementById('__couch_ad_css')) return true;
      var s = document.createElement('style');
      s.id = '__couch_ad_css';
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
