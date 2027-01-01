package top.imsyy.splayer.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.LruCache
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import top.imsyy.splayer.android.MainActivity
import top.imsyy.splayer.android.R
import top.imsyy.splayer.android.audio.NativeAudioEngine
import top.imsyy.splayer.android.audio.PlayerSnapshot
import top.imsyy.splayer.android.audio.TrackMetadata
import top.imsyy.splayer.android.audio.optStr
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * 播放队列项（支持本地文件路径与 NCM / QM / KG 在线曲目）
 */
data class QueueItem(
    val id: String,
    val source: String, // "local" | "ncm" | "qm" | "kg" | "url"
    val title: String,
    val artist: String = "",
    val album: String = "",
    val duration: Double = 0.0,
    val path: String = "",
    val coverUrl: String = "",
    val coverFileName: String = "",
    val codec: String = "",
    val sampleRate: Int = 0,
    val bitsPerSample: Int = 0,
    val songId: String = "",
    val songMid: String = "",
    val songHash: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("source", source)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("duration", duration)
        put("path", path)
        put("coverUrl", coverUrl.ifBlank {
            if (coverFileName.isNotBlank()) "https://splayer.local/covers/$coverFileName" else ""
        })
        put("coverFileName", coverFileName)
        put("codec", codec)
        put("sampleRate", sampleRate)
        put("bitsPerSample", bitsPerSample)
        put("songId", songId)
        put("songMid", songMid)
        put("songHash", songHash)
    }

    companion object {
        fun fromJson(obj: JSONObject): QueueItem = QueueItem(
            id = obj.optStr("id").ifBlank { obj.optStr("path").ifBlank { obj.optStr("songId") } },
            source = obj.optStr("source", "local"),
            title = obj.optStr("title", "未知曲目"),
            artist = obj.optStr("artist", ""),
            album = obj.optStr("album", ""),
            duration = obj.optDouble("duration", 0.0),
            path = obj.optStr("path", ""),
            coverUrl = obj.optStr("coverUrl", ""),
            coverFileName = obj.optStr("coverFileName", ""),
            codec = obj.optStr("codec", ""),
            sampleRate = obj.optInt("sampleRate", 0),
            bitsPerSample = obj.optInt("bitsPerSample", 0),
            songId = obj.optStr("songId", ""),
            songMid = obj.optStr("songMid", ""),
            songHash = obj.optStr("songHash", ""),
        )
    }
}

/**
 * 托管 Rust 音频引擎的前台播放服务：
 * 负责 MediaSession、通知栏上一曲/播放暂停/下一曲、音频焦点、耳机拔出暂停、播放队列与后台自动连播
 */
class PlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val engineHandle = AtomicLong(0L)
    private val isAdvancing = AtomicBoolean(false)
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    lateinit var songCache: SongCacheManager
        private set
    lateinit var downloadManager: DownloadManager
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val coverBitmapCache = LruCache<String, Bitmap>(16)

    // 精确收听时长统计（回写至 play_history.listened_ms）
    @Volatile
    private var currentPlayRowId: Long = -1L

    @Volatile
    private var playSegmentStartMs: Long = 0L

    @Volatile
    private var accumulatedListenedMs: Long = 0L

    // 耳机线控单/双/三击判定
    private var headsetClickCount = 0
    private val headsetClickRunnable = Runnable {
        val clicks = headsetClickCount
        headsetClickCount = 0
        when (clicks) {
            1 -> if (getSnapshot().isPlaying) pause() else play()
            2 -> skipNext(fromAuto = false)
            else -> if (clicks >= 3) skipPrev()
        }
    }

    @Volatile
    private var currentMetadata: TrackMetadata? = null

    @Volatile
    private var currentItem: QueueItem? = null

    @Volatile
    private var currentQualityInfo: JSONObject? = null

    @Volatile
    private var userVolume: Float = 1.0f

    @Volatile
    private var fftEnabled: Boolean = false
    private var noisyReceiverRegistered = false

    // 持久化播放设置
    @Volatile
    private var fadeEnabled: Boolean = true

    @Volatile
    private var fadeDurationMs: Long = 60L

    @Volatile
    private var pauseOnDeviceSwitch: Boolean = true

    @Volatile
    private var rememberLastTrack: Boolean = true

    @Volatile
    private var duckOnFocusLoss: Boolean = true

    // 上次退出时保存的待续播进度（秒），仅在首次点击播放时加载使用
    @Volatile
    private var pendingResumePositionSec: Double? = null

    // 播放队列状态（由 service 权威持有，保障锁屏/后台自动切歌）
    private val queueLock = Any()
    private val queue = mutableListOf<QueueItem>()

    @Volatile
    private var currentIndex: Int = -1

    @Volatile
    private var repeatMode: String = "list" // "list" | "one" | "off"

    @Volatile
    private var shuffleMode: String = "off" // "off" | "on"

    // 回调至 Activity/WebView
    var onTrackChanged: ((TrackMetadata, QueueItem?) -> Unit)? = null
    var onQueueChanged: ((JSONObject) -> Unit)? = null
    var onStateChanged: ((PlayerSnapshot) -> Unit)? = null
    var onLikeToggled: ((QueueItem, Boolean) -> Unit)? = null
    var onDownloadsChanged: ((JSONArray) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && pauseOnDeviceSwitch) {
                pause()
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            AudioManager.AUDIOFOCUS_GAIN -> {
                val handle = engineHandle.get()
                if (handle != 0L) {
                    NativeAudioEngine.nativeSetVolume(handle, userVolume)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (duckOnFocusLoss) {
                    val handle = engineHandle.get()
                    if (handle != 0L) {
                        NativeAudioEngine.nativeSetVolume(handle, userVolume * 0.3f)
                    }
                } else {
                    pause()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        songCache = SongCacheManager(this)
        downloadManager = DownloadManager(this, songCache).apply {
            onChanged = { list -> onDownloadsChanged?.invoke(list) }
        }
        loadServiceSettings()
        createNotificationChannel()

        if (NativeAudioEngine.isLoaded) {
            NativeAudioEngine.nativeInit(applicationContext)
            val created = NativeAudioEngine.nativeCreate()
            engineHandle.set(created)
            if (created != 0L) {
                val coverDir = File(cacheDir, "covers").apply { mkdirs() }
                NativeAudioEngine.nativeSetCoverCacheDir(created, coverDir.absolutePath)
                applyFadeConfig()
            }
        }

        if (rememberLastTrack) {
            restorePlaybackState()
        }

        mediaSession = MediaSessionCompat(this, "SPlayerNextSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = stopPlayback()
                override fun onSeekTo(pos: Long) = seek(pos / 1000.0)
                override fun onSkipToNext() = skipNext(fromAuto = false)
                override fun onSkipToPrevious() = skipPrev()
                override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                    val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonEvent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonEvent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (event != null &&
                        (event.keyCode == KeyEvent.KEYCODE_HEADSETHOOK || event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) &&
                        event.action == KeyEvent.ACTION_DOWN &&
                        event.repeatCount == 0
                    ) {
                        headsetClickCount++
                        mainHandler.removeCallbacks(headsetClickRunnable)
                        mainHandler.postDelayed(headsetClickRunnable, 420L)
                        return true
                    }
                    return super.onMediaButtonEvent(mediaButtonEvent)
                }
            })
            isActive = true
        }

        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        noisyReceiverRegistered = true

        startEndWatcher()
    }

    private fun startEndWatcher() {
        scope.launch {
            while (isActive) {
                delay(1000L)
                val handle = engineHandle.get()
                if (handle == 0L || isAdvancing.get()) continue
                val snap = getSnapshot()
                if (snap.isFinished && snap.state == "playing") {
                    if (isAdvancing.compareAndSet(false, true)) {
                        try {
                            handleTrackEnded()
                        } finally {
                            isAdvancing.set(false)
                        }
                    }
                }
            }
        }
    }

    private fun handleTrackEnded() {
        if (repeatMode == "one") {
            val item = currentItem
            if (item != null) {
                playQueueItemInternal(item)
                return
            }
            seek(0.0)
            play()
            return
        }
        skipNext(fromAuto = true)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                if (getSnapshot().isPlaying) pause() else play()
            }
            ACTION_PREV -> skipPrev()
            ACTION_NEXT -> skipNext(fromAuto = false)
            ACTION_LIKE -> toggleCurrentLike()
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        flushListenedTime()
        savePlaybackState()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        flushListenedTime()
        savePlaybackState()
        mainHandler.removeCallbacks(headsetClickRunnable)
        if (noisyReceiverRegistered) {
            unregisterReceiver(noisyReceiver)
            noisyReceiverRegistered = false
        }
        abandonAudioFocus()
        mediaSession.isActive = false
        mediaSession.release()
        val handle = engineHandle.getAndSet(0L)
        if (handle != 0L) {
            NativeAudioEngine.nativeDestroy(handle)
        }
        downloadManager.release()
        songCache.release()
        scope.cancel()
        super.onDestroy()
    }

    fun setQueue(items: List<QueueItem>, startIndex: Int, autoPlay: Boolean = true) {
        synchronized(queueLock) {
            queue.clear()
            queue.addAll(items)
            currentIndex = if (items.isEmpty()) -1 else startIndex.coerceIn(0, items.lastIndex)
        }
        notifyQueueChanged()
        val target = synchronized(queueLock) {
            if (currentIndex in queue.indices) queue[currentIndex] else null
        }
        if (target != null && autoPlay) {
            scope.launch { playQueueItemInternal(target) }
        }
    }

    fun appendToQueue(item: QueueItem) {
        synchronized(queueLock) {
            queue.add(item)
            if (currentIndex == -1) currentIndex = 0
        }
        notifyQueueChanged()
    }

    fun playIndex(index: Int) {
        val target = synchronized(queueLock) {
            if (index !in queue.indices) return
            currentIndex = index
            queue[index]
        }
        notifyQueueChanged()
        scope.launch { playQueueItemInternal(target) }
    }

    fun removeQueueIndex(index: Int) {
        synchronized(queueLock) {
            if (index !in queue.indices) return
            queue.removeAt(index)
            when {
                queue.isEmpty() -> currentIndex = -1
                index < currentIndex -> currentIndex--
                currentIndex >= queue.size -> currentIndex = queue.lastIndex
                else -> Unit
            }
        }
        notifyQueueChanged()
    }

    fun clearQueue() {
        synchronized(queueLock) {
            queue.clear()
            currentIndex = -1
        }
        currentItem = null
        currentMetadata = null
        currentQualityInfo = null
        pendingResumePositionSec = null
        clearSavedPlaybackState()
        notifyQueueChanged()
    }

    fun setRepeatMode(mode: String) {
        repeatMode = when (mode) {
            "one", "off", "list" -> mode
            else -> "list"
        }
        notifyQueueChanged()
    }

    fun setShuffleMode(mode: String) {
        shuffleMode = if (mode == "on") "on" else "off"
        notifyQueueChanged()
    }

    fun getQueueJson(): JSONObject {
        val arr = JSONArray()
        val idx: Int
        synchronized(queueLock) {
            idx = currentIndex
            for (item in queue) arr.put(item.toJson())
        }
        return JSONObject().apply {
            put("items", arr)
            put("currentIndex", idx)
            put("repeatMode", repeatMode)
            put("shuffleMode", shuffleMode)
        }
    }

    private fun notifyQueueChanged() {
        onQueueChanged?.invoke(getQueueJson())
    }

    fun skipNext(fromAuto: Boolean = false) {
        val target: QueueItem? = synchronized(queueLock) {
            if (queue.isEmpty()) return@synchronized null
            val nextIdx = if (shuffleMode == "on" && queue.size > 1) {
                var candidate = Random.nextInt(queue.size)
                if (candidate == currentIndex) candidate = (candidate + 1) % queue.size
                candidate
            } else {
                val raw = currentIndex + 1
                if (raw >= queue.size) {
                    if (fromAuto && repeatMode == "off") return@synchronized null
                    0
                } else {
                    raw
                }
            }
            currentIndex = nextIdx
            queue[nextIdx]
        }
        if (target == null) {
            pause()
            return
        }
        notifyQueueChanged()
        scope.launch { playQueueItemInternal(target) }
    }

    fun skipPrev() {
        val snap = getSnapshot()
        if (snap.position > 5.0) {
            seek(0.0)
            return
        }
        val target: QueueItem? = synchronized(queueLock) {
            if (queue.isEmpty()) return@synchronized null
            val prevIdx = if (currentIndex <= 0) queue.lastIndex else currentIndex - 1
            currentIndex = prevIdx
            queue[prevIdx]
        }
        if (target != null) {
            notifyQueueChanged()
            scope.launch { playQueueItemInternal(target) }
        }
    }

    private fun playQueueItemInternal(item: QueueItem, startPosSec: Double? = null) {
        val handle = engineHandle.get()
        if (handle == 0L) {
            val detail = NativeAudioEngine.loadError?.let { ": $it" } ?: ""
            onError?.invoke("Rust 音频引擎初始化失败$detail")
            return
        }
        flushListenedTime()
        currentPlayRowId = -1L
        accumulatedListenedMs = 0L
        playSegmentStartMs = 0L
        currentItem = item
        pendingResumePositionSec = null
        var resolvedInfo: ResolvedPlayUrl? = null
        var usedCacheKey: String? = null
        var usedCacheFilename: String? = null
        var pendingDownloadKey: String? = null
        var usedOfflineDownload = false
        val isOnlineSource = item.source.lowercase() in setOf("ncm", "qm", "kg") && !item.path.startsWith("http")

        var resolvedSource = when {
            !isOnlineSource -> item.path
            else -> {
                val downloadedPath = downloadManager.findDownloadedPath(item)
                if (downloadedPath != null) {
                    usedOfflineDownload = true
                    resolvedInfo = ResolvedPlayUrl(
                        url = downloadedPath,
                        requestedLevel = PlatformHttp.ncmQuality,
                        actualLevel = PlatformHttp.ncmQuality,
                        size = File(downloadedPath).length(),
                        source = "download",
                    )
                    downloadedPath
                } else {
                    val cacheKey = songCache.cacheKeyFor(item, PlatformHttp.ncmQuality)
                    val hit = songCache.lookup(cacheKey)
                    if (hit != null) {
                        usedCacheKey = hit.cacheKey
                        usedCacheFilename = hit.filename
                        resolvedInfo = hit.qualityInfo
                        hit.filePath
                    } else {
                        val info = PlatformHttp.resolveOnlinePlayInfo(
                            item.source,
                            item.songId,
                            item.songMid,
                            item.songHash
                        )
                        resolvedInfo = info
                        pendingDownloadKey = cacheKey
                        info.url
                    }
                }
            }
        }

        if (resolvedSource.isBlank()) {
            val msg = resolvedInfo?.error?.takeIf { it.isNotBlank() }
                ?: "无法获取「${item.title}」的播放链接（可能为 VIP 或无版权）"
            onError?.invoke(msg)
            onTrackChanged?.invoke(TrackMetadata(ok = false, error = msg), item)
            return
        }

        requestAudioFocus()
        if (usedCacheFilename != null) {
            songCache.pinnedFilename = usedCacheFilename
        }
        var raw = NativeAudioEngine.nativeLoad(handle, resolvedSource, true)
        var parsed = TrackMetadata.fromJson(raw)

        // 若本地缓存损坏导致解码失败，自动清理并回退到在线直链重试一次
        if (!parsed.ok && usedCacheKey != null) {
            songCache.pinnedFilename = null
            songCache.invalidate(usedCacheKey)
            usedCacheKey = null
            val retryInfo = PlatformHttp.resolveOnlinePlayInfo(
                item.source,
                item.songId,
                item.songMid,
                item.songHash
            )
            if (retryInfo.url.isNotBlank()) {
                resolvedInfo = retryInfo
                resolvedSource = retryInfo.url
                pendingDownloadKey = songCache.cacheKeyFor(item, PlatformHttp.ncmQuality)
                raw = NativeAudioEngine.nativeLoad(handle, resolvedSource, true)
                parsed = TrackMetadata.fromJson(raw)
            }
        }

        if (!parsed.ok) {
            songCache.pinnedFilename = null
            onError?.invoke(parsed.error ?: "加载失败")
            onTrackChanged?.invoke(parsed, item)
            return
        }

        if (usedCacheKey == null) {
            songCache.pinnedFilename = null
        }
        currentQualityInfo = resolvedInfo?.toJson()
        if (startPosSec != null && startPosSec > 1.0) {
            NativeAudioEngine.nativeSeek(handle, startPosSec)
        }

        // 记录真实播放次数与时间（对齐上游 play_history）
        currentPlayRowId = songCache.recordPlay(item)
        accumulatedListenedMs = 0L
        playSegmentStartMs = System.currentTimeMillis()

        // 缓存未命中且非离线下载文件时在后台异步落盘
        val dlKey = pendingDownloadKey
        val dlInfo = resolvedInfo
        if (!usedOfflineDownload && dlKey != null && dlInfo != null) {
            songCache.scheduleDownload(item, dlKey, dlInfo)
        }

        // 用队列项信息兜底在线流缺失或为 null 的标签/封面
        val cleanTitle = parsed.title.takeIf { it.isNotBlank() && it != "null" && it != "未知曲目" }
        val cleanArtist = parsed.artist.takeIf { it.isNotBlank() && it != "null" && it != "未知歌手" }
        val cleanAlbum = parsed.album.takeIf { it.isNotBlank() && it != "null" }
        val cleanCoverFile = parsed.coverFileName?.takeIf { it.isNotBlank() && it != "null" }
        val isOnline = item.source.lowercase() in setOf("ncm", "qm", "kg")
        val merged = parsed.copy(
            title = if (isOnline && item.title.isNotBlank()) item.title else (cleanTitle ?: item.title.ifBlank { "未知曲目" }),
            artist = if (isOnline && item.artist.isNotBlank()) item.artist else (cleanArtist ?: item.artist.ifBlank { "未知歌手" }),
            album = if (isOnline && item.album.isNotBlank()) item.album else (cleanAlbum ?: item.album),
            coverFileName = if (isOnline) cleanCoverFile else (cleanCoverFile ?: item.coverFileName.takeIf { it.isNotBlank() }),
            duration = if (parsed.duration > 0.0) parsed.duration else item.duration,
        )
        currentMetadata = merged
        savePlaybackState(startPosSec ?: 0.0)
        updateMediaSessionMetadata(merged)
        updatePlaybackState()
        promoteForeground(buildNotification(merged, true))
        if (merged.coverPath.isNullOrBlank() && item.coverUrl.startsWith("http")) {
            loadOnlineCoverForNotification(item.coverUrl, merged, true)
        }
        onTrackChanged?.invoke(merged, item)
    }

    fun load(source: String, autoPlay: Boolean = true, onResult: (TrackMetadata) -> Unit) {
        val handle = engineHandle.get()
        if (handle == 0L) {
            val detail = NativeAudioEngine.loadError?.let { ": $it" } ?: ""
            onResult(TrackMetadata(ok = false, error = "Rust 音频引擎初始化失败$detail"))
            return
        }
        scope.launch {
            if (autoPlay) requestAudioFocus()
            val raw = NativeAudioEngine.nativeLoad(handle, source, autoPlay)
            val meta = TrackMetadata.fromJson(raw)
            if (meta.ok) {
                currentMetadata = meta
                updateMediaSessionMetadata(meta)
                updatePlaybackState()
                promoteForeground(buildNotification(meta, autoPlay))
                onTrackChanged?.invoke(meta, currentItem)
            }
            onResult(meta)
        }
    }

    private fun pushStateSnapshot(): PlayerSnapshot {
        val snap = getSnapshot()
        onStateChanged?.invoke(snap)
        return snap
    }

    /** 切换 NCM 音质后按原进度热重载当前曲目（优先命中对应档位本地缓存） */
    fun reloadCurrentNcm() {
        val item = currentItem ?: return
        if (!item.source.equals("ncm", ignoreCase = true)) return
        val handle = engineHandle.get()
        if (handle == 0L) return
        val snap = getSnapshot()
        val resumePos = snap.position.coerceAtLeast(0.0)
        val wasPlaying = snap.isPlaying
        scope.launch {
            val cacheKey = songCache.cacheKeyFor(item, PlatformHttp.ncmQuality)
            val hit = songCache.lookup(cacheKey)
            val info: ResolvedPlayUrl
            val loadSource: String
            if (hit != null) {
                info = hit.qualityInfo
                loadSource = hit.filePath
                songCache.pinnedFilename = hit.filename
            } else {
                info = PlatformHttp.resolveOnlinePlayInfo("ncm", item.songId, item.songMid, item.songHash)
                if (info.url.isBlank()) {
                    onError?.invoke(info.error.ifBlank { "切换音质失败，未能获取播放链接" })
                    return@launch
                }
                loadSource = info.url
            }
            val raw = NativeAudioEngine.nativeLoad(handle, loadSource, wasPlaying)
            val parsed = TrackMetadata.fromJson(raw)
            if (!parsed.ok) {
                if (hit != null) songCache.invalidate(hit.cacheKey)
                songCache.pinnedFilename = null
                onError?.invoke(parsed.error ?: "切换音质失败")
                return@launch
            }
            if (hit == null) {
                songCache.pinnedFilename = null
                songCache.scheduleDownload(item, cacheKey, info)
            }
            if (resumePos > 1.0) {
                NativeAudioEngine.nativeSeek(handle, resumePos)
            }
            currentQualityInfo = info.toJson()
            val merged = parsed.copy(
                title = item.title.ifBlank { parsed.title },
                artist = item.artist.ifBlank { parsed.artist },
                album = item.album.ifBlank { parsed.album },
                coverFileName = parsed.coverFileName?.takeIf { it.isNotBlank() && it != "null" },
                duration = if (parsed.duration > 0.0) parsed.duration else item.duration,
            )
            currentMetadata = merged
            updateMediaSessionMetadata(merged)
            updatePlaybackState()
            pushStateSnapshot()
            onTrackChanged?.invoke(merged, item)
        }
    }

    fun play() {
        val handle = engineHandle.get()
        if (handle == 0L) return
        val snap = getSnapshot()
        val savedItem = currentItem
        val resumePos = pendingResumePositionSec
        if (snap.state == "idle" && savedItem != null) {
            scope.launch { playQueueItemInternal(savedItem, resumePos) }
            return
        }
        scope.launch {
            requestAudioFocus()
            val ok = NativeAudioEngine.nativePlay(handle)
            if (ok && playSegmentStartMs == 0L) {
                playSegmentStartMs = System.currentTimeMillis()
            }
            pushStateSnapshot()
            updatePlaybackState()
            if (ok) {
                currentMetadata?.let { promoteForeground(buildNotification(it, true)) }
            }
        }
    }

    fun pause() {
        val handle = engineHandle.get()
        if (handle == 0L) return
        flushListenedTime()
        scope.launch {
            NativeAudioEngine.nativePause(handle)
            val snap = pushStateSnapshot()
            savePlaybackState(snap.position)
            updatePlaybackState()
            currentMetadata?.let {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(it, false))
            }
        }
    }

    fun stopPlayback() {
        val handle = engineHandle.get()
        if (handle == 0L) return
        flushListenedTime()
        scope.launch {
            val pos = getSnapshot().position
            savePlaybackState(pos)
            NativeAudioEngine.nativeStop(handle)
            abandonAudioFocus()
            pushStateSnapshot()
            updatePlaybackState()
            ServiceCompat.stopForeground(this@PlaybackService, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private fun flushListenedTime() {
        val start = playSegmentStartMs
        if (start > 0L) {
            val delta = (System.currentTimeMillis() - start).coerceAtLeast(0L)
            accumulatedListenedMs += delta
            playSegmentStartMs = 0L
        }
        val rowId = currentPlayRowId
        val total = accumulatedListenedMs
        if (rowId > 0L && total > 0L) {
            songCache.updatePlayListenedMs(rowId, total)
        }
    }

    /** 切换当前播放曲目的红心收藏状态并刷新通知栏图标 */
    fun toggleCurrentLike() {
        val item = currentItem ?: return
        val liked = songCache.toggleLocalFavorite(item)
        refreshNotification()
        onLikeToggled?.invoke(item, liked)
    }

    /** 主动刷新通知栏（用于喜欢状态变更或在线封面下载完成后更新） */
    fun refreshNotification() {
        val meta = currentMetadata ?: return
        val isPlaying = getSnapshot().isPlaying
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(meta, isPlaying))
    }

    fun seek(positionSec: Double) {
        val handle = engineHandle.get()
        if (handle == 0L) return
        val clamped = positionSec.coerceAtLeast(0.0)
        val snap = getSnapshot()
        if (snap.state == "idle" && currentItem != null) {
            pendingResumePositionSec = clamped
            savePlaybackState(clamped)
            onStateChanged?.invoke(getDisplaySnapshot())
            return
        }
        scope.launch {
            NativeAudioEngine.nativeSeek(handle, clamped)
            val updated = pushStateSnapshot()
            if (!updated.isPlaying) {
                savePlaybackState(clamped)
            }
            updatePlaybackState()
        }
    }

    fun setVolume(volume: Float) {
        userVolume = volume.coerceIn(0f, 1f)
        val handle = engineHandle.get()
        if (handle != 0L) {
            NativeAudioEngine.nativeSetVolume(handle, userVolume)
        }
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        val handle = engineHandle.get()
        if (handle != 0L) {
            NativeAudioEngine.nativeSetEqualizerEnabled(handle, enabled)
        }
    }

    fun setEqualizerBands(bands: FloatArray) {
        val handle = engineHandle.get()
        if (handle != 0L) {
            NativeAudioEngine.nativeSetEqualizerBands(handle, bands)
        }
    }

    fun setSpeed(speed: Float) {
        val handle = engineHandle.get()
        if (handle != 0L) {
            NativeAudioEngine.nativeSetSpeed(handle, speed.coerceIn(0.5f, 2.0f))
        }
    }

    fun setPitch(semitones: Int) {
        val handle = engineHandle.get()
        if (handle != 0L) {
            NativeAudioEngine.nativeSetPitch(handle, semitones.coerceIn(-12, 12))
        }
    }

    fun setNormalizationEnabled(enabled: Boolean) {
        val handle = engineHandle.get()
        if (handle != 0L) {
            NativeAudioEngine.nativeSetNormalizationEnabled(handle, enabled)
        }
    }

    fun setFftEnabled(enabled: Boolean) {
        fftEnabled = enabled
        val handle = engineHandle.get()
        if (handle != 0L) {
            NativeAudioEngine.nativeSetFftEnabled(handle, enabled)
        }
    }

    fun isFftEnabled(): Boolean = fftEnabled

    private fun loadServiceSettings() {
        val prefs = getSharedPreferences("splayer_settings", Context.MODE_PRIVATE)
        fadeEnabled = prefs.getBoolean("fade_enabled", true)
        fadeDurationMs = prefs.getLong("fade_duration_ms", 60L).coerceIn(0L, 600L)
        pauseOnDeviceSwitch = prefs.getBoolean("pause_on_device_switch", true)
        rememberLastTrack = prefs.getBoolean("remember_last_track", true)
        duckOnFocusLoss = prefs.getBoolean("duck_on_focus_loss", true)
    }

    private fun applyFadeConfig() {
        val handle = engineHandle.get()
        if (handle != 0L) {
            val effectiveMs = if (fadeEnabled) fadeDurationMs.coerceIn(0L, 600L) else 0L
            NativeAudioEngine.nativeSetFadeDuration(handle, effectiveMs)
        }
    }

    /** 设置淡入淡出开关与时长（毫秒） */
    fun setFadeConfig(enabled: Boolean, durationMs: Long) {
        fadeEnabled = enabled
        fadeDurationMs = durationMs.coerceIn(0L, 600L)
        getSharedPreferences("splayer_settings", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("fade_enabled", fadeEnabled)
            .putLong("fade_duration_ms", fadeDurationMs)
            .apply()
        applyFadeConfig()
    }

    fun isFadeEnabled(): Boolean = fadeEnabled
    fun getFadeDurationMs(): Long = fadeDurationMs

    /** 设置耳机/蓝牙断开时是否自动暂停 */
    fun setPauseOnDeviceSwitch(enabled: Boolean) {
        pauseOnDeviceSwitch = enabled
        getSharedPreferences("splayer_settings", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("pause_on_device_switch", enabled)
            .apply()
    }

    fun isPauseOnDeviceSwitch(): Boolean = pauseOnDeviceSwitch

    /** 设置是否记住上次播放曲目与进度 */
    fun setRememberLastTrack(enabled: Boolean) {
        rememberLastTrack = enabled
        getSharedPreferences("splayer_settings", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("remember_last_track", enabled)
            .apply()
        if (!enabled) {
            clearSavedPlaybackState()
        } else {
            savePlaybackState()
        }
    }

    fun isRememberLastTrack(): Boolean = rememberLastTrack

    /** 设置短暂丢失音频焦点时是否降低音量而非暂停 */
    fun setDuckOnFocusLoss(enabled: Boolean) {
        duckOnFocusLoss = enabled
        getSharedPreferences("splayer_settings", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("duck_on_focus_loss", enabled)
            .apply()
    }

    fun isDuckOnFocusLoss(): Boolean = duckOnFocusLoss

    fun getPendingResumePositionSec(): Double? = pendingResumePositionSec

    private fun savePlaybackState(positionOverrideSec: Double? = null) {
        if (!rememberLastTrack) return
        val item = currentItem ?: return
        try {
            val arr = JSONArray()
            val idx: Int
            synchronized(queueLock) {
                idx = currentIndex
                val maxItems = queue.size.coerceAtMost(200)
                for (i in 0 until maxItems) {
                    arr.put(queue[i].toJson())
                }
            }
            val posSec = (positionOverrideSec ?: getSnapshot().position).coerceAtLeast(0.0)
            getSharedPreferences("splayer_playback", Context.MODE_PRIVATE)
                .edit()
                .putString("queue_json", arr.toString())
                .putInt("current_index", idx)
                .putString("current_item_json", item.toJson().toString())
                .putLong("position_ms", (posSec * 1000.0).toLong())
                .putString("repeat_mode", repeatMode)
                .putString("shuffle_mode", shuffleMode)
                .apply()
        } catch (_: Exception) {
            // 忽略序列化异常，避免影响播放
        }
    }

    private fun restorePlaybackState() {
        try {
            val prefs = getSharedPreferences("splayer_playback", Context.MODE_PRIVATE)
            val itemRaw = prefs.getString("current_item_json", null) ?: return
            val item = QueueItem.fromJson(JSONObject(itemRaw))
            val qRaw = prefs.getString("queue_json", null)
            val restoredQueue = mutableListOf<QueueItem>()
            if (!qRaw.isNullOrBlank()) {
                val arr = JSONArray(qRaw)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { restoredQueue.add(QueueItem.fromJson(it)) }
                }
            }
            if (restoredQueue.isEmpty()) restoredQueue.add(item)
            val savedIdx = prefs.getInt("current_index", 0).coerceIn(0, restoredQueue.lastIndex)
            synchronized(queueLock) {
                queue.clear()
                queue.addAll(restoredQueue)
                currentIndex = savedIdx
            }
            repeatMode = prefs.getString("repeat_mode", "list") ?: "list"
            shuffleMode = prefs.getString("shuffle_mode", "off") ?: "off"
            currentItem = item
            val posMs = prefs.getLong("position_ms", 0L).coerceAtLeast(0L)
            pendingResumePositionSec = (posMs / 1000.0).takeIf { it > 0.5 }
            currentMetadata = TrackMetadata(
                ok = true,
                title = item.title,
                artist = item.artist,
                album = item.album,
                duration = item.duration,
                sampleRate = item.sampleRate,
                bitsPerSample = item.bitsPerSample,
                codec = item.codec,
                coverFileName = item.coverFileName.takeIf { it.isNotBlank() },
            )
        } catch (_: Exception) {
            // 损坏的历史快照直接跳过
        }
    }

    /** 清理持久化的上次播放队列与进度 */
    fun clearSavedPlaybackState() {
        pendingResumePositionSec = null
        getSharedPreferences("splayer_playback", Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun getSnapshot(): PlayerSnapshot {
        val handle = engineHandle.get()
        if (handle == 0L) return PlayerSnapshot()
        return PlayerSnapshot.fromJson(NativeAudioEngine.nativeGetStatus(handle))
    }

    /** 返回面向 UI 的快照：idle 记忆续播态下叠加保存的进度与时长 */
    fun getDisplaySnapshot(): PlayerSnapshot {
        val snap = getSnapshot()
        val resumePos = pendingResumePositionSec
        return if (snap.state == "idle" && currentItem != null) {
            snap.copy(
                position = resumePos ?: snap.position,
                duration = currentMetadata?.duration?.takeIf { it > 0.0 } ?: snap.duration
            )
        } else {
            snap
        }
    }

    fun getCurrentMetadata(): TrackMetadata? = currentMetadata
    fun getCurrentItem(): QueueItem? = currentItem

    fun getCurrentQualityInfo(): JSONObject? = currentQualityInfo

    fun getFft(): FloatArray? {
        val handle = engineHandle.get()
        if (handle == 0L) return null
        return NativeAudioEngine.nativeGetFft(handle)
    }

    /**
     * 收集设备常见音频目录及 MediaStore 音频所在父目录，调用 Rust scanner.rs 批量扫描
     */
    fun scanLocalMusic(onDone: (String) -> Unit) {
        scope.launch {
            val dirs = linkedSetOf<String>()
            val extRoot = Environment.getExternalStorageDirectory()
            listOf("Music", "Download", "Downloads", "Audiobooks", "Netease", "QQMusic", "KuGou").forEach { sub ->
                val f = File(extRoot, sub)
                if (f.exists() && f.isDirectory) dirs.add(f.absolutePath)
            }
            // 通过 MediaStore 补充用户自定义音乐目录
            try {
                val projection = arrayOf(MediaStore.Audio.Media.DATA)
                val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
                contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    null,
                    null
                )?.use { cursor ->
                    val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                    if (dataCol >= 0) {
                        while (cursor.moveToNext()) {
                            val filePath = cursor.getString(dataCol) ?: continue
                            val parent = File(filePath).parentFile ?: continue
                            if (parent.isDirectory) dirs.add(parent.absolutePath)
                        }
                    }
                }
            } catch (_: Exception) {
                // 权限未授予或查询异常时继续扫描默认目录
            }

            // 合并已被包含的子目录，避免 scanner 重复遍历
            val sortedDirs = dirs.sortedBy { it.length }
            val uniqueRoots = mutableListOf<String>()
            for (d in sortedDirs) {
                if (uniqueRoots.none { d == it || d.startsWith("$it/") }) {
                    uniqueRoots.add(d)
                }
            }

            val dirsJson = JSONArray(uniqueRoots).toString()
            val coverDir = File(cacheDir, "covers").apply { mkdirs() }.absolutePath
            val result = if (NativeAudioEngine.isLoaded && uniqueRoots.isNotEmpty()) {
                NativeAudioEngine.nativeScanDirectories(dirsJson, coverDir)
                    ?: JSONObject().put("ok", true).put("tracks", JSONArray()).toString()
            } else {
                JSONObject().put("ok", true).put("tracks", JSONArray()).toString()
            }
            onDone(result)
        }
    }

    private fun promoteForeground(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun requestAudioFocus() {
        if (focusRequest == null) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
        }
        focusRequest?.let { audioManager.requestAudioFocus(it) }
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
    }

    private fun resolveCoverBitmap(meta: TrackMetadata): Bitmap? {
        meta.coverPath?.let { path ->
            coverBitmapCache.get(path)?.let { return it }
            val file = File(path)
            if (file.exists()) {
                BitmapFactory.decodeFile(path)?.let {
                    coverBitmapCache.put(path, it)
                    return it
                }
            }
        }
        val url = currentItem?.coverUrl.orEmpty()
        if (url.startsWith("http")) {
            coverBitmapCache.get(url)?.let { return it }
        }
        return null
    }

    private fun loadOnlineCoverForNotification(coverUrl: String, meta: TrackMetadata, isPlaying: Boolean) {
        if (coverBitmapCache.get(coverUrl) != null) return
        scope.launch {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(coverUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    instanceFollowRedirects = true
                }
                if (conn.responseCode in 200..299) {
                    val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) } ?: return@launch
                    val scaled = if (bmp.width > 300 || bmp.height > 300) {
                        val ratio = 300f / maxOf(bmp.width, bmp.height).toFloat()
                        Bitmap.createScaledBitmap(
                            bmp,
                            (bmp.width * ratio).toInt().coerceAtLeast(1),
                            (bmp.height * ratio).toInt().coerceAtLeast(1),
                            true
                        )
                    } else {
                        bmp
                    }
                    coverBitmapCache.put(coverUrl, scaled)
                    if (currentItem?.coverUrl == coverUrl) {
                        updateMediaSessionMetadata(meta)
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(NOTIFICATION_ID, buildNotification(meta, getSnapshot().isPlaying))
                    }
                }
            } catch (_: Exception) {
                // 封面拉取失败不影响播放与通知
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun updateMediaSessionMetadata(meta: TrackMetadata) {
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, meta.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, meta.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, meta.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, (meta.duration * 1000).toLong())
        resolveCoverBitmap(meta)?.let {
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
        }
        mediaSession.setMetadata(builder.build())
    }

    private fun updatePlaybackState() {
        val snap = getSnapshot()
        val state = when (snap.state) {
            "playing" -> PlaybackStateCompat.STATE_PLAYING
            "paused" -> PlaybackStateCompat.STATE_PAUSED
            "stopped" -> PlaybackStateCompat.STATE_STOPPED
            else -> PlaybackStateCompat.STATE_NONE
        }
        val playbackState = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_STOP or
                    PlaybackStateCompat.ACTION_SEEK_TO or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
            )
            .setState(state, (snap.position * 1000).toLong(), snap.speed)
            .build()
        mediaSession.setPlaybackState(playbackState)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(meta: TrackMetadata, isPlaying: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val prevIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PlaybackService::class.java).setAction(ACTION_PREV),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, PlaybackService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val nextIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, PlaybackService::class.java).setAction(ACTION_NEXT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val likeIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, PlaybackService::class.java).setAction(ACTION_LIKE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val isLiked = currentItem?.let { songCache.isLocalFavorite(songCache.stableKeyFor(it)) } ?: false

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(meta.title.ifBlank { "SPlayer Next" })
            .setContentText(meta.artist.ifBlank { "Rust 音频引擎" })
            .setContentIntent(openIntent)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (isLiked) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off,
                if (isLiked) "取消喜欢" else "喜欢",
                likeIntent
            )
            .addAction(android.R.drawable.ic_media_previous, "上一曲", prevIntent)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "暂停" else "播放",
                toggleIntent
            )
            .addAction(android.R.drawable.ic_media_next, "下一曲", nextIntent)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(1, 2, 3)
            )

        resolveCoverBitmap(meta)?.let { builder.setLargeIcon(it) }

        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "splayer_playback"
        const val NOTIFICATION_ID = 1001
        const val ACTION_PREV = "top.imsyy.splayer.android.PREV"
        const val ACTION_TOGGLE = "top.imsyy.splayer.android.TOGGLE"
        const val ACTION_NEXT = "top.imsyy.splayer.android.NEXT"
        const val ACTION_LIKE = "top.imsyy.splayer.android.LIKE"
        const val ACTION_STOP = "top.imsyy.splayer.android.STOP"
    }
}
