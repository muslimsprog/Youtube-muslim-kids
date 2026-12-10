package org.naslnoor.data

import android.content.Context
import org.naslnoor.R
import org.naslnoor.core.Channel
import org.naslnoor.core.Video
import java.time.Instant

object DemoContent {
    private val covers = listOf(R.drawable.demo_dawn, R.drawable.demo_nature, R.drawable.demo_sky, R.drawable.demo_ink)
    private val avatars = listOf(R.drawable.avatar_dawn, R.drawable.avatar_nature, R.drawable.avatar_sky, R.drawable.avatar_ink)
    private val titles = listOf(R.string.sample_title_1, R.string.sample_title_2, R.string.sample_title_3, R.string.sample_title_4)
    private val names = listOf(R.string.sample_channel_1, R.string.sample_channel_2, R.string.sample_channel_3, R.string.sample_channel_4)
    private val descriptions = listOf(R.string.sample_desc_1, R.string.sample_desc_2, R.string.sample_desc_3, R.string.sample_desc_4)

    fun channels() = names.indices.map { index ->
        Channel("sample:channel-$index", "", demoImage = avatars[index])
    }

    fun videos() = titles.indices.map { index ->
        Video("sample:video-$index", "sample:channel-$index", "", "",
            published = Instant.parse("2026-07-1${9 - 2 * index}T10:00:00Z").toEpochMilli(),
            durationSeconds = 6, demoImage = covers[index])
    }

    fun localize(video: Video, context: Context): Video {
        val index = video.demoImage.let(covers::indexOf)
        return if (index < 0) video else video.copy(title = context.getString(titles[index]),
            channelTitle = context.getString(names[index]), description = context.getString(descriptions[index]))
    }

    fun localize(channel: Channel, context: Context): Channel {
        val index = channel.demoImage.let(avatars::indexOf)
        return if (index < 0) channel else channel.copy(title = context.getString(names[index]),
            description = context.getString(descriptions[index]))
    }
}
