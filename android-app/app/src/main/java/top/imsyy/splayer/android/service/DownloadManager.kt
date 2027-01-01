package top.imsyy.splayer.android.service

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 显式离线歌曲下载管理器
 *
 * 将在线音频下载至应用外部音乐目录（不受 LRU 歌曲缓存淘汰影响），
 * 进度与状态持久化于 SongCacheManager 的 `downloads` 表
 */
class DownloadManager(
    context: Context,
    private val store: SongCacheManager,
) {
    private val downloadDir: File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir,
        "SPlayer"
    ).apply { mkdirs() }

    private val executor = Executors.newFixedThreadPool(2)
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()

    var onChanged: ((JSONArray) -> Unit)? = null

    fun taskIdFor(item: QueueItem): String = store.stableKeyFor(item)

    /** 查询曲目是否已完整下载至本地离线目录 */
    fun findDownloadedPath(item: QueueItem): String? =
        store.findCompletedDownloadPath(taskIdFor(item))

    /** 列出全部下载任务 */
    fun getAllJson(): JSONArray = store.getDownloadsJson()

    /** 添加或重试下载任务 */
    fun enqueue(item: QueueItem) {
        val taskId = taskIdFor(item)
        if (taskId.isBlank() || item.source.lowercase() !in setOf("ncm", "qm", "kg")) return
        if (findDownloadedPath(item) != null) return
        if (cancelFlags.containsKey(taskId)) return

        val cancelFlag = AtomicBoolean(false)
        cancelFlags[taskId] = cancelFlag

        val reqLevel = if (item.source.equals("ncm", true)) PlatformHttp.ncmQuality else ""
        val initialRow = ContentValues().apply {
            put("task_id", taskId)
            put("source", item.source.lowercase())
            put("track_id", store.trackIdFor(item))
            put("title", item.title.ifBlank { "未知曲目" })
            put("artist", item.artist.ifBlank { "未知歌手" })
            put("album", item.album)
            put("cover_url", item.coverUrl)
            put("requested_level", reqLevel)
            put("actual_level", "")
            put("bitrate", 0)
            put("file_path", "")
            put("total_bytes", 0L)
            put("downloaded_bytes", 0L)
            put("status", "queued")
            put("error", "")
            put("track_json", item.toJson().toString())
            put("created_at", System.currentTimeMillis())
        }
        store.upsertDownload(initialRow)
        notifyChanged()

        executor.execute {
            var conn: HttpURLConnection? = null
            var partFile: File? = null
            try {
                if (cancelFlag.get()) {
                    store.updateDownloadProgress(taskId, 0L, 0L, "canceled")
                    return@execute
                }
                val info = PlatformHttp.resolveOnlinePlayInfo(
                    item.source,
                    item.songId,
                    item.songMid,
                    item.songHash
                )
                if (info.url.isBlank()) {
                    store.updateDownloadProgress(taskId, 0L, 0L, "failed", info.error.ifBlank { "无法获取下载链接" })
                    return@execute
                }
                if (info.isTrial) {
                    store.updateDownloadProgress(taskId, 0L, 0L, "failed", "试听片段不支持离线下载")
                    return@execute
                }

                downloadDir.mkdirs()
                val ext = guessExt(info.url, info.actualLevel)
                val safeName = sanitizeName("${item.artist} - ${item.title}")
                    .ifBlank { taskId.replace(":", "_") }
                val finalFile = File(downloadDir, "${safeName}_${taskId.hashCode().toUInt()}.$ext")
                partFile = File(downloadDir, "${finalFile.name}.part")

                conn = (URL(info.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("Referer", "https://music.163.com/")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    store.updateDownloadProgress(taskId, 0L, 0L, "failed", "HTTP $code")
                    return@execute
                }
                val totalLen = conn.contentLengthLong.coerceAtLeast(info.size)
                store.upsertDownload(ContentValues().apply {
                    put("task_id", taskId)
                    put("source", item.source.lowercase())
                    put("track_id", store.trackIdFor(item))
                    put("title", item.title.ifBlank { "未知曲目" })
                    put("artist", item.artist.ifBlank { "未知歌手" })
                    put("album", item.album)
                    put("cover_url", item.coverUrl)
                    put("requested_level", info.requestedLevel)
                    put("actual_level", info.actualLevel)
                    put("bitrate", info.bitrate)
                    put("file_path", finalFile.absolutePath)
                    put("total_bytes", totalLen)
                    put("downloaded_bytes", 0L)
                    put("status", "downloading")
                    put("error", "")
                    put("track_json", item.toJson().toString())
                    put("created_at", System.currentTimeMillis())
                })
                notifyChanged()

                var downloaded = 0L
                var lastPushAt = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (cancelFlag.get()) {
                                partFile.delete()
                                store.updateDownloadProgress(taskId, downloaded, totalLen, "canceled")
                                return@execute
                            }
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastPushAt >= 250L) {
                                lastPushAt = now
                                store.updateDownloadProgress(taskId, downloaded, totalLen, "downloading")
                                notifyChanged()
                            }
                        }
                    }
                }

                if (downloaded <= 0L) {
                    partFile.delete()
                    store.updateDownloadProgress(taskId, 0L, totalLen, "failed", "空文件")
                    return@execute
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.delete()
                    store.updateDownloadProgress(taskId, 0L, totalLen, "failed", "写入失败")
                    return@execute
                }
                store.updateDownloadProgress(taskId, finalFile.length(), finalFile.length(), "done")
            } catch (e: Exception) {
                runCatching { partFile?.delete() }
                store.updateDownloadProgress(taskId, 0L, 0L, "failed", e.message ?: "下载异常")
            } finally {
                conn?.disconnect()
                cancelFlags.remove(taskId)
                notifyChanged()
            }
        }
    }

    /** 取消正在进行的下载任务 */
    fun cancel(taskId: String) {
        cancelFlags[taskId]?.set(true)
        store.updateDownloadProgress(taskId, 0L, 0L, "canceled")
        notifyChanged()
    }

    /** 删除下载记录及本地离线音频文件 */
    fun delete(taskId: String) {
        cancelFlags[taskId]?.set(true)
        val path = store.deleteDownloadRecord(taskId)
        if (!path.isNullOrBlank()) {
            runCatching { File(path).delete() }
            runCatching { File("$path.part").delete() }
        }
        notifyChanged()
    }

    fun release() {
        cancelFlags.values.forEach { it.set(true) }
        executor.shutdownNow()
    }

    private fun notifyChanged() {
        onChanged?.invoke(getAllJson())
    }

    private fun guessExt(url: String, level: String): String {
        val clean = url.substringBefore('?').lowercase()
        return when {
            clean.endsWith(".flac") || level in setOf("lossless", "hires", "jymaster", "jyeffect") -> "flac"
            clean.endsWith(".m4a") -> "m4a"
            clean.endsWith(".ogg") -> "ogg"
            clean.endsWith(".wav") -> "wav"
            else -> "mp3"
        }
    }

    private fun sanitizeName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(60)
}
