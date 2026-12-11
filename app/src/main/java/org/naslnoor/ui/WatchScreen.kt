package org.naslnoor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.naslnoor.MainActivity
import org.naslnoor.NoorViewModel
import org.naslnoor.R
import org.naslnoor.Watch
import org.naslnoor.problemText
import org.naslnoor.core.Catalog
import org.naslnoor.core.Video
import org.naslnoor.player.SamplePlayer
import org.naslnoor.player.PictureCheck
import org.naslnoor.player.PlaybackObservation
import org.naslnoor.player.YoutubePlayer
import org.naslnoor.player.YoutubePlayerError

@Composable
fun WatchScreen(activity: MainActivity, vm: NoorViewModel, watch: Watch, catalog: Catalog, onMenu: (String) -> Unit) {
    val video = catalog.find(watch.id) ?: watch.video
    var showDescription by remember(watch.id) { mutableStateOf(false) }
    val related = remember(video, catalog) { video?.let(catalog::related).orEmpty() }
    var checking by remember(watch.id) { mutableStateOf(false) }
    var observation by remember(watch.id) { mutableStateOf(PlaybackObservation()) }
    if (checking) DisposableEffect(activity) {
        val observer = object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) { checking = false }
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    WatchLayout(player = { size ->
        if (checking) PictureCheck(activity, size) { checking = false; vm.retryWatch() }
        else PlaybackPanel(activity, vm, watch, video, size) { observation = it }
    }) {
        if (checking) LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.picture_check_help)) }
            if (observation.clockAdvanced) item { Text(stringResource(R.string.picture_check_clock)) }
            observation.mediaError?.let { code -> item {
                Text(stringResource(R.string.picture_check_network, if (code > 0) "HTTP $code" else "WebView $code"))
            } }
        }
        else WatchDetails(video, related, catalog, vm, onMenu, showDescription, { showDescription = !showDescription },
            Modifier.fillMaxSize(), checkPicture = if (video?.demo == false && !watch.verifying && !watch.limited &&
                watch.playerError !in setOf(101, 150)) ({
                vm.suspendWatchForDialog()
                checking = true
            }) else null)
    }
}

@Composable
internal fun WatchLayout(player: @Composable (Modifier) -> Unit, details: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 650.dp && maxHeight < 530.dp
        val height = if (wide) (maxHeight - 68.dp).coerceAtLeast(200.dp)
            else (maxWidth / (16f / 9f)).coerceIn(200.dp, 360.dp)
        // Measure and move the same player on rotation so its WebView can keep the session.
        Layout(content = {
            Box(Modifier.padding(start = if (wide) 10.dp else 0.dp, top = if (wide) 6.dp else 0.dp)) {
                player(Modifier.fillMaxWidth().height(height))
            }
            Box { details() }
        }) { children, bounds ->
            val panelWidth = if (wide) (maxWidth * .57f).roundToPx() else bounds.maxWidth
            val panel = children[0].measure(Constraints(panelWidth, panelWidth, 0, bounds.maxHeight))
            val detailsWidth = bounds.maxWidth - if (wide) panelWidth else 0
            val detailsHeight = bounds.maxHeight - if (wide) 0 else panel.height
            val rest = children[1].measure(Constraints.fixed(detailsWidth, detailsHeight))
            layout(bounds.maxWidth, bounds.maxHeight) {
                panel.placeRelative(0, if (wide) (bounds.maxHeight - panel.height) / 2 else 0)
                rest.placeRelative(if (wide) panelWidth else 0, if (wide) 0 else panel.height)
            }
        }
    }
}

