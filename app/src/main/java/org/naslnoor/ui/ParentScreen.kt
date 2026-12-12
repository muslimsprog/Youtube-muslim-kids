package org.naslnoor.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.naslnoor.MainActivity
import org.naslnoor.NoorViewModel
import org.naslnoor.R
import org.naslnoor.core.BackupCodec
import org.naslnoor.core.NoorFailure
import org.naslnoor.core.Problem
import org.naslnoor.core.ThemeMode
import org.naslnoor.data.LibraryState
import java.io.ByteArrayOutputStream

private enum class Panel { CONTENT, SETTINGS }
private enum class Input { CHANNEL, VIDEO, BLOCK, KEY, PIN, MINUTES, THEME, LANGUAGE, PRIVACY }

@Composable
fun ParentScreen(activity: MainActivity, vm: NoorViewModel) {
    if (!vm.parentAuthorized) {
        PinScreen(vm)
        return
    }
    val state = vm.state ?: return
    var panel by remember { mutableStateOf(Panel.CONTENT) }
    var input by remember { mutableStateOf<Input?>(null) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }

    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) vm.finishDocument() else vm.exportDocument { payload ->
            withContext(Dispatchers.IO) {
                val stream = activity.contentResolver.openOutputStream(uri, "wt") ?: throw NoorFailure(Problem.STORAGE)
                stream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            }
        }
    }
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) vm.finishDocument() else vm.importDocument(
            read = { withContext(Dispatchers.IO) { readBackup(activity, uri) } },
            completed = { activity.applyLanguage(it.language) }
        )
    }

    if (vm.parentSearchOpen) {
        ParentYoutubeSearch(state, vm.parentBusy, vm.repository::searchForParent,
            addVideo = { vm.addVideo(it) {} }, addChannel = { vm.addChannel(it) {} },
            preferences = { vm.backFromParents(); panel = Panel.SETTINGS },
            showFamily = { vm.settings({ it.copy(demo = false) }) },
            loadVideo = vm.repository::previewVideo, loadChannel = vm.repository::previewChannel,
            loadPlaylist = vm.repository::previewPlaylist, importPlaylist = vm::importPlaylist,
            fullscreen = activity.fullscreen || activity.expandedTvPlayer, expanded = activity.expandedTvPlayer,
            previewPlayer = { video, size -> ParentPreviewPlayer(activity, video, state.settings.language, size) })
        return
    }

    LazyColumn(Modifier.fillMaxSize().testTag("parent-content"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "parent-tabs") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = panel == Panel.CONTENT, onClick = { panel = Panel.CONTENT },
                    label = { Text(stringResource(R.string.content_management)) })
                FilterChip(selected = panel == Panel.SETTINGS, onClick = { panel = Panel.SETTINGS },
                    label = { Text(stringResource(R.string.preferences)) }, modifier = Modifier.testTag("parent-preferences"))
            }
            if (vm.parentBusy || vm.syncing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }

        if (panel == Panel.CONTENT) {
            contentControls(state, vm, open = { input = it }, confirm = { confirmation = it })
        } else {
            parentPreferences(state, vm, open = { input = it }, confirm = { confirmation = it },
                backup = { if (vm.startDocument()) createDocument.launch("nasl-noor-backup.json") },
                restore = { if (vm.startDocument()) openDocument.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                openExternal = { activity.openExternal(it) })
        }
    }

    vm.pendingExternal?.let { url ->
        ConfirmDialog(stringResource(R.string.external_open), url,
            dismiss = vm::clearPendingExternal) { activity.openExternal(url) }
    }
    val closeInput = { input = null }
    when (input) {
        Input.CHANNEL -> InputDialog(R.string.add_channel, R.string.channel_input, R.string.approve_channel_body,
            "", vm.parentBusy, closeInput) { value -> vm.addChannel(value, closeInput) }
        Input.VIDEO -> InputDialog(R.string.add_video, R.string.video_input, R.string.approve_video_body,
            vm.pendingShare.orEmpty(), vm.parentBusy, closeInput) { value -> vm.addVideo(value, closeInput) }
        Input.BLOCK -> InputDialog(R.string.block_video, R.string.video_input, R.string.block_body,
            vm.pendingBlock.orEmpty(), vm.parentBusy, closeInput) { value ->
                val id = org.naslnoor.core.YoutubeLinks.video(value)
                if (id != null) {
                    vm.block(id)
                    closeInput()
                }
            }
        Input.KEY -> InputDialog(R.string.key_label, R.string.key_label, R.string.key_missing,
            "", vm.parentBusy, closeInput, secret = true, actionLabel = R.string.save) { value -> vm.saveKey(value, closeInput) }
        Input.PIN -> ChangePinDialog(vm, closeInput)
        Input.MINUTES -> MinutesDialog(state.settings.dailyMinutes, closeInput) { minutes ->
            vm.settings({ it.copy(dailyMinutes = minutes) }, closeInput)
        }
        Input.THEME -> ChoiceDialog(R.string.theme, state.settings.theme, listOf(
            ThemeMode.SYSTEM to stringResource(R.string.system), ThemeMode.LIGHT to stringResource(R.string.light),
            ThemeMode.DARK to stringResource(R.string.dark)), closeInput) { mode ->
                vm.settings({ it.copy(theme = mode) }, closeInput)
        }
        Input.LANGUAGE -> ChoiceDialog(R.string.language, state.settings.language,
            listOf("fa" to "فارسی", "ar" to "العربية", "en" to "English", "ckb" to "کوردیی سۆرانی", "tr" to "Türkçe"),
            closeInput) { language -> vm.settings({ it.copy(language = language) }) { closeInput(); activity.applyLanguage(language) } }
        Input.PRIVACY -> PrivacyDialog(closeInput, activity::openExternal)
        null -> Unit
    }
    confirmation?.let {
        ConfirmDialog(stringResource(it.title), stringResource(it.body),
            dismiss = { confirmation = null }, confirm = it.action)
    }
}

