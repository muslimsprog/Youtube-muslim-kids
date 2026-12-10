package org.naslnoor.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.graphics.Rect
import android.net.Uri
import android.os.Message
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.naslnoor.MainActivity
import org.naslnoor.PlayerSignal
import org.naslnoor.R
import org.naslnoor.Watch
import org.naslnoor.core.YoutubeLinks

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
    openYoutube: () -> Unit,
    interceptResource: ((WebResourceRequest) -> WebResourceResponse?)? = null
) {
    var apiReady by remember { mutableStateOf(false) }
    var videoReady by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var approvedUrl by remember { mutableStateOf<String?>(null) }
    var ref by remember { mutableStateOf<WebView?>(null) }
    val latestSignal by rememberUpdatedState(onSignal)
    val latestError by rememberUpdatedState(onError)
    val latestBlocked by rememberUpdatedState(autoplayBlocked)
    fun play(): Boolean {
        val web = ref ?: return false
        val url = approvedUrl ?: return false
        if (!host.playerMayStart() || !moreThanHalfVisible(web)) return false
        web.evaluateJavascript("requestPlay(${JSONObject.quote(url)})", null)
        return true
    }
    Column {
        AndroidView(
            modifier = modifier,
            factory = {
                val web = runCatching { WebView(host) }.getOrElse {
                    host.window.decorView.post { latestError(YoutubePlayerError.WEBVIEW_UPDATE) }
                    return@AndroidView View(host)
                }
                ref = web
                if (!YoutubeLinks.isVideoId(watch.id) ||
                    !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    host.window.decorView.post { latestError(YoutubePlayerError.WEBVIEW_UPDATE) }
                } else {
                    configure(host, web, watch, language, interceptResource) { message ->
                        when (message.optString("event")) {
                            "ready" -> apiReady = true
                            "sample" -> {
                                val signal = PlayerSignal(message.optString("url").ifBlank { null },
                                    message.optInt("state", -1), message.optDouble("seconds", 0.0),
                                    message.optDouble("duration", 0.0))
                                approvedUrl = signal.url?.takeIf { apiReady && signal.confirmsPlayerStartup(watch.id) }
                                if (approvedUrl != null) videoReady = true
                                playing = signal.state == 1
                                latestSignal(signal)
                            }
                            "loadFailed" -> latestError(YoutubePlayerError.CONNECTION)
                            "error" -> latestError(message.optInt("code", -1))
                            "autoplayBlocked" -> latestBlocked()
                        }
                    }
                }
                web
            },
            onRelease = { view ->
                host.hideFullscreen()
                if (view is WebView) view.destroy()
            }
        )
        if (!videoReady) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.watch_player_loading), Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilledTonalButton(
                    enabled = playing || approvedUrl != null,
                    onClick = {
                        if (playing) ref?.evaluateJavascript("requestPause()", null)
                        else if (!play()) latestBlocked()
                    }
                ) {
                    Text(stringResource(if (playing) R.string.pause else R.string.watch_play_video))
                }
                TextButton(onClick = retry) {
                    Text(stringResource(R.string.retry))
                }
                TextButton(onClick = openYoutube, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.watch_open_youtube))
                }
            }
        }
    }
    LaunchedEffect(watch.request, videoReady) {
        if (!videoReady) {
            delay(30_000)
            latestError(YoutubePlayerError.STARTUP_TIMEOUT)
        }
    }
    LaunchedEffect(watch.request, videoReady) {
        if (videoReady && watch.autoplay) {
            repeat(25) {
                if (play()) return@LaunchedEffect
                delay(120)
            }
            latestBlocked()
        }
    }
}

internal fun PlayerSignal.confirmsPlayerStartup(expectedId: String): Boolean =
    YoutubeLinks.video(url.orEmpty()) == expectedId

