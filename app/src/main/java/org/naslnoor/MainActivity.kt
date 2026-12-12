package org.naslnoor

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.app.UiModeManager
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.naslnoor.core.Settings
import org.naslnoor.player.PlayerFullscreen
import org.naslnoor.ui.NoorApp

class MainActivity : ComponentActivity() {
    private val model: NoorViewModel by viewModels()
    var fullscreen by mutableStateOf(false)
        private set
    val isTelevision: Boolean
        get() = getSystemService(UiModeManager::class.java).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    var expandedTvPlayer by mutableStateOf(false)
        private set
    internal var onTvMediaKey: ((Int) -> Boolean)? = null
    internal val playerFullscreen = PlayerFullscreen(this) { fullscreen = it }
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

    fun toggleTvPlayer() {
        if (isTelevision) expandedTvPlayer = !expandedTvPlayer
    }

    fun hideFullscreen() {
        expandedTvPlayer = false
        playerFullscreen.hide()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isTelevision && event.keyCode in tvMediaKeys &&
            (event.action == KeyEvent.ACTION_UP || event.repeatCount == 0) &&
            (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)) {
            if (event.action == KeyEvent.ACTION_DOWN && onTvMediaKey != null) return true
            if (event.action == KeyEvent.ACTION_UP && onTvMediaKey?.invoke(event.keyCode) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        val tvMediaKeys = setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
    }

    private fun ingest(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            @Suppress("DEPRECATION")
            val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
            if (!text.isNullOrBlank() && text.length <= 8192) model.receiveShare(text)
        }
    }
}
