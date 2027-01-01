package top.imsyy.splayer.android

import android.Manifest
import android.annotation.SuppressLint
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
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import top.imsyy.splayer.android.audio.TrackMetadata
import top.imsyy.splayer.android.service.PlaybackService
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

/**
 * 托管原版 Vue 3 + AMLL 逐字歌词界面的全屏 WebView 容器，通过 JS Bridge 连接后台 Rust 音频引擎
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

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as PlaybackService.LocalBinder
            playbackService = binder.getService()
            serviceBound = true
            pushCurrentTrackAndState()
            if (isUiVisible) {
                startPolling()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            playbackService = null
        }
    }

    private val pickAudioLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            val localFile = copyUriToCache(uri)
            if (localFile != null) {
                loadSource(localFile.absolutePath)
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

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pollRunnable = object : Runnable {
        override fun run() {
            val svc = playbackService
            var nextDelay = 1000L
            if (svc != null && isUiVisible && webReady) {
                val snap = svc.getSnapshot()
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
        requestNotificationPermissionIfNeeded()

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0D12"))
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
        if (serviceBound) {
            unbindService(connection)
            serviceBound = false
        }
        webView.removeJavascriptInterface("SPlayerAndroid")
        webView.destroy()
        super.onDestroy()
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
        svc.getCurrentMetadata()?.let { pushTrack(it) }
        val snap = svc.getSnapshot()
        val fft = if (snap.isPlaying && svc.isFftEnabled()) svc.getFft() else null
        evalJs("window.__SPLAYER_STATE__ && window.__SPLAYER_STATE__(${snap.toWebJson(fft)});")
    }

    private fun pushTrack(meta: TrackMetadata) {
        evalJs("window.__SPLAYER_TRACK__ && window.__SPLAYER_TRACK__(${meta.toWebJson()});")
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

    private fun loadSource(source: String) {
        val svc = playbackService ?: run {
            pushError("播放服务尚未就绪")
            return
        }
        val trimmed = source.trim()
        if (trimmed.isEmpty()) {
            pushError("请先选择本地文件或输入音频 URL")
            return
        }
        svc.load(trimmed, true) { meta ->
            pushTrack(meta)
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

        // 映射封面缓存目录，避免 WebGL 流体背景触发 CORS 污染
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
            // SPA 回退到入口 HTML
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

    /** 暴露给 WebView 的原生桥接接口 */
    inner class AndroidBridge {

        @JavascriptInterface
        fun getInitialState(): String {
            val obj = JSONObject()
            obj.put("safeTop", safeTopDp)
            obj.put("safeBottom", safeBottomDp)
            val svc = playbackService
            if (svc != null) {
                svc.getCurrentMetadata()?.let { obj.put("track", it.toWebJson()) }
                val snap = svc.getSnapshot()
                val fft = if (snap.isPlaying && svc.isFftEnabled()) svc.getFft() else null
                obj.put("state", snap.toWebJson(fft))
            }
            return obj.toString()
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
            loadSource(url)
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
    }
}
