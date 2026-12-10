package org.naslnoor.core

import org.json.JSONArray
import org.json.JSONObject

data class Backup(
    val channels: List<ChannelApproval>,
    val approved: Set<String>,
    val blocked: Set<String>,
    val autoplay: Boolean,
    val dailyMinutes: Int,
    val theme: ThemeMode,
    val language: String
)

object BackupCodec {
    const val MAX_BYTES = 2 * 1024 * 1024

    fun encode(backup: Backup): String = JSONObject()
        .put("format", "nasl-noor")
        .put("version", 1)
        .put("channels", JSONArray().apply {
            backup.channels.forEach { put(JSONObject().put("id", it.id).put("enabled", it.enabled)) }
        })
        .put("approvedVideos", JSONArray(backup.approved.sorted()))
        .put("blockedVideos", JSONArray(backup.blocked.sorted()))
        .put("settings", JSONObject().put("autoplay", backup.autoplay)
            .put("dailyMinutes", backup.dailyMinutes).put("theme", backup.theme.name).put("language", backup.language))
        .toString(2)

    fun decode(text: String, now: Long): Backup = try {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        val root = JSONObject(text)
        require(root.get("format") == "nasl-noor" && root.get("version") == 1)
        val channels = root.getJSONArray("channels")
        require(channels.length() <= 2_000)
        val approvals = (0 until channels.length()).map { index ->
            val channel = channels.getJSONObject(index)
            val id = channel.get("id") as String
            require(YoutubeLinks.isChannelId(id))
            ChannelApproval(id, channel.get("enabled") as Boolean, now)
        }
        require(approvals.map { it.id }.toSet().size == approvals.size)
        val settings = root.getJSONObject("settings")
        val limit = settings.get("dailyMinutes") as Int
        val language = settings.get("language") as String
        require(limit in 0..1_440 && language in Settings.languages)
        Backup(approvals, ids(root.getJSONArray("approvedVideos")), ids(root.getJSONArray("blockedVideos")),
            settings.get("autoplay") as Boolean, limit,
            ThemeMode.valueOf(settings.get("theme") as String), language)
    } catch (_: Exception) {
        throw NoorFailure(Problem.INVALID_BACKUP)
    }

    private fun ids(array: JSONArray): Set<String> {
        require(array.length() <= 20_000)
        return (0 until array.length()).map { index ->
            (array.get(index) as String).also { require(YoutubeLinks.isVideoId(it)) }
        }.toSet().also { require(it.size == array.length()) }
    }
}
