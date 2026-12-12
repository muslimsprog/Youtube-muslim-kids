package org.naslnoor.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import org.naslnoor.R
import org.naslnoor.core.Video
import org.naslnoor.core.NoorFailure
import org.naslnoor.core.Problem
import org.naslnoor.data.*
import org.naslnoor.problemText

private data class SearchRequest(val query: String, val kind: SearchKind, val page: String?)

@Composable
internal fun ParentYoutubeSearch(
    state: LibraryState, adding: Boolean,
    search: suspend (String, SearchKind, String?) -> YoutubeSearchPage,
    addVideo: (String) -> Unit, addChannel: (String) -> Unit,
    preferences: () -> Unit, showFamily: () -> Unit,
    loadVideo: suspend (String) -> Video,
    loadChannel: suspend (String, String?) -> ChannelPreview,
    fullscreen: Boolean = false,
    previewPlayer: @Composable (Video, Modifier) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(SearchKind.VIDEO) }
    var request by remember { mutableStateOf<SearchRequest?>(null) }
    var hits by remember { mutableStateOf(emptyList<YoutubeHit>()) }
    var next by remember { mutableStateOf<String?>(null) }
    val pages = remember { mutableSetOf<String>() }
    var completed by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Problem?>(null) }
    var confirmChannel by remember { mutableStateOf<YoutubeHit?>(null) }
    var openedChannel by remember { mutableStateOf<YoutubeHit?>(null) }
    var openedVideo by remember { mutableStateOf<YoutubeHit?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun reset() {
        request = null
        hits = emptyList()
        next = null
        pages.clear()
        completed = false
        problem = null
    }
    fun submit(page: String? = null) {
        if (request != null || query.isBlank()) return
        if (page == null) reset()
        keyboard?.hide()
        problem = null
        request = SearchRequest(query.trim(), kind, page)
    }
    LaunchedEffect(request) {
        val current = request ?: return@LaunchedEffect
        try {
            val result = search(current.query, current.kind, current.page)
            if (current != request) return@LaunchedEffect
            hits = (hits + result.hits).distinctBy(YoutubeHit::id)
            current.page?.let(pages::add)
            next = result.next?.takeUnless { it in pages }
            completed = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: NoorFailure) {
            if (current == request) problem = failure.problem
        } catch (_: Exception) {
            if (current == request) problem = Problem.UNAVAILABLE
        } finally {
            if (current == request) request = null
        }
    }

    val setup = when {
        !state.hasApiKey -> R.string.error_key_required
        !state.settings.privacyAccepted -> R.string.error_privacy
        !state.settings.childDirectedReported -> R.string.error_child_notice
        else -> null
    }
    val managed = state.management
    val channels = remember(managed.channels) { managed.channels.associate { it.first.id to it.first.enabled } }
    val approved = remember(managed.approved) { managed.approved.mapTo(HashSet()) { it.first } }
    val blocked = remember(managed.blocked) { managed.blocked.mapTo(HashSet()) { it.first } }
    BackHandler(!fullscreen && (openedVideo != null || openedChannel != null)) {
        if (openedVideo != null) openedVideo = null else openedChannel = null
    }
    val channelHit = openedChannel
    if (setup == null && (channelHit != null || openedVideo != null)) {
        Box(Modifier.fillMaxSize()) {
            if (channelHit != null) key(channelHit.id) {
                ChannelReview(channelHit.id, loadChannel, visible = openedVideo == null, adding = adding,
                    status = if (channels[channelHit.id] == true) R.string.result_added else null,
                    onAdd = { confirmChannel = channelHit },
                    openVideo = { openedVideo = YoutubeHit(it.id, it.title, it.channelTitle, it.thumbnail) })
            }
            openedVideo?.let { hit -> key(hit.id) {
                VideoReview(hit.id, loadVideo, adding,
                    status = when (hit.id) { in blocked -> R.string.result_blocked; in approved -> R.string.result_added; else -> null },
                    addVideo = { addVideo(hit.id) },
                    addChannel = { video ->
                        confirmChannel = YoutubeHit(video.channelId, video.channelTitle, "", "")
                    },
                    canAddChannel = { channels[it] != true }, player = previewPlayer)
            } }
        }
        confirmChannel?.let { hit ->
            ConfirmDialog(hit.title, stringResource(R.string.approve_channel_body), stringResource(R.string.add_channel),
                dismiss = { confirmChannel = null }, confirm = { addChannel(hit.id) })
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (setup != null) {
            item {
                Text(stringResource(setup))
                Button(preferences) { Text(stringResource(R.string.preferences)) }
            }
        } else {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (type in SearchKind.entries) {
                        FilterChip(kind == type, onClick = { if (kind != type) { reset(); kind = type } },
                            label = { Text(stringResource(if (type == SearchKind.VIDEO) R.string.video_list else R.string.channels)) })
                    }
                }
                OutlinedTextField(query, { reset(); query = it.take(200) }, singleLine = true,
                    label = { Text(stringResource(if (kind == SearchKind.VIDEO) R.string.search_video_title else R.string.search_channel_name)) },
                    modifier = Modifier.fillMaxWidth().testTag("youtube-search-query"),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }))
                Button({ submit() }, enabled = query.isNotBlank() && request == null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Icon(Icons.Default.Search, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.search))
                }
            }
            if (state.settings.demo && (channels.isNotEmpty() || approved.isNotEmpty())) item {
                TextButton(showFamily, enabled = !adding) { Text(stringResource(R.string.show_family_catalog)) }
            }
            if (request != null || adding) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            problem?.let { issue -> item { Text(stringResource(problemText(issue)), color = MaterialTheme.colorScheme.error) } }
            if (completed && hits.isEmpty()) item { Text(stringResource(R.string.no_youtube_results)) }
            items(hits, key = YoutubeHit::id) { hit ->
                val status = if (kind == SearchKind.CHANNEL) {
                    when (channels[hit.id]) { true -> R.string.result_added; false -> R.string.disabled; null -> null }
                } else when (hit.id) { in blocked -> R.string.result_blocked; in approved -> R.string.result_added; else -> null }
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable {
                    keyboard?.hide()
                    if (kind == SearchKind.CHANNEL) openedChannel = hit else openedVideo = hit
                }.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (hit.thumbnail.isNotBlank()) AsyncImage(hit.thumbnail, null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(if (kind == SearchKind.CHANNEL) 48.dp else 76.dp, 48.dp)
                            .clip(MaterialTheme.shapes.small))
                    Column(Modifier.weight(1f)) {
                        Text(hit.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (kind == SearchKind.VIDEO) Text(hit.channelTitle,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (status != null) Text(stringResource(status), style = MaterialTheme.typography.labelMedium)
                }
            }
            next?.let { page -> item {
                TextButton({ submit(page) }, enabled = request == null) { Text(stringResource(R.string.more_search_results)) }
            } }
        }
    }
}