@SuppressLint("SetJavaScriptEnabled")
private fun configure(
    host: MainActivity,
    web: WebView,
    watch: Watch,
    language: String,
    interceptResource: ((WebResourceRequest) -> WebResourceResponse?)?,
    receive: (JSONObject) -> Unit
) {
    val origin = "https://${host.packageName}"
    val documentUrl = "$origin/player/index.html"
    val config = JSONObject().put("video", watch.id).put("start", watch.startAt.coerceIn(0.0, 50_000.0))
        .put("language", language).put("origin", origin)
    val html = host.assets.open("iframe-player.html").bufferedReader().use { it.readText() }
        .replace("__NOOR_CONFIG__", config.toString()).toByteArray(Charsets.UTF_8)
    val localDocument = WebViewAssetLoader.Builder().setDomain(host.packageName)
        .addPathHandler("/player/") { path ->
            if (path == "index.html") WebResourceResponse("text/html", "UTF-8", html.inputStream()) else null
        }.build()
    fun reportError(code: Int) { receive(JSONObject().put("event", "error").put("code", code)) }
    web.setBackgroundColor(Color.BLACK)
    web.layoutDirection = View.LAYOUT_DIRECTION_LTR
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        cacheMode = WebSettings.LOAD_NO_CACHE
        allowFileAccess = false
        allowContentAccess = false
        setSupportMultipleWindows(true)
        javaScriptCanOpenWindowsAutomatically = false
        // The official player can receive an explicit Play click from the native controls.
        mediaPlaybackRequiresUserGesture = false
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
    web.webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            localDocument.shouldInterceptRequest(request.url) ?: interceptResource?.invoke(request)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame || request.url.toString() == documentUrl) return false
            // Linked destinations within the official embed retain their standard behavior
            // via Android. The embedded view itself stays on its fixed player document.
            if (request.hasGesture()) openPlayerLink(host, request.url)
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (isPlayerStartupRequest(request, watch.id)) reportError(YoutubePlayerError.CONNECTION)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (isPlayerStartupRequest(request, watch.id)) reportError(YoutubePlayerError.CONNECTION)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            reportError(YoutubePlayerError.RENDERER_GONE)
            return true
        }
    }
    web.webChromeClient = object : WebChromeClient() {
        override fun onShowCustomView(view: View, callback: CustomViewCallback) = host.showFullscreen(view, callback)
        override fun onHideCustomView() = host.hideFullscreen()

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            if (!isUserGesture) return false
            val transport = result.obj as? WebView.WebViewTransport ?: return false
            val target = WebView(host)
            var handedOff = false
            fun forward(popup: WebView, url: Uri) {
                if (!handedOff && url.scheme in setOf("https", "http")) {
                    handedOff = true
                    openPlayerLink(host, url)
                    popup.post { popup.destroy() }
                }
            }
            target.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(popup: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame) forward(popup, request.url)
                    return true
                }

                override fun onPageStarted(popup: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    forward(popup, Uri.parse(url))
                }
            }
            transport.webView = target
            target.postDelayed({ if (!handedOff) target.destroy() }, 8_000)
            result.sendToTarget()
            return true
        }
    }
    WebViewCompat.addWebMessageListener(web, "NoorPlayer", setOf(origin)) { _, message, source, main, _ ->
        if (main && source.scheme == "https" && source.host == host.packageName && source.port in setOf(-1, 443)) {
            val data = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull()
            data?.let(receive)
        }
    }
    web.loadUrl(documentUrl)
}

private fun isPlayerStartupRequest(request: WebResourceRequest, videoId: String): Boolean {
    if (request.isForMainFrame) return true
    val url = request.url
    return url.scheme == "https" && when (url.host) {
        "www.youtube.com" -> url.path == "/iframe_api"
        "www.youtube-nocookie.com" -> url.path == "/embed/$videoId"
        else -> false
    }
}

private fun openPlayerLink(host: MainActivity, uri: Uri) {
    if (uri.scheme != "https" && uri.scheme != "http") return
    if (uri.host.isNullOrEmpty() || uri.userInfo != null) return
    runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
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
    onError: (Int) -> Unit
) {
    var player by remember { mutableStateOf<SampleVideo?>(null) }
    var playing by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    val latestSignal by rememberUpdatedState(onSignal)
    val latestError by rememberUpdatedState(onError)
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
        OutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            enabled = ready,
            onClick = {
                val video = player ?: return@OutlinedButton
                if (playing) {
                    video.pause()
                    latestSignal(PlayerSignal(null, 2, video.position, video.duration))
                } else {
                    video.play(fromBeginning = ended)
                    ended = false
                }
                playing = video.playing
            }
        ) { Text(stringResource(if (playing) R.string.pause else R.string.play_sample)) }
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
