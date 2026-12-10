package org.naslnoor.player

import android.content.res.AssetManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import org.naslnoor.Watch

internal const val PROBE_VIDEO = "M7lc1UVf-VE"

/** The debug variant compares a native view hierarchy with the production Compose host. */
class PlaybackProbeActivity : ComponentActivity() {
    private val fullscreen = PlayerFullscreen(this)
    internal val isPlayerFullscreen get() = fullscreen.isShowing
    internal lateinit var web: YoutubeWebView
        private set
    internal lateinit var playButton: Button
        private set
    private lateinit var status: TextView
    internal var playback = IFramePlayback()
        private set
    internal var errorCode: Int? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("source")
        val id = when (mode) {
            "reported" -> "_j_3sttWhHY"
            "episode-25" -> "qf9HsGXRBp0"
            else -> PROBE_VIDEO
        }
        val fixture = if (mode in setOf("reported", "episode-25", "youtube-sample")) null else PlaybackFixture(assets)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(layout)
        status = TextView(this).apply { text = "Starting WebView" }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            layout.addView(status)
            showError(YoutubePlayerError.WEBVIEW_UPDATE)
            return
        }
        web = runCatching { YoutubeWebView(this) }.getOrElse {
            layout.addView(status)
            showError(YoutubePlayerError.WEBVIEW_UPDATE)
            return
        }
        if (intent.getStringExtra("layer") == "hardware") web.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        layout.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, playerHeight()))
        playButton = Button(this).apply {
            text = "Play"
            isEnabled = false
            setOnClickListener {
                val url = playback.selectedUrl ?: return@setOnClickListener
                if (web.acceptsMessages && hasWindowFocus()) {
                    val command = if (playback.playing) "requestPause()" else "requestPlay(${JSONObject.quote(url)})"
                    web.evaluateJavascript(command, null)
                }
            }
        }
        layout.addView(playButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        layout.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        log("source=${mode ?: "local"}, layer=${web.layerType}")
        val intercept: ((WebResourceRequest) -> WebResourceResponse?)? = fixture?.let { it::intercept }
        configureYoutubeWebView(this, web, Watch(1, id, emptyList()), "en", fullscreen, intercept) { message ->
            val previous = playback
            when (message.optString("event")) {
                "ready" -> playback = playback.copy(apiReady = true)
                "sample" -> playback = playback.sample(id, message.toPlayerSignal())
                "error" -> showError(message.optInt("code", -1))
                "autoplayBlocked" -> log("IFrame rejected script-initiated playback")
            }
            playButton.isEnabled = playback.selectedUrl != null && errorCode == null
            playButton.text = if (playback.playing) "Pause" else "Play"
            if (previous.apiReady != playback.apiReady || previous.reportedSelection != playback.reportedSelection ||
                previous.playing != playback.playing || previous.clockAdvanced != playback.clockAdvanced) {
                status.text = "API ready=${playback.apiReady}  selected=${playback.reportedSelection}  " +
                    "PLAYING=${playback.playing}  clock advanced=${playback.clockAdvanced}"
                log(status.text.toString())
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreen.isShowing) fullscreen.hide() else finish()
            }
        })
    }

    private fun playerHeight(): Int = (resources.displayMetrics.widthPixels * 9 / 16)
        .coerceAtLeast((200 * resources.displayMetrics.density).toInt())

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::web.isInitialized) web.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, playerHeight())
    }

    override fun onPause() {
        fullscreen.hide()
        if (::web.isInitialized && web.acceptsMessages) web.evaluateJavascript("requestPause()", null)
        super.onPause()
    }

    override fun onDestroy() {
        fullscreen.hide()
        if (::web.isInitialized) web.releasePlayer()
        super.onDestroy()
    }

    private fun showError(code: Int) {
        errorCode = code
        status.text = "Player error $code"
        log(status.text.toString())
    }

    private fun log(message: String) { Log.i("NoorVideo", message) }
}

internal class PlaybackFixture(private val assets: AssetManager) {
    fun intercept(request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        return when {
            uri.scheme == "https" && uri.host == "www.youtube.com" && uri.path == "/iframe_api" ->
                open("text/javascript", "UTF-8", "api.js")
            uri.scheme == "https" && uri.host == "www.youtube-nocookie.com" && uri.path == "/embed/$PROBE_VIDEO" ->
                open("text/html", "UTF-8", "frame.html")
            uri.scheme == "https" && uri.host == "www.youtube-nocookie.com" && uri.path == "/probe/clip.mp4" ->
                open("video/mp4", null, "clip.mp4")
            else -> WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArray(0).inputStream())
        }
    }

    private fun open(mime: String, encoding: String?, file: String) = WebResourceResponse(mime, encoding, assets.open("probe/$file"))
}
