package org.naslnoor

import android.graphics.Color
import android.graphics.Point
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.naslnoor.core.Video
import org.naslnoor.player.YoutubePlayer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class YoutubeControlTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val id = "M7lc1UVf-VE"
    private val url = "https://www.youtube.com/watch?v=$id"

    @OptIn(ExperimentalTestApi::class)
    @Test fun appPlayStartsTheSelectedVideoWhenTheEmbeddedControlsAreBlank() {
        val signals = CopyOnWriteArrayList<PlayerSignal>()
        val errors = CopyOnWriteArrayList<Int>()
        val requests = CopyOnWriteArrayList<String>()
        lateinit var playLabel: String
        compose.activityRule.scenario.onActivity { activity ->
            playLabel = activity.getString(R.string.watch_play_video)
            val watch = Watch(1, id, emptyList(), Video(id, "fixture", "Fixture", "Test video"), verifying = false)
            activity.setContent {
                MaterialTheme {
                    YoutubePlayer(activity, watch, "en", Modifier.fillMaxWidth().height(220.dp),
                        onSignal = { signals.add(it) }, onError = {
                            errors.add(it)
                            Log.e("NoorPlayerTest", "Player error $it")
                        },
                        autoplayBlocked = {}, retry = {}, openYoutube = {}, interceptResource = { request ->
                            requests.add(request.url.toString())
                            Log.i("NoorPlayerTest", "Fixture request ${request.url}")
                            fixture(request)
                        })
                }
            }
            activity.window.decorView.postDelayed({
                findWebView(activity.window.decorView)?.evaluateJavascript(
                    "({url: location.href, ready: document.readyState, bridge: typeof NoorPlayer, api: typeof YT, visibility: document.visibilityState, iframe: document.getElementById('video')?.src})"
                ) { page -> Log.i("NoorPlayerTest", "Player document $page") }
            }, 12_000)
        }
        runCatching {
            compose.waitUntil(60_000) { signals.any { it.url == url } }
            compose.waitUntilAtLeastOneExists(hasText(playLabel) and isEnabled(), 10_000)
        }.getOrElse { error ->
            val page = playerPageState()
            throw AssertionError("Player did not become ready. Requests=$requests errors=$errors signals=$signals page=$page", error)
        }
        val center = Point()
        compose.activityRule.scenario.onActivity { activity ->
            val web = checkNotNull(findWebView(activity.window.decorView))
            val position = IntArray(2)
            web.getLocationOnScreen(position)
            center.set(position[0] + web.width / 2, position[1] + web.height / 2)
        }
        assertEquals(Color.BLACK, pixelAt(center))
        assertTrue(signals.none { it.state == 1 })
        compose.onNodeWithText(playLabel).performClick()
        compose.waitUntil(20_000) { signals.any { it.state == 1 && it.url == url } }
        compose.waitUntil(20_000) { pixelAt(center) == Color.rgb(23, 96, 77) }
        assertTrue(errors.isEmpty())
    }

    private fun playerPageState(): String {
        val resolved = CountDownLatch(1)
        var page = "unavailable"
        compose.activityRule.scenario.onActivity { activity ->
            findWebView(activity.window.decorView)?.evaluateJavascript(
                "({url: location.href, ready: document.readyState, bridge: typeof NoorPlayer, api: typeof YT, visibility: document.visibilityState})"
            ) {
                page = it
                resolved.countDown()
            } ?: resolved.countDown()
        }
        resolved.await(5, TimeUnit.SECONDS)
        return page
    }

    private fun fixture(request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        return when {
            uri.host == "www.youtube.com" && uri.path == "/iframe_api" -> response("text/javascript", """
                window.YT = {Player: function(id, options) {
                  const events = options.events;
                  const player = {
                    state: 5,
                    getPlayerState() { return this.state; },
                    getVideoUrl() { return '$url'; },
                    getCurrentTime() { return 0; },
                    getDuration() { return 60; },
                    playVideo() {
                      this.state = 1;
                      document.getElementById('video').contentWindow.postMessage('paint', 'https://www.youtube-nocookie.com');
                      events.onStateChange({ data: 1 });
                    },
                    pauseVideo() {}
                  };
                  const frame = document.getElementById('video');
                  window.addEventListener('message', message => {
                    if (message.source === frame.contentWindow && message.origin === 'https://www.youtube-nocookie.com' && message.data === 'ready') {
                      events.onReady({ target: player });
                    }
                  });
                  return player;
                }};
                window.onYouTubeIframeAPIReady();
            """.trimIndent())
            uri.host == "www.youtube-nocookie.com" && uri.path == "/embed/$id" -> response("text/html", """
                <!doctype html><meta name="viewport" content="width=device-width, initial-scale=1.0">
                <style>html,body{margin:0;background:#000;height:100%}</style>
                <script>
                  addEventListener('message', e => {
                    if (e.origin === 'https://org.naslnoor' && e.data === 'paint') {
                      document.documentElement.style.background = '#17604d';
                      document.body.style.background = '#17604d';
                    }
                  });
                  parent.postMessage('ready', 'https://org.naslnoor');
                </script>
            """.trimIndent())
            else -> response("text/plain", "")
        }
    }

    private fun response(mime: String, body: String) =
        WebResourceResponse(mime, "UTF-8", body.byteInputStream())

    private fun findWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findWebView(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun pixelAt(at: Point): Int {
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return 0
        return try { screenshot.getPixel(at.x, at.y) }
        finally { screenshot.recycle() }
    }
}
