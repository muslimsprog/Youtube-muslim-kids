package org.naslnoor.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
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
import androidx.core.view.doOnDetach
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import org.json.JSONObject
import org.naslnoor.Watch

private val mainThread = Handler(Looper.getMainLooper())

internal class YoutubeWebView(host: Activity) : WebView(host) {
    private var pendingDocument: String? = null
    private var released = false
    private var rendererLost = false
    private var terminalError = false
    val acceptsMessages get() = !released && !terminalError

    private val startDocument = Runnable {
        if (isAttachedToWindow && width > 0 && height > 0 && acceptsMessages) {
            pendingDocument?.let { url ->
                pendingDocument = null
                if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                    val provider = getCurrentWebViewPackage()
                    Log.d("NoorVideo", "WebView ${provider?.versionName}, viewport ${width}x${height}, hardware=$isHardwareAccelerated, layer=$layerType")
                }
                loadUrl(url)
            }
        }
    }

    fun loadWhenMeasured(url: String) {
        pendingDocument = url
        scheduleDocument()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleDocument()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        scheduleDocument()
    }

    private fun scheduleDocument() {
        if (pendingDocument != null && isAttachedToWindow && width > 0 && height > 0) {
            removeCallbacks(startDocument)
            post(startDocument)
        }
    }

    fun markTerminalError(): Boolean {
        if (!acceptsMessages) return false
        terminalError = true
        return true
    }

    fun rendererExited() { rendererLost = true }

    fun releasePlayer() {
        if (released) return
        released = true
        pendingDocument = null
        removeCallbacks(startDocument)
        if (!rendererLost) {
            evaluateJavascript("requestPause()", null)
            stopLoading()
        }
        // WebView.destroy() must run after the view has left the window.
        doOnDetach { mainThread.post { destroy() } }
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun configureYoutubeWebView(
    host: Activity,
    web: YoutubeWebView,
    watch: Watch,
    language: String,
    fullscreen: PlayerFullscreen,
    interceptResource: ((WebResourceRequest) -> WebResourceResponse?)?,
    mediaFailure: (Int) -> Unit = {},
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
    fun reportError(code: Int) {
        if (web.markTerminalError()) receive(JSONObject().put("event", "error").put("code", code))
    }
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
            else if (web.acceptsMessages && isYoutubeMediaHost(request.url.host)) mediaFailure(error.errorCode)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (isPlayerStartupRequest(request, watch.id)) reportError(YoutubePlayerError.CONNECTION)
            else if (web.acceptsMessages && isYoutubeMediaHost(request.url.host)) mediaFailure(response.statusCode)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            web.rendererExited()
            fullscreen.hide()
            reportError(YoutubePlayerError.RENDERER_GONE)
            return true
        }
    }
    web.webChromeClient = object : WebChromeClient() {
        override fun onShowCustomView(view: View, callback: CustomViewCallback) = fullscreen.show(view, callback)
        override fun onHideCustomView() = fullscreen.hide()

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            if (!isUserGesture) return false
            val transport = result.obj as? WebView.WebViewTransport ?: return false
            val target = WebView(host)
            var handedOff = false
            fun forward(popup: WebView, url: Uri) {
                if (!handedOff && url.scheme in setOf("https", "http")) {
                    handedOff = true
                    openPlayerLink(host, url)
                    mainThread.post { popup.destroy() }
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
            mainThread.postDelayed({ if (!handedOff) { handedOff = true; target.destroy() } }, 8_000)
            result.sendToTarget()
            return true
        }
    }
    WebViewCompat.addWebMessageListener(web, "NoorPlayer", setOf(origin)) { _, message, source, main, _ ->
        if (web.acceptsMessages && main && source.scheme == "https" && source.host == host.packageName && source.port in setOf(-1, 443)) {
            val data = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull()
            when (data?.optString("event")) {
                "loadFailed" -> reportError(YoutubePlayerError.CONNECTION)
                "error" -> reportError(data.optInt("code", -1))
                else -> data?.let(receive)
            }
        }
    }
    web.loadWhenMeasured(documentUrl)
}

internal fun isYoutubeMediaHost(host: String?) = host == "googlevideo.com" || host?.endsWith(".googlevideo.com") == true

private fun isPlayerStartupRequest(request: WebResourceRequest, videoId: String): Boolean {
    if (request.isForMainFrame) return true
    val url = request.url
    return url.scheme == "https" && when (url.host) {
        "www.youtube.com" -> url.path == "/iframe_api"
        "www.youtube-nocookie.com" -> url.path == "/embed/$videoId"
        else -> false
    }
}

private fun openPlayerLink(host: Activity, uri: Uri) {
    if (uri.scheme != "https" && uri.scheme != "http") return
    if (uri.host.isNullOrEmpty() || uri.userInfo != null) return
    runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
}
