package org.naslnoor.player

import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.graphics.Rect
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.annotation.RawRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.naslnoor.MainActivity
import org.naslnoor.PlayerSignal
import org.naslnoor.R
import org.naslnoor.Watch
import org.naslnoor.core.YoutubeLinks
import org.naslnoor.ui.tvFocusHighlight

internal object YoutubePlayerError {
    const val WEBVIEW_UPDATE = -2
    const val CONNECTION = -3
    const val STARTUP_TIMEOUT = -4
    const val RENDERER_GONE = -5
}

@Composable
internal fun YoutubePlayer(
    host: MainActivity,
    watch: Watch,
    language: String,
    modifier: Modifier,
    onSignal: (PlayerSignal) -> Unit,
    onError: (Int) -> Unit,
    autoplayBlocked: () -> Unit,
    retry: () -> Unit,
    openYoutube: (() -> Unit)?,
    interceptResource: ((WebResourceRequest) -> WebResourceResponse?)? = null
) {
    var playback by remember { mutableStateOf(IFramePlayback()) }
    var ref by remember { mutableStateOf<YoutubeWebView?>(null) }
    val latestSignal by rememberUpdatedState(onSignal)
    val latestError by rememberUpdatedState(onError)
    val latestBlocked by rememberUpdatedState(autoplayBlocked)
    fun play(): Boolean {
        val web = ref ?: return false
        val url = playback.selectedUrl ?: return false
        if (!web.acceptsMessages || !host.playerMayStart() || !moreThanHalfVisible(web)) return false
        web.evaluateJavascript("requestPlay(${JSONObject.quote(url)})", null)
        return true
    }
    fun pause(): Boolean {
        val web = ref?.takeIf { it.acceptsMessages } ?: return false
        web.evaluateJavascript("requestPause()", null)
        return true
    }
    fun seek(seconds: Int): Boolean {
        val web = ref?.takeIf { it.acceptsMessages } ?: return false
        val url = playback.selectedUrl ?: return false
        if (!host.playerMayStart() || !moreThanHalfVisible(web)) return false
        web.evaluateJavascript("requestSeek(${JSONObject.quote(url)},$seconds)", null)
        return true
    }
    val toggle = { if (playback.playing) pause() else play() }
    TvMediaControls(host) { code ->
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> toggle()
            KeyEvent.KEYCODE_MEDIA_PLAY -> play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> pause()
            KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-10)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(10)
            else -> false
        }
    }
    val playFocus = remember { FocusRequester() }
    val readyForRemote = playback.selectedUrl != null
    LaunchedEffect(host.isTelevision, readyForRemote) {
        if (host.isTelevision && readyForRemote) playFocus.requestFocus()
    }
    Column {
        NativePlayerSlot(
            host = host,
            modifier = modifier,
            create = {
                val web = runCatching { YoutubeWebView(host) }.getOrElse {
                    host.window.decorView.post { latestError(YoutubePlayerError.WEBVIEW_UPDATE) }
                    return@NativePlayerSlot View(host)
                }
                ref = web
                if (host.isTelevision) {
                    web.isFocusable = false
                    web.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
                if (!YoutubeLinks.isVideoId(watch.id) ||
                    !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    host.window.decorView.post { latestError(YoutubePlayerError.WEBVIEW_UPDATE) }
                } else {
                    configureYoutubeWebView(host, web, watch, language, host.playerFullscreen, interceptResource) { message ->
                        when (message.optString("event")) {
                            "ready" -> playback = playback.copy(apiReady = true)
                            "sample" -> {
                                val signal = message.toPlayerSignal()
                                playback = playback.sample(watch.id, signal)
                                latestSignal(signal)
                            }
                            "error" -> latestError(message.optInt("code", -1))
                            "autoplayBlocked" -> latestBlocked()
                        }
                    }
                }
                web
            },
            release = { view ->
                host.hideFullscreen()
                if (view is YoutubeWebView) view.releasePlayer()
            }
        )
        if (!playback.reportedSelection) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.watch_player_loading), Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        } else {
            if (host.isTelevision) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { if (!toggle()) latestBlocked() },
                        modifier = Modifier.focusRequester(playFocus).tvFocusHighlight(), enabled = readyForRemote) {
                        Text(stringResource(if (playback.playing) R.string.pause else R.string.watch_play_video))
                    }
                    TextButton({ seek(-10) }, Modifier.tvFocusHighlight(), enabled = readyForRemote) {
                        Text(stringResource(R.string.tv_back_ten))
                    }
                    TextButton({ seek(10) }, Modifier.tvFocusHighlight(), enabled = readyForRemote) {
                        Text(stringResource(R.string.tv_forward_ten))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(host::toggleTvPlayer, Modifier.tvFocusHighlight()) {
                        Text(stringResource(if (host.expandedTvPlayer) R.string.tv_exit_fullscreen else R.string.tv_fullscreen))
                    }
                    TextButton(retry, Modifier.tvFocusHighlight()) { Text(stringResource(R.string.retry)) }
                }
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilledTonalButton(enabled = readyForRemote, onClick = { if (!toggle()) latestBlocked() }) {
                    Text(stringResource(if (playback.playing) R.string.pause else R.string.watch_play_video))
                }
                TextButton(onClick = retry) { Text(stringResource(R.string.retry)) }
                if (openYoutube != null) TextButton(onClick = openYoutube, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.watch_open_youtube))
                }
            }
        }
    }
    LaunchedEffect(watch.request, playback.reportedSelection) {
        if (!playback.reportedSelection) {
            delay(30_000)
            if (ref?.markTerminalError() != false) latestError(YoutubePlayerError.STARTUP_TIMEOUT)
        }
    }
    LaunchedEffect(watch.request, playback.reportedSelection) {
        if (playback.reportedSelection && watch.autoplay) {
            repeat(25) {
                if (play()) return@LaunchedEffect
                delay(120)
            }
            latestBlocked()
        }
    }
}

