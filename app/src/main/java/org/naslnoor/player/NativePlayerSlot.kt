package org.naslnoor.player

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import kotlin.math.roundToInt

/** Compose reserves the rectangle. Android draws the WebView directly in the activity window. */
@Composable
internal fun NativePlayerSlot(
    host: Activity, modifier: Modifier, create: () -> View, release: (View) -> Unit
) {
    val slot = remember(host) { PlayerSlot(host.findViewById(android.R.id.content)) }
    Spacer(modifier.onGloballyPositioned { coordinates ->
        val origin = coordinates.positionInWindow()
        slot.place(origin.x.roundToInt(), origin.y.roundToInt(), coordinates.size.width, coordinates.size.height)
    })
    DisposableEffect(slot) {
        val view = create()
        slot.attach(view)
        onDispose {
            release(view)
            slot.detach(view)
        }
    }
}

private class PlayerSlot(private val root: FrameLayout) {
    private var child: View? = null
    private val rootPosition = IntArray(2)
    private var left = 0
    private var top = 0
    private var width = 0
    private var height = 0

    fun attach(view: View) {
        child = view
        view.visibility = View.INVISIBLE
        root.addView(view, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        update()
    }

    fun place(x: Int, y: Int, width: Int, height: Int) {
        root.getLocationInWindow(rootPosition)
        left = x - rootPosition[0]
        top = y - rootPosition[1]
        this.width = width
        this.height = height
        update()
    }

    private fun update() {
        val view = child ?: return
        val params = view.layoutParams as FrameLayout.LayoutParams
        if (params.width != width || params.height != height || params.leftMargin != left || params.topMargin != top) {
            params.width = width
            params.height = height
            params.leftMargin = left
            params.topMargin = top
            view.layoutParams = params
        }
        view.visibility = if (width > 0 && height > 0) View.VISIBLE else View.INVISIBLE
    }

    fun detach(view: View) {
        child = null
        root.removeView(view)
    }
}
