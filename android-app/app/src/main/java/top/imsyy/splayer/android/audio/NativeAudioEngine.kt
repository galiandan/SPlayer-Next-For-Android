package top.imsyy.splayer.android.audio

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 封装 Rust `libaudio_engine.so` 的 JNI 接口
 */
object NativeAudioEngine {
    private const val TAG = "NativeAudioEngine"

    var isLoaded: Boolean = false
        private set

    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("audio_engine")
            isLoaded = true
        } catch (t: Throwable) {
            loadError = t.message ?: t.javaClass.simpleName
            Log.e(TAG, "加载 libaudio_engine.so 失败", t)
        }
    }

    external fun nativeInit(context: Context)
    external fun nativeCreate(): Long
    external fun nativeDestroy(handle: Long)
    external fun nativeLoad(handle: Long, source: String, autoPlay: Boolean): String?
    external fun nativePlay(handle: Long): Boolean
    external fun nativePause(handle: Long)
    external fun nativeStop(handle: Long)
    external fun nativeSeek(handle: Long, position: Double): Boolean
    external fun nativeSetVolume(handle: Long, volume: Float)
    external fun nativeSetCoverCacheDir(handle: Long, dir: String)
    external fun nativeGetStatus(handle: Long): String?
    external fun nativeSetEqualizerEnabled(handle: Long, enabled: Boolean)
    external fun nativeSetEqualizerBands(handle: Long, bands: FloatArray)
    external fun nativeSetSpeed(handle: Long, speed: Float)
    external fun nativeSetPitch(handle: Long, semitones: Int)
    external fun nativeSetNormalizationEnabled(handle: Long, enabled: Boolean)
    external fun nativeSetFadeDuration(handle: Long, durationMs: Long)
    external fun nativeSetFftEnabled(handle: Long, enabled: Boolean)
    external fun nativeGetFft(handle: Long): FloatArray?
    external fun nativeScanDirectories(dirsJson: String, coverCacheDir: String): String?
}

internal fun JSONObject.optStr(key: String, fallback: String = ""): String =
    if (isNull(key)) fallback else optString(key, fallback).let { if (it == "null") fallback else it }

data class TrackMetadata(
    val ok: Boolean,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val duration: Double = 0.0,
    val sampleRate: Int = 0,
    val bitsPerSample: Int = 0,
    val channels: Int = 0,
    val bitrate: Int = 0,
    val codec: String = "",
    val coverPath: String? = null,
    val coverFileName: String? = null,
    val outputSampleRate: Int = 0,
    val outputChannels: Int = 0,
    val embeddedLyric: String? = null,
    val externalLyrics: JSONArray? = null,
    val error: String? = null,
) {
    /** 转换为给 WebView 使用的 JSON（封面自动映射至 https://splayer.local/covers/） */
    fun toWebJson(): JSONObject {
        val obj = JSONObject()
        obj.put("ok", ok)
        if (!ok) {
            obj.put("error", error ?: "加载失败")
            return obj
        }
        obj.put("title", title)
        obj.put("artist", artist)
        obj.put("album", album)
        obj.put("duration", duration)
        obj.put("sampleRate", sampleRate)
        obj.put("bitsPerSample", bitsPerSample)
        obj.put("channels", channels)
        obj.put("bitrate", bitrate)
        obj.put("codec", codec)
        obj.put("outputSampleRate", outputSampleRate)
        obj.put("outputChannels", outputChannels)
        if (!coverFileName.isNullOrBlank() && coverFileName != "null") {
            obj.put("coverUrl", "https://splayer.local/covers/$coverFileName")
        }
        if (!embeddedLyric.isNullOrBlank() && embeddedLyric != "null") {
            obj.put("embeddedLyric", embeddedLyric)
        }
        if (externalLyrics != null && externalLyrics.length() > 0) {
            obj.put("externalLyrics", externalLyrics)
        }
        return obj
    }

    companion object {
        fun fromJson(raw: String?): TrackMetadata {
            if (raw.isNullOrBlank()) {
                return TrackMetadata(ok = false, error = "原生引擎返回空响应")
            }
            return try {
                val obj = JSONObject(raw)
                val ok = obj.optBoolean("ok", false)
                if (!ok) {
                    return TrackMetadata(ok = false, error = obj.optStr("error", "加载失败"))
                }
                TrackMetadata(
                    ok = true,
                    title = obj.optStr("title", ""),
                    artist = obj.optStr("artist", ""),
                    album = obj.optStr("album", ""),
                    duration = obj.optDouble("duration", 0.0),
                    sampleRate = obj.optInt("sampleRate", 0),
                    bitsPerSample = obj.optInt("bitsPerSample", 0),
                    channels = obj.optInt("channels", 0),
                    bitrate = obj.optInt("bitrate", 0),
                    codec = obj.optStr("codec", ""),
                    coverPath = obj.optStr("coverPath").takeIf { it.isNotBlank() },
                    coverFileName = obj.optStr("coverFileName").takeIf { it.isNotBlank() },
                    outputSampleRate = obj.optInt("outputSampleRate", 0),
                    outputChannels = obj.optInt("outputChannels", 0),
                    embeddedLyric = obj.optStr("embeddedLyric").takeIf { it.isNotBlank() },
                    externalLyrics = obj.optJSONArray("externalLyrics"),
                )
            } catch (e: Exception) {
                TrackMetadata(ok = false, error = "解析元信息失败: ${e.message}")
            }
        }
    }
}

data class PlayerSnapshot(
    val state: String = "idle",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val volume: Float = 1.0f,
    val isFinished: Boolean = false,
    val speed: Float = 1.0f,
    val pitch: Int = 0,
    val equalizerEnabled: Boolean = false,
    val normalizationEnabled: Boolean = false,
    val fadeDuration: Long = 60L,
) {
    val isPlaying: Boolean get() = state == "playing"

    fun toWebJson(fft: FloatArray? = null): JSONObject {
        val obj = JSONObject()
        obj.put("state", state)
        obj.put("position", position)
        obj.put("duration", duration)
        obj.put("volume", volume.toDouble())
        obj.put("isFinished", isFinished)
        obj.put("speed", speed.toDouble())
        obj.put("pitch", pitch)
        obj.put("equalizerEnabled", equalizerEnabled)
        obj.put("normalizationEnabled", normalizationEnabled)
        obj.put("fadeDuration", fadeDuration)
        if (fft != null && fft.isNotEmpty()) {
            val arr = JSONArray()
            for (v in fft) arr.put(v.toDouble())
            obj.put("fft", arr)
        }
        return obj
    }

    companion object {
        fun fromJson(raw: String?): PlayerSnapshot {
            if (raw.isNullOrBlank()) return PlayerSnapshot()
            return try {
                val obj = JSONObject(raw)
                PlayerSnapshot(
                    state = obj.optString("state", "idle"),
                    position = obj.optDouble("position", 0.0),
                    duration = obj.optDouble("duration", 0.0),
                    volume = obj.optDouble("volume", 1.0).toFloat(),
                    isFinished = obj.optBoolean("isFinished", false),
                    speed = obj.optDouble("speed", 1.0).toFloat(),
                    pitch = obj.optInt("pitch", 0),
                    equalizerEnabled = obj.optBoolean("equalizerEnabled", false),
                    normalizationEnabled = obj.optBoolean("normalizationEnabled", false),
                    fadeDuration = obj.optLong("fadeDuration", 60L),
                )
            } catch (_: Exception) {
                PlayerSnapshot()
            }
        }
    }
}
