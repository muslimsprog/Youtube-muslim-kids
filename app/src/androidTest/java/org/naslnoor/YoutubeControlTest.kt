package org.naslnoor

import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.naslnoor.core.Video
import org.naslnoor.player.PROBE_VIDEO
import org.naslnoor.player.PlaybackFixture
import org.naslnoor.player.PictureCheck
import org.naslnoor.player.YoutubePlayer
import org.naslnoor.player.YoutubeWebView
import org.naslnoor.ui.WatchLayout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class YoutubeControlTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun offlinePictureCheckShowsTheYellowSquareMovingOnScreen() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme { WatchLayout(player = { PictureCheck(activity, it) {} }) { Box(Modifier) } }
            }
        }
        // setContent schedules a recomposition on the Compose rule's frame clock.
        // Finish it before polling the Android window outside the Compose test APIs.
        compose.waitForIdle()
        var attached: WebView? = null
        compose.waitUntil(60_000) {
            compose.activityRule.scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                attached = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<WebView>()
                    .singleOrNull { it.isShown && it.hasWindowFocus() && it.width > 0 && it.height > 0 }
            }
            attached != null
        }
        val view = checkNotNull(attached)
        val viewport = boundsOf(view)
        android.util.Log.i("NoorPictureTest", "Attached ${WebView.getCurrentWebViewPackage()?.versionName} at $viewport")
        // Inspect only the bundled offline document. Some WebViews require a tap on a video with sound.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            check(view.settings.blockNetworkLoads)
            view.settings.javaScriptEnabled = true
            if (InstrumentationRegistry.getArguments().getString("pictureLayer") == "hardware") {
                view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            }
        }
        var sentPlay = false
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.elapsedRealtime() + 60_000
        var first: Int? = null
        var last: Int? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val rect = boundsOf(view)
            if (!sentPlay && first == null) {
                val state = localVideoState(view)
                if (state != null) {
                    check(state.optInt("error") == 0) { "Bundled media error: $state" }
                    if (state.optBoolean("paused")) {
                        android.util.Log.i("NoorPictureTest", "Tapping local player: $state")
                        val now = SystemClock.uptimeMillis()
                        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                                rect.exactCenterX(), rect.exactCenterY(), 0)
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            try { ui.injectInputEvent(event, true) } finally { event.recycle() }
                        }
                        sentPlay = true
                    }
                }
            }
            ui.takeScreenshot()?.let { shot ->
                val center = try { squareCenter(shot, rect) } finally { shot.recycle() }
                if (center != null) {
                    if (first == null) first = center
                    last = center
                    if (kotlin.math.abs(center - first!!) > rect.width() / 10) {
                        android.util.Log.i("NoorPictureTest", "Yellow square moved from x=$first to x=$center")
                        return
                    }
                }
            }
            SystemClock.sleep(150)
        }
        throw AssertionError("No yellow-square motion in $viewport (first=$first, last=$last, media=${localVideoState(view)})")
    }

    // Older WebViews use different control and letterbox insets. Examine the whole visible viewport.
    private fun squareCenter(shot: android.graphics.Bitmap, bounds: Rect): Int? {
        val crop = Rect(bounds)
        if (!crop.intersect(0, 0, shot.width, shot.height)) return null
        val width = crop.width()
        val pixels = IntArray(width * crop.height())
        shot.getPixels(pixels, 0, width, crop.left, crop.top, width, crop.height())
        var total = 0
        var count = 0
        for (y in 0 until crop.height() step 3) for (x in 0 until width step 3) {
            val color = pixels[y * width + x]
            if (Color.red(color) > 185 && Color.green(color) > 155 && Color.blue(color) < 95) {
                total += x
                count++
            }
        }
        return if (count >= 15) crop.left + total / count else null
    }

    private fun localVideoState(view: WebView): JSONObject? {
        val latch = CountDownLatch(1)
        var state: JSONObject? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            view.evaluateJavascript("""(function() {
                if (location.pathname !== '/picture-check') return null;
                var v = document.querySelector('video');
                if (!v) return null;
                // Repeat our five-second fixture so a slow screenshot can still observe motion.
                v.loop = true;
                var decodedSquare = null;
                if (v.readyState >= 2 && v.videoWidth) try {
                    var c = document.createElement('canvas');
                    c.width = 80; c.height = 45;
                    var ctx = c.getContext('2d');
                    ctx.drawImage(v, 0, 0, 80, 45);
                    var pixels = ctx.getImageData(0, 22, 80, 1).data;
                    for (var x = 0; x < 80; x++) {
                        if (pixels[x*4] > 185 && pixels[x*4+1] > 155 && pixels[x*4+2] < 95) {
                            decodedSquare = x; break;
                        }
                    }
                } catch (_) {}
                return {paused:v.paused, time:v.currentTime, ready:v.readyState, width:v.videoWidth,
                    decodedSquare:decodedSquare, error:v.error ? v.error.code : 0};
            })()""") {
                state = runCatching { JSONObject(it) }.getOrNull()
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        return state
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun approvedVideoDrawsMovingFramesAndKeepsItsWebViewOnRotation() {
        val samples = CopyOnWriteArrayList<PlayerSignal>()
        val errors = CopyOnWriteArrayList<Int>()
        val url = "https://www.youtube.com/watch?v=$PROBE_VIDEO"
        lateinit var playLabel: String
        compose.activityRule.scenario.onActivity { activity ->
            playLabel = activity.getString(R.string.watch_play_video)
            val watch = Watch(1, PROBE_VIDEO, emptyList(), Video(PROBE_VIDEO, "fixture", "Fixture", "Test video"), verifying = false)
            val fixture = PlaybackFixture(activity.assets)
            activity.setContent {
                MaterialTheme {
                    WatchLayout(player = { size ->
                        YoutubePlayer(activity, watch, "en", size, samples::add, errors::add,
                            autoplayBlocked = {}, retry = {}, openYoutube = {}, interceptResource = fixture::intercept)
                    }) { Box(Modifier) }
                }
            }
        }
        compose.waitUntil(45_000) { errors.isNotEmpty() || samples.any { it.url == url } }
        assertTrue("Iframe startup errors $errors", errors.isEmpty())
        compose.waitUntilAtLeastOneExists(hasText(playLabel) and isEnabled(), 10_000)
        val original = webView()
        compose.activityRule.scenario.onActivity {
            assertTrue(original.isHardwareAccelerated)
            assertSame(it.findViewById<View>(android.R.id.content), original.parent)
        }
        assertTrue(samples.none { it.state == 1 })
        compose.onNodeWithText(playLabel).performClick()
        compose.waitUntil(15_000) { errors.isNotEmpty() || samples.any { it.state == 1 && it.seconds >= 0.5 } }
        assertTrue("Playback errors $errors", errors.isEmpty())
        assertMovingFrames { boundsOf(original) }

        tapFixtureFullscreen(original)
        compose.waitUntil(15_000) { isFullscreen() || errors.isNotEmpty() }
        assertTrue("Fullscreen errors $errors", errors.isEmpty())
        assertMovingFrames { contentBounds() }
        compose.activityRule.scenario.onActivity { it.hideFullscreen() }
        compose.waitUntil(10_000) { !isFullscreen() }

        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(20_000) { contentBounds().width() > contentBounds().height() }
        assertSame(original, webView())
        assertMovingFrames { boundsOf(original) }
        assertTrue("Playback errors $errors", errors.isEmpty())
    }

    private fun webView(): YoutubeWebView {
        lateinit var web: YoutubeWebView
        compose.activityRule.scenario.onActivity { web = checkNotNull(findWebView(it.window.decorView)) }
        return web
    }

    private fun findWebView(view: View): YoutubeWebView? {
        if (view is YoutubeWebView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findWebView(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun isFullscreen(): Boolean {
        var fullscreen = false
        compose.activityRule.scenario.onActivity { fullscreen = it.fullscreen }
        return fullscreen
    }

    private fun contentBounds(): Rect {
        lateinit var content: View
        compose.activityRule.scenario.onActivity { content = it.findViewById(android.R.id.content) }
        return boundsOf(content)
    }
}