private data class Confirmation(@param:StringRes val title: Int, @param:StringRes val body: Int, val action: () -> Unit)

@Composable
private fun PinScreen(vm: NoorViewModel) {
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().testTag("pin-screen").verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 490.dp).fillMaxWidth().padding(horizontal = 22.dp, vertical = 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            BrandMark(48)
            Heading(if (vm.hasPin) R.string.pin_enter else R.string.pin_setup)
            Text(stringResource(R.string.pin_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (vm.pendingShare != null) MessagePanel(R.string.incoming, vm.pendingShare.orEmpty())
            PinField(pin, { pin = it }, R.string.pin_label, Modifier.testTag("pin-input"))
            if (!vm.hasPin) PinField(confirm, { confirm = it }, R.string.pin_confirm, Modifier.testTag("pin-confirm"))
            vm.pinError?.let { message ->
                Text(if (message.arg == null) stringResource(message.text) else stringResource(message.text, message.arg),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { vm.pin(pin, confirm) }, modifier = Modifier.fillMaxWidth().testTag("pin-submit"),
                enabled = !vm.parentBusy && pin.length >= 4 && (vm.hasPin || confirm.length >= 4)) {
                Text(stringResource(if (vm.hasPin) R.string.confirm else R.string.save))
            }
            if (vm.parentBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!vm.hasPin) Text(stringResource(R.string.pin_rules), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun LazyListScope.contentControls(state: LibraryState, vm: NoorViewModel,
                                          open: (Input) -> Unit, confirm: (Confirmation) -> Unit) {
    if (vm.pendingShare != null) item(key = "shared-video") {
        MessagePanel(R.string.incoming, vm.pendingShare.orEmpty()) {
            TextButton({ open(Input.VIDEO) }) { Text(stringResource(R.string.review_video)) }
            TextButton(vm::clearShare) { Text(stringResource(R.string.cancel)) }
        }
    }
    if (vm.pendingBlock != null) item(key = "block-pending") {
        MessagePanel(R.string.block_video, vm.pendingBlock.orEmpty()) {
            TextButton({ open(Input.BLOCK) }) { Text(stringResource(R.string.confirm)) }
            TextButton(vm::clearPendingBlock) { Text(stringResource(R.string.cancel)) }
        }
    }
    item(key = "add") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = vm::openParentSearch, modifier = Modifier.fillMaxWidth().testTag("parent-youtube-search"),
                enabled = !vm.parentBusy) {
                Icon(Icons.Default.Search, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.youtube_search))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { open(Input.CHANNEL) }, modifier = Modifier.weight(1f),
                    enabled = !vm.parentBusy) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.add_channel))
                }
                OutlinedButton(onClick = { open(Input.VIDEO) }, modifier = Modifier.weight(1f),
                    enabled = !vm.parentBusy) { Text(stringResource(R.string.add_video)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { vm.sync(true) }, enabled = !vm.syncing && !vm.parentBusy) {
                    Text(stringResource(R.string.refresh))
                }
                TextButton(onClick = { open(Input.BLOCK) }, enabled = !vm.parentBusy) { Text(stringResource(R.string.block_video)) }
            }
        }
    }
    val data = state.management
    item(key = "channels-title") { Heading(R.string.approved_channels) }
    if (data.channels.isEmpty()) item(key = "channels-empty") { EmptyPanel(R.string.empty_management) }
    items(data.channels, key = { "channel-${it.first.id}" }) { (approval, channel) ->
        var more by remember { mutableStateOf(false) }
        ParentRow(
            title = channel?.title ?: approval.id,
            subtitle = stringResource(if (approval.enabled) R.string.active else R.string.disabled),
            leading = { Avatar(channel, channel?.title ?: approval.id) },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = approval.enabled, onCheckedChange = { vm.enableChannel(approval.id, it) },
                        enabled = !vm.parentBusy)
                    Box {
                        IconButton({ more = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
                        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.remove)) }, onClick = {
                                more = false
                                confirm(Confirmation(R.string.remove, R.string.remove_channel_body) { vm.removeChannel(approval.id) })
                            })
                        }
                    }
                }
            })
    }
    item(key = "approved-title") { Heading(R.string.approved_videos) }
    if (data.approved.isEmpty()) item(key = "approved-empty") { EmptyPanel(R.string.empty_management) }
    items(data.approved, key = { "approved-${it.first}" }) { (id, video) ->
        var more by remember { mutableStateOf(false) }
        ParentRow(title = video?.title ?: id, subtitle = video?.channelTitle,
            trailing = {
                Box {
                    IconButton({ more = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.remove)) }, onClick = {
                            more = false
                            confirm(Confirmation(R.string.remove, R.string.remove_video_body) { vm.removeVideo(id) })
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.block_video)) }, onClick = {
                            more = false
                            confirm(Confirmation(R.string.block_video, R.string.block_body) { vm.block(id) })
                        })
                    }
                }
            })
    }
    item(key = "blocked-title") { Heading(R.string.blocked_videos) }
    if (data.blocked.isEmpty()) item(key = "blocked-empty") { EmptyPanel(R.string.empty_management) }
    items(data.blocked, key = { "blocked-${it.first}" }) { (id, video) ->
        ParentRow(title = video?.title ?: id, subtitle = video?.channelTitle, trailing = {
            TextButton(onClick = { vm.unblock(id) }, enabled = !vm.parentBusy) { Text(stringResource(R.string.unblock_video)) }
        })
    }
}

