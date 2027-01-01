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
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import top.imsyy.splayer.android.MainActivity
import top.imsyy.splayer.android.R
import top.imsyy.splayer.android.audio.NativeAudioEngine
import top.imsyy.splayer.android.audio.PlayerSnapshot
import top.imsyy.splayer.android.audio.TrackMetadata
import java.io.File

/**
 * 托管 Rust 音频引擎的前台播放服务，负责 MediaSession、通知栏控制、音频焦点与耳机拔出暂停
 */
class PlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var engineHandle: Long = 0L
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var currentMetadata: TrackMetadata? = null
    private var noisyReceiverRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pause()
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (engineHandle != 0L) {
                    NativeAudioEngine.nativeSetVolume(engineHandle, 1.0f)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (engineHandle != 0L) {
                    NativeAudioEngine.nativeSetVolume(engineHandle, 0.3f)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createNotificationChannel()

        engineHandle = NativeAudioEngine.nativeCreate()
        if (engineHandle != 0L) {
            val coverDir = File(cacheDir, "covers").apply { mkdirs() }
            NativeAudioEngine.nativeSetCoverCacheDir(engineHandle, coverDir.absolutePath)
        }

        mediaSession = MediaSessionCompat(this, "SPlayerNextSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = stopPlayback()
                override fun onSeekTo(pos: Long) = seek(pos / 1000.0)
            })
            isActive = true
        }

        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        noisyReceiverRegistered = true
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                if (getSnapshot().isPlaying) pause() else play()
            }
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (noisyReceiverRegistered) {
            unregisterReceiver(noisyReceiver)
            noisyReceiverRegistered = false
        }
        abandonAudioFocus()
        mediaSession.isActive = false
        mediaSession.release()
        if (engineHandle != 0L) {
            NativeAudioEngine.nativeDestroy(engineHandle)
            engineHandle = 0L
        }
        scope.cancel()
        super.onDestroy()
    }

    fun load(source: String, autoPlay: Boolean = true, onResult: (TrackMetadata) -> Unit) {
        if (engineHandle == 0L) {
            onResult(TrackMetadata(ok = false, error = "Rust 音频引擎初始化失败"))
            return
        }
        scope.launch {
            if (autoPlay) requestAudioFocus()
            val raw = NativeAudioEngine.nativeLoad(engineHandle, source, autoPlay)
            val meta = TrackMetadata.fromJson(raw)
            if (meta.ok) {
                currentMetadata = meta
                updateMediaSessionMetadata(meta)
                updatePlaybackState()
                startForeground(NOTIFICATION_ID, buildNotification(meta, autoPlay))
            }
            onResult(meta)
        }
    }

    fun play() {
        if (engineHandle == 0L) return
        requestAudioFocus()
        scope.launch {
            NativeAudioEngine.nativePlay(engineHandle)
            updatePlaybackState()
            currentMetadata?.let {
                startForeground(NOTIFICATION_ID, buildNotification(it, true))
            }
        }
    }

    fun pause() {
        if (engineHandle == 0L) return
        NativeAudioEngine.nativePause(engineHandle)
        updatePlaybackState()
        currentMetadata?.let {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(it, false))
        }
    }

    fun stopPlayback() {
        if (engineHandle == 0L) return
        NativeAudioEngine.nativeStop(engineHandle)
        abandonAudioFocus()
        updatePlaybackState()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    fun seek(positionSec: Double) {
        if (engineHandle == 0L) return
        scope.launch {
            NativeAudioEngine.nativeSeek(engineHandle, positionSec)
            updatePlaybackState()
        }
    }

    fun setVolume(volume: Float) {
        if (engineHandle != 0L) {
            NativeAudioEngine.nativeSetVolume(engineHandle, volume.coerceIn(0f, 1f))
        }
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        if (engineHandle != 0L) {
            NativeAudioEngine.nativeSetEqualizerEnabled(engineHandle, enabled)
        }
    }

    fun setEqualizerBands(bands: FloatArray) {
        if (engineHandle != 0L) {
            NativeAudioEngine.nativeSetEqualizerBands(engineHandle, bands)
        }
    }

    fun setSpeed(speed: Float) {
        if (engineHandle != 0L) {
            NativeAudioEngine.nativeSetSpeed(engineHandle, speed.coerceIn(0.5f, 2.0f))
        }
    }

    fun setPitch(semitones: Int) {
        if (engineHandle != 0L) {
            NativeAudioEngine.nativeSetPitch(engineHandle, semitones.coerceIn(-12, 12))
        }
    }

    fun setNormalizationEnabled(enabled: Boolean) {
        if (engineHandle != 0L) {
            NativeAudioEngine.nativeSetNormalizationEnabled(engineHandle, enabled)
        }
    }

    fun getSnapshot(): PlayerSnapshot {
        if (engineHandle == 0L) return PlayerSnapshot()
        return PlayerSnapshot.fromJson(NativeAudioEngine.nativeGetStatus(engineHandle))
    }

    fun getFft(): FloatArray? {
        if (engineHandle == 0L) return null
        return NativeAudioEngine.nativeGetFft(engineHandle)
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

    private fun updateMediaSessionMetadata(meta: TrackMetadata) {
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, meta.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, meta.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, meta.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, (meta.duration * 1000).toLong())
        meta.coverPath?.let { path ->
            val file = File(path)
            if (file.exists()) {
                BitmapFactory.decodeFile(path)?.let {
                    builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
                }
            }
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
                    PlaybackStateCompat.ACTION_SEEK_TO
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
        val toggleIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PlaybackService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, PlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(meta.title.ifBlank { "SPlayer Next" })
            .setContentText(meta.artist.ifBlank { "Rust 音频引擎" })
            .setContentIntent(openIntent)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "暂停" else "播放",
                toggleIntent
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "停止",
                stopIntent
            )
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1)
            )

        meta.coverPath?.let { path ->
            val file = File(path)
            if (file.exists()) {
                BitmapFactory.decodeFile(path)?.let { builder.setLargeIcon(it) }
            }
        }

        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "splayer_playback"
        const val NOTIFICATION_ID = 1001
        const val ACTION_TOGGLE = "top.imsyy.splayer.android.TOGGLE"
        const val ACTION_STOP = "top.imsyy.splayer.android.STOP"
    }
}
