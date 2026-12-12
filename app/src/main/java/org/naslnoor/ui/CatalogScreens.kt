package org.naslnoor.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import org.naslnoor.LibrarySection
import org.naslnoor.NoorViewModel
import org.naslnoor.R
import org.naslnoor.core.Catalog
import org.naslnoor.core.Channel
import org.naslnoor.core.History
import org.naslnoor.core.SortOrder
import org.naslnoor.core.Video
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: NoorViewModel, catalog: Catalog, demo: Boolean, onMenu: (String) -> Unit) {
    var channelPicker by remember { mutableStateOf(false) }
    var visibleLimit by remember { mutableIntStateOf(48) }
    val videoChannels = remember(catalog.videos, catalog.channels) {
        (catalog.channels + catalog.videos.map { Channel(it.channelId, it.channelTitle) })
            .distinctBy(Channel::id).sortedBy(Channel::title)
    }
    if (vm.homeChannel != null && videoChannels.none { it.id == vm.homeChannel }) SideEffect { vm.homeChannel = null }
    val scope = catalog.videos.filter { vm.homeChannel == null || it.channelId == vm.homeChannel }
    val ordered = remember(scope, vm.sort, vm.shuffleSeed, catalog.history) {
        when (vm.sort) {
            SortOrder.NEWEST -> scope
            SortOrder.OLDEST -> scope.sortedBy(Video::published)
            SortOrder.RANDOM -> scope.shuffled(Random(vm.shuffleSeed))
            SortOrder.UNWATCHED -> scope.filter { it.id !in catalog.history }
        }
    }

    PullToRefreshBox(isRefreshing = vm.syncing && !demo, onRefresh = { vm.sync(true) },
        modifier = Modifier.fillMaxSize()) {
        ContentGrid {
            full {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 5.dp)) {
                    Text(stringResource(R.string.family_videos), style = MaterialTheme.typography.headlineLarge)
                    if (demo) {
                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                            Row(Modifier.fillMaxWidth().padding(start = 15.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
                                    Text(stringResource(R.string.sample_mode), style = MaterialTheme.typography.titleSmall)
                                    Text(stringResource(R.string.sample_help), style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = vm::openParents) {
                                    Text(stringResource(R.string.preferences))
                                }
                            }
                        }
                    } else {
                        Text(stringResource(R.string.real_source), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            full {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf(SortOrder.NEWEST to R.string.newest, SortOrder.OLDEST to R.string.oldest,
                            SortOrder.RANDOM to R.string.random, SortOrder.UNWATCHED to R.string.unwatched).forEach { (order, label) ->
                            FilterChip(selected = vm.sort == order, onClick = {
                                vm.sort = order
                                if (order == SortOrder.RANDOM) vm.reshuffle()
                            }, label = { Text(stringResource(label)) })
                        }
                    }
                    if (videoChannels.isNotEmpty()) {
                        Box {
                            IconButton({ channelPicker = true }) {
                                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.channel_filter))
                            }
                            DropdownMenu(expanded = channelPicker, onDismissRequest = { channelPicker = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.all_channels)) },
                                    onClick = { vm.homeChannel = null; channelPicker = false })
                                videoChannels.forEach { channel ->
                                    DropdownMenuItem(text = { Text(channel.title) },
                                        leadingIcon = if (vm.homeChannel == channel.id) ({ Icon(Icons.Default.Check, null) }) else null,
                                        onClick = { vm.homeChannel = channel.id; channelPicker = false })
                                }
                            }
                        }
                    }
                }
                videoChannels.firstOrNull { it.id == vm.homeChannel }?.let {
                    Text(it.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (ordered.isEmpty()) full { EmptyPanel(R.string.empty_home, R.string.parents, vm::openParents) }
            cards(ordered.take(visibleLimit), catalog, vm, onMenu)
            if (visibleLimit < ordered.size || (!demo && vm.state?.hasMore == true)) full {
                OutlinedButton(
                    onClick = { if (visibleLimit < ordered.size) visibleLimit += 48 else vm.sync(true) },
                    modifier = Modifier.fillMaxWidth(), enabled = !vm.syncing
                ) { Text(stringResource(R.string.load_more)) }
            }
        }
    }
}

