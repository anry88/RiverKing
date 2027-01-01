package com.riverking.mobile.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Device preferences shared by the game, dialogs and the sign-in screen. */
internal object RiverSettings {
    private const val FILE = "riverking_ui"
    var dark by mutableStateOf(false)
        private set
    var sounds by mutableStateOf(true)
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        dark = prefs.getBoolean("dark", false)
        sounds = prefs.getBoolean("sounds", true)
    }

    fun chooseTheme(context: Context, useDark: Boolean) {
        dark = useDark
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("dark", dark).apply()
    }

    fun enableSounds(context: Context, enabled: Boolean) {
        sounds = enabled
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("sounds", enabled).apply()
    }
}
