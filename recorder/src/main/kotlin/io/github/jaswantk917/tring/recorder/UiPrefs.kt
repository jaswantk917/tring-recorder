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
    private const val KEY_FONT = "font"
    private const val KEY_BLUR = "blur"
    private const val KEY_HINT_TIMELINE_SCRUB = "hint_timeline_scrub_seen"
    private const val KEY_UNPLAYED_IDS = "unplayed_ids"
    private const val MAX_UNPLAYED_STORED = 200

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
    private val _font = MutableStateFlow(AppFont.BOLD)
    private val _blur = MutableStateFlow(defaultBlur)
    private val _timelineScrubSeen = MutableStateFlow(false)
    private val _unplayedIds = MutableStateFlow<Set<Long>>(emptySet())

    val amoled: StateFlow<Boolean> = _amoled
    val darkMode: StateFlow<DarkMode> = _darkMode
    val palette: StateFlow<RecorderPalette> = _palette
    val font: StateFlow<AppFont> = _font
    val blur: StateFlow<Boolean> = _blur
    val timelineScrubSeen: StateFlow<Boolean> = _timelineScrubSeen
    val unplayedIds: StateFlow<Set<Long>> = _unplayedIds

    fun ensureLoaded(context: Context) {
        if (loaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _amoled.value = prefs.getBoolean(KEY_AMOLED, false)
        _darkMode.value = DarkMode.entries.firstOrNull { it.name == prefs.getString(KEY_DARK_MODE, null) } ?: DarkMode.SYSTEM
        _palette.value = RecorderPalette.entries.firstOrNull { it.name == prefs.getString(KEY_PALETTE, null) } ?: defaultPalette
        _font.value = AppFont.parse(prefs.getString(KEY_FONT, null))
        _blur.value = prefs.getBoolean(KEY_BLUR, defaultBlur)
        _timelineScrubSeen.value = prefs.getBoolean(KEY_HINT_TIMELINE_SCRUB, false)
        _unplayedIds.value = parseUnplayedIds(prefs.getStringSet(KEY_UNPLAYED_IDS, null))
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

    fun setFont(context: Context, font: AppFont) {
        ensureLoaded(context)
        _font.value = font
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FONT, font.name).apply()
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

    /** Marks a newly saved voicemail or Tap & Talk recording as unplayed. */
    fun markUnplayed(context: Context, id: Long) {
        ensureLoaded(context)
        val next = addUnplayed(_unplayedIds.value, id)
        if (next == _unplayedIds.value) return
        _unplayedIds.value = next
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_UNPLAYED_IDS, encodeUnplayedIds(next))
            .apply()
    }

    /** Clears the unplayed indicator once a recording is opened, played, or deleted. */
    fun markPlayed(context: Context, id: Long) {
        ensureLoaded(context)
        val next = removeUnplayed(_unplayedIds.value, id)
        if (next == _unplayedIds.value) return
        _unplayedIds.value = next
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_UNPLAYED_IDS, encodeUnplayedIds(next))
            .apply()
    }

    fun isUnplayed(context: Context, id: Long): Boolean {
        ensureLoaded(context)
        return id in _unplayedIds.value
    }

    internal fun parseUnplayedIds(raw: Set<String>?): Set<Long> =
        raw?.mapNotNull { it.toLongOrNull() }?.filter { it >= 0L }?.toSet() ?: emptySet()

    internal fun encodeUnplayedIds(ids: Set<Long>): Set<String> =
        ids.sortedDescending().take(MAX_UNPLAYED_STORED).map { it.toString() }.toSet()

    internal fun addUnplayed(current: Set<Long>, id: Long): Set<Long> {
        if (id < 0L || id in current) return current
        val combined = current + id
        return if (combined.size <= MAX_UNPLAYED_STORED) combined else combined.sortedDescending().take(MAX_UNPLAYED_STORED).toSet()
    }

    internal fun removeUnplayed(current: Set<Long>, id: Long): Set<Long> =
        if (id in current) current - id else current
}
