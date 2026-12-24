package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Lightweight reactive UI preferences for Tring++ matching the suite Look settings. */
object UiPrefs {
    private const val PREFS = "ui"
    private const val KEY_AMOLED = "amoled"
    private const val KEY_DARK_MODE = "dark_mode"
    private const val KEY_PALETTE = "palette"
    private const val KEY_BLUR = "blur"
    private const val KEY_HINT_TIMELINE_SCRUB = "hint_timeline_scrub_seen"

    private val defaultBlur = Build.MANUFACTURER.equals("Google", ignoreCase = true)
    private val defaultPalette = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        RecorderPalette.Wallpaper
    } else {
        RecorderPalette.Tring
    }

    @Volatile private var loaded = false
    private val _amoled = MutableStateFlow(false)
    private val _darkMode = MutableStateFlow(DarkMode.SYSTEM)
    private val _palette = MutableStateFlow(defaultPalette)
    private val _blur = MutableStateFlow(defaultBlur)
    private val _timelineScrubSeen = MutableStateFlow(false)

    val amoled: StateFlow<Boolean> = _amoled
    val darkMode: StateFlow<DarkMode> = _darkMode
    val palette: StateFlow<RecorderPalette> = _palette
    val blur: StateFlow<Boolean> = _blur
    val timelineScrubSeen: StateFlow<Boolean> = _timelineScrubSeen

    fun ensureLoaded(context: Context) {
        if (loaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _amoled.value = prefs.getBoolean(KEY_AMOLED, false)
        _darkMode.value = DarkMode.entries.firstOrNull { it.name == prefs.getString(KEY_DARK_MODE, null) } ?: DarkMode.SYSTEM
        _palette.value = RecorderPalette.entries.firstOrNull { it.name == prefs.getString(KEY_PALETTE, null) } ?: defaultPalette
        _blur.value = prefs.getBoolean(KEY_BLUR, defaultBlur)
        _timelineScrubSeen.value = prefs.getBoolean(KEY_HINT_TIMELINE_SCRUB, false)
        loaded = true
    }

    fun isAmoled(context: Context): Boolean {
        ensureLoaded(context)
        return _amoled.value
    }

    fun setAmoled(context: Context, on: Boolean) {
        ensureLoaded(context)
        _amoled.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AMOLED, on).apply()
    }

    fun setDarkMode(context: Context, mode: DarkMode) {
        ensureLoaded(context)
        _darkMode.value = mode
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DARK_MODE, mode.name).apply()
    }

    fun setPalette(context: Context, palette: RecorderPalette) {
        ensureLoaded(context)
        _palette.value = palette
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PALETTE, palette.name).apply()
    }

    fun setBlur(context: Context, on: Boolean) {
        ensureLoaded(context)
        _blur.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BLUR, on).apply()
    }

    fun markTimelineScrubSeen(context: Context) {
        ensureLoaded(context)
        if (_timelineScrubSeen.value) return
        _timelineScrubSeen.value = true
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HINT_TIMELINE_SCRUB, true).apply()
    }
}
