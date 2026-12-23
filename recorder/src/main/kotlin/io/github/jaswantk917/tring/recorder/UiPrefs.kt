package io.github.jaswantk917.tring.recorder

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Lightweight reactive UI preferences for Tring++. */
object UiPrefs {
    private const val PREFS = "ui"
    private const val KEY_AMOLED = "amoled"

    @Volatile private var loaded = false
    private val _amoled = MutableStateFlow(false)
    val amoled: StateFlow<Boolean> = _amoled

    fun isAmoled(context: Context): Boolean {
        if (loaded) return _amoled.value
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AMOLED, false)
        _amoled.value = saved
        loaded = true
        return saved
    }

    fun setAmoled(context: Context, on: Boolean) {
        loaded = true
        _amoled.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AMOLED, on).apply()
    }
}
