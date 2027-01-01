package top.imsyy.splayer.android

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import top.imsyy.splayer.android.audio.TrackMetadata
import top.imsyy.splayer.android.service.PlaybackService
import top.imsyy.splayer.android.ui.SpectrumView
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private var playbackService: PlaybackService? = null
    private var serviceBound = false
    private val uiHandler = Handler(Looper.getMainLooper())
    private var isUserSeeking = false
    private var isUiVisible = false
    private var lastTempTrack: File? = null

    private lateinit var coverView: ImageView
    private lateinit var titleText: TextView
    private lateinit var artistText: TextView
    private lateinit var formatText: TextView
    private lateinit var urlInput: EditText
    private lateinit var spectrumView: SpectrumView
    private lateinit var seekBar: SeekBar
    private lateinit var timeText: TextView
    private lateinit var playPauseBtn: Button
    private lateinit var speedLabel: TextView
    private lateinit var pitchLabel: TextView

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as PlaybackService.LocalBinder
            playbackService = binder.getService()
            serviceBound = true
            playbackService?.setFftEnabled(isUiVisible)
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
                urlInput.setText(localFile.absolutePath)
                loadSource(localFile.absolutePath)
            } else {
                Toast.makeText(this, "读取音频文件失败", Toast.LENGTH_SHORT).show()
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pollRunnable = object : Runnable {
        override fun run() {
            val svc = playbackService
            if (svc != null && isUiVisible) {
                val snap = svc.getSnapshot()
                if (!isUserSeeking && snap.duration > 0) {
                    val max = (snap.duration * 1000).toInt()
                    seekBar.max = max
                    seekBar.progress = (snap.position * 1000).toInt().coerceIn(0, max)
                }
                timeText.text = "${formatTime(snap.position)} / ${formatTime(snap.duration)}"
                playPauseBtn.text = if (snap.isPlaying) "暂停" else "播放"
                spectrumView.updateSpectrum(if (snap.isPlaying) svc.getFft() else null)
            }
            if (isUiVisible) {
                uiHandler.postDelayed(this, 60L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        val ui = buildUi()
        ViewCompat.setOnApplyWindowInsetsListener(ui) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(ui)

        val intent = Intent(this, PlaybackService::class.java)
        startService(intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    override fun onStart() {
        super.onStart()
        isUiVisible = true
        playbackService?.setFftEnabled(true)
        if (playbackService != null) {
            startPolling()
        }
    }

    override fun onStop() {
        isUiVisible = false
        uiHandler.removeCallbacks(pollRunnable)
        playbackService?.setFftEnabled(false)
        super.onStop()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(pollRunnable)
        if (serviceBound) {
            unbindService(connection)
            serviceBound = false
        }
        super.onDestroy()
    }

    private fun startPolling() {
        uiHandler.removeCallbacks(pollRunnable)
        uiHandler.post(pollRunnable)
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

    private fun loadSource(source: String) {
        val svc = playbackService ?: return
        val trimmed = source.trim()
        if (trimmed.isEmpty()) {
            Toast.makeText(this, "请先选择本地文件或输入音频 URL", Toast.LENGTH_SHORT).show()
            return
        }
        titleText.text = "正在加载…"
        artistText.text = trimmed.takeLast(64)
        formatText.text = ""
        svc.load(trimmed, true) { meta ->
            runOnUiThread { applyMetadata(meta) }
        }
    }

    private fun applyMetadata(meta: TrackMetadata) {
        if (!meta.ok) {
            titleText.text = "加载失败"
            artistText.text = meta.error ?: "未知错误"
            artistText.setTextIsSelectable(true)
            formatText.text = ""
            Toast.makeText(this, meta.error ?: "加载失败", Toast.LENGTH_LONG).show()
            return
        }
        artistText.setTextIsSelectable(false)
        titleText.text = meta.title.ifBlank { "未知曲目" }
        artistText.text = listOf(meta.artist, meta.album)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .ifBlank { "未知歌手" }
        formatText.text = buildString {
            if (meta.codec.isNotBlank()) append(meta.codec.uppercase(Locale.US))
            if (meta.sampleRate > 0) append("  ·  ${meta.sampleRate} Hz")
            if (meta.bitsPerSample > 0) append("  ·  ${meta.bitsPerSample} bit")
            if (meta.channels > 0) append("  ·  ${meta.channels} ch")
            if (meta.outputSampleRate > 0) append("  →  AAudio ${meta.outputSampleRate} Hz")
        }
        val coverPath = meta.coverPath
        if (coverPath != null && File(coverPath).exists()) {
            BitmapFactory.decodeFile(coverPath)?.let { coverView.setImageBitmap(it) }
        } else {
            coverView.setImageResource(android.R.drawable.ic_media_play)
        }
    }

    private fun resolveExtension(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx) ?: ""
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                        if (ext.isNotBlank() && ext.length <= 8) return ext
                    }
                }
            }
        val mime = contentResolver.getType(uri)
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "audio"
    }

    private fun copyUriToCache(uri: Uri): File? {
        return try {
            val targetDir = File(cacheDir, "tracks").apply { mkdirs() }
            // 清理上次复制的临时文件，避免缓存目录无限膨胀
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

    private fun formatTime(seconds: Double): String {
        val total = seconds.toInt().coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun cardBackground(colorHex: String = "#171B24"): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(16).toFloat()
        }

    private fun buildUi(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0E1015"))
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        scroll.addView(root)

        val header = TextView(this).apply {
            text = "SPlayer Next · Rust Engine"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val subHeader = TextView(this).apply {
            text = "FFmpeg 解码 · CPAL/AAudio 输出 · 实时 DSP 与 FFT"
            textSize = 12f
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(0, dp(4), 0, dp(16))
        }
        root.addView(header)
        root.addView(subHeader)

        val playerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        coverView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#232938"))
            setImageResource(android.R.drawable.ic_media_play)
            layoutParams = LinearLayout.LayoutParams(dp(180), dp(180)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        }
        titleText = TextView(this).apply {
            text = "未加载音频"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        artistText = TextView(this).apply {
            text = "选择本地文件或输入直链开始播放"
            textSize = 13f
            setTextColor(Color.parseColor("#9AA4B2"))
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))
        }
        formatText = TextView(this).apply {
            text = ""
            textSize = 11f
            setTextColor(Color.parseColor("#4FD1C5"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        }
        spectrumView = SpectrumView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(64)
            ).apply {
                bottomMargin = dp(10)
            }
        }
        seekBar = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        timeText.text = "${formatTime(progress / 1000.0)} / ${formatTime(max / 1000.0)}"
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = true
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = false
                    playbackService?.seek((sb?.progress ?: 0) / 1000.0)
                }
            })
        }
        timeText = TextView(this).apply {
            text = "00:00 / 00:00"
            textSize = 12f
            setTextColor(Color.parseColor("#9AA4B2"))
            gravity = Gravity.END
            setPadding(0, dp(2), 0, dp(12))
        }

        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        playPauseBtn = Button(this).apply {
            text = "播放"
            setOnClickListener {
                val svc = playbackService ?: return@setOnClickListener
                if (svc.getSnapshot().isPlaying) svc.pause() else svc.play()
            }
        }
        val stopBtn = Button(this).apply {
            text = "停止"
            setOnClickListener { playbackService?.stopPlayback() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(12)
            }
        }
        controlRow.addView(playPauseBtn)
        controlRow.addView(stopBtn)

        playerCard.addView(coverView)
        playerCard.addView(titleText)
        playerCard.addView(artistText)
        playerCard.addView(formatText)
        playerCard.addView(spectrumView)
        playerCard.addView(seekBar)
        playerCard.addView(timeText)
        playerCard.addView(controlRow)
        root.addView(playerCard)

        val sourceCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        urlInput = EditText(this).apply {
            hint = "输入音频直链 (FLAC / MP3 / OGG / WAV)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            textSize = 13f
            maxLines = 2
        }
        val sourceBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val pickBtn = Button(this).apply {
            text = "选择本地音频"
            setOnClickListener { pickAudioLauncher.launch(arrayOf("audio/*")) }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val loadBtn = Button(this).apply {
            text = "加载播放"
            setOnClickListener { loadSource(urlInput.text.toString()) }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        sourceBtns.addView(pickBtn)
        sourceBtns.addView(loadBtn)
        sourceCard.addView(urlInput)
        sourceCard.addView(sourceBtns)
        root.addView(sourceCard)

        val dspCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val dspTitle = TextView(this).apply {
            text = "Rust DSP 音效控制"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(10))
        }
        val normSwitch = Switch(this).apply {
            text = "响度均衡（Normalization）"
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                playbackService?.setNormalizationEnabled(checked)
            }
        }
        val eqSwitch = Switch(this).apply {
            text = "10 段均衡器（EQ）"
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                playbackService?.setEqualizerEnabled(checked)
            }
        }

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val presets = listOf(
            "平坦" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            "低音" to floatArrayOf(6f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 1f, 2f),
            "人声" to floatArrayOf(-2f, -1f, 0f, 2f, 4f, 4f, 2f, 0f, -1f, -2f),
            "摇滚" to floatArrayOf(4f, 3f, 1f, -1f, -1f, 1f, 3f, 4f, 4f, 3f),
        )
        presets.forEach { (label, gains) ->
            presetRow.addView(Button(this).apply {
                text = label
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    eqSwitch.isChecked = true
                    playbackService?.setEqualizerEnabled(true)
                    playbackService?.setEqualizerBands(gains)
                    Toast.makeText(this@MainActivity, "已应用 $label 预设", Toast.LENGTH_SHORT).show()
                }
            })
        }

        speedLabel = TextView(this).apply {
            text = "倍速：1.00x"
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(10), 0, dp(2))
        }
        val speedSeek = SeekBar(this).apply {
            max = 150
            progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val speed = 0.5f + progress / 100f
                    speedLabel.text = String.format(Locale.US, "倍速：%.2fx", speed)
                    if (fromUser) playbackService?.setSpeed(speed)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        pitchLabel = TextView(this).apply {
            text = "变调：0 半音"
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(8), 0, dp(2))
        }
        val pitchSeek = SeekBar(this).apply {
            max = 24
            progress = 12
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val semitones = progress - 12
                    pitchLabel.text = "变调：${if (semitones > 0) "+" else ""}$semitones 半音"
                    if (fromUser) playbackService?.setPitch(semitones)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        dspCard.addView(dspTitle)
        dspCard.addView(normSwitch)
        dspCard.addView(eqSwitch)
        dspCard.addView(presetRow)
        dspCard.addView(speedLabel)
        dspCard.addView(speedSeek)
        dspCard.addView(pitchLabel)
        dspCard.addView(pitchSeek)
        root.addView(dspCard)

        return scroll
    }
}