private fun LazyListScope.parentPreferences(state: LibraryState, vm: NoorViewModel, open: (Input) -> Unit,
                                            confirm: (Confirmation) -> Unit, backup: () -> Unit,
                                            restore: () -> Unit, openExternal: (String) -> Unit) {
    val settings = state.settings
    item(key = "youtube-notice") {
        MessagePanel(R.string.player_limits, stringResource(R.string.player_notice)) {
            TextButton({ open(Input.PRIVACY) }) { Text(stringResource(R.string.privacy)) }
        }
    }
    item(key = "privacy-consent") {
        ToggleRow(stringResource(R.string.privacy_agree), settings.privacyAccepted, !vm.parentBusy) { accepted ->
            vm.settings({ it.copy(privacyAccepted = accepted, demo = if (accepted) it.demo else true) })
        }
    }
    item(key = "declare") {
        Column {
            TextButton({ openExternal("https://support.google.com/policies/answer/9664901") }) {
                Text(stringResource(R.string.declare_google))
            }
            ToggleRow(stringResource(R.string.declared_google), settings.childDirectedReported, !vm.parentBusy) { enabled ->
                vm.settings({ it.copy(childDirectedReported = enabled, demo = if (enabled) it.demo else true) })
            }
        }
    }
    item(key = "key") {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            ParentRow(stringResource(R.string.key_label),
                stringResource(if (state.hasApiKey) R.string.key_ready else R.string.key_missing),
                onClick = { open(Input.KEY) })
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton({ openExternal("https://developers.google.com/youtube/v3/getting-started") }) {
                    Text(stringResource(R.string.key_help))
                }
                if (state.hasApiKey) TextButton(onClick = vm::deleteKey, enabled = !vm.parentBusy) {
                    Text(stringResource(R.string.key_delete))
                }
            }
        }
    }
    item(key = "demo") {
        ToggleRow(stringResource(R.string.sample_mode), settings.demo, !vm.parentBusy) { demo ->
            vm.settings({ it.copy(demo = demo) })
        }
    }
    item(key = "autoplay") {
        ToggleRow(stringResource(R.string.autoplay), settings.autoplay, !vm.parentBusy, stringResource(R.string.autoplay_help)) { enabled ->
            vm.settings({ it.copy(autoplay = enabled) })
        }
    }
    item(key = "minutes") {
        ParentRow(stringResource(R.string.daily_limit),
            if (settings.dailyMinutes == 0) stringResource(R.string.unlimited) else stringResource(R.string.daily_minutes, settings.dailyMinutes),
            onClick = { open(Input.MINUTES) })
    }
    item(key = "pin") { ParentRow(stringResource(R.string.change_pin), onClick = { open(Input.PIN) }) }
    item(key = "history") {
        ParentRow(stringResource(R.string.clear_history), onClick = {
            confirm(Confirmation(R.string.clear_history, R.string.clear_history_body, vm::clearHistory))
        })
    }
    item(key = "cache") {
        ParentRow(stringResource(R.string.clear_cache), onClick = {
            confirm(Confirmation(R.string.clear_cache, R.string.clear_cache_body, vm::clearCache))
        })
    }
    item(key = "appearance-title") { Heading(R.string.appearance) }
    item(key = "theme") {
        val label = when (settings.theme) {
            ThemeMode.LIGHT -> R.string.light
            ThemeMode.DARK -> R.string.dark
            ThemeMode.SYSTEM -> R.string.system
        }
        ParentRow(stringResource(R.string.theme), stringResource(label), onClick = { open(Input.THEME) })
    }
    item(key = "language") { ParentRow(stringResource(R.string.language), onClick = { open(Input.LANGUAGE) }) }
    item(key = "backup") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Heading(R.string.backups)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = backup, modifier = Modifier.weight(1f), enabled = !vm.parentBusy) {
                    Text(stringResource(R.string.export_backup))
                }
                OutlinedButton(onClick = { confirm(Confirmation(R.string.import_backup, R.string.import_body, restore)) },
                    modifier = Modifier.weight(1f), enabled = !vm.parentBusy) {
                    Text(stringResource(R.string.import_backup))
                }
            }
        }
    }
}