@Composable
fun ChannelsScreen(vm: NoorViewModel, catalog: Catalog, onMenu: (String) -> Unit) {
    val detail = catalog.channels.firstOrNull { it.id == vm.channelId }
    ContentGrid {
        if (detail == null) {
            full { Heading(R.string.approved_channels) }
            if (catalog.channels.isEmpty()) full { EmptyPanel(R.string.empty_channel, R.string.parents, vm::openParents) }
            items(catalog.channels, key = { it.id }) { channel ->
                ChannelCard(channel) { vm.channel(channel.id) }
            }
        } else {
            full {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(vm::backFromChannel) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                    Text(stringResource(R.string.channels), style = MaterialTheme.typography.titleMedium)
                }
                ChannelCard(detail, expanded = true, followLink = vm::requestExternal)
            }
            val videos = catalog.videos.filter { it.channelId == detail.id }
            full { Heading(R.string.video_list) }
            if (videos.isEmpty()) full { EmptyPanel(R.string.no_videos) }
            cards(videos, catalog, vm, onMenu)
        }
    }
}

@Composable
fun SearchScreen(vm: NoorViewModel, catalog: Catalog, onMenu: (String) -> Unit) {
    val query = vm.search.trim()
    val result = remember(query, catalog) { if (query.isBlank()) null else catalog.search(query) }
    ContentGrid {
        full {
            Heading(R.string.search)
            OutlinedTextField(
                value = vm.search, onValueChange = { vm.search = it.take(200) },
                modifier = Modifier.fillMaxWidth().testTag("catalog-search"),
                label = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                shape = RoundedCornerShape(18.dp)
            )
        }
        if (result == null) {
            full { EmptyPanel(R.string.search_intro) }
        } else {
            val (channels, videos) = result
            if (channels.isNotEmpty()) {
                full { Heading(R.string.channels) }
                items(channels, key = { it.id }) { channel -> ChannelCard(channel) { vm.channel(channel.id) } }
            }
            full { Heading(R.string.video_list) }
            if (videos.isEmpty()) full { EmptyPanel(R.string.no_videos) }
            cards(videos, catalog, vm, onMenu)
        }
    }
}

@Composable
fun LibraryScreen(vm: NoorViewModel, catalog: Catalog, onMenu: (String) -> Unit) {
    var add by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    val selectedList = catalog.playlists.firstOrNull { it.id == vm.playlist }

    ContentGrid {
        full {
            Heading(R.string.library)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(LibrarySection.HISTORY to R.string.history, LibrarySection.FAVORITES to R.string.favorites,
                    LibrarySection.LATER to R.string.watch_later, LibrarySection.PLAYLISTS to R.string.playlists).forEach { (section, label) ->
                    FilterChip(selected = vm.librarySection == section, onClick = { vm.librarySection = section; vm.playlist = null },
                        label = { Text(stringResource(label)) })
                }
            }
        }
        when (vm.librarySection) {
            LibrarySection.HISTORY -> {
                val history = catalog.history.values.mapNotNull { entry -> catalog.find(entry.id) }
                val remaining = history.filter { video -> catalog.history[video.id]?.let { !it.completed && it.position > 0 } == true }
                if (remaining.isNotEmpty()) {
                    full { Heading(R.string.continue_watch) }
                    cards(remaining, catalog, vm, onMenu, "continue")
                }
                full { Heading(R.string.history) }
                if (history.isEmpty()) full { EmptyPanel(R.string.empty_library) }
                cards(history, catalog, vm, onMenu, "history")
            }
            LibrarySection.FAVORITES -> {
                val favorites = catalog.favorites.mapNotNull(catalog::find)
                if (favorites.isEmpty()) full { EmptyPanel(R.string.empty_library) }
                cards(favorites, catalog, vm, onMenu)
            }
            LibrarySection.LATER -> {
                val later = catalog.playlist(1)
                if (later.isEmpty()) full { EmptyPanel(R.string.empty_library) }
                cards(later, catalog, vm, onMenu)
            }
            LibrarySection.PLAYLISTS -> {
                if (selectedList == null) {
                    full {
                        OutlinedButton(onClick = { add = true }) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.new_list))
                        }
                    }
                    val lists = catalog.playlists.filter { it.id > 1 }
                    if (lists.isEmpty()) full { EmptyPanel(R.string.empty_library) }
                    items(lists, key = { it.id }) { list ->
                        Surface(onClick = { vm.playlist = list.id }, shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainer) {
                            ListItem(headlineContent = { Text(list.name) }, leadingContent = { Icon(Icons.AutoMirrored.Filled.List, null) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                        }
                    }
                } else {
                    full {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(onClick = { vm.playlist = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                            }
                            Text(selectedList.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = { remove = true }) { Text(stringResource(R.string.remove)) }
                        }
                    }
                    val videos = catalog.playlist(selectedList.id)
                    if (videos.isEmpty()) full { EmptyPanel(R.string.empty_library) }
                    cards(videos, catalog, vm, onMenu)
                }
            }
        }
    }
    if (add) PlaylistName({ add = false }) { name -> vm.newList(name) { vm.playlist = it }; add = false }
    if (remove && selectedList != null) ConfirmDialog(stringResource(R.string.delete_list),
        stringResource(R.string.delete_list_body), stringResource(R.string.remove), { remove = false }) { vm.deleteList(selectedList.id) }
}

