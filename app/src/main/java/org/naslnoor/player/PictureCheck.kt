package org.naslnoor.player

import android.os.Build
import android.util.Base64
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.naslnoor.MainActivity
import org.naslnoor.R

/** Plays bundled H.264/AAC in the same window slot as the official player, with networking disabled. */
@Composable
internal fun PictureCheck(host: MainActivity, size: Modifier, done: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    val provider = remember { runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull() ?: "—" }
    Column {
        if (failed) Box(size) { Text(stringResource(R.string.watch_player_renderer), Modifier.padding(16.dp)) }
        else NativePlayerSlot(host, size, create = {
            val web = runCatching { WebView(host) }.getOrElse {
                failed = true
                return@NativePlayerSlot View(host)
            }
            web.setBackgroundColor(android.graphics.Color.BLACK)
            web.settings.apply {
                blockNetworkLoads = true
                allowContentAccess = false
                allowFileAccess = false
                mediaPlaybackRequiresUserGesture = false
            }
            web.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    failed = true
                    return true
                }
            }
            val clip = host.assets.open("picture-check/motion.mp4").use { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
            val document = """<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
                <style>html,body,video{width:100%;height:100%;margin:0;background:#000}video{display:block}</style>
                <video autoplay playsinline controls src="data:video/mp4;base64,$clip"></video>"""
            web.loadDataWithBaseURL("https://${host.packageName}/picture-check", document, "text/html", "UTF-8", null)
            web
        }, release = { view -> if (view is WebView) view.postAfterRemoval() })
        Text(stringResource(R.string.picture_check_device, Build.VERSION.RELEASE, provider),
            Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelSmall)
        TextButton(done) { Text(stringResource(R.string.back_to_video)) }
    }
}

private fun WebView.postAfterRemoval() {
    android.os.Handler(android.os.Looper.getMainLooper()).post { destroy() }
}
