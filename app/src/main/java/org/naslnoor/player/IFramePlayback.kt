package org.naslnoor.player

import org.json.JSONObject
import org.naslnoor.PlayerSignal
import org.naslnoor.core.YoutubeLinks

internal data class PlaybackObservation(val clockAdvanced: Boolean = false, val mediaError: Int? = null)

internal data class IFramePlayback(
    val apiReady: Boolean = false,
    val selectedUrl: String? = null,
    val reportedSelection: Boolean = false,
    val playing: Boolean = false,
    val clockAdvanced: Boolean = false,
    private val previousPlayingPosition: Double? = null
) {
    fun sample(videoId: String, signal: PlayerSignal): IFramePlayback {
        val selected = signal.url?.takeIf { apiReady && YoutubeLinks.video(it) == videoId }
        val isPlaying = selected != null && signal.state == 1
        val position = signal.seconds.takeIf { isPlaying && it.isFinite() && it >= 0 }
        val advanced = position != null && previousPlayingPosition?.let { position > it } == true
        return copy(selectedUrl = selected, reportedSelection = reportedSelection || selected != null,
            playing = isPlaying, clockAdvanced = clockAdvanced || advanced, previousPlayingPosition = position)
    }
}

internal fun JSONObject.toPlayerSignal() = PlayerSignal(
    optString("url").ifBlank { null }, optInt("state", -1), optDouble("seconds", Double.NaN), optDouble("duration", 0.0)
)
