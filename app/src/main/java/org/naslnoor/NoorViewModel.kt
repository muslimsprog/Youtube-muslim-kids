package org.naslnoor

import android.app.Application
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel as EventChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.naslnoor.core.*
import org.naslnoor.data.DemoContent
import org.naslnoor.data.LibraryState

enum class Tab { HOME, CHANNELS, SEARCH, LIBRARY }
enum class LibrarySection { HISTORY, FAVORITES, LATER, PLAYLISTS }

data class Notice(@param:StringRes val text: Int, val arg: Long? = null)
data class PlayerSignal(val url: String?, val state: Int, val seconds: Double, val duration: Double)

data class Watch(
    val request: Long,
    val id: String,
    val queue: List<String>,
    val video: Video? = null,
    val startAt: Double = 0.0,
    val autoplay: Boolean = false,
    val verifying: Boolean = true,
    val failure: Problem? = null,
    val playerError: Int? = null,
    val limited: Boolean = false,
    val needsResume: Boolean = false,
    val autoplayBlocked: Boolean = false
)

class NoorViewModel(application: Application) : AndroidViewModel(application) {
    val repository = (application as NoorApplication).repository
    private val messages = EventChannel<Notice>(EventChannel.BUFFERED)
    val notices = messages.receiveAsFlow()
    var state by mutableStateOf<LibraryState?>(null)
        private set
    var tab by mutableStateOf(Tab.HOME)
        private set
    var channelId by mutableStateOf<String?>(null)
        private set
    var search by mutableStateOf("")
    var sort by mutableStateOf(SortOrder.NEWEST)
    var homeChannel by mutableStateOf<String?>(null)
    var shuffleSeed by mutableStateOf(0)
    var librarySection by mutableStateOf(LibrarySection.HISTORY)
    var playlist by mutableStateOf<Long?>(null)
    var parentPage by mutableStateOf(false)
        private set
    var parentSearchOpen by mutableStateOf(false)
        private set
    var parentAuthorized by mutableStateOf(false)
        private set
    var hasPin by mutableStateOf(repository.parents.hasPin)
        private set
    var parentBusy by mutableStateOf(false)
        private set
    var syncing by mutableStateOf(false)
        private set
    var pendingShare by mutableStateOf<String?>(null)
        private set
    var pendingExternal by mutableStateOf<String?>(null)
        private set
    var pendingBlock by mutableStateOf<String?>(null)
        private set
    var pinError by mutableStateOf<Notice?>(null)
        private set
    var watch by mutableStateOf<Watch?>(null)
        private set
    var watchLeft by mutableStateOf(Long.MAX_VALUE)
        private set

    private var serial = 0L
    private var foreground = false
    private var documentInFlight = false
    private var watchStart: Job? = null
    private var lastTick = 0L
    private var lastHistory = 0L
    private var lastPlayerState = -1
    private var signalBusy = false
    private var queuedSignal: Pair<Long, PlayerSignal>? = null
    private var watchHasPlayed = false

    init {
        viewModelScope.launch {
            execute {
                repository.initialize(DemoContent.channels(), DemoContent.videos())
                repository.revisions.collectLatest {
                    val latest = repository.snapshot()
                    state = latest
                    if (watch == null) watchLeft = latest.watchTimeLeft
                    val current = watch
                    if (current?.video != null && latest.catalog.find(current.id) == null) {
                        stopWith(current, Problem.UNAVAILABLE)
                    }
                }
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(5_000)
                if (parentAuthorized && !repository.parents.authorized) {
                    parentAuthorized = false
                    parentSearchOpen = false
                    documentInFlight = false
                }
            }
        }
    }

    fun onForeground() {
        foreground = true
        parentAuthorized = parentPage && repository.parents.authorized
        viewModelScope.launch { execute { repository.maintain() } }
        sync(false)
    }

    fun onBackground() {
        foreground = false
        if (!documentInFlight) {
            repository.parents.lock()
            parentAuthorized = false
            parentSearchOpen = false
        }
        suspendWatchForDialog()
    }

    fun suspendWatchForDialog() {
        watchStart?.cancel()
        watch?.let { current ->
            if (current.verifying || current.video != null) {
                watch = current.copy(request = ++serial, video = null, verifying = false, needsResume = true)
            }
        }
        resetMeter()
    }

