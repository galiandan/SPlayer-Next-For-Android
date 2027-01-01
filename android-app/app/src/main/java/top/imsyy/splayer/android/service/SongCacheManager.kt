package top.imsyy.splayer.android.service

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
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
    const val LRU = "lru"
    const val PLAY_COUNT = "playCount"
    const val FIFO = "fifo"

    fun normalize(raw: String?): String = when (raw) {
        PLAY_COUNT -> PLAY_COUNT
        FIFO -> FIFO
        else -> LRU
    }
}

/**
 * 在线歌曲磁盘缓存、歌词离线缓存、本地收藏歌单、下载记录与播放历史统计管理器（SQLite）
 *
 * 复用 SPlayer-Next 桌面端 `song_cache` 与 `play_history` 表结构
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

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS lyric_cache (
                    track_key TEXT PRIMARY KEY,
                    format TEXT NOT NULL,
                    label TEXT NOT NULL,
                    content TEXT NOT NULL,
                    trans TEXT,
                    roma TEXT,
                    cached_at INTEGER NOT NULL
                )
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS local_favorites (
                    track_key TEXT PRIMARY KEY,
                    source TEXT NOT NULL,
                    track_id TEXT NOT NULL,
                    track_json TEXT NOT NULL,
                    added_at INTEGER NOT NULL
                )
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS local_playlists (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS local_playlist_tracks (
                    playlist_id TEXT NOT NULL,
                    track_key TEXT NOT NULL,
                    track_json TEXT NOT NULL,
                    added_at INTEGER NOT NULL,
                    PRIMARY KEY (playlist_id, track_key)
                )
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS downloads (
                    task_id TEXT PRIMARY KEY,
                    source TEXT NOT NULL,
                    track_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    album TEXT NOT NULL,
                    cover_url TEXT,
                    requested_level TEXT,
                    actual_level TEXT,
                    bitrate INTEGER NOT NULL DEFAULT 0,
                    file_path TEXT,
                    total_bytes INTEGER NOT NULL DEFAULT 0,
                    downloaded_bytes INTEGER NOT NULL DEFAULT 0,
                    status TEXT NOT NULL,
                    error TEXT,
                    track_json TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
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

    /** 统一生成跨会话稳定的曲目键（不含音质档位） */
    fun stableKeyFor(item: QueueItem): String = "${item.source.lowercase()}:${trackIdFor(item)}"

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
        val (lyricBytes, lyricCount) = getLyricCacheStats()
        val (totalPlays, uniqueTracks) = getPlayStatsSummary()
        return JSONObject().apply {
            put("enabled", enabled)
            put("sizeLimitMb", sizeLimitMb)
            put("strategy", strategy)
            put("songBytes", bytes)
            put("songFiles", count)
            put("lyricBytes", lyricBytes)
            put("lyricCount", lyricCount)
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

    /** 同步写入一条播放历史并返回行 ID，供后续回写 listened_ms */
    fun recordPlay(item: QueueItem, listenedMs: Long = 0L): Long {
        val trackId = trackIdFor(item)
        if (trackId.isBlank()) return -1L
        val source = item.source.lowercase()
        val now = System.currentTimeMillis()
        return synchronized(dbLock) {
            runCatching {
                val values = ContentValues().apply {
                    put("track_id", trackId)
                    put("source", source)
                    put("started_at", now)
                    put("listened_ms", listenedMs.coerceAtLeast(0L))
                    put("track_json", item.toJson().toString())
                }
                dbHelper.writableDatabase.insert("play_history", null, values)
            }.getOrDefault(-1L)
        }
    }

    /** 更新指定播放记录的累计收听时长（毫秒） */
    fun updatePlayListenedMs(rowId: Long, listenedMs: Long) {
        if (rowId <= 0L || listenedMs <= 0L) return
        scope.launch {
            synchronized(dbLock) {
                runCatching {
                    val values = ContentValues().apply { put("listened_ms", listenedMs) }
                    dbHelper.writableDatabase.update("play_history", values, "id = ?", arrayOf(rowId.toString()))
                }
            }
        }
    }

    /** 聚合返回听歌统计页数据（汇总指标、最近播放与最常播放） */
    fun getPlayStatsPageJson(limit: Int = 50): JSONObject {
        val safeLimit = limit.coerceIn(10, 100)
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStart = cal.timeInMillis
        val daysFromMonday = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
        val weekStart = dayStart - daysFromMonday * 86_400_000L

        return synchronized(dbLock) {
            val db = dbHelper.readableDatabase
            fun scalarLong(sql: String, vararg args: String): Long {
                db.rawQuery(sql, if (args.isEmpty()) null else args).use { c ->
                    return if (c.moveToFirst()) c.getLong(0) else 0L
                }
            }

            val todayMs = scalarLong("SELECT COALESCE(SUM(listened_ms), 0) FROM play_history WHERE started_at >= ?", dayStart.toString())
            val weekMs = scalarLong("SELECT COALESCE(SUM(listened_ms), 0) FROM play_history WHERE started_at >= ?", weekStart.toString())
            val totalMs = scalarLong("SELECT COALESCE(SUM(listened_ms), 0) FROM play_history")
            val weekPlays = scalarLong("SELECT COUNT(*) FROM play_history WHERE started_at >= ?", weekStart.toString())
            val totalPlays = scalarLong("SELECT COUNT(*) FROM play_history")
            val uniqueTracks = scalarLong("SELECT COUNT(DISTINCT (source || ':' || track_id)) FROM play_history")

            // 计算连续听歌天数
            val days = mutableListOf<String>()
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            db.rawQuery("SELECT started_at FROM play_history ORDER BY started_at DESC LIMIT 1000", null).use { c ->
                val seen = LinkedHashSet<String>()
                while (c.moveToNext()) {
                    seen.add(fmt.format(Date(c.getLong(0))))
                }
                days.addAll(seen)
            }
            val todayKey = fmt.format(Date(now))
            val yesterdayKey = fmt.format(Date(now - 86_400_000L))
            var streak = 0
            if (days.isNotEmpty() && (days[0] == todayKey || days[0] == yesterdayKey)) {
                val present = days.toSet()
                val cursor = Calendar.getInstance().apply {
                    timeInMillis = if (days[0] == todayKey) now else now - 86_400_000L
                }
                while (present.contains(fmt.format(cursor.time))) {
                    streak++
                    cursor.add(Calendar.DAY_OF_YEAR, -1)
                }
            }

            // 最近播放（按曲目去重，保留最新一条）
            val recentArr = JSONArray()
            db.rawQuery(
                """
                SELECT track_json, MAX(started_at) AS last_at, COUNT(*) AS plays
                FROM play_history
                GROUP BY source, track_id
                ORDER BY last_at DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(safeLimit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    runCatching {
                        val obj = JSONObject().apply {
                            put("track", JSONObject(c.getString(0)))
                            put("lastPlayedAt", c.getLong(1))
                            put("playCount", c.getInt(2))
                        }
                        recentArr.put(obj)
                    }
                }
            }

            // 最常播放
            val topArr = JSONArray()
            db.rawQuery(
                """
                SELECT track_json, COUNT(*) AS plays, MAX(started_at) AS last_at
                FROM play_history
                GROUP BY source, track_id
                ORDER BY plays DESC, last_at DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(safeLimit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    runCatching {
                        val obj = JSONObject().apply {
                            put("track", JSONObject(c.getString(0)))
                            put("playCount", c.getInt(1))
                            put("lastPlayedAt", c.getLong(2))
                        }
                        topArr.put(obj)
                    }
                }
            }

            JSONObject().apply {
                put("summary", JSONObject().apply {
                    put("todayListenedMs", todayMs)
                    put("weekListenedMs", weekMs)
                    put("totalListenedMs", totalMs)
                    put("weekPlayCount", weekPlays)
                    put("totalPlayCount", totalPlays)
                    put("uniqueTracks", uniqueTracks)
                    put("streakDays", streak)
                })
                put("recent", recentArr)
                put("topTracks", topArr)
            }
        }
    }

    // ==================== 歌词离线缓存 ====================

    fun getLyricCache(trackKey: String): JSONObject? {
        if (trackKey.isBlank()) return null
        return synchronized(dbLock) {
            var res: JSONObject? = null
            runCatching {
                dbHelper.readableDatabase.rawQuery(
                    "SELECT format, label, content, trans, roma FROM lyric_cache WHERE track_key = ? LIMIT 1",
                    arrayOf(trackKey)
                ).use { c ->
                    if (c.moveToFirst()) {
                        res = JSONObject().apply {
                            put("format", c.getString(0))
                            put("label", c.getString(1))
                            put("content", c.getString(2))
                            put("trans", c.getString(3) ?: "")
                            put("roma", c.getString(4) ?: "")
                        }
                    }
                }
            }
            res
        }
    }

    fun saveLyricCache(
        trackKey: String,
        format: String,
        label: String,
        content: String,
        trans: String = "",
        roma: String = "",
    ) {
        if (trackKey.isBlank() || content.isBlank()) return
        val now = System.currentTimeMillis()
        scope.launch {
            synchronized(dbLock) {
                runCatching {
                    val values = ContentValues().apply {
                        put("track_key", trackKey)
                        put("format", format)
                        put("label", label)
                        put("content", content)
                        put("trans", trans)
                        put("roma", roma)
                        put("cached_at", now)
                    }
                    dbHelper.writableDatabase.insertWithOnConflict(
                        "lyric_cache",
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }
        }
    }

    fun getLyricCacheStats(): Pair<Long, Int> = synchronized(dbLock) {
        var bytes = 0L
        var count = 0
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT COALESCE(SUM(LENGTH(content) + LENGTH(COALESCE(trans,'')) + LENGTH(COALESCE(roma,''))), 0), COUNT(*) FROM lyric_cache",
                null
            ).use { c ->
                if (c.moveToFirst()) {
                    bytes = c.getLong(0)
                    count = c.getInt(1)
                }
            }
        }
        bytes to count
    }

    fun clearLyricCache() {
        synchronized(dbLock) {
            runCatching { dbHelper.writableDatabase.delete("lyric_cache", null, null) }
        }
    }

    // ==================== 本地红心收藏与自建歌单 ====================

    fun isLocalFavorite(trackKey: String): Boolean {
        if (trackKey.isBlank()) return false
        return synchronized(dbLock) {
            runCatching {
                dbHelper.readableDatabase.rawQuery(
                    "SELECT 1 FROM local_favorites WHERE track_key = ? LIMIT 1",
                    arrayOf(trackKey)
                ).use { it.moveToFirst() }
            }.getOrDefault(false)
        }
    }

    fun toggleLocalFavorite(item: QueueItem): Boolean {
        val key = stableKeyFor(item)
        if (key.isBlank()) return false
        return synchronized(dbLock) {
            val exists = runCatching {
                dbHelper.readableDatabase.rawQuery(
                    "SELECT 1 FROM local_favorites WHERE track_key = ? LIMIT 1",
                    arrayOf(key)
                ).use { it.moveToFirst() }
            }.getOrDefault(false)
            if (exists) {
                dbHelper.writableDatabase.delete("local_favorites", "track_key = ?", arrayOf(key))
                false
            } else {
                val values = ContentValues().apply {
                    put("track_key", key)
                    put("source", item.source.lowercase())
                    put("track_id", trackIdFor(item))
                    put("track_json", item.toJson().toString())
                    put("added_at", System.currentTimeMillis())
                }
                dbHelper.writableDatabase.insertWithOnConflict(
                    "local_favorites",
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
                true
            }
        }
    }

    fun getLocalFavoritesJson(): JSONArray = synchronized(dbLock) {
        val arr = JSONArray()
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT track_json FROM local_favorites ORDER BY added_at DESC",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    runCatching { arr.put(JSONObject(c.getString(0))) }
                }
            }
        }
        arr
    }

    fun createLocalPlaylist(name: String): JSONObject {
        val cleanName = name.trim().ifBlank { "新建歌单" }
        val id = "local_pl_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        synchronized(dbLock) {
            val values = ContentValues().apply {
                put("id", id)
                put("name", cleanName)
                put("created_at", now)
            }
            dbHelper.writableDatabase.insert("local_playlists", null, values)
        }
        return JSONObject().apply {
            put("id", id)
            put("name", cleanName)
            put("createdAt", now)
            put("trackCount", 0)
            put("coverUrl", "")
        }
    }

    fun deleteLocalPlaylist(playlistId: String) {
        synchronized(dbLock) {
            dbHelper.writableDatabase.delete("local_playlist_tracks", "playlist_id = ?", arrayOf(playlistId))
            dbHelper.writableDatabase.delete("local_playlists", "id = ?", arrayOf(playlistId))
        }
    }

    fun getLocalPlaylistsJson(): JSONArray = synchronized(dbLock) {
        val arr = JSONArray()
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                """
                SELECT p.id, p.name, p.created_at, COUNT(t.track_key) AS cnt,
                       (SELECT track_json FROM local_playlist_tracks WHERE playlist_id = p.id ORDER BY added_at DESC LIMIT 1) AS latest_json
                FROM local_playlists p
                LEFT JOIN local_playlist_tracks t ON t.playlist_id = p.id
                GROUP BY p.id
                ORDER BY p.created_at DESC
                """.trimIndent(),
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val cover = c.getString(4)?.let { raw ->
                        runCatching { JSONObject(raw).optString("coverUrl", "") }.getOrDefault("")
                    } ?: ""
                    arr.put(JSONObject().apply {
                        put("id", c.getString(0))
                        put("name", c.getString(1))
                        put("createdAt", c.getLong(2))
                        put("trackCount", c.getInt(3))
                        put("coverUrl", cover)
                    })
                }
            }
        }
        arr
    }

    fun addTrackToLocalPlaylist(playlistId: String, item: QueueItem) {
        val key = stableKeyFor(item)
        if (playlistId.isBlank() || key.isBlank()) return
        synchronized(dbLock) {
            val values = ContentValues().apply {
                put("playlist_id", playlistId)
                put("track_key", key)
                put("track_json", item.toJson().toString())
                put("added_at", System.currentTimeMillis())
            }
            dbHelper.writableDatabase.insertWithOnConflict(
                "local_playlist_tracks",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
    }

    fun removeTrackFromLocalPlaylist(playlistId: String, trackKey: String) {
        synchronized(dbLock) {
            dbHelper.writableDatabase.delete(
                "local_playlist_tracks",
                "playlist_id = ? AND track_key = ?",
                arrayOf(playlistId, trackKey)
            )
        }
    }

    fun getLocalPlaylistTracksJson(playlistId: String): JSONArray = synchronized(dbLock) {
        val arr = JSONArray()
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT track_json FROM local_playlist_tracks WHERE playlist_id = ? ORDER BY added_at DESC",
                arrayOf(playlistId)
            ).use { c ->
                while (c.moveToNext()) {
                    runCatching { arr.put(JSONObject(c.getString(0))) }
                }
            }
        }
        arr
    }

    // ==================== 离线下载记录（供 DownloadManager 读写） ====================

    fun upsertDownload(row: ContentValues) {
        synchronized(dbLock) {
            runCatching {
                dbHelper.writableDatabase.insertWithOnConflict(
                    "downloads",
                    null,
                    row,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }
        }
    }

    fun updateDownloadProgress(taskId: String, downloaded: Long, total: Long, status: String, error: String = "") {
        synchronized(dbLock) {
            runCatching {
                val values = ContentValues().apply {
                    put("downloaded_bytes", downloaded)
                    if (total > 0L) put("total_bytes", total)
                    put("status", status)
                    put("error", error)
                }
                dbHelper.writableDatabase.update("downloads", values, "task_id = ?", arrayOf(taskId))
            }
        }
    }

    fun findCompletedDownloadPath(taskId: String): String? = synchronized(dbLock) {
        var path: String? = null
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT file_path, status FROM downloads WHERE task_id = ? LIMIT 1",
                arrayOf(taskId)
            ).use { c ->
                if (c.moveToFirst() && c.getString(1) == "done") {
                    val p = c.getString(0)
                    if (!p.isNullOrBlank() && File(p).exists()) path = p
                }
            }
        }
        path
    }

    fun getDownloadsJson(): JSONArray = synchronized(dbLock) {
        val arr = JSONArray()
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT task_id, source, track_id, title, artist, album, cover_url, actual_level, bitrate, file_path, total_bytes, downloaded_bytes, status, error, track_json, created_at FROM downloads ORDER BY created_at DESC",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    arr.put(JSONObject().apply {
                        put("taskId", c.getString(0))
                        put("source", c.getString(1))
                        put("trackId", c.getString(2))
                        put("title", c.getString(3))
                        put("artist", c.getString(4))
                        put("album", c.getString(5))
                        put("coverUrl", c.getString(6) ?: "")
                        put("actualLevel", c.getString(7) ?: "")
                        put("bitrate", c.getInt(8))
                        put("filePath", c.getString(9) ?: "")
                        put("totalBytes", c.getLong(10))
                        put("downloadedBytes", c.getLong(11))
                        put("status", c.getString(12))
                        put("error", c.getString(13) ?: "")
                        put("track", runCatching { JSONObject(c.getString(14)) }.getOrNull())
                        put("createdAt", c.getLong(15))
                    })
                }
            }
        }
        arr
    }

    fun deleteDownloadRecord(taskId: String): String? = synchronized(dbLock) {
        var filePath: String? = null
        runCatching {
            dbHelper.readableDatabase.rawQuery(
                "SELECT file_path FROM downloads WHERE task_id = ? LIMIT 1",
                arrayOf(taskId)
            ).use { c ->
                if (c.moveToFirst()) filePath = c.getString(0)
            }
            dbHelper.writableDatabase.delete("downloads", "task_id = ?", arrayOf(taskId))
        }
        filePath
    }

    // ==================== 在线歌曲 LRU/LFU/FIFO 磁盘缓存 ====================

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

    /** 后台异步缓存音频流 */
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

    fun release() {
        downloadExecutor.shutdownNow()
    }

    private fun sizeLimitBytes(): Long =
        if (sizeLimitMb > 0) sizeLimitMb.toLong() * 1024L * 1024L else Long.MAX_VALUE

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

    private fun cleanupOrphans() {
        synchronized(dbLock) {
            val entries = cacheDir.listFiles() ?: return
            for (f in entries) {
                if (f.name.endsWith(".part")) {
                    runCatching { f.delete() }
                }
            }
            val known = mutableMapOf<String, String>()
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
        private const val DB_VERSION = 2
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
