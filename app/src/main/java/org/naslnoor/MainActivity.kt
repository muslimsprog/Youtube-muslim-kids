package org.naslnoor

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.LocaleList
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.naslnoor.core.Settings
import org.naslnoor.ui.NoorApp

class MainActivity : ComponentActivity() {
    private val model: NoorViewModel by viewModels()
    private var playerView: View? = null
    private var playerCallback: WebChromeClient.CustomViewCallback? = null
    var fullscreen by mutableStateOf(false)
        private set
    private var resumed = false

    override fun attachBaseContext(base: Context) {
        val language = base.getSharedPreferences("display-language", MODE_PRIVATE).getString("tag", "fa")
            ?.takeIf { it in Settings.languages } ?: "fa"
        val locales = LocaleList.forLanguageTags(language)
        val config = Configuration(base.resources.configuration).apply {
            setLocales(locales)
            setLayoutDirection(locales.get(0))
        }
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NoorApp(this, model) }
        if (savedInstanceState == null) ingest(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ingest(intent)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        model.onForeground()
    }

    override fun onPause() {
        resumed = false
        if (!isChangingConfigurations) {
            hideFullscreen()
            model.onBackground()
        }
        super.onPause()
    }

    fun playerMayStart() = resumed && hasWindowFocus()

    fun applyLanguage(language: String) {
        val prefs = getSharedPreferences("display-language", MODE_PRIVATE)
        if (prefs.getString("tag", "fa") != language) {
            prefs.edit().putString("tag", language).apply()
            model.leaveParents()
            recreate()
        }
    }

    fun showFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreen) {
            callback.onCustomViewHidden()
            return
        }
        (view.parent as? ViewGroup)?.removeView(view)
        findViewById<FrameLayout>(android.R.id.content)
            .addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        playerView = view
        playerCallback = callback
        fullscreen = true
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun hideFullscreen() {
        val view = playerView ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        playerView = null
        val callback = playerCallback
        playerCallback = null
        fullscreen = false
        callback?.onCustomViewHidden()
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    private fun ingest(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            @Suppress("DEPRECATION")
            val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
            if (!text.isNullOrBlank() && text.length <= 8192) model.receiveShare(text)
        }
    }
}
