package org.naslnoor.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.naslnoor.core.*
import java.time.ZoneId

data class LibraryState(
    val settings: Settings,
    val catalog: Catalog,
    val management: ManagedContent,
    val hasApiKey: Boolean,
    val hasMore: Boolean,
    val watchTimeLeft: Long
)

data class ChannelPreview(val channel: Channel, val videos: List<Video>, val next: String?)

data class PlaylistPreview(val playlist: YoutubePlaylist, val videos: List<Video>, val next: String?)

class CatalogRepository(
    private val real: NoorDatabase,
    private val demo: NoorDatabase,
    private val vault: SecretVault,
    val parents: ParentAccess,
    private val api: YoutubeApi,
    private val now: () -> Long = System::currentTimeMillis,
    private val bundledKey: String = ""
) {
    private val syncLock = Mutex()
    private val writes = Mutex()
    val revisions = MutableStateFlow(0L)

    suspend fun initialize(channels: List<Channel>, videos: List<Video>) = write {
        demo.seedDemo(channels, videos)
        prune()
    }

    suspend fun snapshot(): LibraryState = withContext(Dispatchers.IO) {
        writes.withLock {
            val time = now()
            val settings = real.settings()
            val active = activeDb(settings)
            LibraryState(settings, active.catalog(time), real.management(time), hasApiKey(),
                !settings.demo && real.activeChannels().any {
                    val scan = real.scan(it)
                    !scan.started || scan.token != null
                }, timeLeft(settings, time))
        }
    }

    suspend fun refresh(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!syncLock.tryLock()) return@withContext
        try {
            val time = now()
            val settings = real.settings()
            if (!force && settings.demo) return@withContext
            if (!force && real.setting(SYNC_ATTEMPT).isRecent(time, SYNC_INTERVAL_MS)) return@withContext
            if (!force && (!hasApiKey() || !settings.childDirectedReported || !settings.privacyAccepted)) return@withContext
            val ticket = credentials()
            write {
                prune()
                real.set(SYNC_ATTEMPT, time.toString())
            }
            refreshVideos(ticket, if (force) time else time - CACHE_RECHECK_MS, if (force) 500 else 150)
            syncChannels(ticket, if (force) 28 else 9)
        } finally {
            syncLock.unlock()
        }
    }

    private suspend fun refreshVideos(ticket: ApiTicket, cutoff: Long, limit: Int) {
        val due = real.dueVideos(cutoff, limit)
        due.chunked(50).forEach { ids ->
            val videos = request(ticket) { api.videos(ids, it, now()) }
            apply(ticket) { real.updateVideos(ids, videos, now()) }
            fillVideoChannels(ticket, videos)
        }
    }

    private suspend fun syncChannels(ticket: ApiTicket, pageBudget: Int) {
        val ids = real.activeChannels().take((pageBudget / 2).coerceAtLeast(1))
        if (ids.isEmpty()) return
        val channels = request(ticket) { api.channels(ids, it, now()) }.associateBy(Channel::id)
        apply(ticket) { real.updateChannels(ids, channels.values.toList(), now()) }
        var remaining = pageBudget
        val older = ArrayDeque<Channel>()
        ids.mapNotNull(channels::get).forEach { channel ->
            if (!real.isActive(channel.id)) return@forEach
            val scan = real.scan(channel.id)
            val head = fetchPage(ticket, channel, null) ?: return@forEach
            val updated = afterHead(scan, head)
            apply(ticket) { real.setScan(channel.id, updated) }
            if (updated.token != null) older.addLast(channel)
            remaining--
        }
        while (remaining > 0 && older.isNotEmpty()) {
            val channel = older.removeFirst()
            val scan = real.scan(channel.id)
            val token = scan.token ?: continue
            val page = fetchPage(ticket, channel, token)
            if (page == null || page.next == token) {
                apply(ticket) { real.setScan(channel.id, Scan(lastHead = scan.lastHead)) }
            } else {
                apply(ticket) { real.setScan(channel.id, scan.copy(token = page.next)) }
                if (page.next != null) older.addLast(channel)
            }
            remaining--
        }
    }

    private fun afterHead(scan: Scan, head: CursorPage): Scan {
        val headShiftedPastAnchor = scan.headId != null && scan.headId !in head.ids
        val olderCursor = if (!scan.started || headShiftedPastAnchor) head.next else scan.token
        return Scan(olderCursor, true, now(), head.ids.firstOrNull())
    }

    private suspend fun fetchPage(ticket: ApiTicket, channel: Channel, token: String?): CursorPage? {
        val page = try {
            request(ticket) { api.uploads(channel.uploads, token, it) }
        } catch (failure: NoorFailure) {
            if (failure.problem == Problem.MISSING || (token != null && failure.problem == Problem.INVALID_LINK)) return null
            throw failure
        }
        if (page.ids.isNotEmpty()) {
            val videos = request(ticket) { api.videos(page.ids, it, now()) }
            apply(ticket) {
                if (real.isActive(channel.id)) real.updateVideos(page.ids, videos, now())
            }
        }
        return page
    }

    suspend fun searchForParent(query: String, kind: SearchKind, page: String? = null): YoutubeSearchPage =
        withContext(Dispatchers.IO) {
            parents.requireAccess()
            val term = query.trim()
            require(term.length in 1..200)
            val ticket = credentials()
            val playlistId = if (kind == SearchKind.PLAYLIST) YoutubeLinks.playlist(term) else null
            val result = if (playlistId == null) request(ticket) { api.search(term, kind, page, it) }
            else {
                val playlist = request(ticket) { api.playlist(playlistId, it) }
                YoutubeSearchPage(listOfNotNull(playlist?.let { YoutubeHit(it.id, it.title, "", it.thumbnail) }), null)
            }
            verifyParentRead(ticket)
            result
        }

    suspend fun previewVideo(id: String): Video = withContext(Dispatchers.IO) {
        parents.requireAccess()
        if (!YoutubeLinks.isVideoId(id)) throw NoorFailure(Problem.INVALID_LINK)
        val ticket = credentials()
        val video = request(ticket) { api.videos(listOf(id), it, now()) }
            .singleOrNull { it.id == id } ?: throw NoorFailure(Problem.UNAVAILABLE)
        verifyParentRead(ticket)
        video
    }

    suspend fun previewChannel(id: String, page: String?): ChannelPreview = withContext(Dispatchers.IO) {
        parents.requireAccess()
        if (!YoutubeLinks.isChannelId(id)) throw NoorFailure(Problem.INVALID_LINK)
        val ticket = credentials()
        val channel = request(ticket) { api.channels(listOf(id), it, now()) }
            .singleOrNull { it.id == id } ?: throw NoorFailure(Problem.MISSING)
        val uploads = request(ticket) { api.uploads(channel.uploads, page, it) }
        val videos = if (uploads.ids.isEmpty()) emptyList() else request(ticket) { api.videos(uploads.ids, it, now()) }
        verifyParentRead(ticket)
        val index = videos.filter { it.channelId == id && it.publiclyListed }.associateBy(Video::id)
        ChannelPreview(channel, uploads.ids.mapNotNull(index::get), uploads.next?.takeUnless { it == page })
    }

    suspend fun previewPlaylist(id: String, page: String?): PlaylistPreview = withContext(Dispatchers.IO) {
        parents.requireAccess()
        if (!YoutubeLinks.isPlaylistId(id)) throw NoorFailure(Problem.INVALID_LINK)
        val ticket = credentials()
        val list = request(ticket) { api.playlist(id, it) } ?: throw NoorFailure(Problem.MISSING)
        val items = request(ticket) { api.uploads(list.id, page, it) }
        val videos = if (items.ids.isEmpty()) emptyList() else request(ticket) { api.videos(items.ids, it, now()) }
        verifyParentRead(ticket)
        val byId = videos.associateBy(Video::id)
        PlaylistPreview(list, items.ids.mapNotNull(byId::get), items.next?.takeUnless { it == page })
    }

    suspend fun importPlaylist(id: String): Int = withContext(Dispatchers.IO) {
        parents.requireAccess()
        if (!YoutubeLinks.isPlaylistId(id)) throw NoorFailure(Problem.INVALID_LINK)
        val ticket = credentials()
        val list = request(ticket) { api.playlist(id, it) } ?: throw NoorFailure(Problem.MISSING)
        val seenPages = HashSet<String>()
        val videos = LinkedHashMap<String, Video>()
        var page: String? = null
        do {
            coroutineContext.ensureActive()
            parents.requireAccess()
            val items = request(ticket) { api.uploads(list.id, page, it) }
            val ids = items.ids.distinct().filterNot(videos::containsKey)
            if (ids.isNotEmpty()) {
                val byId = request(ticket) { api.videos(ids, it, now()) }.associateBy(Video::id)
                ids.forEach { id -> byId[id]?.let { videos[id] = it } }
            }
            page = items.next
            if (page != null && !seenPages.add(page)) throw NoorFailure(Problem.UNAVAILABLE)
        } while (page != null)
        coroutineContext.ensureActive()
        apply(ticket) {
            parents.requireAccess()
            real.importYoutubePlaylist(list, videos.values.toList(), now())
        }
    }

    suspend fun addChannel(input: String) = withContext(Dispatchers.IO) {
        parents.requireAccess()
        val ref = YoutubeLinks.channel(input) ?: throw NoorFailure(Problem.INVALID_LINK)
        val ticket = credentials()
        val channel = request(ticket) { secret ->
            // Exact legacy username first, exact handle as a fallback for a bare name.
            api.resolve(ref, secret, now()) ?: if (ref is ChannelRef.Username)
                api.resolve(ChannelRef.Handle(ref.value), secret, now()) else null
        } ?: throw NoorFailure(Problem.MISSING)
        apply(ticket) {
            parents.requireAccess()
            real.approveChannel(channel, now())
        }
        val page = fetchPage(ticket, channel, null)
        if (page != null) apply(ticket) {
            val scan = real.scan(channel.id)
            real.setScan(channel.id, afterHead(scan, page))
            real.set(SYNC_ATTEMPT, "0")
        }
    }

    suspend fun addVideo(input: String) = withContext(Dispatchers.IO) {
        parents.requireAccess()
        val id = YoutubeLinks.video(input) ?: throw NoorFailure(Problem.INVALID_LINK)
        val ticket = credentials()
        val video = request(ticket) { api.videos(listOf(id), it, now()) }.singleOrNull()
            ?: throw NoorFailure(Problem.UNAVAILABLE)
        apply(ticket) {
            parents.requireAccess()
            real.approveVideo(video, now())
        }
        fillVideoChannels(ticket, listOf(video))
    }

    private suspend fun fillVideoChannels(ticket: ApiTicket, videos: List<Video>) {
        val ids = videos.mapTo(HashSet(), Video::channelId)
        val due = real.videoChannelsDue(ids, now() - CACHE_RECHECK_MS)
        if (due.isNotEmpty()) {
            // The video stays approved if its uploader's optional avatar cannot be fetched.
            val channels = try {
                request(ticket) { api.channels(due, it, now()) }
            } catch (_: NoorFailure) {
                return
            }
            apply(ticket) { real.cacheVideoChannels(channels) }
        }
    }

    suspend fun enableChannel(id: String, enabled: Boolean) = parentWrite {
        real.setChannelEnabled(id, enabled)
        if (enabled) real.set(SYNC_ATTEMPT, "0")
    }

    suspend fun removeChannel(id: String) = parentWrite { real.removeChannel(id) }
    suspend fun removeVideo(id: String) = parentWrite { real.removeApproval(id) }
    suspend fun block(id: String) = parentWrite {
        if (!YoutubeLinks.isVideoId(id)) throw NoorFailure(Problem.INVALID_LINK)
        real.block(id, now())
    }
    suspend fun unblock(id: String) = parentWrite { real.unblock(id) }
    suspend fun clearHistory() = parentWrite { real.clearHistory(); demo.clearHistory() }

    suspend fun clearCache() = parentWrite {
        bumpCatalogVersion()
        real.clearCache()
        real.set(SYNC_ATTEMPT, "0")
    }

    suspend fun setSettings(update: (Settings) -> Settings) = parentWrite {
        val old = real.settings()
        val changed = update(old)
        if (!changed.demo) {
            if (!changed.privacyAccepted) throw NoorFailure(Problem.PRIVACY)
            if (!changed.childDirectedReported) throw NoorFailure(Problem.CHILD_NOTICE)
            if (!hasApiKey()) throw NoorFailure(Problem.KEY_REQUIRED)
        }
        if (old.childDirectedReported != changed.childDirectedReported || old.privacyAccepted != changed.privacyAccepted) {
            bumpCatalogVersion()
            real.set(SYNC_ATTEMPT, "0")
        }
        real.saveSettings(changed)
    }

    suspend fun storeKey(key: String) = parentWrite {
        val clean = key.trim()
        if (clean.length !in 20..120 || !clean.matches(Regex("[A-Za-z0-9_-]+"))) throw NoorFailure(Problem.KEY)
        vault.write(API_KEY, clean.toByteArray(Charsets.UTF_8))
        bumpCatalogVersion()
        real.set(BACKOFF, "0")
        real.set(SYNC_ATTEMPT, "0")
    }

    suspend fun deleteKey() = parentWrite {
        vault.write(API_KEY, null)
        real.set(BUNDLED_KEY_DISABLED, "1")
        real.saveSettings(real.settings().copy(demo = true))
        bumpCatalogVersion()
        real.set(BACKOFF, "0")
        real.set(SYNC_ATTEMPT, "0")
    }

    suspend fun exportBackup(): String = withContext(Dispatchers.IO) {
        parents.requireAccess()
        BackupCodec.encode(real.backup())
    }

    suspend fun restoreBackup(text: String) = withContext(Dispatchers.IO) {
        val backup = BackupCodec.decode(text, now())
        parentWrite {
            bumpCatalogVersion()
            real.restore(backup, now())
        }
    }

    suspend fun currentVideo(id: String): Video? = withContext(Dispatchers.IO) { activeDb().allowed(id, now()) }

    suspend fun preparePlayback(id: String): Video = withContext(Dispatchers.IO) {
        val initial = activeDb().allowed(id, now()) ?: throw NoorFailure(Problem.UNAVAILABLE)
        if (initial.demo) return@withContext initial
        if (!YoutubeLinks.isVideoId(id)) throw NoorFailure(Problem.UNAVAILABLE)
        val ticket = credentials()
        val video = request(ticket) { api.videos(listOf(id), it, now()) }
        apply(ticket) { real.updateVideos(listOf(id), video, now()) }
        real.allowed(id, now())?.takeIf { !real.settings().demo } ?: throw NoorFailure(Problem.UNAVAILABLE)
    }

    suspend fun toggleFavorite(id: String) = write { activeDb().toggleFavorite(id, now()) }
    suspend fun createPlaylist(name: String): Long = write {
        val clean = name.trim().take(80)
        if (clean.isBlank()) throw NoorFailure(Problem.UNAVAILABLE)
        activeDb().createPlaylist(clean)
    }
    suspend fun removePlaylist(id: Long) = write { activeDb().removePlaylist(id) }
    suspend fun togglePlaylist(list: Long, id: String) = write { activeDb().togglePlaylist(list, id, now()) }

    suspend fun markWatch(id: String, position: Double, ended: Boolean) = write {
        activeDb().saveHistory(id, position, ended, now())
    }

    suspend fun timeLeft(): Long = withContext(Dispatchers.IO) { timeLeft(real.settings(), now()) }

    suspend fun chargeWatchTime(ms: Long): Long = withContext(Dispatchers.IO) {
        val time = now()
        val settings = real.settings()
        val used = real.addUsage(WatchBudget.day(time), ms.coerceIn(0L, 5_000L))
        WatchBudget.left(settings.dailyMinutes, used)
    }

    suspend fun maintain() = write { prune() }

    private fun timeLeft(settings: Settings, time: Long) = WatchBudget.left(settings.dailyMinutes, real.usage(WatchBudget.day(time)))

    private fun prune() {
        val time = now()
        val cutoff = java.time.Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().minusDays(35)
        real.purge(time, cutoff.toString())
    }

    private fun activeDb(settings: Settings = real.settings()) = if (settings.demo) demo else real

    private suspend fun verifyParentRead(ticket: ApiTicket) = writes.withLock {
        parents.requireAccess()
        if (catalogVersion != ticket.revision) throw NoorFailure(Problem.UNAVAILABLE)
    }

    private fun defaultKey(): String? = bundledKey.takeIf { it.isNotBlank() && real.setting(BUNDLED_KEY_DISABLED) != "1" }

    private fun hasApiKey(): Boolean = vault.contains(API_KEY) || defaultKey() != null

    private data class ApiTicket(val key: String, val revision: Long)
    private var catalogVersion = 0L

    private suspend fun credentials(): ApiTicket = writes.withLock {
        val settings = real.settings()
        if (!settings.childDirectedReported) throw NoorFailure(Problem.CHILD_NOTICE)
        if (!settings.privacyAccepted) throw NoorFailure(Problem.PRIVACY)
        backoff()?.let { throw it }
        val raw = vault.read(API_KEY)
        if (raw == null) return@withLock ApiTicket(defaultKey() ?: throw NoorFailure(Problem.KEY_REQUIRED), catalogVersion)
        try {
            ApiTicket(raw.toString(Charsets.UTF_8), catalogVersion)
        } finally {
            raw.fill(0)
        }
    }

    private suspend fun <T> request(ticket: ApiTicket, fetch: (String) -> T): T {
        writes.withLock {
            if (catalogVersion != ticket.revision) throw NoorFailure(Problem.UNAVAILABLE)
            backoff()?.let { throw it }
        }
        return try {
            fetch(ticket.key)
        } catch (failure: NoorFailure) {
            if (failure.retryAt > 0L) apply(ticket) {
                real.set(BACKOFF, failure.retryAt.toString())
                real.set(BACKOFF_REASON, failure.problem.name)
            }
            throw failure
        }
    }

    private fun backoff(): NoorFailure? {
        val retryAt = real.setting(BACKOFF)?.toLongOrNull() ?: 0L
        if (retryAt <= now()) return null
        val reason = if (real.setting(BACKOFF_REASON) == Problem.QUOTA.name) Problem.QUOTA else Problem.RATE
        return NoorFailure(reason, retryAt)
    }

    private fun bumpCatalogVersion() { catalogVersion++ }

    private suspend fun <T> apply(ticket: ApiTicket, action: () -> T): T = write {
        if (catalogVersion != ticket.revision) throw NoorFailure(Problem.UNAVAILABLE)
        action()
    }

    private suspend fun <T> parentWrite(action: () -> T): T = write {
        parents.requireAccess()
        action()
    }

    private suspend fun <T> write(action: () -> T): T = withContext(Dispatchers.IO) {
        writes.withLock {
            action().also { revisions.update { it + 1 } }
        }
    }

    private fun String?.isRecent(time: Long, interval: Long): Boolean {
        val timestamp = this?.toLongOrNull() ?: return false
        return time - timestamp in 0 until interval
    }

    private companion object {
        const val BUNDLED_KEY_DISABLED = "bundled_youtube_key_disabled"
        const val API_KEY = "youtube-api-key"
        const val SYNC_ATTEMPT = "sync_attempt"
        const val BACKOFF = "retry_after"
        const val BACKOFF_REASON = "retry_reason"
    }
}