@Composable
private fun PlaybackPanel(activity: MainActivity, vm: NoorViewModel, watch: Watch, video: Video?, size: Modifier,
                          onObservation: (PlaybackObservation) -> Unit) {
    val validVideo = watch.video
    key(watch.request, validVideo != null) {
        when {
            validVideo != null && validVideo.demo -> {
                val resource = when (validVideo.demoImage) {
                    R.drawable.demo_nature -> R.raw.demo_nature
                    R.drawable.demo_sky -> R.raw.demo_sky
                    R.drawable.demo_ink -> R.raw.demo_ink
                    else -> R.raw.demo_dawn
                }
                SamplePlayer(size.background(Color.Black), resource, watch.startAt, watch.autoplay,
                    { vm.onSignal(watch.request, it) }, { vm.onPlayerError(watch.request, it) })
            }
            validVideo != null -> Column {
                YoutubePlayer(activity, watch, vm.state?.settings?.language ?: "fa", size,
                    { vm.onSignal(watch.request, it) }, { vm.onPlayerError(watch.request, it) },
                    { vm.onAutoplayBlocked(watch.request) }, vm::retryWatch, vm::requestExternalWatch,
                    onObservation = onObservation)
                if (watch.autoplayBlocked) Text(stringResource(R.string.autoplay_blocked), Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
            else -> Box(size.background(MaterialTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
                if (watch.needsResume && video?.demo == true) {
                    Thumbnail(video, Modifier.matchParentSize())
                }
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large,
                    modifier = Modifier.padding(18.dp).widthIn(max = 420.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        val message = when {
                            watch.verifying -> stringResource(R.string.watch_validating)
                            watch.limited -> stringResource(R.string.watch_limited)
                            watch.needsResume -> stringResource(R.string.watch_resume_hint)
                            watch.playerError != null -> playerErrorMessage(watch.playerError)
                            watch.failure != null -> stringResource(problemText(watch.failure))
                            else -> stringResource(R.string.error_unavailable)
                        }
                        if (watch.verifying) CircularProgressIndicator(Modifier.size(28.dp))
                        Text(message, style = MaterialTheme.typography.bodyMedium)
                        if (!watch.verifying) Button(onClick = vm::retryWatch) {
                            Text(stringResource(if (watch.needsResume) R.string.continue_watch else R.string.retry))
                        }
                        if (!watch.verifying && !watch.limited && video?.demo == false) {
                            TextButton(onClick = vm::requestExternalWatch) { Text(stringResource(R.string.watch_open_youtube)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun playerErrorMessage(code: Int): String = when (code) {
    YoutubePlayerError.WEBVIEW_UPDATE -> stringResource(R.string.webview_update)
    YoutubePlayerError.CONNECTION -> stringResource(R.string.watch_player_connection)
    YoutubePlayerError.STARTUP_TIMEOUT -> stringResource(R.string.watch_player_timeout)
    YoutubePlayerError.RENDERER_GONE -> stringResource(R.string.watch_player_renderer)
    101, 150 -> stringResource(R.string.watch_player_embed_denied, code)
    153 -> stringResource(R.string.watch_player_identity, code)
    else -> stringResource(R.string.watch_player_error, code)
}

@Composable
private fun WatchDetails(video: Video?, related: List<Video>, catalog: Catalog, vm: NoorViewModel,
                         onMenu: (String) -> Unit, descriptionOpen: Boolean, toggleDescription: () -> Unit,
                         modifier: Modifier, checkPicture: (() -> Unit)?) {
    val channel = catalog.channels.firstOrNull { it.id == video?.channelId }
    val queue = related.map(Video::id)
    LazyColumn(modifier.background(MaterialTheme.colorScheme.surface), contentPadding = PaddingValues(horizontal = 15.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (video != null) item(key = "details") {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (checkPicture != null) TextButton(checkPicture) { Text(stringResource(R.string.picture_check)) }
                Text(video.title, style = MaterialTheme.typography.headlineSmall)
                VideoMeta(video)
                Text(stringResource(if (video.demo) R.string.offline_sample else R.string.real_source),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!video.demo && video.madeForKids) Text(stringResource(R.string.made_for_kids),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = (if (channel == null) Modifier else Modifier.clickable { vm.channel(channel.id) }).padding(vertical = 3.dp)) {
                    Avatar(channel ?: catalog.videoChannels[video.channelId], video.channelTitle)
                    Text(video.channelTitle, style = MaterialTheme.typography.titleMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    val favorite = video.id in catalog.favorites
                    val later = video.id in catalog.items[1].orEmpty()
                    FilterChip(selected = favorite, onClick = { vm.toggleFavorite(video.id) }, label = {
                        Text(stringResource(R.string.favorites), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }, leadingIcon = { Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null,
                        modifier = Modifier.size(16.dp)) }, modifier = Modifier.weight(1f))
                    FilterChip(selected = later, onClick = { vm.toggleList(1, video.id) }, label = {
                        Text(stringResource(R.string.watch_later), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }, leadingIcon = if (later) ({ Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }) else null,
                        modifier = Modifier.weight(1f))
                    IconButton({ onMenu(video.id) }) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
                }
                if (video.description.isNotBlank()) Surface(color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(15.dp), modifier = Modifier.fillMaxWidth().clickable(onClick = toggleDescription)) {
                    Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.description), style = MaterialTheme.typography.titleSmall)
                        val text = if (descriptionOpen) descriptionWithLinks(video.description, vm::requestExternal)
                            else androidx.compose.ui.text.AnnotatedString(video.description)
                        Text(text, style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (descriptionOpen) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (related.isNotEmpty()) item(key = "related-title") { Heading(R.string.up_next) }
        items(related, key = Video::id) { next ->
            Row(Modifier.fillMaxWidth().clickable(onClick = {
                vm.startWatch(next.id, queue.dropWhile { it != next.id }.drop(1))
            }).padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Thumbnail(next, Modifier.width(128.dp).aspectRatio(16f / 9f).background(MaterialTheme.colorScheme.surfaceContainer))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(next.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(next.channelTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}


private val externalUrls = Regex("https?://[^\\s<>«»]+", RegexOption.IGNORE_CASE)

@Composable
fun descriptionWithLinks(text: String, open: (String) -> Unit): androidx.compose.ui.text.AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    return remember(text, color, open) {
        buildAnnotatedString {
            var offset = 0
            externalUrls.findAll(text).forEach { match ->
                val url = match.value.trimEnd('.', ',', '،', ')', ']', '؛')
                if (url.isEmpty()) return@forEach
                append(text.substring(offset, match.range.first))
                withLink(LinkAnnotation.Clickable(url,
                    TextLinkStyles(style = SpanStyle(color = color, textDecoration = TextDecoration.Underline))) { open(url) }) {
                    append(url)
                }
                offset = match.range.first + url.length
            }
            append(text.substring(offset))
        }
    }
}
