package org.naslnoor

import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.naslnoor.player.PlaybackProbeActivity
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class WebViewRenderingTest {
    @Test fun nativeWebViewRendersInlineAndFullscreen() = verifyNative(View.LAYER_TYPE_NONE)

    @Test fun nativeWebViewRendersWithExplicitHardwareLayer() = verifyNative(View.LAYER_TYPE_HARDWARE)

    private fun verifyNative(layer: Int) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, PlaybackProbeActivity::class.java).apply {
            if (layer == View.LAYER_TYPE_HARDWARE) putExtra("layer", "hardware")
        }
        ActivityScenario.launch<PlaybackProbeActivity>(intent).use { scenario ->
            waitForProbe("selected video", scenario) { it.playback.selectedUrl != null && it.hasWindowFocus() }
            lateinit var web: View
            lateinit var content: View
            scenario.onActivity {
                web = it.web
                content = it.findViewById(android.R.id.content)
                assertTrue(web.isHardwareAccelerated)
                assertEquals(layer, web.layerType)
                it.playButton.performClick()
            }
            waitForProbe("media clock has advanced", scenario) { it.playback.clockAdvanced }
            assertMovingFrames { boundsOf(web) }
            tapFixtureFullscreen(web)
            waitForProbe("fullscreen", scenario) { it.isPlayerFullscreen }
            assertMovingFrames { boundsOf(content) }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitForProbe("inline after fullscreen", scenario) { !it.isPlayerFullscreen }
        }
    }

    private fun waitForProbe(
        label: String, scenario: ActivityScenario<PlaybackProbeActivity>, condition: (PlaybackProbeActivity) -> Boolean
    ) {
        val deadline = SystemClock.elapsedRealtime() + 45_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var matches = false
            scenario.onActivity {
                assertNull("WebView error while waiting for $label", it.errorCode)
                matches = condition(it)
            }
            if (matches) return
            SystemClock.sleep(160)
        }
        throw AssertionError("Timed out waiting for $label")
    }
}

internal fun boundsOf(view: View): Rect {
    val rect = Rect()
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val position = IntArray(2)
        view.getLocationOnScreen(position)
        rect.set(position[0], position[1], position[0] + view.width, position[1] + view.height)
    }
    return rect
}

internal fun tapFixtureFullscreen(view: View) {
    val rect = boundsOf(view)
    val density = view.resources.displayMetrics.density
    val x = rect.right - 48 * density
    val y = rect.bottom - 26 * density
    val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    val time = SystemClock.uptimeMillis()
    for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { assertTrue(ui.injectInputEvent(event, true)) } finally { event.recycle() }
    }
}

/** The probe clip has a moving test pattern and burned-in timestamps. Sample its center away from controls. */
internal fun assertMovingFrames(bounds: () -> Rect) {
    val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    val limit = SystemClock.elapsedRealtime() + 12_000
    var previous: IntArray? = null
    while (SystemClock.elapsedRealtime() < limit) {
        val rect = bounds()
        val shot = ui.takeScreenshot()
        if (shot != null) {
            val sampled = try {
                IntArray(96) { index ->
                    val x = (rect.left + rect.width() * (0.24 + index % 12 * 0.045)).toInt().coerceIn(0, shot.width - 1)
                    val y = (rect.top + rect.height() * (0.30 + index / 12 * 0.055)).toInt().coerceIn(0, shot.height - 1)
                    shot.getPixel(x, y)
                }
            } finally { shot.recycle() }
            if (sampled.count { rgbDistance(it, Color.BLACK) > 32 } > 30) {
                val prior = previous
                if (prior != null && sampled.indices.count { rgbDistance(sampled[it], prior[it]) > 32 } >= 6) return
                previous = sampled
            }
        }
        SystemClock.sleep(400)
    }
    throw AssertionError("The viewport did not render two distinct frames of the probe clip")
}

private fun rgbDistance(left: Int, right: Int) =
    abs(Color.red(left) - Color.red(right)) + abs(Color.green(left) - Color.green(right)) +
        abs(Color.blue(left) - Color.blue(right))