@Composable
private fun ContentGrid(content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(columns = GridCells.Adaptive(minSize = if (LocalTvMode.current) 250.dp else 318.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 18.dp, top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content)
}

private fun LazyGridScope.full(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { Column { content() } }
}

private fun LazyGridScope.cards(videos: List<Video>, catalog: Catalog, vm: NoorViewModel,
                               onMenu: (String) -> Unit, prefix: String = "video") {
    val ids = videos.map(Video::id)
    val channels = catalog.videoChannels + catalog.channels.associateBy(Channel::id)
    items(videos, key = { "$prefix-${it.id}" }, contentType = { "video" }) { video ->
        VideoCard(video, channels[video.channelId], catalog.history[video.id],
            onClick = { vm.startWatch(video.id, ids.dropWhile { it != video.id }.drop(1)) }, onMenu = { onMenu(video.id) })
    }
}

@Composable
fun Heading(@StringRes text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.padding(vertical = 5.dp))
}

@Composable
fun EmptyPanel(@StringRes text: Int, @StringRes action: Int? = null, click: () -> Unit = {}) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 23.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp), horizontalAlignment = Alignment.Start) {
            Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
            action?.let { TextButton(onClick = click, contentPadding = PaddingValues(horizontal = 4.dp)) { Text(stringResource(it)) } }
        }
    }
}

@Composable
fun VideoCard(video: Video, channel: Channel?, history: History? = null, onClick: () -> Unit, onMenu: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().testTag("video-card-${video.id}")) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .tvFocusHighlight().clickable(onClick = onClick)) {
                Thumbnail(video, Modifier.matchParentSize())
                if (history != null && !history.completed && video.durationSeconds > 0) {
                    LinearProgressIndicator(progress = { (history.position / video.durationSeconds).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter),
                        color = MaterialTheme.colorScheme.primary, trackColor = Color.Black.copy(alpha = .35f))
                }
                if (video.durationSeconds > 0 || video.live) Surface(
                    color = Color(0xEB15201C), contentColor = Color.White, shape = RoundedCornerShape(7.dp),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(9.dp)
                ) {
                    Text(if (video.live) stringResource(R.string.live) else formatDuration(video.durationSeconds),
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, bottom = 11.dp, end = 4.dp),
                verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Avatar(channel, video.channelTitle, Modifier.size(37.dp))
                val titleAction = if (LocalTvMode.current) Modifier else Modifier.tvFocusHighlight().clickable(onClick = onClick)
                Column(Modifier.weight(1f).then(titleAction), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(video.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(video.channelTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    VideoMeta(video)
                }
                IconButton(onMenu, modifier = Modifier.size(44.dp).tvFocusHighlight()) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.more))
                }
            }
        }
    }
}

