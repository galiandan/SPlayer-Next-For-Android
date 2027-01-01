package top.imsyy.splayer.android.service

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** 在线播放直链与服务端真实返回音质信息 */
data class ResolvedPlayUrl(
    val url: String,
    val requestedLevel: String = "",
    val actualLevel: String = "",
    val bitrate: Int = 0,
    val size: Long = 0L,
    val isTrial: Boolean = false,
    val degraded: Boolean = false,
    val source: String = "",
    val error: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("requestedLevel", requestedLevel)
        put("actualLevel", actualLevel)
        put("bitrate", bitrate)
        put("size", size)
        put("isTrial", isTrial)
        put("degraded", degraded)
        put("source", source)
    }
}

/**
 * 原生 HTTP 请求与在线音乐平台（NCM / QM / KG）直链解析、逐字歌词（QRC / KRC）解密工具
 */
object PlatformHttp {
    private const val WEB_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val QRC_KEY = "!@#)(*\$%123ZXC!@!@#)(NHL".toByteArray(Charsets.UTF_8)
    private val KRC_KEY = byteArrayOf(
        0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
        0x51, 0x36, 0x31, 0x2d, 0xce.toByte(), 0xd2.toByte(), 0x6e, 0x69
    )

    /** 持久化的 NCM 登录 Cookie（由 MainActivity 启动/登录时同步） */
    @Volatile
    var ncmCookie: String = ""

    /** 持久化的 NCM 目标音质档位 */
    @Volatile
    var ncmQuality: String = "lossless"

    /** 无对应音质权限时是否允许自动向下回退 */
    @Volatile
    var ncmAllowFallback: Boolean = true

    /** 无完整播放权限时是否允许回退到 30 秒试听片段 */
    @Volatile
    var ncmAllowTrial: Boolean = true

    private val NCM_QUALITY_ORDER = listOf("jymaster", "jyeffect", "hires", "lossless", "exhigh", "standard")

    fun ncmLevelLabel(level: String): String = when (level.lowercase()) {
        "standard" -> "标准"
        "exhigh" -> "极高"
        "lossless" -> "无损 FLAC"
        "hires" -> "Hi-Res"
        "jyeffect" -> "高清环绕"
        "jymaster" -> "超清母带"
        "sky" -> "沉浸环绕"
        "vivid" -> "臻音全景"
        else -> level.ifBlank { "未知档位" }
    }

    /** 组装 NCM 请求 Cookie（保留原字段并补齐基础客户端标识） */
    private fun buildNcmCookieHeader(raw: String): String {
        val base = raw.trim().trimEnd(';')
        val extras = mutableListOf<String>()
        if (!base.contains("os=")) extras.add("os=pc")
        if (!base.contains("appver=")) extras.add("appver=3.1.24.204457")
        if (!base.contains("__remember_me=")) extras.add("__remember_me=true")
        return listOf(base, extras.joinToString("; ")).filter { it.isNotBlank() }.joinToString("; ")
    }