@Composable
private fun ParentRow(title: String, subtitle: String? = null, onClick: (() -> Unit)? = null,
                      leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.tvFocusHighlight().clickable(onClick = onClick))) {
        Row(Modifier.padding(start = 14.dp, end = if (trailing == null) 14.dp else 5.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            trailing?.invoke()
        }
    }
}

@Composable
private fun ToggleRow(title: String, selected: Boolean, enabled: Boolean, subtitle: String? = null, toggle: (Boolean) -> Unit) {
    ParentRow(title, subtitle, trailing = { Switch(selected, toggle, enabled = enabled, modifier = Modifier.padding(horizontal = 7.dp)) })
}

@Composable
private fun MessagePanel(@StringRes title: Int, text: String, buttons: (@Composable RowScope.() -> Unit)? = null) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(Icons.Default.Info, null, modifier = Modifier.size(18.dp))
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (buttons != null) Row(Modifier.horizontalScroll(rememberScrollState()), content = buttons)
        }
    }
}

@Composable
private fun InputDialog(@StringRes title: Int, @StringRes label: Int, @StringRes info: Int,
                        initial: String, busy: Boolean, close: () -> Unit, secret: Boolean = false,
                        @StringRes actionLabel: Int = R.string.confirm, save: (String) -> Unit) {
    val context = LocalContext.current
    var value by remember(initial) { mutableStateOf(initial) }
    var invalid by remember(initial) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text(stringResource(title)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(info), style = MaterialTheme.typography.bodyMedium)
            if (secret) OutlinedTextField(value, { value = it.take(120) }, singleLine = true,
                label = { Text(stringResource(label)) }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            else OutlinedTextField(value, { value = it.take(8192); invalid = false },
                modifier = Modifier.testTag("content-link"), label = { Text(stringResource(label)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), maxLines = 3,
                isError = invalid, supportingText = if (invalid) ({ Text(stringResource(R.string.error_invalid_link)) }) else null)
            TextButton(onClick = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.let { value = it.toString().take(8192); invalid = false }
            }, enabled = !busy) { Text(stringResource(R.string.paste)) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(onClick = {
        val valid = when (title) {
            R.string.add_channel -> org.naslnoor.core.YoutubeLinks.channel(value) != null
            R.string.add_video, R.string.block_video -> org.naslnoor.core.YoutubeLinks.video(value) != null
            else -> true
        }
        if (valid) save(value) else invalid = true
    }, enabled = !busy && value.isNotBlank()) {
        Text(stringResource(actionLabel))
    } }, dismissButton = { TextButton(close, enabled = !busy) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun PinField(pin: String, change: (String) -> Unit, @StringRes label: Int, modifier: Modifier = Modifier) {
    OutlinedTextField(pin, { change(digits(it).take(8)) }, modifier = modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        visualTransformation = PasswordVisualTransformation(), singleLine = true)
}

private fun digits(text: String) = text.mapNotNull { it.digitToIntOrNull() }.joinToString("")

@Composable
private fun ChangePinDialog(vm: NoorViewModel, close: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.change_pin)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            PinField(old, { old = it }, R.string.pin_current)
            PinField(pin, { pin = it }, R.string.pin_new)
            PinField(confirm, { confirm = it }, R.string.pin_confirm)
        }
    }, confirmButton = { TextButton({ vm.changePin(old, pin, confirm, close) },
        enabled = !vm.parentBusy && old.length >= 4 && pin.length >= 4 && confirm == pin) {
        Text(stringResource(R.string.save))
    } }, dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun MinutesDialog(value: Int, close: () -> Unit, save: (Int) -> Unit) {
    var minutes by remember { mutableStateOf(value.toString()) }
    val valid = minutes.toIntOrNull()?.takeIf { it in 0..1_440 }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.daily_limit)) }, text = {
        OutlinedTextField(minutes, { minutes = digits(it).take(4) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            label = { Text(stringResource(R.string.minutes_input)) }, singleLine = true)
    }, confirmButton = { TextButton({ valid?.let(save) }, enabled = valid != null) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun <T> ChoiceDialog(@StringRes title: Int, value: T, choices: List<Pair<T, String>>, close: () -> Unit, change: (T) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(title)) }, text = {
        Column {
            choices.forEach { (entry, label) ->
                Row(Modifier.fillMaxWidth().tvFocusHighlight().clickable { change(entry) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(value == entry, onClick = { change(entry) })
                    Text(label)
                }
            }
        }
    }, confirmButton = { TextButton(close) { Text(stringResource(R.string.close)) } })
}

@Composable
fun PrivacyDialog(close: () -> Unit, open: (String) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.privacy)) }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.privacy_notice))
            Text(stringResource(R.string.terms_notice), Modifier.padding(top = 8.dp))
            TextButton({ open("https://www.youtube.com/t/terms") }) { Text(stringResource(R.string.youtube_terms)) }
            TextButton({ open("https://policies.google.com/privacy") }) { Text(stringResource(R.string.google_privacy)) }
            TextButton({ open("https://security.google.com/settings/security/permissions") }) { Text(stringResource(R.string.google_permissions)) }
        }
    }, confirmButton = { TextButton(close) { Text(stringResource(R.string.close)) } })
}

private fun MainActivity.openExternal(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
}

private fun readBackup(context: Context, uri: Uri): String {
    val stream = context.contentResolver.openInputStream(uri) ?: throw NoorFailure(Problem.STORAGE)
    return stream.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = it.read(buffer)
            if (size < 0) break
            if (output.size() + size > BackupCodec.MAX_BYTES) throw NoorFailure(Problem.INVALID_BACKUP)
            output.write(buffer, 0, size)
        }
        output.toString("UTF-8")
    }
}