@Composable
private fun TvMediaControls(host: MainActivity?, onKey: (Int) -> Boolean) {
    val latest by rememberUpdatedState(onKey)
    if (host?.isTelevision == true) DisposableEffect(host) {
        val listener: (Int) -> Boolean = { latest(it) }
        host.onTvMediaKey = listener
        onDispose {
            if (host.onTvMediaKey === listener) host.onTvMediaKey = null
            host.hideFullscreen()
        }
    }
}

private fun moreThanHalfVisible(view: View): Boolean {
    if (!view.isShown || view.width == 0 || view.height == 0) return false
    val rect = Rect()
    return view.getGlobalVisibleRect(rect) && rect.width().toLong() * rect.height() * 2L >
        view.width.toLong() * view.height
}

@Composable
fun SamplePlayer(
    modifier: Modifier,
    @RawRes resource: Int,
    startAt: Double,
    autoplay: Boolean,
    onSignal: (PlayerSignal) -> Unit,
    onError: (Int) -> Unit,
    host: MainActivity? = null
) {
    var player by remember { mutableStateOf<SampleVideo?>(null) }
    var playing by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    val latestSignal by rememberUpdatedState(onSignal)
    val latestError by rememberUpdatedState(onError)
    val togglePlayback = {
        player?.let { video ->
            if (playing) {
                video.pause()
                latestSignal(PlayerSignal(null, 2, video.position, video.duration))
            } else {
                video.play(fromBeginning = ended)
                ended = false
            }
            playing = video.playing
        }
    }
    TvMediaControls(host) { code ->
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlayback(); ready }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (!playing) togglePlayback(); ready }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (playing) togglePlayback(); ready }
            else -> false
        }
    }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(host, ready) {
        if (host?.isTelevision == true && ready) playFocus.requestFocus()
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                SampleVideo(
                    context, resource, startAt, autoplay,
                    onReady = { ready = true },
                    onEnd = { duration ->
                        ended = true
                        playing = false
                        latestSignal(PlayerSignal(null, 0, duration, duration))
                    },
                    onError = { latestError(-1) }
                ).also { player = it }
            },
            onRelease = { it.close() }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(modifier = Modifier.weight(1f).focusRequester(playFocus).tvFocusHighlight(),
                enabled = ready, onClick = { togglePlayback() }) {
                Text(stringResource(if (playing) R.string.pause else R.string.play_sample))
            }
            if (host?.isTelevision == true) TextButton(host::toggleTvPlayer, Modifier.tvFocusHighlight()) {
                Text(stringResource(if (host.expandedTvPlayer) R.string.tv_exit_fullscreen else R.string.tv_fullscreen))
            }
        }
    }
    LaunchedEffect(player) {
        while (true) {
            delay(450)
            val video = player ?: continue
            playing = video.playing
            if (playing) latestSignal(PlayerSignal(null, 1, video.position, video.duration))
        }
    }
}

private class SampleVideo(
    context: Context,
    @RawRes private val resource: Int,
    private val startAt: Double,
    private val autoplay: Boolean,
    private val onReady: () -> Unit,
    private val onEnd: (Double) -> Unit,
    private val onError: () -> Unit
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var media: MediaPlayer? = null
    private var output: Surface? = null
    private var prepared = false
    private var videoWidth = 0
    private var videoHeight = 0

    val playing get() = prepared && media?.isPlaying == true
    val position get() = if (prepared) (media?.currentPosition ?: 0) / 1000.0 else 0.0
    val duration get() = if (prepared) (media?.duration ?: 0) / 1000.0 else 0.0

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        output = Surface(texture)
        val player = MediaPlayer()
        media = player
        try {
            player.setSurface(output)
            player.setDataSource(context, Uri.parse("android.resource://${context.packageName}/$resource"))
            player.setOnVideoSizeChangedListener { _, w, h ->
                videoWidth = w
                videoHeight = h
                fitVideo()
            }
            player.setOnPreparedListener {
                prepared = true
                if (startAt > 0.0) player.seekTo((startAt * 1000.0).toInt())
                onReady()
                if (autoplay && moreThanHalfVisible(this)) player.start()
            }
            player.setOnCompletionListener { onEnd(duration) }
            player.setOnErrorListener { _, _, _ ->
                close()
                onError()
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            close()
            onError()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fitVideo()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        close()
        return true
    }

    fun play(fromBeginning: Boolean) {
        if (!prepared) return
        if (fromBeginning) media?.seekTo(0)
        media?.start()
    }

    fun pause() { if (prepared) media?.pause() }

    fun close() {
        prepared = false
        media?.release()
        media = null
        output?.release()
        output = null
    }

    private fun fitVideo() {
        if (videoWidth <= 0 || videoHeight <= 0 || width <= 0 || height <= 0) return
        val viewRatio = width.toFloat() / height
        val contentRatio = videoWidth.toFloat() / videoHeight
        val scaleX = (contentRatio / viewRatio).coerceAtMost(1f)
        val scaleY = (viewRatio / contentRatio).coerceAtMost(1f)
        setTransform(Matrix().apply { setScale(scaleX, scaleY, width / 2f, height / 2f) })
    }
}
