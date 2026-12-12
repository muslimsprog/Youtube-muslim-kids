package org.naslnoor.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.naslnoor.core.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

interface YoutubeApi {
    fun search(query: String, kind: SearchKind, page: String?, key: String): YoutubeSearchPage
    fun resolve(ref: ChannelRef, key: String, now: Long): Channel?
    fun channels(ids: List<String>, key: String, now: Long): List<Channel>
    fun playlist(id: String, key: String): YoutubePlaylist?
    fun uploads(playlist: String, page: String?, key: String): CursorPage
    fun videos(ids: List<String>, key: String, now: Long): List<Video>
}

enum class SearchKind(val apiType: String) { VIDEO("video"), CHANNEL("channel"), PLAYLIST("playlist") }
data class YoutubeHit(val id: String, val title: String, val channelTitle: String, val thumbnail: String)
data class YoutubePlaylist(val id: String, val title: String, val description: String, val thumbnail: String)
data class YoutubeSearchPage(val hits: List<YoutubeHit>, val next: String?)

internal fun searchParameters(query: String, kind: SearchKind, page: String?): Map<String, String> {
    val parameters = mutableMapOf("part" to "snippet", "q" to query, "type" to kind.apiType,
        "safeSearch" to "strict", "maxResults" to "15",
        "fields" to "nextPageToken,items(id(kind,videoId,channelId,playlistId),snippet(title,channelTitle,thumbnails))")
    if (kind == SearchKind.VIDEO) {
        parameters["videoEmbeddable"] = "true"
        parameters["videoSyndicated"] = "true"
    }
    if (page != null) parameters["pageToken"] = page
    return parameters
}

internal fun parseSearchPage(response: JSONObject, kind: SearchKind): YoutubeSearchPage {
    val hits = response.items().mapNotNull { item ->
        val identity = item.optJSONObject("id") ?: return@mapNotNull null
        val id = when (kind) {
            SearchKind.VIDEO -> identity.optString("videoId").takeIf(YoutubeLinks::isVideoId)
            SearchKind.CHANNEL -> identity.optString("channelId").takeIf(YoutubeLinks::isChannelId)
            SearchKind.PLAYLIST -> identity.optString("playlistId").takeIf(YoutubeLinks::isPlaylistId)
        } ?: return@mapNotNull null
        if (identity.optString("kind") != "youtube#${kind.apiType}") return@mapNotNull null
        val snippet = item.optJSONObject("snippet") ?: return@mapNotNull null
        fun label(name: String) = android.text.Html.fromHtml(snippet.optString(name), android.text.Html.FROM_HTML_MODE_LEGACY)
            .toString().trim().take(300)
        val title = label("title").ifBlank { return@mapNotNull null }
        YoutubeHit(id, title, label("channelTitle"), thumbnail(snippet, kind == SearchKind.VIDEO))
    }.distinctBy(YoutubeHit::id)
    return YoutubeSearchPage(hits, response.optString("nextPageToken").takeIf { it.isNotBlank() && it.length <= 512 })
}

