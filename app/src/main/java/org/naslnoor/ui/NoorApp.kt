package org.naslnoor.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import org.naslnoor.MainActivity
import org.naslnoor.NoorViewModel
import org.naslnoor.R
import org.naslnoor.Tab
import org.naslnoor.core.Catalog
import org.naslnoor.core.ThemeMode
import org.naslnoor.data.DemoContent

@Composable
fun NoorApp(activity: MainActivity, vm: NoorViewModel) {
    val state = vm.state
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val lang = config.locales.get(0).language
    val rtl = lang in setOf("fa", "ar", "ckb")
    val source = state?.catalog
    val catalog = remember(context, source, lang) {
        if (source != null && state.settings.demo) {
            source.copy(videos = source.videos.map { DemoContent.localize(it, context) },
                channels = source.channels.map { DemoContent.localize(it, context) })
        } else source ?: Catalog()
    }
    var menuVideo by remember { mutableStateOf<String?>(null) }
    var listVideo by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val savedTabs = rememberSaveableStateHolder()
    var privacy by remember { mutableStateOf(false) }

    LaunchedEffect(vm, context) {
        vm.notices.collect { notice ->
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(if (notice.arg == null) context.getString(notice.text) else context.getString(notice.text, notice.arg))
        }
    }

    BackHandler(vm.watch != null || vm.parentPage || vm.channelId != null || vm.playlist != null || vm.tab != Tab.HOME) {
        when {
            vm.watch != null -> vm.closeWatch()
            vm.parentPage -> vm.backFromParents()
            vm.channelId != null -> vm.backFromChannel()
            vm.playlist != null -> vm.playlist = null
            else -> vm.selectTab(Tab.HOME)
        }
    }
    BackHandler(activity.fullscreen || activity.expandedTvPlayer) { activity.hideFullscreen() }

    val mode = state?.settings?.theme ?: ThemeMode.SYSTEM
    SideEffect {
        val systemDark = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val isDark = mode == ThemeMode.DARK || (mode == ThemeMode.SYSTEM && systemDark)
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        LocalTvMode provides activity.isTelevision) {
        NoorTheme(mode) {
            Scaffold(
                modifier = if (activity.isTelevision && !activity.expandedTvPlayer)
                    Modifier.padding(horizontal = 24.dp, vertical = 12.dp) else Modifier,
                topBar = {
                    if (!activity.expandedTvPlayer) MainBar(
                        title = when {
                            vm.parentPage && vm.parentAuthorized && vm.parentSearchOpen -> R.string.youtube_search
                            vm.parentPage -> R.string.parents
                            vm.watch != null -> R.string.watch
                            else -> R.string.app_name
                        },
                        showBack = vm.parentPage || vm.watch != null,
                        onBack = { activity.onBackPressedDispatcher.onBackPressed() },
                        openSearch = { vm.selectTab(Tab.SEARCH) },
                        openParents = vm::openParents,
                        openPrivacy = { vm.closeWatch(); privacy = true }
                    )
                },
                bottomBar = { if (!vm.parentPage && vm.watch == null) NoorNavigation(vm.tab, vm::selectTab) },
                snackbarHost = { SnackbarHost(snackbar) },
                containerColor = MaterialTheme.colorScheme.surface,
                contentWindowInsets = WindowInsets.safeDrawing
            ) { insets ->
                val content = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                Box(content) {
                    val watching = vm.watch
                    when {
                        vm.parentPage -> ParentScreen(activity, vm)
                        state == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        watching != null -> WatchScreen(activity, vm, watching, catalog, onMenu = {
                            vm.suspendWatchForDialog(); menuVideo = it
                        })
                        vm.tab == Tab.HOME -> savedTabs.SaveableStateProvider("home") {
                            HomeScreen(vm, catalog, state.settings.demo) { menuVideo = it }
                        }
                        vm.tab == Tab.CHANNELS -> ChannelsScreen(vm, catalog) { menuVideo = it }
                        vm.tab == Tab.SEARCH -> SearchScreen(vm, catalog) { menuVideo = it }
                        else -> LibraryScreen(vm, catalog) { menuVideo = it }
                    }
                }
            }
            if (privacy) PrivacyDialog({ privacy = false }) { url -> privacy = false; vm.requestExternal(url) }
            val selected = menuVideo?.let(catalog::find)
            if (selected != null) {
                VideoMenu(selected, catalog, vm, close = { menuVideo = null },
                    addToList = { listVideo = selected.id; menuVideo = null })
            }
            listVideo?.let { id ->
                if (catalog.find(id) != null) PlaylistPicker(catalog, id, vm) { listVideo = null }
                else SideEffect { listVideo = null }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainBar(title: Int, showBack: Boolean, onBack: () -> Unit, openSearch: () -> Unit,
                    openParents: () -> Unit, openPrivacy: () -> Unit) {
    TopAppBar(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                if (!showBack) BrandMark()
                Text(stringResource(title), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = {
            if (showBack) IconButton(onBack, Modifier.tvFocusHighlight()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
        },
        actions = {
            IconButton(openPrivacy, Modifier.tvFocusHighlight()) { Icon(Icons.Default.Info, stringResource(R.string.privacy), Modifier.size(20.dp)) }
            if (!showBack) {
                IconButton(openSearch, Modifier.tvFocusHighlight()) { Icon(Icons.Default.Search, stringResource(R.string.search)) }
                IconButton(openParents, Modifier.tvFocusHighlight()) { Icon(Icons.Default.Settings, stringResource(R.string.parents)) }
                Spacer(Modifier.width(4.dp))
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        expandedHeight = if (showBack) 52.dp else 62.dp
    )
}

@Composable
fun BrandMark(size: Int = 36) {
    Surface(modifier = Modifier.size(size.dp), shape = RoundedCornerShape((size * 0.28f).dp),
        color = androidx.compose.ui.graphics.Color(0xFF113E37)) {
        Image(painterResource(R.drawable.ic_mark), contentDescription = null)
    }
}

@Composable
private fun NoorNavigation(selected: Tab, change: (Tab) -> Unit) {
    val tv = LocalTvMode.current
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(tv) { if (tv) initialFocus.requestFocus() }
    val items = listOf(
        Triple(Tab.HOME, R.string.home, Icons.Default.Home),
        Triple(Tab.CHANNELS, R.string.channels, Icons.Default.PlayArrow),
        Triple(Tab.SEARCH, R.string.search, Icons.Default.Search),
        Triple(Tab.LIBRARY, R.string.library, Icons.AutoMirrored.Filled.List)
    )
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.heightIn(min = 70.dp)
    ) {
        items.forEach { (tab, label, icon) ->
            NavigationBarItem(selected = selected == tab, onClick = { change(tab) },
                modifier = (if (tv && selected == tab) Modifier.focusRequester(initialFocus) else Modifier).tvFocusHighlight(),
                icon = { Icon(icon, null) }, label = { Text(stringResource(label), maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.primaryContainer))
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirmLabel: String = stringResource(R.string.confirm),
                  dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton({ dismiss(); confirm() }) { Text(confirmLabel) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } })
}