    fun selectTab(value: Tab) {
        closeWatch()
        channelId = null
        playlist = null
        tab = value
    }

    fun channel(id: String) {
        closeWatch()
        channelId = id
        tab = Tab.CHANNELS
    }

    fun backFromChannel() { channelId = null }
    fun reshuffle() { shuffleSeed++ }

    fun openParents() {
        closeWatch()
        parentSearchOpen = false
        parentPage = true
        parentAuthorized = repository.parents.authorized
        hasPin = repository.parents.hasPin
        pinError = null
    }

    fun openParentSearch() {
        if (parentPage && parentAuthorized && repository.parents.authorized) parentSearchOpen = true
    }

    fun backFromParents() {
        if (parentSearchOpen) parentSearchOpen = false else leaveParents()
    }

    fun leaveParents() {
        repository.parents.lock()
        parentSearchOpen = false
        parentPage = false
        parentAuthorized = false
        pinError = null
        pendingShare = null
        pendingBlock = null
        pendingExternal = null
        documentInFlight = false
    }

    fun receiveShare(text: String) {
        val id = YoutubeLinks.video(text)
        if (id == null) {
            notify(R.string.error_invalid_link)
            return
        }
        // An incoming intent only pre-fills a parental form. It never grants an approval.
        repository.parents.lock()
        openParents()
        pendingShare = id
    }

    fun clearShare() { pendingShare = null }

    fun requestBlock(id: String) {
        openParents()
        pendingBlock = id
    }

    fun clearPendingBlock() { pendingBlock = null }