class YoutubeDataApi(
    private val country: () -> String? = { null },
    private val androidIdentity: () -> Pair<String, String>? = { null }
) : YoutubeApi {
    override fun search(query: String, kind: SearchKind, page: String?, key: String): YoutubeSearchPage =
        parseSearchPage(request("search", key, searchParameters(query, kind, page)), kind)

    override fun resolve(ref: ChannelRef, key: String, now: Long): Channel? {
        val filter = when (ref) {
            is ChannelRef.Id -> "id" to ref.value
            is ChannelRef.Handle -> "forHandle" to ref.value
            is ChannelRef.Username -> "forUsername" to ref.value
        }
        return channelResponse(mapOf(filter), key, now).singleOrNull()
    }

    override fun channels(ids: List<String>, key: String, now: Long): List<Channel> {
        require(ids.size in 1..50)
        return channelResponse(mapOf("id" to ids.joinToString(",")), key, now).filter { it.id in ids }
    }

    private fun channelResponse(query: Map<String, String>, key: String, now: Long): List<Channel> =
        request("channels", key, query + mapOf(
            "part" to "snippet,contentDetails",
            "fields" to "items(id,snippet(title,description,thumbnails),contentDetails/relatedPlaylists/uploads)"
        )).items().mapNotNull { item ->
            val id = item.optString("id")
            val snippet = item.optJSONObject("snippet") ?: return@mapNotNull null
            val uploads = item.optJSONObject("contentDetails")?.optJSONObject("relatedPlaylists")?.optString("uploads")
            val title = snippet.optString("title").take(200)
            if (!YoutubeLinks.isChannelId(id) || title.isBlank() || uploads.isNullOrBlank()) return@mapNotNull null
            Channel(id, title, snippet.optString("description").take(5000), thumbnail(snippet, false), uploads, now)
        }

    override fun playlist(id: String, key: String): YoutubePlaylist? =
        request("playlists", key, mapOf("part" to "snippet", "id" to id,
            "fields" to "items(id,snippet(title,description,thumbnails))")).items().singleOrNull()?.let { item ->
            if (item.optString("id") != id) return@let null
            val snippet = item.optJSONObject("snippet") ?: return@let null
            val title = snippet.optString("title").trim().take(300)
            if (title.isEmpty()) return@let null
            YoutubePlaylist(id, title, snippet.optString("description").take(5000), thumbnail(snippet, true))
        }

    override fun uploads(playlist: String, page: String?, key: String): CursorPage {
        val params = mutableMapOf("playlistId" to playlist, "maxResults" to "50", "part" to "contentDetails",
            "fields" to "nextPageToken,items(contentDetails/videoId)")
        page?.let { params["pageToken"] = it }
        return request("playlistItems", key, params).let { response ->
            CursorPage(response.items().mapNotNull {
                it.optJSONObject("contentDetails")?.optString("videoId")?.takeIf(YoutubeLinks::isVideoId)
            }.distinct(), response.optString("nextPageToken").ifBlank { null })
        }
    }

    override fun videos(ids: List<String>, key: String, now: Long): List<Video> {
        require(ids.size in 1..50)
        return request("videos", key, mapOf("id" to ids.joinToString(","),
            "part" to "snippet,contentDetails,status,statistics",
            "fields" to "items(id,snippet(title,description,channelId,channelTitle,publishedAt,liveBroadcastContent,thumbnails),contentDetails(duration,contentRating/ytRating,regionRestriction),status(privacyStatus,embeddable,madeForKids,uploadStatus),statistics/viewCount)"
        )).items().mapNotNull { item -> parseVideo(item, now, country()) }.filter { it.id in ids }
    }

    private fun request(endpoint: String, key: String, params: Map<String, String>): JSONObject {
        val query = (params + ("key" to key)).entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val connection = try {
            URL("https://www.googleapis.com/youtube/v3/$endpoint?$query").openConnection() as HttpsURLConnection
        } catch (_: IOException) {
            throw NoorFailure(Problem.OFFLINE)
        }
        return try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            androidIdentity()?.let { (packageName, certificate) ->
                connection.setRequestProperty("X-Android-Package", packageName)
                connection.setRequestProperty("X-Android-Cert", certificate)
            }
            val status = connection.responseCode
            if (status in 200..299) {
                JSONObject(connection.inputStream.use { stream ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (output.size() + read > 2 * 1024 * 1024) throw NoorFailure(Problem.UNAVAILABLE)
                        output.write(buffer, 0, read)
                    }
                    output.toString("UTF-8")
                })
            } else {
                val error = runCatching {
                    connection.errorStream?.bufferedReader()?.use {
                        val buffer = CharArray(8192)
                        val count = it.read(buffer)
                        if (count <= 0) "" else String(buffer, 0, count)
                    }
                }.getOrNull().orEmpty()
                throw failure(status, error, connection.getHeaderField("Retry-After"), System.currentTimeMillis())
            }
        } catch (_: IOException) {
            throw NoorFailure(Problem.OFFLINE)
        } catch (_: JSONException) {
            throw NoorFailure(Problem.UNAVAILABLE)
        } finally {
            connection.disconnect()
        }
    }
}

