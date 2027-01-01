package top.imsyy.splayer.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import top.imsyy.splayer.android.audio.TrackMetadata
import top.imsyy.splayer.android.service.PlatformHttp
import top.imsyy.splayer.android.service.PlaybackService
import top.imsyy.splayer.android.service.QueueItem
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 托管 Vue 3 移动曲库 + 在线平台 + AMLL 逐字歌词界面的全屏 WebView 容器
 */
class MainActivity : AppCompatActivity() {

    private var playbackService: PlaybackService? = null
    private var serviceBound = false
    private var isUiVisible = false
    private var webReady = false
    private var safeTopDp = 0
    private var safeBottomDp = 0
    private var lastTempTrack: File? = null

    private lateinit var webView: WebView
    private val uiHandler = Handler(Looper.getMainLooper())
    private val httpExecutor = Executors.newFixedThreadPool(4)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as PlaybackService.LocalBinder
            val svc = binder.getService()
            playbackService = svc
            serviceBound = true
            svc.onTrackChanged = { meta, item -> pushTrack(meta, item) }
            svc.onQueueChanged = { queueJson ->
                evalJs("window.__SPLAYER_QUEUE__ && window.__SPLAYER_QUEUE__($queueJson);")
            }
            svc.onStateChanged = { snap ->
                val fft = if (snap.isPlaying && svc.isFftEnabled()) svc.getFft() else null
                evalJs("window.__SPLAYER_STATE__ && window.__SPLAYER_STATE__(${snap.toWebJson(fft)});")
            }
            svc.onLikeToggled = { item, liked ->
                evalJs("window.__SPLAYER_LIKE_TOGGLED__ && window.__SPLAYER_LIKE_TOGGLED__(${item.toJson()}, $liked);")
            }
            svc.onDownloadsChanged = { list ->
                evalJs("window.__SPLAYER_DOWNLOADS__ && window.__SPLAYER_DOWNLOADS__($list);")
            }
            svc.onError = { message -> pushError(message) }
            pushCurrentTrackAndState()
            if (isUiVisible) {
                startPolling()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            playbackService?.onTrackChanged = null
            playbackService?.onQueueChanged = null
            playbackService?.onStateChanged = null
            playbackService?.onLikeToggled = null
            playbackService?.onDownloadsChanged = null
            playbackService?.onError = null
            serviceBound = false
            playbackService = null
        }
    }

    private val pickAudioLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            val localFile = copyUriToCache(uri)
            if (localFile != null) {
                val displayName = resolveDisplayName(uri) ?: localFile.name
                val item = QueueItem(
                    id = localFile.absolutePath,
                    source = "local",
                    title = displayName.substringBeforeLast('.'),
                    path = localFile.absolutePath
                )
                playbackService?.setQueue(listOf(item), 0, true)
            } else {
                pushError("读取本地音频文件失败")
            }
        }

    private val pickLyricLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            try {
                val fileName = resolveDisplayName(uri) ?: "external.lrc"
                val content = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                if (!content.isNullOrBlank()) {
                    evalJs(
                        "window.__SPLAYER_LYRIC__ && window.__SPLAYER_LYRIC__(${JSONObject.quote(content)}, ${JSONObject.quote(fileName)});"
                    )
                } else {
                    pushError("歌词文件内容为空")
                }
            } catch (e: Exception) {
                pushError("读取歌词文件失败: ${e.message}")
            }
        }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            evalJs("window.__SPLAYER_PERMISSION__ && window.__SPLAYER_PERMISSION__(${granted});")
            if (granted) {
                playbackService?.scanLocalMusic { json ->
                    evalJs("window.__SPLAYER_LIBRARY__ && window.__SPLAYER_LIBRARY__($json);")
                }
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pollRunnable = object : Runnable {
        override fun run() {
            val svc = playbackService
            var nextDelay = 1000L
            if (svc != null && isUiVisible && webReady) {
                val snap = svc.getDisplaySnapshot()
                val wantFft = snap.isPlaying && svc.isFftEnabled()
                val fft = if (wantFft) svc.getFft() else null
                evalJs("window.__SPLAYER_STATE__ && window.__SPLAYER_STATE__(${snap.toWebJson(fft)});")
                nextDelay = when {
                    wantFft -> 80L
                    snap.isPlaying -> 350L
                    else -> 1000L
                }
            }
            if (isUiVisible) {
                uiHandler.postDelayed(this, nextDelay)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        PlatformHttp.ncmCookie = loadSavedNcmCookie()
        PlatformHttp.ncmQuality = loadSavedNcmQuality()
        PlatformHttp.ncmAllowFallback = loadSavedNcmAllowFallback()
        PlatformHttp.ncmAllowTrial = loadSavedNcmAllowTrial()
        requestNotificationPermissionIfNeeded()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webReady) {
                    webView.evaluateJavascript(
                        "(function(){return window.__SPLAYER_BACK__ ? Boolean(window.__SPLAYER_BACK__()) : false;})()"
                    ) { result ->
                        if (result != "true") {
                            moveTaskToBack(true)
                        }
                    }
                } else {
                    moveTaskToBack(true)
                }
            }
        })

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = WebView.OVER_SCROLL_NEVER

            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT

            addJavascriptInterface(AndroidBridge(), "SPlayerAndroid")

            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                    Log.d("SPlayerWeb", "${msg.messageLevel()}: ${msg.message()} (${msg.sourceId()}:${msg.lineNumber()})")
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    return interceptLocalAsset(request.url)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    webReady = true
                    pushSafeArea()
                    pushCurrentTrackAndState()
                    if (isUiVisible) {
                        startPolling()
                    }
                }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(webView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            safeTopDp = (bars.top / density).toInt()
            safeBottomDp = (bars.bottom / density).toInt()
            pushSafeArea()
            insets
        }

        setContentView(webView)
        webView.loadUrl("https://splayer.local/")

        val intent = Intent(this, PlaybackService::class.java)
        startService(intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    override fun onStart() {
        super.onStart()
        isUiVisible = true
        webView.onResume()
        if (playbackService != null && webReady) {
            startPolling()
        }
    }

    override fun onStop() {
        isUiVisible = false
        uiHandler.removeCallbacks(pollRunnable)
        playbackService?.setFftEnabled(false)
        webView.onPause()
        super.onStop()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(pollRunnable)
        httpExecutor.shutdownNow()
        playbackService?.onTrackChanged = null
        playbackService?.onQueueChanged = null
        playbackService?.onStateChanged = null
        playbackService?.onLikeToggled = null
        playbackService?.onDownloadsChanged = null
        playbackService?.onError = null
        if (serviceBound) {
            unbindService(connection)
            serviceBound = false
        }
        webView.removeJavascriptInterface("SPlayerAndroid")
        webView.destroy()
        super.onDestroy()
    }

    private fun requiredAudioPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, requiredAudioPermission()) == PackageManager.PERMISSION_GRANTED
    }

    private fun startPolling() {
        uiHandler.removeCallbacks(pollRunnable)
        uiHandler.post(pollRunnable)
    }

    private fun pushSafeArea() {
        if (!webReady) return
        evalJs("window.__SPLAYER_SAFE_AREA__ && window.__SPLAYER_SAFE_AREA__($safeTopDp, $safeBottomDp);")
    }

    private fun pushCurrentTrackAndState() {
        val svc = playbackService ?: return
        if (!webReady) return
        val nativeSettings = JSONObject().apply {
            put("fadeEnabled", svc.isFadeEnabled())
            put("fadeDuration", svc.getFadeDurationMs())
            put("pauseOnDeviceSwitch", svc.isPauseOnDeviceSwitch())
            put("rememberLastTrack", svc.isRememberLastTrack())
            put("duckOnFocusLoss", svc.isDuckOnFocusLoss())
            put("songCache", svc.songCache.getConfigAndStatsJson())
            put("appInfo", buildAppInfoJson())
        }
        evalJs("window.__SPLAYER_NATIVE_SETTINGS__ && window.__SPLAYER_NATIVE_SETTINGS__($nativeSettings);")
        svc.getCurrentMetadata()?.let { pushTrack(it, svc.getCurrentItem()) }
        evalJs("window.__SPLAYER_QUEUE__ && window.__SPLAYER_QUEUE__(${svc.getQueueJson()});")
        val snap = svc.getDisplaySnapshot()
        val fft = if (snap.isPlaying && svc.isFftEnabled()) svc.getFft() else null
        evalJs("window.__SPLAYER_STATE__ && window.__SPLAYER_STATE__(${snap.toWebJson(fft)});")
    }

    private fun pushTrack(meta: TrackMetadata, item: QueueItem?) {
        val json = meta.toWebJson()
        if (item != null) {
            json.put("queueItem", item.toJson())
            playbackService?.getCurrentQualityInfo()?.let { json.put("qualityInfo", it) }
            val currentCover = json.optString("coverUrl", "")
            if ((currentCover.isBlank() || currentCover == "null" || currentCover.endsWith("/null")) && item.coverUrl.isNotBlank()) {
                json.put("coverUrl", item.coverUrl)
            }
            val currentSource = json.optString("source", "")
            if (currentSource.isBlank() || currentSource == "null") {
                json.put("source", item.source)
            }
        }
        evalJs("window.__SPLAYER_TRACK__ && window.__SPLAYER_TRACK__($json);")
    }

    private fun pushError(message: String) {
        evalJs("window.__SPLAYER_ERROR__ && window.__SPLAYER_ERROR__(${JSONObject.quote(message)});")
    }

    private fun evalJs(script: String) {
        uiHandler.post {
            if (!isDestroyed) {
                webView.evaluateJavascript(script, null)
            }
        }
    }

    private fun interceptLocalAsset(uri: Uri): WebResourceResponse? {
        if (uri.scheme != "https" || uri.host != "splayer.local") {
            return null
        }
        val rawPath = (uri.path ?: "/").removePrefix("/")
        val corsHeaders = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "no-cache"
        )

        if (rawPath.startsWith("covers/")) {
            val fileName = rawPath.removePrefix("covers/")
            if (fileName.isBlank() || fileName.contains("..")) {
                return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", corsHeaders, ByteArrayInputStream(ByteArray(0)))
            }
            val coversDir = File(cacheDir, "covers").canonicalFile
            val target = File(coversDir, fileName).canonicalFile
            if (!target.path.startsWith(coversDir.path + File.separator) || !target.exists()) {
                return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", corsHeaders, ByteArrayInputStream(ByteArray(0)))
            }
            val mime = guessMimeType(target.name)
            return WebResourceResponse(mime, null, 200, "OK", corsHeaders, FileInputStream(target))
        }

        val assetPath = if (rawPath.isEmpty() || rawPath == "index.html") {
            "web/mobile.html"
        } else {
            "web/$rawPath"
        }
        return try {
            val stream = assets.open(assetPath)
            val mime = guessMimeType(assetPath)
            WebResourceResponse(mime, "utf-8", 200, "OK", corsHeaders, stream)
        } catch (_: Exception) {
            try {
                val fallback = assets.open("web/mobile.html")
                WebResourceResponse("text/html", "utf-8", 200, "OK", corsHeaders, fallback)
            } catch (_: Exception) {
                WebResourceResponse("text/plain", "utf-8", 404, "Not Found", corsHeaders, ByteArrayInputStream(ByteArray(0)))
            }
        }
    }

    private fun guessMimeType(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
            "html" -> "text/html"
            "js", "mjs" -> "text/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "wasm" -> "application/wasm"
            else -> "application/octet-stream"
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
    }

    private fun resolveExtension(uri: Uri): String {
        val name = resolveDisplayName(uri)
        if (!name.isNullOrBlank()) {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext.isNotBlank() && ext.length <= 8) return ext
        }
        val mime = contentResolver.getType(uri)
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "audio"
    }

    private fun copyUriToCache(uri: Uri): File? {
        return try {
            val targetDir = File(cacheDir, "tracks").apply { mkdirs() }
            lastTempTrack?.let { if (it.exists()) it.delete() }
            val ext = resolveExtension(uri)
            val file = File(targetDir, "current_${System.currentTimeMillis()}.$ext")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(file).use { output -> input.copyTo(output) }
            } ?: return null
            lastTempTrack = file
            file
        } catch (_: Exception) {
            null
        }
    }

    private fun loadSavedNcmCookie(): String {
        val prefs = getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
        return prefs.getString("ncm_cookie", "") ?: ""
    }

    private fun loadSavedNcmQuality(): String {
        val prefs = getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
        return prefs.getString("ncm_quality", "lossless") ?: "lossless"
    }

    private fun saveNcmQuality(level: String) {
        val cleaned = level.trim().ifBlank { "lossless" }
        PlatformHttp.ncmQuality = cleaned
        getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
            .edit()
            .putString("ncm_quality", cleaned)
            .apply()
    }

    private fun loadSavedNcmAllowFallback(): Boolean {
        val prefs = getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
        return prefs.getBoolean("ncm_allow_fallback", true)
    }

    private fun saveNcmAllowFallback(enabled: Boolean) {
        PlatformHttp.ncmAllowFallback = enabled
        getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("ncm_allow_fallback", enabled)
            .apply()
    }

    private fun loadSavedNcmAllowTrial(): Boolean {
        val prefs = getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
        return prefs.getBoolean("ncm_allow_trial", true)
    }

    private fun saveNcmAllowTrial(enabled: Boolean) {
        PlatformHttp.ncmAllowTrial = enabled
        getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("ncm_allow_trial", enabled)
            .apply()
    }

    private fun dirStats(dir: File): Pair<Long, Int> {
        if (!dir.exists()) return 0L to 0
        var bytes = 0L
        var count = 0
        dir.walkTopDown().forEach { f ->
            if (f.isFile) {
                bytes += f.length()
                count++
            }
        }
        return bytes to count
    }

    private fun clearDirContents(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
    }

    private fun buildCacheStatsJson(): JSONObject {
        val coversDir = File(cacheDir, "covers")
        val tracksDir = File(cacheDir, "tracks")
        val songsDir = File(cacheDir, "songs")
        val (coverBytes, coverFiles) = dirStats(coversDir)
        val (trackBytes, trackFiles) = dirStats(tracksDir)
        val (songBytes, songFiles) = dirStats(songsDir)
        val (totalBytes, totalFiles) = dirStats(cacheDir)
        val webBytes = (totalBytes - coverBytes - trackBytes - songBytes).coerceAtLeast(0L)
        val webFiles = (totalFiles - coverFiles - trackFiles - songFiles).coerceAtLeast(0)
        return JSONObject().apply {
            put("coverBytes", coverBytes)
            put("coverFiles", coverFiles)
            put("trackBytes", trackBytes)
            put("trackFiles", trackFiles)
            put("songBytes", songBytes)
            put("songFiles", songFiles)
            put("webBytes", webBytes)
            put("webFiles", webFiles)
            put("totalBytes", totalBytes)
        }
    }

    @Suppress("DEPRECATION")
    private fun buildAppInfoJson(): JSONObject {
        val pkgInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo?.longVersionCode ?: 1L
        } else {
            (pkgInfo?.versionCode ?: 1).toLong()
        }
        val meta = playbackService?.getCurrentMetadata()
        return JSONObject().apply {
            put("versionName", pkgInfo?.versionName ?: "0.1.0-alpha")
            put("versionCode", versionCode)
            put("rustEngineLoaded", top.imsyy.splayer.android.audio.NativeAudioEngine.isLoaded)
            put("androidVersion", Build.VERSION.RELEASE ?: "")
            put("sdkInt", Build.VERSION.SDK_INT)
            put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("outputSampleRate", meta?.outputSampleRate ?: 0)
            put("outputChannels", meta?.outputChannels ?: 0)
        }
    }

    private fun saveNcmCookie(raw: String) {
        val cleaned = raw.trim()
        PlatformHttp.ncmCookie = cleaned
        getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
            .edit()
            .putString("ncm_cookie", cleaned)
            .apply()
        evalJs("window.__SPLAYER_NCM_AUTH__ && window.__SPLAYER_NCM_AUTH__(${JSONObject.quote(cleaned)});")
    }

    private fun collectNcmCookies(): String {
        val cm = CookieManager.getInstance()
        val parts = linkedMapOf<String, String>()
        for (domain in listOf("https://music.163.com", "https://y.music.163.com", "https://interface.music.163.com")) {
            val raw = cm.getCookie(domain) ?: continue
            for (seg in raw.split(";")) {
                val pair = seg.trim()
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    if (key.isNotEmpty()) parts[key] = value
                }
            }
        }
        return parts.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openNcmLoginDialog() {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111113"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1C1C1E"))
            val padH = (12 * resources.displayMetrics.density).toInt()
            val padTop = ((safeTopDp.coerceAtLeast(10)) * resources.displayMetrics.density).toInt()
            val padBottom = (10 * resources.displayMetrics.density).toInt()
            setPadding(padH, padTop, padH, padBottom)
        }

        val titleView = TextView(this).apply {
            text = "登录 NCM"
            setTextColor(Color.WHITE)
            textSize = 17f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val checkBtn = Button(this).apply {
            text = "完成"
            setTextColor(Color.parseColor("#FA2D48"))
            setBackgroundColor(Color.TRANSPARENT)
            isAllCaps = false
        }

        val closeBtn = Button(this).apply {
            text = "取消"
            setTextColor(Color.LTGRAY)
            setBackgroundColor(Color.TRANSPARENT)
            isAllCaps = false
        }

        bar.addView(closeBtn)
        bar.addView(titleView)
        bar.addView(checkBtn)

        val loginWebView = WebView(this)
        var captured = false
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(loginWebView, true)

        val tryCapture: (Boolean) -> Unit = { manual ->
            if (!captured) {
                val merged = collectNcmCookies()
                if (merged.contains("MUSIC_U=")) {
                    captured = true
                    saveNcmCookie(merged)
                    dialog.dismiss()
                } else if (manual) {
                    pushError("未检测到登录态（请先完成手机号/验证码登录）")
                }
            }
        }

        val checkRunnable = object : Runnable {
            override fun run() {
                if (!captured && dialog.isShowing) {
                    tryCapture(false)
                    uiHandler.postDelayed(this, 1200L)
                }
            }
        }

        loginWebView.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    tryCapture(false)
                }
            }
            loadUrl("https://y.music.163.com/m/login")
        }

        closeBtn.setOnClickListener { dialog.dismiss() }
        checkBtn.setOnClickListener { tryCapture(true) }
        dialog.setOnDismissListener {
            uiHandler.removeCallbacks(checkRunnable)
            loginWebView.stopLoading()
            loginWebView.destroy()
        }

        root.addView(bar)
        root.addView(loginWebView)
        dialog.setContentView(root)
        dialog.show()
        uiHandler.postDelayed(checkRunnable, 1500L)
    }

    /** 暴露给 WebView 的原生桥接接口 */
    inner class AndroidBridge {

        @JavascriptInterface
        fun getInitialState(): String {
            val obj = JSONObject()
            obj.put("safeTop", safeTopDp)
            obj.put("safeBottom", safeBottomDp)
            obj.put("hasAudioPermission", hasAudioPermission())
            obj.put("ncmLoggedIn", PlatformHttp.ncmCookie.contains("MUSIC_U="))
            obj.put("ncmQuality", PlatformHttp.ncmQuality)
            obj.put("ncmAllowFallback", PlatformHttp.ncmAllowFallback)
            obj.put("ncmAllowTrial", PlatformHttp.ncmAllowTrial)
            obj.put("appInfo", buildAppInfoJson())
            val svc = playbackService
            if (svc != null) {
                obj.put("fadeEnabled", svc.isFadeEnabled())
                obj.put("fadeDuration", svc.getFadeDurationMs())
                obj.put("pauseOnDeviceSwitch", svc.isPauseOnDeviceSwitch())
                obj.put("rememberLastTrack", svc.isRememberLastTrack())
                obj.put("duckOnFocusLoss", svc.isDuckOnFocusLoss())
                obj.put("songCache", svc.songCache.getConfigAndStatsJson())
                svc.getCurrentMetadata()?.let { meta ->
                    val trackJson = meta.toWebJson()
                    val item = svc.getCurrentItem()
                    if (item != null) {
                        trackJson.put("queueItem", item.toJson())
                        svc.getCurrentQualityInfo()?.let { trackJson.put("qualityInfo", it) }
                        val currentCover = trackJson.optString("coverUrl", "")
                        if ((currentCover.isBlank() || currentCover == "null" || currentCover.endsWith("/null")) && item.coverUrl.isNotBlank()) {
                            trackJson.put("coverUrl", item.coverUrl)
                        }
                    }
                    obj.put("track", trackJson)
                }
                obj.put("queue", svc.getQueueJson())
                val displaySnap = svc.getDisplaySnapshot()
                val fft = if (displaySnap.isPlaying && svc.isFftEnabled()) svc.getFft() else null
                obj.put("state", displaySnap.toWebJson(fft))
            }
            return obj.toString()
        }

        @JavascriptInterface
        fun hasAudioPermission(): Boolean = this@MainActivity.hasAudioPermission()

        @JavascriptInterface
        fun requestAudioPermission() {
            uiHandler.post {
                if (this@MainActivity.hasAudioPermission()) {
                    evalJs("window.__SPLAYER_PERMISSION__ && window.__SPLAYER_PERMISSION__(true);")
                    playbackService?.scanLocalMusic { json ->
                        evalJs("window.__SPLAYER_LIBRARY__ && window.__SPLAYER_LIBRARY__($json);")
                    }
                } else {
                    audioPermissionLauncher.launch(requiredAudioPermission())
                }
            }
        }

        @JavascriptInterface
        fun scanLocalMusic() {
            val svc = playbackService ?: return
            svc.scanLocalMusic { json ->
                evalJs("window.__SPLAYER_LIBRARY__ && window.__SPLAYER_LIBRARY__($json);")
            }
        }

        @JavascriptInterface
        fun setQueue(itemsJson: String, startIndex: Int, autoPlay: Boolean) {
            try {
                val arr = JSONArray(itemsJson)
                val list = mutableListOf<QueueItem>()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { list.add(QueueItem.fromJson(it)) }
                }
                playbackService?.setQueue(list, startIndex, autoPlay)
            } catch (e: Exception) {
                pushError("设置播放队列失败: ${e.message}")
            }
        }

        @JavascriptInterface
        fun appendQueueItem(itemJson: String) {
            try {
                val item = QueueItem.fromJson(JSONObject(itemJson))
                playbackService?.appendToQueue(item)
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun playQueueIndex(index: Int) {
            playbackService?.playIndex(index)
        }

        @JavascriptInterface
        fun removeQueueIndex(index: Int) {
            playbackService?.removeQueueIndex(index)
        }

        @JavascriptInterface
        fun clearQueue() {
            playbackService?.clearQueue()
        }

        @JavascriptInterface
        fun setRepeatMode(mode: String) {
            playbackService?.setRepeatMode(mode)
        }

        @JavascriptInterface
        fun setShuffleMode(mode: String) {
            playbackService?.setShuffleMode(mode)
        }

        @JavascriptInterface
        fun next() {
            playbackService?.skipNext(fromAuto = false)
        }

        @JavascriptInterface
        fun prev() {
            playbackService?.skipPrev()
        }

        @JavascriptInterface
        fun play() {
            playbackService?.play()
        }

        @JavascriptInterface
        fun pause() {
            playbackService?.pause()
        }

        @JavascriptInterface
        fun stop() {
            playbackService?.stopPlayback()
        }

        @JavascriptInterface
        fun seek(positionMs: Double) {
            playbackService?.seek(positionMs / 1000.0)
        }

        @JavascriptInterface
        fun loadUrl(url: String) {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return
            val item = QueueItem(
                id = trimmed,
                source = "url",
                title = trimmed.substringAfterLast('/').substringBefore('?').ifBlank { "网络音频" },
                path = trimmed
            )
            playbackService?.setQueue(listOf(item), 0, true)
        }

        @JavascriptInterface
        fun pickAudio() {
            uiHandler.post {
                pickAudioLauncher.launch(arrayOf("audio/*"))
            }
        }

        @JavascriptInterface
        fun pickLyric() {
            uiHandler.post {
                pickLyricLauncher.launch(arrayOf("*/*"))
            }
        }

        @JavascriptInterface
        fun setVolume(volume: Double) {
            playbackService?.setVolume(volume.toFloat())
        }

        @JavascriptInterface
        fun setEqualizerEnabled(enabled: Boolean) {
            playbackService?.setEqualizerEnabled(enabled)
        }

        @JavascriptInterface
        fun setEqualizerBands(bandsJson: String) {
            try {
                val arr = JSONArray(bandsJson)
                val gains = FloatArray(arr.length()) { idx -> arr.optDouble(idx, 0.0).toFloat() }
                playbackService?.setEqualizerBands(gains)
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun setSpeed(speed: Double) {
            playbackService?.setSpeed(speed.toFloat())
        }

        @JavascriptInterface
        fun setPitch(semitones: Int) {
            playbackService?.setPitch(semitones)
        }

        @JavascriptInterface
        fun setNormalizationEnabled(enabled: Boolean) {
            playbackService?.setNormalizationEnabled(enabled)
        }

        @JavascriptInterface
        fun setFftEnabled(enabled: Boolean) {
            playbackService?.setFftEnabled(enabled)
            if (isUiVisible && webReady) {
                uiHandler.post { startPolling() }
            }
        }

        @JavascriptInterface
        fun httpRequestAsync(
            reqId: String,
            url: String,
            method: String,
            headersJson: String,
            body: String
        ) {
            httpExecutor.execute {
                val res = PlatformHttp.request(
                    urlStr = url,
                    method = method,
                    headersJson = headersJson.takeIf { it.isNotBlank() },
                    body = body.takeIf { it.isNotBlank() }
                )
                evalJs(
                    "window.__SPLAYER_HTTP_RESULT__ && window.__SPLAYER_HTTP_RESULT__(${JSONObject.quote(reqId)}, $res);"
                )
            }
        }

        @JavascriptInterface
        fun decryptQrc(hexStr: String): String = PlatformHttp.decryptQrc(hexStr)

        @JavascriptInterface
        fun decryptKrc(base64Str: String): String = PlatformHttp.decryptKrc(base64Str)

        @JavascriptInterface
        fun openNcmLogin() {
            uiHandler.post { openNcmLoginDialog() }
        }

        @JavascriptInterface
        fun setNcmCookie(cookie: String) {
            saveNcmCookie(cookie)
        }

        @JavascriptInterface
        fun getNcmCookie(): String = PlatformHttp.ncmCookie

        @JavascriptInterface
        fun logoutNcm() {
            PlatformHttp.ncmCookie = ""
            getSharedPreferences("splayer_auth", Context.MODE_PRIVATE)
                .edit()
                .remove("ncm_cookie")
                .apply()
            uiHandler.post {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
            }
            evalJs("window.__SPLAYER_NCM_AUTH__ && window.__SPLAYER_NCM_AUTH__(\"\");")
        }

        @JavascriptInterface
        fun setNcmQuality(level: String, reloadCurrent: Boolean) {
            saveNcmQuality(level)
            if (reloadCurrent) {
                playbackService?.reloadCurrentNcm()
            }
        }

        @JavascriptInterface
        fun getNcmQuality(): String = PlatformHttp.ncmQuality

        @JavascriptInterface
        fun setNcmAllowFallback(enabled: Boolean) {
            saveNcmAllowFallback(enabled)
        }

        @JavascriptInterface
        fun getNcmAllowFallback(): Boolean = PlatformHttp.ncmAllowFallback

        @JavascriptInterface
        fun setNcmAllowTrial(enabled: Boolean) {
            saveNcmAllowTrial(enabled)
        }

        @JavascriptInterface
        fun getNcmAllowTrial(): Boolean = PlatformHttp.ncmAllowTrial

        @JavascriptInterface
        fun setFadeConfig(enabled: Boolean, durationMs: Int) {
            playbackService?.setFadeConfig(enabled, durationMs.toLong())
        }

        @JavascriptInterface
        fun setPauseOnDeviceSwitch(enabled: Boolean) {
            playbackService?.setPauseOnDeviceSwitch(enabled)
        }

        @JavascriptInterface
        fun setRememberLastTrack(enabled: Boolean) {
            playbackService?.setRememberLastTrack(enabled)
        }

        @JavascriptInterface
        fun setDuckOnFocusLoss(enabled: Boolean) {
            playbackService?.setDuckOnFocusLoss(enabled)
        }

        @JavascriptInterface
        fun getSongCacheConfig(): String {
            return playbackService?.songCache?.getConfigAndStatsJson()?.toString()
                ?: JSONObject().apply {
                    put("enabled", false)
                    put("sizeLimitMb", 1024)
                    put("strategy", "lru")
                    put("songBytes", 0L)
                    put("songFiles", 0)
                    put("totalPlays", 0)
                    put("uniquePlayedTracks", 0)
                }.toString()
        }

        @JavascriptInterface
        fun setSongCacheConfig(enabled: Boolean, sizeLimitMb: Int, strategy: String): String {
            val svc = playbackService ?: return getSongCacheConfig()
            svc.songCache.updateConfig(enabled, sizeLimitMb, strategy)
            return svc.songCache.getConfigAndStatsJson().toString()
        }

        @JavascriptInterface
        fun getPlayStats(limit: Int): String {
            return playbackService?.songCache?.getPlayStatsPageJson(limit)?.toString()
                ?: JSONObject().apply {
                    put("summary", JSONObject())
                    put("recent", JSONArray())
                    put("topTracks", JSONArray())
                }.toString()
        }

        @JavascriptInterface
        fun getLyricCache(trackKey: String): String {
            return playbackService?.songCache?.getLyricCache(trackKey)?.toString() ?: ""
        }

        @JavascriptInterface
        fun saveLyricCache(
            trackKey: String,
            format: String,
            label: String,
            content: String,
            trans: String,
            roma: String,
        ) {
            playbackService?.songCache?.saveLyricCache(trackKey, format, label, content, trans, roma)
        }

        @JavascriptInterface
        fun isLocalFavorite(trackKey: String): Boolean {
            return playbackService?.songCache?.isLocalFavorite(trackKey) ?: false
        }

        @JavascriptInterface
        fun toggleLocalFavorite(itemJson: String): Boolean {
            val svc = playbackService ?: return false
            return try {
                val item = QueueItem.fromJson(JSONObject(itemJson))
                val liked = svc.songCache.toggleLocalFavorite(item)
                svc.refreshNotification()
                liked
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun getLocalFavorites(): String {
            return playbackService?.songCache?.getLocalFavoritesJson()?.toString() ?: "[]"
        }

        @JavascriptInterface
        fun createLocalPlaylist(name: String): String {
            return playbackService?.songCache?.createLocalPlaylist(name)?.toString() ?: "{}"
        }

        @JavascriptInterface
        fun deleteLocalPlaylist(playlistId: String) {
            playbackService?.songCache?.deleteLocalPlaylist(playlistId)
        }

        @JavascriptInterface
        fun getLocalPlaylists(): String {
            return playbackService?.songCache?.getLocalPlaylistsJson()?.toString() ?: "[]"
        }

        @JavascriptInterface
        fun addTrackToLocalPlaylist(playlistId: String, itemJson: String) {
            try {
                val item = QueueItem.fromJson(JSONObject(itemJson))
                playbackService?.songCache?.addTrackToLocalPlaylist(playlistId, item)
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun removeTrackFromLocalPlaylist(playlistId: String, trackKey: String) {
            playbackService?.songCache?.removeTrackFromLocalPlaylist(playlistId, trackKey)
        }

        @JavascriptInterface
        fun getLocalPlaylistTracks(playlistId: String): String {
            return playbackService?.songCache?.getLocalPlaylistTracksJson(playlistId)?.toString() ?: "[]"
        }

        @JavascriptInterface
        fun enqueueDownload(itemJson: String) {
            try {
                val item = QueueItem.fromJson(JSONObject(itemJson))
                playbackService?.downloadManager?.enqueue(item)
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun cancelDownload(taskId: String) {
            playbackService?.downloadManager?.cancel(taskId)
        }

        @JavascriptInterface
        fun deleteDownload(taskId: String) {
            playbackService?.downloadManager?.delete(taskId)
        }

        @JavascriptInterface
        fun getDownloads(): String {
            return playbackService?.downloadManager?.getAllJson()?.toString() ?: "[]"
        }

        @JavascriptInterface
        fun getCacheStats(): String = buildCacheStatsJson().toString()

        @JavascriptInterface
        fun clearCache(target: String): String {
            val clearWebViewSync = {
                val latch = CountDownLatch(1)
                uiHandler.post {
                    try {
                        if (!isDestroyed) webView.clearCache(true)
                    } finally {
                        latch.countDown()
                    }
                }
                runCatching { latch.await(1500L, TimeUnit.MILLISECONDS) }
            }
            when (target.lowercase()) {
                "covers" -> clearDirContents(File(cacheDir, "covers"))
                "tracks" -> {
                    lastTempTrack = null
                    clearDirContents(File(cacheDir, "tracks"))
                }
                "songs" -> playbackService?.songCache?.clearAll()
                "lyrics" -> playbackService?.songCache?.clearLyricCache()
                "webview" -> clearWebViewSync()
                "all" -> {
                    lastTempTrack = null
                    clearDirContents(File(cacheDir, "covers"))
                    clearDirContents(File(cacheDir, "tracks"))
                    playbackService?.songCache?.clearAll()
                    playbackService?.songCache?.clearLyricCache()
                    clearWebViewSync()
                }
            }
            return buildCacheStatsJson().toString()
        }

        @JavascriptInterface
        fun getAppInfo(): String = buildAppInfoJson().toString()

        /** 触发轻量触感震动反馈（无需额外震动权限） */
        @JavascriptInterface
        fun hapticFeedback(kind: String) {
            uiHandler.post {
                val constant = when (kind) {
                    "confirm" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        HapticFeedbackConstants.CONFIRM
                    } else {
                        HapticFeedbackConstants.VIRTUAL_KEY
                    }
                    "tap" -> HapticFeedbackConstants.VIRTUAL_KEY
                    else -> HapticFeedbackConstants.CLOCK_TICK
                }
                runCatching {
                    webView.performHapticFeedback(
                        constant,
                        HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                    )
                }
            }
        }
    }
}