    fun requestExternal(url: String) {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return
        if (uri.scheme !in setOf("https", "http") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return
        openParents()
        pendingExternal = url
    }

    fun clearPendingExternal() { pendingExternal = null }

    fun requestExternalWatch() {
        val current = watch ?: return
        if (current.limited || !YoutubeLinks.isVideoId(current.id)) return
        viewModelScope.launch {
            execute {
                val allowed = repository.currentVideo(current.id)
                if (watch?.request != current.request) return@execute
                if (allowed == null || allowed.demo) throw NoorFailure(Problem.UNAVAILABLE)
                repository.parents.lock()
                requestExternal("https://www.youtube.com/watch?v=${current.id}")
            }
        }
    }


    fun pin(pin: String, confirm: String) {
        if (parentBusy) return
        parentBusy = true
        pinError = null
        viewModelScope.launch {
            try {
                execute {
                    val result = withContext(Dispatchers.IO) {
                        if (repository.parents.hasPin) repository.parents.unlock(pin)
                        else repository.parents.setup(pin, confirm)
                    }
                    hasPin = repository.parents.hasPin
                    if (result.accepted && foreground && parentPage) {
                        parentAuthorized = true
                    } else if (result.accepted) {
                        repository.parents.lock()
                    } else {
                        pinError = if (result.retrySeconds > 0) Notice(R.string.pin_wait, result.retrySeconds)
                        else Notice(if (hasPin) R.string.pin_wrong else R.string.pin_rules)
                    }
                }
            } finally {
                parentBusy = false
            }
        }
    }

    fun changePin(old: String, pin: String, confirm: String, completed: () -> Unit) = parentAction {
        val result = withContext(Dispatchers.IO) { repository.parents.change(old, pin, confirm) }
        if (result.accepted) {
            notify(R.string.saved)
            completed()
        } else if (result.retrySeconds > 0) {
            parentAuthorized = repository.parents.authorized
            notify(R.string.pin_wait, result.retrySeconds)
        } else {
            notify(R.string.pin_rules)
        }
    }

    fun settings(update: (Settings) -> Settings, saved: () -> Unit = {}) = parentAction {
        repository.setSettings(update)
        saved()
        if (!repository.snapshot().settings.demo) sync(false)
    }

    fun addChannel(value: String, saved: () -> Unit) = parentAction {
        repository.addChannel(value)
        notify(R.string.channel_added)
        saved()
    }

    fun addVideo(value: String, saved: () -> Unit) = parentAction {
        repository.addVideo(value)
        pendingShare = null
        notify(R.string.video_added)
        saved()
    }

    fun importPlaylist(id: String) = parentAction {
        notify(R.string.playlist_imported, repository.importPlaylist(id).toLong())
    }

    fun saveKey(value: String, saved: () -> Unit) = parentAction { repository.storeKey(value); saved(); notify(R.string.saved) }
    fun deleteKey() = parentAction { repository.deleteKey(); notify(R.string.saved) }
    fun enableChannel(id: String, enabled: Boolean) = parentAction {
        repository.enableChannel(id, enabled)
        if (enabled) sync(false)
    }
    fun removeChannel(id: String) = parentAction { repository.removeChannel(id); notify(R.string.saved) }
    fun removeVideo(id: String) = parentAction { repository.removeVideo(id); notify(R.string.saved) }
    fun block(id: String) = parentAction { repository.block(id); pendingBlock = null; notify(R.string.saved) }
    fun unblock(id: String) = parentAction { repository.unblock(id); notify(R.string.saved) }
    fun clearHistory() = parentAction { repository.clearHistory(); notify(R.string.saved) }
    fun clearCache() = parentAction { repository.clearCache(); notify(R.string.saved) }

    fun startDocument(): Boolean {
        if (!parentAuthorized || !repository.parents.authorized) return false
        documentInFlight = true
        return true
    }

    fun finishDocument() { documentInFlight = false }

    fun exportDocument(write: suspend (String) -> Unit) = parentAction {
        try {
            write(repository.exportBackup())
            notify(R.string.backup_saved)
        } finally {
            finishDocument()
        }
    }

    fun importDocument(read: suspend () -> String, completed: (Settings) -> Unit) = parentAction {
        try {
            repository.restoreBackup(read())
            val settings = repository.snapshot().settings
            completed(settings)
            notify(R.string.backup_restored)
            if (!settings.demo) sync(false)
        } finally {
            finishDocument()
        }
    }

    fun sync(force: Boolean) {
        if (syncing) return
        if (force && state?.settings?.demo == true && !parentAuthorized) return
        syncing = true
        viewModelScope.launch {
            try {
                execute { repository.refresh(force) }
            } finally {
                syncing = false
            }
        }
    }

    fun toggleFavorite(id: String) = action { repository.toggleFavorite(id) }
    fun toggleList(list: Long, id: String) = action { repository.togglePlaylist(list, id) }
    fun newList(name: String, created: (Long) -> Unit) = action { created(repository.createPlaylist(name)) }
    fun deleteList(id: Long) = action { repository.removePlaylist(id); playlist = null }

    fun startWatch(id: String, queue: List<String> = emptyList(), autoplay: Boolean = false) {
        val catalog = state?.catalog ?: return
        if (catalog.find(id) == null) return
        val ids = catalog.videos.mapTo(HashSet(), Video::id)
        val approvedQueue = queue.distinct().filter { it != id && it in ids }
        val request = ++serial
        watchStart?.cancel()
        resetMeter()
        watch = Watch(request, id, approvedQueue, autoplay = autoplay)
        watchStart = viewModelScope.launch {
            try {
                val availableTime = repository.timeLeft()
                if (!current(request)) return@launch
                watchLeft = availableTime
                if (availableTime <= 0) {
                    limitReached(request)
                    return@launch
                }
                val video = repository.preparePlayback(id)
                if (!current(request)) return@launch
                val history = catalog.history[id]
                val position = history?.takeUnless { it.completed || video.live }?.position ?: 0.0
                watch = Watch(request, id, approvedQueue, video, position, autoplay, verifying = false)
            } catch (failure: NoorFailure) {
                if (current(request)) watch?.let { stopWith(it, failure.problem) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current(request)) watch?.let { stopWith(it, Problem.STORAGE) }
            }
        }
    }

    fun retryWatch() { watch?.let { startWatch(it.id, it.queue) } }

    fun closeWatch() {
        watchStart?.cancel()
        watch = null
        ++serial
        resetMeter()
    }

    fun onPlayerError(request: Long, code: Int) {
        if (!current(request)) return
        watch = watch?.copy(video = null, verifying = false, playerError = code)
        resetMeter()
    }

    fun onAutoplayBlocked(request: Long) {
        if (current(request)) watch = watch?.copy(autoplayBlocked = true)
    }

    fun onSignal(request: Long, signal: PlayerSignal) {
        if (watch?.takeIf { it.request == request && it.video != null } == null || !foreground) return
        queuedSignal = request to signal
        if (signalBusy) return
        signalBusy = true
        viewModelScope.launch {
            try {
                while (true) {
                    val (token, sample) = queuedSignal ?: break
                    queuedSignal = null
                    val showing = watch?.takeIf { it.request == token && it.video != null } ?: continue
                    execute {
                        val id = showing.id
                        val stillAllowed = repository.currentVideo(id) != null
                        if (!current(token)) return@execute
                        val videoChanged = !id.startsWith(DEMO_PREFIX) && when {
                            sample.state == 1 -> !Allowlist.matchesPlayback(id, sample.url, stillAllowed)
                            !sample.url.isNullOrBlank() && sample.state in setOf(0, 2, 3, 5) ->
                                YoutubeLinks.video(sample.url) != id
                            else -> false
                        }
                        if (!stillAllowed || videoChanged) {
                            stopWith(showing, Problem.UNAVAILABLE)
                            return@execute
                        }
                        recordSample(showing, sample)
                    }
                }
            } finally {
                signalBusy = false
            }
        }
    }

    private suspend fun recordSample(showing: Watch, signal: PlayerSignal) {
        val clock = SystemClock.elapsedRealtime()
        if (lastPlayerState == 1 && lastTick != 0L) {
            val left = repository.chargeWatchTime((clock - lastTick).coerceIn(0L, 3_000L))
            if (!current(showing.request)) return
            watchLeft = left
            if (left <= 0L) {
                limitReached(showing.request)
                return
            }
        }
        val ended = signal.state == 0
        if (signal.state == 1) watchHasPlayed = true
        if (watchHasPlayed && signal.seconds.isFinite() && signal.seconds >= 0 &&
            (ended || (lastPlayerState == 1 && signal.state != 1) ||
                (signal.state == 1 && clock - lastHistory >= 3_000L))) {
            repository.markWatch(showing.id, signal.seconds, ended)
            if (!current(showing.request)) return
            lastHistory = clock
        }
        val newEnd = ended && lastPlayerState != 0 && watchHasPlayed
        lastTick = clock
        lastPlayerState = signal.state
        if (newEnd && state?.settings?.autoplay == true) {
            val next = showing.queue.firstOrNull { repository.currentVideo(it) != null }
            if (next != null && current(showing.request)) {
                startWatch(next, showing.queue.dropWhile { it != next }.drop(1), autoplay = true)
            }
        }
    }

    private fun current(request: Long) = foreground && watch?.request == request
    private fun limitReached(request: Long) {
        if (!current(request)) return
        watch = watch?.copy(video = null, verifying = false, limited = true)
        resetMeter()
    }

    private fun stopWith(showing: Watch, failure: Problem) {
        watch = showing.copy(video = null, verifying = false, failure = failure)
        resetMeter()
    }

    private fun resetMeter() {
        queuedSignal = null
        lastTick = 0L
        lastHistory = 0L
        lastPlayerState = -1
        watchHasPlayed = false
    }

    private fun parentAction(block: suspend () -> Unit) {
        if (!parentAuthorized || parentBusy) {
            if (documentInFlight) finishDocument()
            return
        }
        parentBusy = true
        viewModelScope.launch {
            try {
                execute(block)
            } finally {
                parentBusy = false
            }
        }
    }

    private fun action(block: suspend () -> Unit) { viewModelScope.launch { execute(block) } }

    private suspend fun execute(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (failure: NoorFailure) {
            if (failure.problem == Problem.PIN) parentAuthorized = false
            notify(problemText(failure.problem))
        } catch (_: Exception) {
            notify(R.string.error_storage)
        }
    }

    private fun notify(@StringRes id: Int, arg: Long? = null) { messages.trySend(Notice(id, arg)) }
}

@StringRes
fun problemText(problem: Problem): Int = when (problem) {
    Problem.KEY_REQUIRED -> R.string.error_key_required
    Problem.CHILD_NOTICE -> R.string.error_child_notice
    Problem.PRIVACY -> R.string.error_privacy
    Problem.OFFLINE -> R.string.error_offline
    Problem.QUOTA -> R.string.error_quota
    Problem.RATE -> R.string.error_rate
    Problem.KEY -> R.string.error_key
    Problem.MISSING -> R.string.error_missing
    Problem.UNAVAILABLE -> R.string.error_unavailable
    Problem.INVALID_LINK -> R.string.error_invalid_link
    Problem.INVALID_BACKUP -> R.string.error_backup
    Problem.STORAGE -> R.string.error_storage
    Problem.PIN -> R.string.error_pin
}