@Composable
fun Thumbnail(video: Video, modifier: Modifier) {
    if (video.demoImage != 0) {
        Image(painterResource(video.demoImage), null, modifier, contentScale = ContentScale.Crop)
    } else if (video.thumbnail.isNotBlank()) {
        AsyncImage(model = video.thumbnail, contentDescription = null, modifier = modifier,
            contentScale = ContentScale.Crop)
    } else Box(modifier, contentAlignment = Alignment.Center) {
        Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Avatar(channel: Channel?, name: String, modifier: Modifier = Modifier.size(40.dp)) {
    Box(modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        if (channel != null && channel.demoImage != 0) {
            Image(painterResource(channel.demoImage), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else if (!channel?.avatar.isNullOrBlank()) {
            AsyncImage(channel?.avatar, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else Text(name.trim().firstOrNull()?.uppercase().orEmpty(),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun ChannelCard(channel: Channel, expanded: Boolean = false, followLink: ((String) -> Unit)? = null,
                        onClick: (() -> Unit)? = null) {
    val click = if (onClick == null) Modifier else Modifier.tvFocusHighlight().clickable(onClick = onClick)
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
        Row(click.padding(if (expanded) 22.dp else 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Avatar(channel, channel.title, Modifier.size(if (expanded) 72.dp else 56.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(channel.title, style = if (expanded) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge)
                if (channel.description.isNotBlank()) {
                    var open by remember { mutableStateOf(false) }
                    Text(if (open && followLink != null) descriptionWithLinks(channel.description, followLink) else
                        androidx.compose.ui.text.AnnotatedString(channel.description),
                        maxLines = if (open) Int.MAX_VALUE else if (expanded) 5 else 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                        modifier = if (expanded) Modifier.clickable { open = !open } else Modifier)
                }
            }
        }
    }
}

@Composable
fun VideoMeta(video: Video) {
    val locale = LocalConfiguration.current.locales.get(0)
    val date = remember(video.published, locale) {
        video.published.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(it)) }
    }
    val views = video.views?.let { stringResource(R.string.views, NumberFormat.getIntegerInstance(locale).format(it)) }
    val values = listOfNotNull(date, views)
    if (values.isNotEmpty()) Text(values.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

private fun formatDuration(seconds: Long): String =
    if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

@Composable
fun VideoMenu(video: Video, catalog: Catalog, vm: NoorViewModel, close: () -> Unit, addToList: () -> Unit) {
    val favorite = video.id in catalog.favorites
    val later = video.id in catalog.items[1].orEmpty()
    AlertDialog(onDismissRequest = close,
        title = { Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                MenuChoice(R.string.favorites, favorite) { vm.toggleFavorite(video.id); close() }
                MenuChoice(R.string.watch_later, later) { vm.toggleList(1, video.id); close() }
                MenuChoice(R.string.add_to_list, false, addToList)
                if (!video.demo) MenuChoice(R.string.block_video, false) { close(); vm.requestBlock(video.id) }
            }
        }, confirmButton = { TextButton(close) { Text(stringResource(R.string.close)) } })
}

@Composable
private fun MenuChoice(@StringRes label: Int, checked: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().tvFocusHighlight().clickable(onClick = onClick).padding(vertical = 11.dp, horizontal = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(label), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (checked) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun PlaylistPicker(catalog: Catalog, id: String, vm: NoorViewModel, close: () -> Unit) {
    var create by remember { mutableStateOf(false) }
    if (create) {
        PlaylistName(close) { name -> vm.newList(name) { vm.toggleList(it, id) }; close() }
    } else AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.choose_list)) }, text = {
        Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState())) {
            catalog.playlists.filter { it.id > 1 }.forEach { playlist ->
                val checked = id in catalog.items[playlist.id].orEmpty()
                Row(Modifier.fillMaxWidth().clickable { vm.toggleList(playlist.id, id); close() }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(playlist.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    if (checked) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            MenuChoice(R.string.new_list, false) { create = true }
        }
    }, confirmButton = { TextButton(close) { Text(stringResource(R.string.close)) } })
}

@Composable
private fun PlaylistName(close: () -> Unit, save: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.new_list)) },
        text = { OutlinedTextField(name, { name = it.take(80) }, singleLine = true,
            label = { Text(stringResource(R.string.list_name)) }) },
        confirmButton = { TextButton({ save(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } })
}
