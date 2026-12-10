package org.naslnoor.core

const val DEMO_PREFIX = "sample:"
const val CACHE_LIFETIME_MS = 29 * 24 * 60 * 60 * 1000L
const val SYNC_INTERVAL_MS = 6 * 60 * 60 * 1000L
const val CACHE_RECHECK_MS = 24 * 60 * 60 * 1000L

data class Video(
    val id: String,
    val channelId: String,
    val channelTitle: String,
    val title: String,
    val description: String = "",
    val thumbnail: String = "",
    val published: Long = 0,
    val durationSeconds: Long = 0,
    val views: Long? = null,
    val madeForKids: Boolean = false,
    val publiclyListed: Boolean = true,
    val live: Boolean = false,
    val cachedAt: Long = 0,
    val demoImage: Int = 0
) {
    val demo get() = id.startsWith(DEMO_PREFIX)
}

data class Channel(
    val id: String,
    val title: String,
    val description: String = "",
    val avatar: String = "",
    val uploads: String = "",
    val cachedAt: Long = 0,
    val demoImage: Int = 0
)

data class ChannelApproval(val id: String, val enabled: Boolean, val addedAt: Long)
data class Playlist(val id: Long, val name: String)
data class History(val id: String, val watchedAt: Long, val position: Double, val completed: Boolean)
data class Scan(val token: String? = null, val started: Boolean = false, val lastHead: Long = 0, val headId: String? = null)
data class CursorPage(val ids: List<String>, val next: String?)

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class SortOrder { NEWEST, OLDEST, RANDOM, UNWATCHED }

data class Settings(
    val demo: Boolean = true,
    val autoplay: Boolean = false,
    val dailyMinutes: Int = 0,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val language: String = "fa",
    val childDirectedReported: Boolean = false,
    val privacyAccepted: Boolean = false
) {
    companion object {
        val languages = setOf("fa", "ar", "en", "ckb", "tr")
    }
}

data class Catalog(
    val videos: List<Video> = emptyList(),
    val channels: List<Channel> = emptyList(),
    val favorites: Set<String> = emptySet(),
    val history: Map<String, History> = emptyMap(),
    val playlists: List<Playlist> = emptyList(),
    val items: Map<Long, List<String>> = emptyMap(),
    val videoChannels: Map<String, Channel> = emptyMap()
) {
    fun find(id: String) = videos.firstOrNull { it.id == id }

    fun search(query: String): Pair<List<Channel>, List<Video>> {
        val words = query.normalizedSearch().split(Regex("\\s+")).filter { it.isNotBlank() }
        return channels.filter { channel ->
            val text = (channel.title + " " + channel.description).normalizedSearch()
            words.all(text::contains)
        } to videos.filter { video ->
            val text = (video.title + " " + video.channelTitle + " " + video.description).normalizedSearch()
            words.all(text::contains)
        }
    }

    fun related(video: Video) = videos.filter { it.id != video.id }
        .sortedByDescending { it.channelId == video.channelId }

    fun playlist(id: Long): List<Video> {
        val index = videos.associateBy(Video::id)
        return items[id].orEmpty().mapNotNull(index::get)
    }
}

private fun String.normalizedSearch() = lowercase()
    .replace('ي', 'ی').replace('ك', 'ک').replace('\u200c', ' ').trim()

data class ManagedContent(
    val channels: List<Pair<ChannelApproval, Channel?>> = emptyList(),
    val approved: List<Pair<String, Video?>> = emptyList(),
    val blocked: List<Pair<String, Video?>> = emptyList()
)

enum class Problem { KEY_REQUIRED, CHILD_NOTICE, PRIVACY, OFFLINE, QUOTA, RATE, KEY, MISSING, UNAVAILABLE, INVALID_LINK, INVALID_BACKUP, STORAGE, PIN }
class NoorFailure(val problem: Problem, val retryAt: Long = 0L) : Exception(problem.name)

object Allowlist {
    // The database supplies only approved rows. A player must still prove that its
    // current video is the requested, currently approved row.
    fun matchesPlayback(expected: String, playerUrl: String?, stillAllowed: Boolean): Boolean =
        stillAllowed && YoutubeLinks.video(playerUrl.orEmpty()) == expected
}