    /** 通用 HTTP 请求（绕过 WebView CORS，支持自定义请求头并自动附加 NCM 登录 Cookie） */
    fun request(
        urlStr: String,
        method: String = "GET",
        headersJson: String? = null,
        body: String? = null,
        timeoutMs: Int = 10000
    ): JSONObject {
        val result = JSONObject()
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method.uppercase()
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", WEB_UA)
                var hasCustomCookie = false
                if (!headersJson.isNullOrBlank()) {
                    val headers = JSONObject(headersJson)
                    val keys = headers.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k.equals("Cookie", ignoreCase = true)) hasCustomCookie = true
                        setRequestProperty(k, headers.optString(k))
                    }
                }
                if (!hasCustomCookie && url.host.endsWith("music.163.com") && ncmCookie.isNotBlank()) {
                    setRequestProperty("Cookie", buildNcmCookieHeader(ncmCookie))
                }
                if (method.equals("POST", ignoreCase = true) && body != null) {
                    doOutput = true
                    if (getRequestProperty("Content-Type") == null) {
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            result.put("ok", code in 200..299)
            result.put("status", code)
            result.put("body", text)
            result.put("finalUrl", conn.url.toString())
            result
        } catch (e: Exception) {
            result.put("ok", false)
            result.put("status", 0)
            result.put("error", e.message ?: e.javaClass.simpleName)
            result
        } finally {
            conn?.disconnect()
        }
    }

    /** 解密 QQ 音乐 QRC/LRC 密文（hex → TripleDES ECB → zlib inflate） */
    fun decryptQrc(hexStr: String): String {
        if (hexStr.isBlank()) return ""
        return try {
            val clean = hexStr.trim()
            val encrypted = ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            val cipher = Cipher.getInstance("DESede/ECB/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(QRC_KEY, "DESede"))
            val decrypted = cipher.doFinal(encrypted)
            inflateBytes(decrypted)
        } catch (_: Exception) {
            ""
        }
    }

    /** 解密酷狗 KRC 密文（base64 → 去头 4 字节 → 16 字节循环 XOR → zlib inflate） */
    fun decryptKrc(base64Str: String): String {
        if (base64Str.isBlank()) return ""
        return try {
            val raw = Base64.decode(base64Str.trim(), Base64.DEFAULT)
            if (raw.size <= 4) return ""
            val payload = ByteArray(raw.size - 4) { i ->
                (raw[i + 4].toInt() xor KRC_KEY[i % 16].toInt()).toByte()
            }
            inflateBytes(payload)
        } catch (_: Exception) {
            ""
        }
    }

    private fun inflateBytes(data: ByteArray): String {
        for (nowrap in listOf(false, true)) {
            try {
                val inflater = Inflater(nowrap)
                val out = ByteArrayOutputStream()
                InflaterInputStream(data.inputStream(), inflater).use { input ->
                    val buf = ByteArray(4096)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                    }
                }
                inflater.end()
                val text = out.toString("UTF-8")
                if (text.isNotBlank()) return text
            } catch (_: Exception) {
                // 尝试下一种模式
            }
        }
        val plain = String(data, Charsets.UTF_8)
        return if (plain.contains("[") || plain.contains("<")) plain else ""
    }

    /** 后台直接解析在线平台播放直链与真实音质信息 */
    fun resolveOnlinePlayInfo(platform: String, id: String, mid: String = "", hash: String = ""): ResolvedPlayUrl {
        return when (platform.lowercase()) {
            "ncm" -> resolveNcmPlayInfo(id.trim())
            "qm" -> {
                val url = resolveQmPlayUrl(mid.ifBlank { id })
                ResolvedPlayUrl(url = url ?: "", source = "qm", error = if (url == null) "无法获取 QM 播放链接" else "")
            }
            "kg" -> {
                val url = resolveKgPlayUrl(hash.ifBlank { id })
                ResolvedPlayUrl(url = url ?: "", source = "kg", error = if (url == null) "无法获取 KG 播放链接" else "")
            }
            else -> ResolvedPlayUrl(url = "", error = "不支持的音源平台")
        }
    }

    /** 兼容旧调用的纯直链解析方法 */
    fun resolveOnlinePlayUrl(platform: String, id: String, mid: String = "", hash: String = ""): String? =
        resolveOnlinePlayInfo(platform, id, mid, hash).url.takeIf { it.isNotBlank() }

    /** 解析 NCM 播放直链（读取真实 level / br / size / freeTrialInfo 并遵循自动降级开关） */
    private fun resolveNcmPlayInfo(songId: String): ResolvedPlayUrl {
        val targetQuality = ncmQuality.ifBlank { "lossless" }
        if (songId.isBlank()) {
            return ResolvedPlayUrl(url = "", requestedLevel = targetQuality, error = "曲目 ID 为空")
        }
        val allowFallback = ncmAllowFallback
        if (ncmCookie.contains("MUSIC_U=")) {
            val headers = JSONObject().apply {
                put("Referer", "https://music.163.com/")
                put("Origin", "https://music.163.com")
            }.toString()
            val startIdx = NCM_QUALITY_ORDER.indexOf(targetQuality).takeIf { it >= 0 }
                ?: NCM_QUALITY_ORDER.indexOf("exhigh")
            val candidates = if (allowFallback) NCM_QUALITY_ORDER.drop(startIdx) else listOf(targetQuality)
            var trialFallback: ResolvedPlayUrl? = null
            var rejectedActualLevel = ""
            var sawTrial = false
            var sawNetworkError = false

            for (level in candidates) {
                val encodedIds = URLEncoder.encode("[$songId]", "UTF-8")
                val apiUrl =
                    "https://music.163.com/api/song/enhance/player/url/v1?ids=$encodedIds&level=$level&encodeType=flac"
                val resp = request(apiUrl, "GET", headers)
                if (!resp.optBoolean("ok")) {
                    sawNetworkError = true
                    continue
                }
                try {
                    val json = JSONObject(resp.optString("body"))
                    val item = json.optJSONArray("data")?.optJSONObject(0) ?: continue
                    val rawUrl = if (item.isNull("url")) "" else item.optString("url", "")
                    if (!rawUrl.startsWith("http")) continue
                    val safeUrl = rawUrl.replaceFirst("http://", "https://")
                    val actualLevel = if (item.isNull("level")) level else item.optString("level", level).ifBlank { level }
                    val br = item.optInt("br", 0)
                    val size = item.optLong("size", 0L)
                    val isTrial = !item.isNull("freeTrialInfo") && item.optJSONObject("freeTrialInfo") != null
                    if (isTrial) sawTrial = true
                    val reqIdx = NCM_QUALITY_ORDER.indexOf(targetQuality)
                    val actIdx = NCM_QUALITY_ORDER.indexOf(actualLevel)
                    val degraded = if (reqIdx >= 0 && actIdx >= 0) actIdx > reqIdx else actualLevel != targetQuality

                    // 关闭自动降级时，若服务端仍强行返回了更低档位则拒接并明确告知用户
                    if (!allowFallback && degraded) {
                        rejectedActualLevel = actualLevel
                        continue
                    }

                    val resolved = ResolvedPlayUrl(
                        url = safeUrl,
                        requestedLevel = targetQuality,
                        actualLevel = actualLevel,
                        bitrate = br,
                        size = size,
                        isTrial = isTrial,
                        degraded = degraded,
                        source = "v1",
                    )
                    if (!isTrial) return resolved
                    if (ncmAllowTrial && trialFallback == null) trialFallback = resolved
                } catch (_: Exception) {
                    // 尝试下一档音质
                }
            }
            if (ncmAllowTrial && trialFallback != null) return trialFallback
            if (!allowFallback) {
                val hint = when {
                    rejectedActualLevel.isNotBlank() ->
                        "当前账号无法播放「${ncmLevelLabel(targetQuality)}」（服务端仅返回「${ncmLevelLabel(rejectedActualLevel)}」），可开启自动降级或切换音质"
                    !ncmAllowTrial && sawTrial ->
                        "当前账号仅可试听「${ncmLevelLabel(targetQuality)}」（已关闭试听片段播放）"
                    sawNetworkError ->
                        "获取「${ncmLevelLabel(targetQuality)}」播放链接失败，请检查网络或重试"
                    else ->
                        "当前账号无「${ncmLevelLabel(targetQuality)}」播放权限，可开启自动降级或切换音质"
                }
                return ResolvedPlayUrl(url = "", requestedLevel = targetQuality, source = "v1", error = hint)
            }
            if (!ncmAllowTrial && sawTrial) {
                return ResolvedPlayUrl(
                    url = "",
                    requestedLevel = targetQuality,
                    source = "v1",
                    error = "当前曲目仅提供试听片段（已在设置中关闭试听播放）"
                )
            }
            if (sawNetworkError) {
                return ResolvedPlayUrl(
                    url = "",
                    requestedLevel = targetQuality,
                    source = "v1",
                    error = "获取播放链接失败，请检查网络连接"
                )
            }
        }
        return ResolvedPlayUrl(
            url = "https://music.163.com/song/media/outer/url?id=$songId.mp3",
            requestedLevel = targetQuality,
            actualLevel = "standard",
            bitrate = 128000,
            isTrial = false,
            degraded = targetQuality != "standard",
            source = "outer",
        )
    }

    private fun resolveQmPlayUrl(songMid: String): String? {
        if (songMid.isBlank()) return null
        val guid = UUID.randomUUID().toString().replace("-", "")
        val filenames = JSONArray().apply {
            put("M800${songMid}${songMid}.mp3")
            put("M500${songMid}${songMid}.mp3")
            put("C400${songMid}${songMid}.m4a")
        }
        val mids = JSONArray().apply {
            repeat(3) { put(songMid) }
        }
        val types = JSONArray().apply {
            repeat(3) { put(0) }
        }
        val payload = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("uin", "")
                put("format", "json")
                put("ct", 24)
                put("cv", 4747474)
                put("platform", "yqq.json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("needNewCode", 1)
            })
            put("req_0", JSONObject().apply {
                put("module", "music.vkey.GetVkey")
                put("method", "UrlGetVkey")
                put("param", JSONObject().apply {
                    put("guid", guid)
                    put("songmid", mids)
                    put("filename", filenames)
                    put("songtype", types)
                    put("uin", "")
                    put("ctx", 0)
                })
            })
        }
        val headers = JSONObject().apply {
            put("Content-Type", "application/json")
            put("Referer", "https://y.qq.com/")
            put("Origin", "https://y.qq.com")
        }.toString()
        val resp = request("https://u.y.qq.com/cgi-bin/musicu.fcg", "POST", headers, payload.toString())
        if (!resp.optBoolean("ok")) return null
        return try {
            val json = JSONObject(resp.optString("body"))
            val data = json.optJSONObject("req_0")?.optJSONObject("data") ?: return null
            val sipArr = data.optJSONArray("sip")
            var sip = "https://isure.stream.qqmusic.qq.com/"
            if (sipArr != null) {
                for (i in 0 until sipArr.length()) {
                    val s = sipArr.optString(i)
                    if (s.startsWith("http")) {
                        sip = s
                        break
                    }
                }
            }
            val infos = data.optJSONArray("midurlinfo") ?: return null
            for (i in 0 until infos.length()) {
                val purl = infos.optJSONObject(i)?.optString("purl") ?: ""
                if (purl.isNotBlank()) {
                    return if (purl.startsWith("http")) purl else "$sip$purl"
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveKgPlayUrl(hash: String): String? {
        if (hash.isBlank()) return null
        val url = "https://www.kugou.com/yy/index.php?r=play/getdata&hash=${URLEncoder.encode(hash, "UTF-8")}"
        val mid = UUID.randomUUID().toString().replace("-", "")
        val headers = JSONObject().apply {
            put("Referer", "https://www.kugou.com/")
            put("Cookie", "kg_mid=$mid")
        }.toString()
        val resp = request(url, "GET", headers)
        if (!resp.optBoolean("ok")) return null
        return try {
            val json = JSONObject(resp.optString("body"))
            val data = json.optJSONObject("data") ?: return null
            val playUrl = data.optString("play_url").ifBlank { data.optString("play_backup_url") }
            playUrl.takeIf { it.startsWith("http") }
        } catch (_: Exception) {
            null
        }
    }
}
