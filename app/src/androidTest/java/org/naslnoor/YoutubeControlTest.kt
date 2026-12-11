package org.naslnoor

import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.graphics.Color
import android.os.SystemClock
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

@RunWith(AndroidJUnit4::class)
class YoutubeControlTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun offlinePictureCheckShowsTheYellowSquareMovingOnScreen() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme { WatchLayout(player = { PictureCheck(activity, it) {} }) { Box(Modifier) } }
            }
        }
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var first: Int? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            var web: WebView? = null
            compose.activityRule.scenario.onActivity {
                val root = it.findViewById<ViewGroup>(android.R.id.content)
                web = (0 until root.childCount).firstNotNullOfOrNull { index -> root.getChildAt(index) as? WebView }
            }
            web?.let { view ->
                val rect = boundsOf(view)
                val shot = ui.takeScreenshot() ?: return@let
                val center = try {
                    val y = rect.centerY()
                    if (y !in 0 until shot.height) null else {
                        val points = (rect.left.coerceAtLeast(0) until rect.right.coerceAtMost(shot.width) step 2).filter { x ->
                            val color = shot.getPixel(x, y)
                            Color.red(color) > 185 && Color.green(color) > 155 && Color.blue(color) < 95
                        }
                        points.takeIf { it.size >= 5 }?.average()?.toInt()
                    }
                } finally { shot.recycle() }
                if (center != null) {
                    if (first == null) first = center
                    if (center - first!! > rect.width() / 10) return
                }
            }
            SystemClock.sleep(150)
        }
        throw AssertionError("Did not see the yellow square advance across the physical WebView on screen")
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
