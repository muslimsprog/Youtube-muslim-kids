package org.naslnoor.player

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

internal class PlayerFullscreen(private val activity: Activity, private val onChange: (Boolean) -> Unit = {}) {
    private var overlay: FrameLayout? = null
    private var callback: WebChromeClient.CustomViewCallback? = null
    val isShowing get() = overlay != null

    fun show(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (isShowing || activity.isFinishing || activity.isDestroyed) {
            callback.onCustomViewHidden()
            return
        }
        (view.parent as? ViewGroup)?.removeView(view)
        val container = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, matchParent())
        }
        activity.findViewById<FrameLayout>(android.R.id.content)
            .addView(container, matchParent())
        overlay = container
        this.callback = callback
        onChange(true)
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun hide() {
        val container = overlay ?: return
        val previousCallback = callback
        overlay = null
        callback = null
        container.removeAllViews()
        (container.parent as? ViewGroup)?.removeView(container)
        onChange(false)
        previousCallback?.onCustomViewHidden()
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    )
}
