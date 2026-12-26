package com.adwatcher.overlay.data

import android.content.Context
import android.content.SharedPreferences

class WatcherPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var autoBackFromStore: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BACK_STORE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BACK_STORE, value).apply()

    var aggressiveMode: Boolean
        get() = prefs.getBoolean(KEY_AGGRESSIVE_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_AGGRESSIVE_MODE, value).apply()

    var tapCooldownMs: Long
        get() = prefs.getLong(KEY_COOLDOWN_MS, 1500L)
        set(value) = prefs.edit().putLong(KEY_COOLDOWN_MS, value.coerceIn(1000L, 5000L)).apply()

    var targetPackages: Set<String>
        get() = prefs.getStringSet(KEY_TARGET_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_TARGET_PACKAGES, value).apply()

    companion object {
        private const val PREFS_NAME = "ad_watcher_prefs"
        private const val KEY_AUTO_BACK_STORE = "auto_back_store"
        private const val KEY_AGGRESSIVE_MODE = "aggressive_mode"
        private const val KEY_COOLDOWN_MS = "cooldown_ms"
        private const val KEY_TARGET_PACKAGES = "target_packages"
    }
}
