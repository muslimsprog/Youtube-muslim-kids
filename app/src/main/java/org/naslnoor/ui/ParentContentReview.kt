package org.naslnoor.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.naslnoor.MainActivity
import org.naslnoor.R
import org.naslnoor.Watch
import org.naslnoor.core.NoorFailure
import org.naslnoor.core.Problem
import org.naslnoor.core.Video
import org.naslnoor.core.YoutubeLinks
import org.naslnoor.core.Channel
import org.naslnoor.player.YoutubePlayer
import org.naslnoor.problemText

@Composable
internal fun VideoReview(
    id: String, load: suspend (String) -> Video, adding: Boolean, @StringRes status: Int?,
    addVideo: () -> Unit, addChannel: (Video) -> Unit, canAddChannel: (String) -> Boolean,
    addPlaylist: (() -> Unit)? = null, expanded: Boolean = false, player: @Composable (Video, Modifier) -> Unit
) {
    var video by remember(id) { mutableStateOf<Video?>(null) }
    var error by remember(id) { mutableStateOf<Problem?>(null) }
    var attempt by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(id, attempt) {
        reviewRequest({ video = load(id) }, { error = it })
    }
    val current = video
    if (current == null) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            ReviewStatus(error) { error = null; attempt++ }
        }
        return
    }
    WatchLayout(player = { player(current, it) }, expanded = expanded) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(current.title, style = MaterialTheme.typography.headlineSmall)
                Text(current.channelTitle, style = MaterialTheme.typography.titleMedium)
                VideoMeta(current)
            }
            item {
                Column(Modifier.fillMaxWidth()) {
                    if (status == null) Button(addVideo, Modifier.fillMaxWidth(), enabled = !adding) {
                        Text(stringResource(R.string.add_video))
                    } else Text(stringResource(status))
                    if (adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (canAddChannel(current.channelId)) OutlinedButton(
                        onClick = { addChannel(current) }, modifier = Modifier.fillMaxWidth(), enabled = !adding
                    ) { Text(stringResource(R.string.add_channel)) }
                    if (addPlaylist != null) OutlinedButton(addPlaylist, Modifier.fillMaxWidth(), enabled = !adding) {
                        Text(stringResource(R.string.add_youtube_playlist))
                    }
                }
            }
            if (current.description.isNotBlank()) item { Text(current.description) }
        }
    }
}

internal data class ReviewCollection(
    val title: String, val description: String, val videos: List<Video>, val next: String?, val channel: Channel? = null
)

@Composable
internal fun CollectionReview(
    load: suspend (String?) -> ReviewCollection, visible: Boolean, adding: Boolean,
    @StringRes addLabel: Int, @StringRes status: Int?, onAdd: () -> Unit, openVideo: (Video) -> Unit
) {
    var preview by remember { mutableStateOf<ReviewCollection?>(null) }
    var page by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Problem?>(null) }
    val fetchedPages = remember { mutableSetOf<String>() }
    LaunchedEffect(loading) {
        if (!loading) return@LaunchedEffect
        reviewRequest({
            val result = load(page)
            page?.let(fetchedPages::add)
            preview = result.copy(videos = (preview?.videos.orEmpty() + result.videos).distinctBy(Video::id),
                next = result.next?.takeUnless(fetchedPages::contains))
        }, { error = it })
        loading = false
    }
    if (!visible) return
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        preview?.let { current ->
            item {
                current.channel?.let { Avatar(it, current.title) }
                Text(current.title, style = MaterialTheme.typography.headlineSmall)
                if (current.description.isNotBlank()) Text(current.description, maxLines = 5)
                if (status == null) Button(onAdd, enabled = !adding) {
                    Text(stringResource(addLabel))
                } else Text(stringResource(status))
                if (adding) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            items(current.videos, key = Video::id) { video ->
                Column(Modifier.fillMaxWidth().tvFocusHighlight().clickable { openVideo(video) }.padding(bottom = 8.dp)) {
                    Thumbnail(video, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    Text(video.title, style = MaterialTheme.typography.titleMedium)
                    VideoMeta(video)
                }
            }
            if (current.videos.isEmpty() && current.next == null) item { Text(stringResource(R.string.no_youtube_results)) }
            if (current.next != null && !loading && error == null) item {
                TextButton({ page = current.next; loading = true }) { Text(stringResource(R.string.more_search_results)) }
            }
        }
        if (loading || error != null) item {
            ReviewStatus(error) { error = null; loading = true }
        }
    }
}

@Composable
internal fun ParentPreviewPlayer(activity: MainActivity, video: Video, language: String, modifier: Modifier) {
    var error by remember { mutableStateOf<Int?>(null) }
    var changed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val retry = { error = null; changed = false; attempt++; Unit }
    if (error == null && !changed) {
        key(attempt) {
            YoutubePlayer(activity, Watch(attempt.toLong(), video.id, emptyList(), video, verifying = false), language, modifier,
                onSignal = { signal ->
                    val currentId = YoutubeLinks.video(signal.url.orEmpty())
                    if ((signal.state == 1 || currentId != null) && currentId != video.id) changed = true
                },
                onError = { error = it }, autoplayBlocked = {}, retry = retry, openYoutube = null)
        }
    } else {
        Column(modifier.padding(16.dp)) {
            Text(error?.let { playerErrorMessage(it) } ?: stringResource(R.string.error_unavailable))
            TextButton(retry) { Text(stringResource(R.string.retry)) }
        }
    }
}

@Composable
private fun ReviewStatus(error: Problem?, retry: () -> Unit) {
    if (error == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        Text(stringResource(problemText(error)), color = MaterialTheme.colorScheme.error)
        TextButton(retry) { Text(stringResource(R.string.retry)) }
    }
}

private suspend fun reviewRequest(load: suspend () -> Unit, onError: (Problem) -> Unit) {
    try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: NoorFailure) {
        onError(failure.problem)
    } catch (_: Exception) {
        onError(Problem.UNAVAILABLE)
    }
}