internal fun parseVideo(item: JSONObject, now: Long, region: String?): Video? {
    val id = item.optString("id").takeIf(YoutubeLinks::isVideoId) ?: return null
    val snippet = item.optJSONObject("snippet") ?: return null
    val status = item.optJSONObject("status") ?: return null
    val details = item.optJSONObject("contentDetails") ?: return null
    val privacy = status.optString("privacyStatus")
    val madeForKids = status.opt("madeForKids") as? Boolean ?: return null
    val embeddable = status.opt("embeddable") as? Boolean ?: return null
    val live = snippet.optString("liveBroadcastContent") == "live"
    val ageRestricted = details.optJSONObject("contentRating")?.optString("ytRating") == "ytAgeRestricted"
    if (!embeddable || privacy !in setOf("public", "unlisted") || ageRestricted ||
        snippet.optString("liveBroadcastContent") == "upcoming" ||
        !regionPermitted(details.optJSONObject("regionRestriction"), region)) return null
    if (status.optString("uploadStatus") != "processed" && !live) return null
    val title = snippet.optString("title").take(300)
    val channelTitle = snippet.optString("channelTitle").take(200)
    val channelId = snippet.optString("channelId").takeIf(YoutubeLinks::isChannelId) ?: return null
    val publish = runCatching { Instant.parse(snippet.optString("publishedAt")).toEpochMilli() }.getOrDefault(0)
    val duration = runCatching { Duration.parse(details.optString("duration")).seconds }
        .getOrNull()?.takeIf { it >= 0 } ?: if (live) 0 else return null
    if (title.isBlank() || channelTitle.isBlank()) return null
    val views = item.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull()?.takeIf { it >= 0 }
    return Video(id, channelId, channelTitle, title, snippet.optString("description").take(10_000),
        thumbnail(snippet, true), publish, duration, views, madeForKids, privacy == "public", live, now)
}

private fun regionPermitted(restriction: JSONObject?, region: String?): Boolean {
    if (restriction == null) return true
    val country = region?.uppercase(Locale.ROOT)?.takeIf { it.matches(Regex("[A-Z]{2}")) }
    restriction.optJSONArray("allowed")?.let { return country != null && country in it.strings() }
    restriction.optJSONArray("blocked")?.let { return it.length() == 0 || (country != null && country !in it.strings()) }
    return false
}

private fun JSONArray.strings() = (0 until length()).map { optString(it) }

private fun thumbnail(snippet: JSONObject, video: Boolean): String {
    val sizes = snippet.optJSONObject("thumbnails") ?: return ""
    val order = if (video) listOf("standard", "high", "medium", "default") else listOf("medium", "default", "high")
    return order.firstNotNullOfOrNull { name ->
        sizes.optJSONObject(name)?.optString("url")?.takeIf {
            val host = runCatching { java.net.URI(it) }.getOrNull()
            host?.scheme == "https" && host.rawUserInfo == null && host.port == -1 &&
                host.host.orEmpty().let { hostname ->
                    hostname == "i.ytimg.com" || hostname.endsWith(".ytimg.com") ||
                        hostname.endsWith(".ggpht.com") || hostname.endsWith(".googleusercontent.com")
                }
        }
    }.orEmpty()
}

private fun JSONObject.items(): List<JSONObject> {
    val items = optJSONArray("items") ?: throw NoorFailure(Problem.UNAVAILABLE)
    return (0 until items.length()).map { items.optJSONObject(it) ?: throw NoorFailure(Problem.UNAVAILABLE) }
}

internal fun failure(status: Int, body: String, retry: String?, now: Long): NoorFailure {
    val reasons = runCatching {
        val error = JSONObject(body).getJSONObject("error")
        val list = error.optJSONArray("errors") ?: JSONArray()
        (0 until list.length()).map { list.optJSONObject(it)?.optString("reason").orEmpty() } + error.optString("status")
    }.getOrDefault(emptyList())
    return when {
        reasons.any { it in setOf("quotaExceeded", "dailyLimitExceeded", "dailyLimitExceededUnreg") } -> {
            val pacific = ZoneId.of("America/Los_Angeles")
            val nextDay = Instant.ofEpochMilli(now).atZone(pacific).toLocalDate().plusDays(1)
            NoorFailure(Problem.QUOTA, nextDay.atStartOfDay(pacific).toInstant().toEpochMilli())
        }
        status == 429 || reasons.any { it in setOf("rateLimitExceeded", "userRateLimitExceeded") } -> {
            val retrySeconds = retry?.toLongOrNull()?.coerceIn(60, 86_400) ?: 900
            NoorFailure(Problem.RATE, now + retrySeconds * 1000)
        }
        "invalidPageToken" in reasons -> NoorFailure(Problem.INVALID_LINK)
        status == 401 || status == 403 || "keyInvalid" in reasons ||
            "accessNotConfigured" in reasons || "API_KEY_INVALID" in body -> NoorFailure(Problem.KEY)
        status == 404 -> NoorFailure(Problem.MISSING)
        status in 500..599 -> NoorFailure(Problem.OFFLINE)
        else -> NoorFailure(Problem.UNAVAILABLE)
    }
}
