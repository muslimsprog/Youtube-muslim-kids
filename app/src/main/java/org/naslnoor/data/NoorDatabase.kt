package org.naslnoor.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.contentValuesOf
import org.naslnoor.core.*

class NoorDatabase(context: Context, name: String = "nasl-noor.db") : SQLiteOpenHelper(context, name, null, 2) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        val schema = listOf(
            """CREATE TABLE approved_channels (id TEXT PRIMARY KEY NOT NULL,
                enabled INTEGER NOT NULL CHECK(enabled IN (0,1)), added_at INTEGER NOT NULL)""",
            "CREATE TABLE approved_videos (id TEXT PRIMARY KEY NOT NULL, added_at INTEGER NOT NULL)",
            "CREATE TABLE blocked_videos (id TEXT PRIMARY KEY NOT NULL, added_at INTEGER NOT NULL)",
            """CREATE TABLE channel_cache (id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, description TEXT NOT NULL,
                avatar TEXT NOT NULL, uploads TEXT NOT NULL, cached_at INTEGER NOT NULL, demo_image INTEGER NOT NULL)""",
            """CREATE TABLE video_cache (id TEXT PRIMARY KEY NOT NULL, channel_id TEXT NOT NULL, channel_title TEXT NOT NULL,
                title TEXT NOT NULL, description TEXT NOT NULL, thumbnail TEXT NOT NULL, published INTEGER NOT NULL,
                duration INTEGER NOT NULL, views INTEGER, made_for_kids INTEGER NOT NULL, is_public INTEGER NOT NULL,
                is_live INTEGER NOT NULL, cached_at INTEGER NOT NULL, demo_image INTEGER NOT NULL)""",
            "CREATE INDEX video_channel ON video_cache(channel_id)",
            "CREATE INDEX video_date ON video_cache(published)",
            "CREATE TABLE video_checks (id TEXT PRIMARY KEY NOT NULL, checked_at INTEGER NOT NULL)",
            """CREATE TABLE channel_sync (id TEXT PRIMARY KEY REFERENCES approved_channels(id) ON DELETE CASCADE,
                token TEXT, started INTEGER NOT NULL, last_head INTEGER NOT NULL, head_id TEXT)""",
            "CREATE TABLE favorites (id TEXT PRIMARY KEY NOT NULL, added_at INTEGER NOT NULL)",
            """CREATE TABLE watch_history (id TEXT PRIMARY KEY NOT NULL, watched_at INTEGER NOT NULL,
                position REAL NOT NULL, completed INTEGER NOT NULL)""",
            """CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, youtube_id TEXT)""",
            "CREATE UNIQUE INDEX playlist_youtube ON playlists(youtube_id)",
            """CREATE TABLE playlist_items (playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                video_id TEXT NOT NULL, added_at INTEGER NOT NULL, PRIMARY KEY(playlist_id, video_id))""",
            "CREATE TABLE app_settings (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)",
            "CREATE TABLE daily_usage (day TEXT PRIMARY KEY NOT NULL, millis INTEGER NOT NULL)",
            "INSERT INTO playlists(id,name) VALUES(1,'')"
        )
        schema.forEach { db.execSQL(it) }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2)
        db.execSQL("ALTER TABLE playlists ADD COLUMN youtube_id TEXT")
        db.execSQL("CREATE UNIQUE INDEX playlist_youtube ON playlists(youtube_id)")
    }

    fun catalog(now: Long): Catalog = transaction { db ->
        val videos = db.rows(
            "SELECT v.* FROM video_cache v WHERE $APPROVED_VIDEO ORDER BY v.published DESC, v.id",
            freshness(now), Cursor::toVideo
        )
        val channels = db.rows("""SELECT c.* FROM channel_cache c INNER JOIN approved_channels a ON a.id=c.id
            WHERE a.enabled=1 AND (c.demo_image!=0 OR c.cached_at BETWEEN ? AND ?)
            ORDER BY c.title COLLATE NOCASE""", freshness(now), Cursor::toChannel)
        val videoChannelIds = videos.mapTo(HashSet(), Video::channelId)
        val sourceChannels = db.rows("SELECT * FROM channel_cache WHERE demo_image!=0 OR cached_at BETWEEN ? AND ?",
            freshness(now), Cursor::toChannel).filter { it.id in videoChannelIds }.associateBy(Channel::id)
        val ids = videos.mapTo(HashSet(), Video::id)
        val favorites = db.rows("SELECT id FROM favorites ORDER BY added_at DESC", emptyArray()) { getString(0) }
        val history = db.rows("SELECT * FROM watch_history ORDER BY watched_at DESC", emptyArray(), Cursor::toHistory)
        val playlists = db.rows("SELECT * FROM playlists ORDER BY id", emptyArray()) { Playlist(getLong(0), getString(1)) }
        val entries = db.rows("SELECT playlist_id,video_id FROM playlist_items ORDER BY added_at, rowid",
            emptyArray()) { getLong(0) to getString(1) }
        Catalog(videos, channels, favorites.filter(ids::contains).toCollection(LinkedHashSet()),
            history.filter { it.id in ids }.associateBy(History::id), playlists,
            entries.filter { it.second in ids }.groupBy({ it.first }, { it.second }), sourceChannels)
    }

    fun allowed(id: String, now: Long): Video? = readableDatabase.rows(
        "SELECT v.* FROM video_cache v WHERE v.id=? AND $APPROVED_VIDEO", arrayOf(id, *freshness(now)), Cursor::toVideo
    ).firstOrNull()

    fun management(now: Long): ManagedContent = transaction { db ->
        val channels = db.rows("SELECT * FROM approved_channels ORDER BY added_at DESC", emptyArray(), Cursor::toApproval)
        val channelCache = db.rows("SELECT * FROM channel_cache WHERE cached_at BETWEEN ? AND ?",
            freshness(now), Cursor::toChannel).associateBy(Channel::id)
        val videos = db.rows("""SELECT * FROM video_cache WHERE cached_at BETWEEN ? AND ? AND
            (id IN (SELECT id FROM approved_videos) OR id IN (SELECT id FROM blocked_videos))""",
            freshness(now), Cursor::toVideo).associateBy(Video::id)
        ManagedContent(channels.map { it to channelCache[it.id] },
            db.ids("approved_videos").map { it to videos[it] }, db.ids("blocked_videos").map { it to videos[it] })
    }

    fun approveChannel(channel: Channel, now: Long) = transaction { db ->
        db.insertWithOnConflict("approved_channels", null, contentValuesOf("id" to channel.id,
            "enabled" to 1, "added_at" to now), SQLiteDatabase.CONFLICT_IGNORE)
        db.update("approved_channels", contentValuesOf("enabled" to 1), "id=?", arrayOf(channel.id))
        db.cacheChannel(channel)
    }

    fun setChannelEnabled(id: String, enabled: Boolean) {
        writableDatabase.update("approved_channels", contentValuesOf("enabled" to enabled), "id=?", arrayOf(id))
    }

    fun removeChannel(id: String) = transaction { db ->
        db.remove("approved_channels", id)
        db.remove("channel_cache", id)
        db.discardChannelVideos(id)
    }

    fun updateChannels(requested: List<String>, found: List<Channel>, now: Long) = transaction { db ->
        val index = found.associateBy(Channel::id)
        requested.forEach { id ->
            if (db.rows("SELECT id FROM approved_channels WHERE id=?", arrayOf(id)) { getString(0) }.isEmpty()) return@forEach
            val channel = index[id]
            if (channel == null) {
                db.remove("channel_cache", id)
                db.discardChannelVideos(id)
                db.execSQL("""INSERT OR REPLACE INTO channel_sync(id,token,started,last_head)
                    VALUES(?,NULL,0,?)""", arrayOf<Any>(id, now))
            } else {
                db.cacheChannel(channel)
            }
        }
    }

    fun activeChannels(): List<String> = readableDatabase.rows(
        """SELECT a.id FROM approved_channels a LEFT JOIN channel_sync s ON s.id=a.id
        WHERE a.enabled=1 ORDER BY COALESCE(s.last_head,0), a.added_at, a.id""", emptyArray()
    ) { getString(0) }

    fun isActive(id: String): Boolean = readableDatabase.rows(
        "SELECT 1 FROM approved_channels WHERE id=? AND enabled=1", arrayOf(id)
    ) { getInt(0) }.isNotEmpty()

    fun cacheVideoChannels(channels: List<Channel>) = transaction { db ->
        channels.forEach { db.cacheChannel(it) }
    }

    fun videoChannelsDue(ids: Set<String>, oldest: Long): List<String> = ids.filter { id ->
        readableDatabase.rows("SELECT cached_at FROM channel_cache WHERE id=?", arrayOf(id)) { getLong(0) }
            .firstOrNull()?.let { it <= oldest } ?: true
    }

    fun scan(id: String): Scan = readableDatabase.rows(
        "SELECT token,started,last_head,head_id FROM channel_sync WHERE id=?", arrayOf(id)
    ) { Scan(getString(0), getInt(1) == 1, getLong(2), getString(3)) }.firstOrNull() ?: Scan()

    fun setScan(id: String, scan: Scan) {
        writableDatabase.execSQL("""INSERT OR REPLACE INTO channel_sync(id,token,started,last_head,head_id)
            SELECT id,?,?,?,? FROM approved_channels WHERE id=? AND enabled=1""",
            arrayOf<Any?>(scan.token, if (scan.started) 1 else 0, scan.lastHead, scan.headId, id))
    }

    fun approveVideo(video: Video, now: Long) = transaction { db -> db.approveVideo(video, now) }

    private fun SQLiteDatabase.approveVideo(video: Video, now: Long) {
        insertWithOnConflict("approved_videos", null, contentValuesOf("id" to video.id, "added_at" to now),
            SQLiteDatabase.CONFLICT_IGNORE)
        cacheVideo(video)
        replace("video_checks", contentValuesOf("id" to video.id, "checked_at" to now))
    }

    fun removeApproval(id: String) {
        writableDatabase.remove("approved_videos", id)
    }

    fun block(id: String, now: Long) {
        writableDatabase.insertWithOnConflict("blocked_videos", null, contentValuesOf("id" to id, "added_at" to now),
            SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun unblock(id: String) {
        writableDatabase.remove("blocked_videos", id)
    }

    fun updateVideos(requested: List<String>, found: List<Video>, now: Long) = transaction { db ->
        val index = found.associateBy(Video::id)
        requested.forEach { id ->
            val video = index[id]
            if (video == null) db.remove("video_cache", id) else db.cacheVideo(video)
            db.replace("video_checks", contentValuesOf("id" to id, "checked_at" to now))
        }
    }

    fun dueVideos(cutoff: Long, limit: Int): List<String> = readableDatabase.rows(
        """SELECT candidates.id FROM (
              SELECT id FROM approved_videos
              UNION
              SELECT v.id FROM video_cache v JOIN approved_channels a ON a.id=v.channel_id AND a.enabled=1
            ) AS candidates LEFT JOIN video_checks k ON k.id=candidates.id
            WHERE COALESCE(k.checked_at,0) <= ? ORDER BY COALESCE(k.checked_at,0),candidates.id LIMIT ?""",
        arrayOf(cutoff.toString(), limit.toString())
    ) { getString(0) }

    fun toggleFavorite(id: String, now: Long) = transaction { db ->
        if (db.isAllowed(id, now) && db.delete("favorites", "id=?", arrayOf(id)) == 0) {
            db.insertOrThrow("favorites", null, contentValuesOf("id" to id, "added_at" to now))
        }
    }

    fun saveHistory(id: String, position: Double, completed: Boolean, now: Long) = transaction { db ->
        if (db.isAllowed(id, now)) {
            db.replace("watch_history", contentValuesOf("id" to id, "watched_at" to now,
                "position" to position.coerceAtLeast(0.0), "completed" to completed))
        }
    }

    fun clearHistory() {
        writableDatabase.delete("watch_history", null, null)
    }

    fun importYoutubePlaylist(list: YoutubePlaylist, videos: List<Video>, now: Long): Int = transaction { db ->
        val blocked = db.ids("blocked_videos").toHashSet()
        val allowed = videos.filterNot { it.id in blocked }
        if (allowed.isEmpty()) throw NoorFailure(Problem.UNAVAILABLE)
        val id = db.rows("SELECT id FROM playlists WHERE youtube_id=?", arrayOf(list.id)) { getLong(0) }
            .singleOrNull() ?: db.insertOrThrow("playlists", null,
                contentValuesOf("name" to list.title, "youtube_id" to list.id))
        for (video in allowed) {
            db.approveVideo(video, now)
            db.insertWithOnConflict("playlist_items", null,
                contentValuesOf("playlist_id" to id, "video_id" to video.id, "added_at" to now),
                SQLiteDatabase.CONFLICT_IGNORE)
        }
        allowed.size
    }

    fun createPlaylist(name: String): Long =
        writableDatabase.insertOrThrow("playlists", null, contentValuesOf("name" to name))

    fun removePlaylist(id: Long) {
        writableDatabase.delete("playlists", "id=? AND id>1", arrayOf(id.toString()))
    }

    fun togglePlaylist(playlist: Long, id: String, now: Long) = transaction { db ->
        val playlistExists = db.rows("SELECT id FROM playlists WHERE id=?", arrayOf(playlist.toString())) { getLong(0) }
            .isNotEmpty()
        if (playlistExists && db.isAllowed(id, now) &&
            db.delete("playlist_items", "playlist_id=? AND video_id=?", arrayOf(playlist.toString(), id)) == 0) {
            db.insertOrThrow("playlist_items", null, contentValuesOf("playlist_id" to playlist,
                "video_id" to id, "added_at" to now))
        }
    }

    fun settings(): Settings {
        val values = readableDatabase.rows("SELECT name,value FROM app_settings", emptyArray()) {
            getString(0) to getString(1)
        }.toMap()
        return Settings(values["demo"] != "false", values["autoplay"] == "true",
            values["minutes"]?.toIntOrNull()?.coerceIn(0, 1_440) ?: 0,
            ThemeMode.entries.firstOrNull { it.name == values["theme"] } ?: ThemeMode.SYSTEM,
            values["language"]?.takeIf { it in Settings.languages } ?: "fa",
            values["child_directed"] == "true", values["privacy_version"] == "1")
    }

    fun saveSettings(settings: Settings) = transaction { db ->
        db.preferences(mapOf("demo" to settings.demo.toString(), "autoplay" to settings.autoplay.toString(),
            "minutes" to settings.dailyMinutes.toString(), "theme" to settings.theme.name,
            "language" to settings.language, "child_directed" to settings.childDirectedReported.toString(),
            "privacy_version" to if (settings.privacyAccepted) "1" else "0"))
    }

    fun setting(name: String): String? =
        readableDatabase.rows("SELECT value FROM app_settings WHERE name=?", arrayOf(name)) { getString(0) }.firstOrNull()

    fun set(name: String, value: String) {
        writableDatabase.preferences(mapOf(name to value))
    }

    fun usage(day: String): Long = readableDatabase.rows(
        "SELECT millis FROM daily_usage WHERE day=?", arrayOf(day)
    ) { getLong(0) }.firstOrNull() ?: 0L

    fun addUsage(day: String, amountMs: Long): Long = transaction { db ->
        db.execSQL("INSERT OR IGNORE INTO daily_usage(day,millis) VALUES(?,0)", arrayOf(day))
        db.execSQL("UPDATE daily_usage SET millis=millis+? WHERE day=?", arrayOf<Any>(amountMs, day))
        db.rows("SELECT millis FROM daily_usage WHERE day=?", arrayOf(day)) { getLong(0) }.single()
    }

    fun purge(now: Long, usageCutoff: String) = transaction { db ->
        val cutoff = (now - CACHE_LIFETIME_MS).toString()
        db.delete("video_cache", "demo_image=0 AND (cached_at<? OR cached_at>?)", arrayOf(cutoff, now.toString()))
        db.delete("channel_cache", "demo_image=0 AND (cached_at<? OR cached_at>?)", arrayOf(cutoff, now.toString()))
        db.delete("video_checks", "checked_at<? OR checked_at>?", arrayOf(cutoff, now.toString()))
        db.delete("daily_usage", "day<?", arrayOf(usageCutoff))
    }

    fun clearCache() = transaction { db -> db.clearApiData() }

    fun backup(): Backup = transaction { db ->
        val current = settings()
        Backup(db.rows("SELECT * FROM approved_channels ORDER BY added_at", emptyArray(), Cursor::toApproval),
            db.ids("approved_videos").toSet(), db.ids("blocked_videos").toSet(), current.autoplay,
            current.dailyMinutes, current.theme, current.language)
    }

    fun restore(backup: Backup, now: Long) = transaction { db ->
        listOf("approved_channels", "approved_videos", "blocked_videos").forEach { db.delete(it, null, null) }
        db.clearApiData()
        backup.channels.forEach {
            db.insertOrThrow("approved_channels", null, contentValuesOf("id" to it.id, "enabled" to it.enabled,
                "added_at" to it.addedAt))
        }
        mapOf("approved_videos" to backup.approved, "blocked_videos" to backup.blocked).forEach { (table, ids) ->
            ids.forEach { db.insertOrThrow(table, null, contentValuesOf("id" to it, "added_at" to now)) }
        }
        db.preferences(mapOf("autoplay" to backup.autoplay.toString(), "minutes" to backup.dailyMinutes.toString(),
            "theme" to backup.theme.name, "language" to backup.language, "sync_attempt" to "0"))
    }

    fun seedDemo(channels: List<Channel>, videos: List<Video>) = transaction { db ->
        val seeded = db.rows("SELECT value FROM app_settings WHERE name='seeded'", emptyArray()) { getString(0) }
        if (seeded.isEmpty()) {
            channels.forEach {
                db.insertOrThrow("approved_channels", null, contentValuesOf("id" to it.id, "enabled" to true,
                    "added_at" to 0L))
                db.cacheChannel(it)
            }
            videos.forEach { db.cacheVideo(it) }
            db.preferences(mapOf("seeded" to "true"))
        }
    }

    private fun <T> transaction(action: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        return try {
            action(db).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    private companion object {
        // This predicate is the sole gate for child-facing catalog and video-by-ID reads.
        const val APPROVED_VIDEO = """(v.demo_image!=0 OR v.cached_at BETWEEN ? AND ?)
            AND NOT EXISTS (SELECT 1 FROM blocked_videos b WHERE b.id=v.id)
            AND (EXISTS (SELECT 1 FROM approved_videos p WHERE p.id=v.id)
            OR (v.is_public=1 AND EXISTS (SELECT 1 FROM approved_channels a WHERE a.id=v.channel_id AND a.enabled=1)))"""
    }

    private fun SQLiteDatabase.isAllowed(id: String, now: Long): Boolean =
        rows("SELECT v.id FROM video_cache v WHERE v.id=? AND $APPROVED_VIDEO",
            arrayOf(id, *freshness(now))) { getString(0) }.isNotEmpty()
}

private fun freshness(now: Long) = arrayOf((now - CACHE_LIFETIME_MS).toString(), now.toString())

private fun <T> SQLiteDatabase.rows(sql: String, args: Array<String>, read: Cursor.() -> T): List<T> =
    rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.read()) } }

