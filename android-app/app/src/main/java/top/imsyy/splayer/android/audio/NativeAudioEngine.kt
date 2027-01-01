package top.imsyy.splayer.android.audio

import org.json.JSONObject

/**
 * 封装 Rust `libaudio_engine.so` 的 JNI 接口
 */
object NativeAudioEngine {
    init {
        System.loadLibrary("audio_engine")
    }

    external fun nativeCreate(): Long
    external fun nativeDestroy(handle: Long)
    external fun nativeLoad(handle: Long, source: String, autoPlay: Boolean): String
    external fun nativePlay(handle: Long): Boolean
    external fun nativePause(handle: Long)
    external fun nativeStop(handle: Long)
    external fun nativeSeek(handle: Long, position: Double): Boolean
    external fun nativeSetVolume(handle: Long, volume: Float)
    external fun nativeSetCoverCacheDir(handle: Long, dir: String)
    external fun nativeGetStatus(handle: Long): String
    external fun nativeSetEqualizerEnabled(handle: Long, enabled: Boolean)
    external fun nativeSetEqualizerBands(handle: Long, bands: FloatArray)
    external fun nativeSetSpeed(handle: Long, speed: Float)
    external fun nativeSetPitch(handle: Long, semitones: Int)
    external fun nativeSetNormalizationEnabled(handle: Long, enabled: Boolean)
    external fun nativeGetFft(handle: Long): FloatArray?
}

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
    val error: String? = null,
) {
    companion object {
        fun fromJson(raw: String): TrackMetadata {
            val obj = JSONObject(raw)
            val ok = obj.optBoolean("ok", false)
            if (!ok) {
                return TrackMetadata(ok = false, error = obj.optString("error", "加载失败"))
            }
            return TrackMetadata(
                ok = true,
                title = obj.optString("title", "未知曲目"),
                artist = obj.optString("artist", "未知歌手"),
                album = obj.optString("album", ""),
                duration = obj.optDouble("duration", 0.0),
                sampleRate = obj.optInt("sampleRate", 0),
                bitsPerSample = obj.optInt("bitsPerSample", 0),
                channels = obj.optInt("channels", 0),
                bitrate = obj.optInt("bitrate", 0),
                codec = obj.optString("codec", ""),
                coverPath = obj.optString("coverPath").takeIf { it.isNotBlank() },
            )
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
) {
    val isPlaying: Boolean get() = state == "playing"

    companion object {
        fun fromJson(raw: String): PlayerSnapshot {
            val obj = JSONObject(raw)
            return PlayerSnapshot(
                state = obj.optString("state", "idle"),
                position = obj.optDouble("position", 0.0),
                duration = obj.optDouble("duration", 0.0),
                volume = obj.optDouble("volume", 1.0).toFloat(),
                isFinished = obj.optBoolean("isFinished", false),
                speed = obj.optDouble("speed", 1.0).toFloat(),
                pitch = obj.optInt("pitch", 0),
                equalizerEnabled = obj.optBoolean("equalizerEnabled", false),
                normalizationEnabled = obj.optBoolean("normalizationEnabled", false),
            )
        }
    }
}
