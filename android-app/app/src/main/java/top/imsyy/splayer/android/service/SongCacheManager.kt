package top.imsyy.splayer.android.service

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** 歌曲缓存命中结果（含真实音质与缓存来源标记） */
data class SongCacheHit(
    val cacheKey: String,
    val filePath: String,
    val filename: String,
    val qualityInfo: ResolvedPlayUrl,
)

/** 缓存淘汰/保留策略 */
object CacheStrategy {
    const val LRU = "lru"           // 最近播放优先（淘汰最久未播放）
    const val PLAY_COUNT = "playCount" // 播放次数优先（淘汰播放次数最少）
    const val FIFO = "fifo"         // 最新缓存优先（淘汰最早缓存）

    fun normalize(raw: String?): String = when (raw) {
        PLAY_COUNT -> PLAY_COUNT
        FIFO -> FIFO
        else -> LRU
    }
}

/**
 * 在线歌曲磁盘缓存与播放次数统计管理器
 *
 * 复用 SPlayer-Next 桌面端 `song_cache` 与 `play_history` 表结构（SQLite），
 * 额外支持「最近播放 / 播放次数 / 缓存时间」三种淘汰策略与最大缓存上限控制
 */
class SongCacheManager(private val context: Context) {

    private class CacheDbHelper(context: Context) :
        SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS song_cache (
                    cache_key TEXT PRIMARY KEY,
                    source TEXT NOT NULL,
                    track_id TEXT NOT NULL,
                    filename TEXT NOT NULL,
                    size INTEGER NOT NULL,
                    mime TEXT,
                    requested_level TEXT,
                    actual_level TEXT,
                    bitrate INTEGER NOT NULL DEFAULT 0,
                    degraded INTEGER NOT NULL DEFAULT 0,
                    cached_at INTEGER NOT NULL,
                    last_used_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_song_cache_last_used ON song_cache(last_used_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_song_cache_cached_at ON song_cache(cached_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_song_cache_track ON song_cache(source, track_id)")

            // 对齐上游 electron/main/database/index.ts 的 play_history 结构
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS play_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    track_id TEXT NOT NULL,
                    source TEXT NOT NULL,
                    started_at INTEGER NOT NULL,
                    listened_ms INTEGER NOT NULL,
                    track_json TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_play_history_started ON play_history(started_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_play_history_track ON play_history(source, track_id)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            onCreate(db)
        }
    }

    private val dbHelper = CacheDbHelper(context.applicationContext)
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cacheDir: File = File(context.cacheDir, "songs").apply { mkdirs() }
    private val downloadExecutor = Executors.newFixedThreadPool(MAX_CONCURRENT)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Boolean>()
    private val dbLock = Any()

    @Volatile
    var enabled: Boolean = prefs.getBoolean(KEY_ENABLED, false)
        private set

    /** 最大缓存上限（MB），0 表示不限制 */
    @Volatile
    var sizeLimitMb: Int = prefs.getInt(KEY_SIZE_LIMIT_MB, DEFAULT_SIZE_LIMIT_MB).coerceAtLeast(0)
        private set

    /** 缓存挑选与淘汰策略 */
    @Volatile
    var strategy: String = CacheStrategy.normalize(prefs.getString(KEY_STRATEGY, CacheStrategy.LRU))
        private set

    /** 正在播放的缓存文件名，防止淘汰时误删 */
    @Volatile
    var pinnedFilename: String? = null

    init {
        scope.launch { cleanupOrphans() }
    }

    /** 统一计算曲目稳定 ID（用于 play_history 与 song_cache 关联） */
    fun trackIdFor(item: QueueItem): String = when (item.source.lowercase()) {
        "ncm" -> item.songId.ifBlank { item.id }
        "qm" -> item.songMid.ifBlank { item.songId.ifBlank { item.id } }
        "kg" -> item.songHash.ifBlank { item.songId.ifBlank { item.id } }
        else -> item.path.ifBlank { item.id }
    }

    /** 生成包含平台与目标音质的唯一缓存键 */
    fun cacheKeyFor(item: QueueItem, requestedLevel: String): String {
        val tid = trackIdFor(item)
        return when (item.source.lowercase()) {
            "ncm" -> "ncm:$tid:${requestedLevel.ifBlank { "lossless" }}"
            "qm" -> "qm:$tid"
            "kg" -> "kg:$tid"
            else -> ""
        }
    }

    /** 更新缓存配置并按新策略立即执行淘汰 */
    fun updateConfig(enabled: Boolean, sizeLimitMb: Int, strategy: String) {
        this.enabled = enabled
        this.sizeLimitMb = sizeLimitMb.coerceAtLeast(0)
        this.strategy = CacheStrategy.normalize(strategy)
        prefs.edit()
            .putBoolean(KEY_ENABLED, this.enabled)
            .putInt(KEY_SIZE_LIMIT_MB, this.sizeLimitMb)
            .putString(KEY_STRATEGY, this.strategy)
            .apply()
        if (this.enabled) {
            scope.launch { evictIfNeeded() }
        }
    }

    /** 导出缓存配置、占用与播放次数统计 JSON */
    fun getConfigAndStatsJson(): JSONObject {
        val (bytes, count) = getDiskStats()
        val (totalPlays, uniqueTracks) = getPlayStatsSummary()
        return JSONObject().apply {
            put("enabled", enabled)
            put("sizeLimitMb", sizeLimitMb)
            put("strategy", strategy)
            put("songBytes", bytes)
            put("songFiles", count)
            put("totalPlays", totalPlays)
            put("uniquePlayedTracks", uniqueTracks)
        }
    }

    /** 查询磁盘歌曲缓存真实字节数与文件数 */
    fun getDiskStats(): Pair<Long, Int> = synchronized(dbLock) {
        var bytes = 0L
        var count = 0
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT COALESCE(SUM(size), 0), COUNT(*) FROM song_cache",
                null
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    bytes = cursor.getLong(0)
                    count = cursor.getInt(1)
                }
            }
        }
        bytes to count
    }

    /** 查询累计播放次数与去重曲目数 */
    fun getPlayStatsSummary(): Pair<Int, Int> = synchronized(dbLock) {
        var total = 0
        var unique = 0
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT COUNT(*), COUNT(DISTINCT (source || ':' || track_id)) FROM play_history",
                null
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    total = cursor.getInt(0)
                    unique = cursor.getInt(1)
                }
            }
        }
        total to unique
    }

    /** 记录一条播放历史（对齐上游 play_history 表，供按播放次数淘汰与统计复用） */
    fun recordPlay(item: QueueItem, listenedMs: Long = 0L) {
        val trackId = trackIdFor(item)
        if (trackId.isBlank()) return
        val source = item.source.lowercase()
        val now = System.currentTimeMillis()
        scope.launch {
            synchronized(dbLock) {
                runCatching {
                    val values = ContentValues().apply {
                        put("track_id", trackId)
                        put("source", source)
                        put("started_at", now)
                        put("listened_ms", listenedMs.coerceAtLeast(0L))
                        put("track_json", item.toJson().toString())
                    }
                    dbHelper.writableDatabase.insert("play_history", null, values)
                }
            }
        }
    }

    /** 查询指定缓存键是否命中且本地文件完整 */
    fun lookup(cacheKey: String): SongCacheHit? {
        if (!enabled || cacheKey.isBlank()) return null
        val row = synchronized(dbLock) {
            var found: SongCacheHit? = null
            runCatching {
                dbHelper.readableDatabase.rawQuery(
                    """
                    SELECT filename, size, requested_level, actual_level, bitrate, degraded
                    FROM song_cache WHERE cache_key = ? LIMIT 1
                    """.trimIndent(),
                    arrayOf(cacheKey)
                ).use { c ->
                    if (c.moveToFirst()) {
                        val filename = c.getString(0)
                        val file = File(cacheDir, filename)
                        if (file.exists() && file.length() > 0L) {
                            found = SongCacheHit(
                                cacheKey = cacheKey,
                                filePath = file.absolutePath,
                                filename = filename,
                                qualityInfo = ResolvedPlayUrl(
                                    url = file.absolutePath,
                                    requestedLevel = c.getString(2) ?: "",
                                    actualLevel = c.getString(3) ?: "",
                                    bitrate = c.getInt(4),
                                    size = c.getLong(1),
                                    isTrial = false,
                                    degraded = c.getInt(5) != 0,
                                    source = "cache",
                                )
                            )
                        } else {
                            dbHelper.writableDatabase.delete("song_cache", "cache_key = ?", arrayOf(cacheKey))
                        }
                    }
                }
            }
            found
        } ?: return null

        touchLastUsed(cacheKey)
        return row
    }

    /** 更新最近播放时间（供 LRU 策略使用） */
    private fun touchLastUsed(cacheKey: String) {
        val now = System.currentTimeMillis()
        scope.launch {
            synchronized(dbLock) {
                runCatching {
                    val values = ContentValues().apply { put("last_used_at", now) }
                    dbHelper.writableDatabase.update("song_cache", values, "cache_key = ?", arrayOf(cacheKey))
                }
            }
        }
    }

    /** 若本地缓存解码损坏则移除记录和文件 */
    fun invalidate(cacheKey: String) {
        if (cacheKey.isBlank()) return
        synchronized(dbLock) {
            runCatching {
                dbHelper.readableDatabase.rawQuery(
                    "SELECT filename FROM song_cache WHERE cache_key = ?",
                    arrayOf(cacheKey)
                ).use { c ->
                    while (c.moveToNext()) {
                        val f = File(cacheDir, c.getString(0))
                        if (f.exists()) f.delete()
                    }
                }
                dbHelper.writableDatabase.delete("song_cache", "cache_key = ?", arrayOf(cacheKey))
            }
        }
    }

    /** 后台异步缓存音频流（自动去重、拒绝 HTML/JSON 假音频、跳过试听片段并按策略淘汰） */
    fun scheduleDownload(item: QueueItem, cacheKey: String, info: ResolvedPlayUrl) {
        if (!enabled || cacheKey.isBlank() || info.isTrial || !info.url.startsWith("http")) return
        val source = item.source.lowercase()
        val trackId = trackIdFor(item)
        if (source !in setOf("ncm", "qm", "kg") || trackId.isBlank()) return
        if (inFlight.putIfAbsent(cacheKey, true) != null) return

        downloadExecutor.execute {
            val filename = filenameFor(cacheKey)
            val finalFile = File(cacheDir, filename)
            val partFile = File(cacheDir, "$filename.part")
            var conn: HttpURLConnection? = null
            try {
                cacheDir.mkdirs()
                val cap = sizeLimitBytes()
                if (info.size > 0L && info.size > cap) return@execute

                conn = (URL(info.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 12000
                    readTimeout = 20000
                    instanceFollowRedirects = true
                    setRequestProperty("Referer", "https://music.163.com/")
                }
                val code = conn.responseCode
                if (code !in 200..299) return@execute
                val mime = conn.contentType
                if (isRejectedMime(mime)) return@execute
                val declaredLen = conn.contentLengthLong
                if (declaredLen > 0L && declaredLen > cap) return@execute

                var written = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            written += read
                            if (written > cap) {
                                partFile.delete()
                                return@execute
                            }
                            output.write(buf, 0, read)
                        }
                    }
                }

                if (written <= 0L || !looksLikeAudio(partFile)) {
                    partFile.delete()
                    return@execute
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.delete()
                    return@execute
                }

                val now = System.currentTimeMillis()
                synchronized(dbLock) {
                    val values = ContentValues().apply {
                        put("cache_key", cacheKey)
                        put("source", source)
                        put("track_id", trackId)
                        put("filename", filename)
                        put("size", finalFile.length())
                        put("mime", mime ?: "")
                        put("requested_level", info.requestedLevel)
                        put("actual_level", info.actualLevel)
                        put("bitrate", info.bitrate)
                        put("degraded", if (info.degraded) 1 else 0)
                        put("cached_at", now)
                        put("last_used_at", now)
                    }
                    dbHelper.writableDatabase.insertWithOnConflict(
                        "song_cache",
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
                evictIfNeeded()
            } catch (_: Exception) {
                runCatching { partFile.delete() }
            } finally {
                conn?.disconnect()
                inFlight.remove(cacheKey)
            }
        }
    }

    /** 清空全部在线歌曲缓存文件与数据库索引 */
    fun clearAll() {
        synchronized(dbLock) {
            runCatching { dbHelper.writableDatabase.delete("song_cache", null, null) }
            cacheDir.listFiles()?.forEach { child ->
                if (child.name != pinnedFilename) {
                    runCatching { child.deleteRecursively() }
                }
            }
        }
    }

    /** 释放后台资源 */
    fun release() {
        downloadExecutor.shutdownNow()
    }

    private fun sizeLimitBytes(): Long =
        if (sizeLimitMb > 0) sizeLimitMb.toLong() * 1024L * 1024L else Long.MAX_VALUE

    /** 按用户选择的淘汰策略（最近播放 / 播放次数 / 缓存时间）清理超限条目 */
    private fun evictIfNeeded() {
        val cap = sizeLimitBytes()
        if (cap == Long.MAX_VALUE) return
        val orderBy = when (strategy) {
            CacheStrategy.PLAY_COUNT -> "COALESCE(p.plays, 0) ASC, s.last_used_at ASC"
            CacheStrategy.FIFO -> "s.cached_at ASC, s.last_used_at ASC"
            else -> "s.last_used_at ASC, COALESCE(p.plays, 0) ASC"
        }
        synchronized(dbLock) {
            var current = getTotalSizeLocked()
            if (current <= cap) return
            val sql = """
                SELECT s.cache_key, s.filename, s.size
                FROM song_cache s
                LEFT JOIN (
                    SELECT source, track_id, COUNT(*) AS plays
                    FROM play_history
                    GROUP BY source, track_id
                ) p ON p.source = s.source AND p.track_id = s.track_id
                ORDER BY $orderBy
                LIMIT 32
            """.trimIndent()

            var safety = 0
            while (current > cap && safety++ < 20) {
                val victims = mutableListOf<Triple<String, String, Long>>()
                dbHelper.readableDatabase.rawQuery(sql, null).use { c ->
                    while (c.moveToNext()) {
                        val key = c.getString(0)
                        val name = c.getString(1)
                        val size = c.getLong(2)
                        if (name != pinnedFilename) {
                            victims.add(Triple(key, name, size))
                        }
                    }
                }
                if (victims.isEmpty()) break
                for ((key, name, size) in victims) {
                    runCatching { File(cacheDir, name).delete() }
                    dbHelper.writableDatabase.delete("song_cache", "cache_key = ?", arrayOf(key))
                    current -= size
                    if (current <= cap) break
                }
            }
        }
    }

    private fun getTotalSizeLocked(): Long {
        var total = 0L
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT COALESCE(SUM(size), 0) FROM song_cache",
                null
            ).use { c ->
                if (c.moveToFirst()) total = c.getLong(0)
            }
        }
        return total
    }

    /** 启动时清理残留 .part、无记录孤儿文件与缺失文件的索引行 */
    private fun cleanupOrphans() {
        synchronized(dbLock) {
            val entries = cacheDir.listFiles() ?: return
            for (f in entries) {
                if (f.name.endsWith(".part")) {
                    runCatching { f.delete() }
                }
            }
            val known = mutableMapOf<String, String>() // filename -> cache_key
            runCatching {
                dbHelper.readableDatabase.rawQuery(
                    "SELECT cache_key, filename FROM song_cache",
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        known[c.getString(1)] = c.getString(0)
                    }
                }
            }
            for (f in entries) {
                if (f.isFile && !f.name.endsWith(".part") && !known.containsKey(f.name)) {
                    runCatching { f.delete() }
                }
            }
            for ((filename, key) in known) {
                if (!File(cacheDir, filename).exists()) {
                    runCatching {
                        dbHelper.writableDatabase.delete("song_cache", "cache_key = ?", arrayOf(key))
                    }
                }
            }
        }
    }

    private fun filenameFor(cacheKey: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(cacheKey.toByteArray(Charsets.UTF_8))
        val hex = buildString {
            for (i in 0 until 8) append(String.format("%02x", digest[i]))
        }
        return "$hex.bin"
    }

    private fun isRejectedMime(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        val lower = mime.lowercase()
        return REJECTED_MIME_PREFIXES.any { lower.startsWith(it) }
    }

    private fun looksLikeAudio(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val first = input.read()
            first != -1 && first != 0x3c && first != 0x7b && first != 0x5b
        }
    }.getOrDefault(false)

    companion object {
        private const val DB_NAME = "splayer_cache.db"
        private const val DB_VERSION = 1
        private const val PREFS_NAME = "splayer_song_cache"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_SIZE_LIMIT_MB = "size_limit_mb"
        private const val KEY_STRATEGY = "strategy"
        private const val DEFAULT_SIZE_LIMIT_MB = 1024
        private const val MAX_CONCURRENT = 2
        private val REJECTED_MIME_PREFIXES = listOf(
            "text/html",
            "application/json",
            "application/xml",
            "text/xml",
        )
    }
}