private fun SQLiteDatabase.ids(table: String) = rows("SELECT id FROM $table ORDER BY added_at DESC", emptyArray()) { getString(0) }
private fun SQLiteDatabase.replace(table: String, values: ContentValues) = replaceOrThrow(table, null, values)
private fun SQLiteDatabase.remove(table: String, id: String) = delete(table, "id=?", arrayOf(id))
private fun SQLiteDatabase.discardChannelVideos(id: String) =
    delete("video_cache", "channel_id=? AND id NOT IN (SELECT id FROM approved_videos)", arrayOf(id))

private fun SQLiteDatabase.clearApiData() {
    listOf("video_cache", "channel_cache", "video_checks", "channel_sync").forEach { delete(it, null, null) }
}

private fun SQLiteDatabase.preferences(values: Map<String, String>) =
    values.forEach { (name, value) -> replace("app_settings", contentValuesOf("name" to name, "value" to value)) }

private fun SQLiteDatabase.cacheChannel(channel: Channel) = replace("channel_cache",
    contentValuesOf("id" to channel.id, "title" to channel.title, "description" to channel.description,
        "avatar" to channel.avatar, "uploads" to channel.uploads, "cached_at" to channel.cachedAt,
        "demo_image" to channel.demoImage))

private fun SQLiteDatabase.cacheVideo(video: Video) = replace("video_cache",
    contentValuesOf("id" to video.id, "channel_id" to video.channelId, "channel_title" to video.channelTitle,
        "title" to video.title, "description" to video.description, "thumbnail" to video.thumbnail,
        "published" to video.published, "duration" to video.durationSeconds, "views" to video.views,
        "made_for_kids" to video.madeForKids, "is_public" to video.publiclyListed, "is_live" to video.live,
        "cached_at" to video.cachedAt, "demo_image" to video.demoImage))

private fun Cursor.toVideo() = Video(text("id"), text("channel_id"), text("channel_title"), text("title"),
    text("description"), text("thumbnail"), number("published"), number("duration"),
    getColumnIndexOrThrow("views").let { if (isNull(it)) null else getLong(it) },
    number("made_for_kids") == 1L, number("is_public") == 1L, number("is_live") == 1L, number("cached_at"),
    number("demo_image").toInt())

private fun Cursor.toChannel() = Channel(text("id"), text("title"), text("description"), text("avatar"),
    text("uploads"), number("cached_at"), number("demo_image").toInt())

private fun Cursor.toApproval() = ChannelApproval(text("id"), number("enabled") == 1L, number("added_at"))
private fun Cursor.toHistory() = History(text("id"), number("watched_at"),
    getDouble(getColumnIndexOrThrow("position")), number("completed") == 1L)
private fun Cursor.text(name: String) = getString(getColumnIndexOrThrow(name))
private fun Cursor.number(name: String) = getLong(getColumnIndexOrThrow(name))
