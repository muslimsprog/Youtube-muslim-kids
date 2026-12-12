package org.naslnoor.core

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

sealed interface ChannelRef {
    data class Id(val value: String) : ChannelRef
    data class Handle(val value: String) : ChannelRef
    data class Username(val value: String) : ChannelRef
}

object YoutubeLinks {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val playlistId = Regex("[A-Za-z0-9_-]{10,150}")
    private val channelId = Regex("UC[A-Za-z0-9_-]{22}")
    private val handle = Regex("[\\p{L}\\p{M}\\p{N}_.·-]{1,100}")
    private val user = Regex("[A-Za-z0-9_-]{1,100}")
    private val urls = Regex("https?://[^\\s<>\"«»]+", RegexOption.IGNORE_CASE)
    private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")
    private val embedHosts = setOf("youtube-nocookie.com", "www.youtube-nocookie.com")

    fun isVideoId(value: String) = videoId.matches(value)
    fun isChannelId(value: String) = channelId.matches(value)

    fun isPlaylistId(value: String) = playlistId.matches(value)

    fun playlist(input: String): String? {
        val url = uri(input.trim()) ?: return null
        if (url.host.lowercase(Locale.ROOT) !in youtubeHosts + "youtu.be") return null
        val ids = url.rawQuery.orEmpty().split('&').mapNotNull {
            val pair = it.split('=', limit = 2)
            if (pair.size == 2 && decode(pair[0]) == "list") decode(pair[1]) else null
        }
        return ids.singleOrNull()?.takeIf(::isPlaylistId)
    }

    fun video(input: String): String? {
        val full = input.trim()
        if (isVideoId(full)) return full
        if (full.length > 8192) return null
        val results = urls.findAll(full).mapNotNull {
            parseVideoUrl(it.value.trimEnd('.', ',', '،', ')', ']', '؛'))
        }.distinct().take(2).toList()
        return results.singleOrNull()
    }

    private fun parseVideoUrl(value: String): String? {
        val uri = uri(value) ?: return null
        val path = parts(uri) ?: return null
        val host = uri.host.lowercase(Locale.ROOT)
        val id = when {
            host == "youtu.be" && path.size == 1 -> path.single()
            host in embedHosts && path.size == 2 && path[0] == "embed" -> path[1]
            host in youtubeHosts && path == listOf("watch") -> {
                val ids = uri.rawQuery.orEmpty().split('&').mapNotNull {
                    val keyValue = it.split('=', limit = 2)
                    if (keyValue.size == 2 && decode(keyValue[0]) == "v") decode(keyValue[1]) else null
                }
                ids.singleOrNull()
            }
            host in youtubeHosts && path.size == 2 && path[0] in setOf("shorts", "live", "embed", "v") -> path[1]
            else -> null
        }
        return id?.takeIf(::isVideoId)
    }

    fun channel(input: String): ChannelRef? {
        val value = input.trim()
        if (isChannelId(value)) return ChannelRef.Id(value)
        if (value.startsWith('@') && handle.matches(value.drop(1))) return ChannelRef.Handle(value.drop(1))
        if (user.matches(value)) return ChannelRef.Username(value)
        val uri = uri(value) ?: return null
        if (uri.host.lowercase(Locale.ROOT) !in youtubeHosts) return null
        val path = parts(uri) ?: return null
        val tail = setOf("videos", "shorts", "streams", "playlists", "community", "featured", "about")
        return when {
            path.size in 1..2 && (path.size == 1 || path[1] in tail) &&
                path[0].startsWith('@') -> channel(path[0])
            path.size in 2..3 && (path.size == 2 || path[2] in tail) &&
                path[0] == "channel" && isChannelId(path[1]) -> ChannelRef.Id(path[1])
            path.size in 2..3 && (path.size == 2 || path[2] in tail) &&
                path[0] == "user" && user.matches(path[1]) -> ChannelRef.Username(path[1])
            else -> null
        }
    }

    private fun uri(value: String): URI? = runCatching { URI(value) }.getOrNull()?.takeIf {
        (it.scheme.equals("https", true) || it.scheme.equals("http", true)) &&
            it.host != null && it.rawUserInfo == null && it.port == -1
    }

    private fun parts(uri: URI): List<String>? {
        val raw = uri.rawPath.orEmpty().trim('/')
        if (raw.isEmpty()) return emptyList()
        return raw.split('/').map { decode(it) ?: return null }
    }

    private fun decode(value: String): String? =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()
}
