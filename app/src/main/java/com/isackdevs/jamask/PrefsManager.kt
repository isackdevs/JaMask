package com.isackdevs.jamask

import android.content.Context
import android.content.SharedPreferences

class PrefsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getBannerX(defaultValue: Int): Int = prefs.getInt(KEY_BANNER_X, defaultValue)

    fun getBannerY(defaultValue: Int): Int = prefs.getInt(KEY_BANNER_Y, defaultValue)

    fun saveBannerPosition(x: Int, y: Int) {
        prefs.edit()
            .putInt(KEY_BANNER_X, x)
            .putInt(KEY_BANNER_Y, y)
            .apply()
    }

    fun getBannerScale(defaultValue: Int = DEFAULT_BANNER_SCALE): Int =
        prefs.getInt(KEY_BANNER_SCALE, defaultValue).coerceIn(MIN_BANNER_SCALE, MAX_BANNER_SCALE)

    fun saveBannerScale(scalePercent: Int) {
        prefs.edit()
            .putInt(KEY_BANNER_SCALE, scalePercent.coerceIn(MIN_BANNER_SCALE, MAX_BANNER_SCALE))
            .apply()
    }

    fun getBannerDurationMs(defaultValue: Long = DEFAULT_DURATION_MS): Long =
        prefs.getLong(KEY_BANNER_DURATION_MS, defaultValue).coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)

    fun saveBannerDurationMs(durationMs: Long) {
        prefs.edit()
            .putLong(KEY_BANNER_DURATION_MS, durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS))
            .apply()
    }

    fun getBannerThemeMode(): Int =
        prefs.getInt(KEY_BANNER_THEME_MODE, THEME_AUTO).coerceIn(THEME_AUTO, THEME_DARK)

    fun saveBannerThemeMode(mode: Int) {
        prefs.edit()
            .putInt(KEY_BANNER_THEME_MODE, mode.coerceIn(THEME_AUTO, THEME_DARK))
            .apply()
    }

    /**
     * Defaults to TRUE so every installed and newly installed app automatically uses
     * JaMask's floating banner without requiring manual per-app toggling.
     * Turns false only if the user explicitly taps "All Off".
     */
    fun isApplyToAllEnabled(): Boolean = prefs.getBoolean(KEY_GLOBAL_APPLY_ALL, true)

    fun getGlobalSoundUri(): String? =
        prefs.getString(KEY_GLOBAL_SOUND_URI, null)?.takeIf { it.isNotBlank() }

    fun getGlobalSoundName(): String? =
        prefs.getString(KEY_GLOBAL_SOUND_NAME, null)?.takeIf { it.isNotBlank() }

    fun setGlobalSound(uri: String, displayName: String) {
        prefs.edit()
            .putString(KEY_GLOBAL_SOUND_URI, uri)
            .putString(KEY_GLOBAL_SOUND_NAME, displayName)
            .apply()
    }

    fun clearGlobalSound() {
        prefs.edit()
            .remove(KEY_GLOBAL_SOUND_URI)
            .remove(KEY_GLOBAL_SOUND_NAME)
            .apply()
    }

    fun isAppEnabled(packageName: String): Boolean {
        val key = KEY_APP_ENABLED_PREFIX + packageName
        return if (prefs.contains(key)) {
            prefs.getBoolean(key, true)
        } else {
            isApplyToAllEnabled()
        }
    }

    fun setAppEnabled(packageName: String, enabled: Boolean) {
        prefs.edit()
            .putBoolean(KEY_APP_ENABLED_PREFIX + packageName, enabled)
            .apply()
    }

    fun getEffectiveSoundUri(packageName: String): String? {
        val key = KEY_APP_SOUND_URI_PREFIX + packageName
        if (prefs.contains(key)) {
            val value = prefs.getString(key, null)
            return if (value.isNullOrBlank()) null else value
        }
        return if (isApplyToAllEnabled()) getGlobalSoundUri() else null
    }

    fun getEffectiveSoundName(packageName: String): String? {
        val key = KEY_APP_SOUND_NAME_PREFIX + packageName
        if (prefs.contains(key)) {
            val value = prefs.getString(key, null)
            return if (value.isNullOrBlank()) null else value
        }
        return if (isApplyToAllEnabled()) getGlobalSoundName() else null
    }

    fun setAppSound(packageName: String, uri: String, displayName: String) {
        prefs.edit()
            .putString(KEY_APP_SOUND_URI_PREFIX + packageName, uri)
            .putString(KEY_APP_SOUND_NAME_PREFIX + packageName, displayName)
            .apply()
    }

    fun clearAppSound(packageName: String) {
        val editor = prefs.edit()
        if (isApplyToAllEnabled()) {
            // Explicit empty string prevents falling back to global sound for this single app.
            editor.putString(KEY_APP_SOUND_URI_PREFIX + packageName, "")
            editor.putString(KEY_APP_SOUND_NAME_PREFIX + packageName, "")
        } else {
            editor.remove(KEY_APP_SOUND_URI_PREFIX + packageName)
            editor.remove(KEY_APP_SOUND_NAME_PREFIX + packageName)
        }
        editor.apply()
    }

    fun applyGlobalToAll(packages: List<String>, uri: String?, displayName: String?) {
        val editor = prefs.edit()
        editor.putBoolean(KEY_GLOBAL_APPLY_ALL, true)
        if (!uri.isNullOrBlank() && !displayName.isNullOrBlank()) {
            editor.putString(KEY_GLOBAL_SOUND_URI, uri)
            editor.putString(KEY_GLOBAL_SOUND_NAME, displayName)
        }
        for (pkg in packages) {
            editor.putBoolean(KEY_APP_ENABLED_PREFIX + pkg, true)
            if (!uri.isNullOrBlank() && !displayName.isNullOrBlank()) {
                editor.putString(KEY_APP_SOUND_URI_PREFIX + pkg, uri)
                editor.putString(KEY_APP_SOUND_NAME_PREFIX + pkg, displayName)
            }
        }
        editor.apply()
    }

    fun disableAllApps(packages: List<String>) {
        val editor = prefs.edit()
        editor.putBoolean(KEY_GLOBAL_APPLY_ALL, false)
        for (pkg in packages) {
            editor.putBoolean(KEY_APP_ENABLED_PREFIX + pkg, false)
        }
        editor.apply()
    }

    fun isFlashEnabled(): Boolean = prefs.getBoolean(KEY_FLASH_ENABLED, false)

    fun setFlashEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FLASH_ENABLED, enabled).apply()
    }

    fun isFlashAllApps(): Boolean = prefs.getBoolean(KEY_FLASH_ALL_APPS, true)

    fun setFlashAllApps(allApps: Boolean) {
        prefs.edit().putBoolean(KEY_FLASH_ALL_APPS, allApps).apply()
    }

    fun getFlashSelectedApps(): Set<String> =
        prefs.getStringSet(KEY_FLASH_SELECTED_APPS, emptySet())?.toSet() ?: emptySet()

    fun setFlashAppSelected(packageName: String, selected: Boolean) {
        val updated = getFlashSelectedApps().toMutableSet()
        if (selected) {
            updated.add(packageName)
        } else {
            updated.remove(packageName)
        }
        prefs.edit().putStringSet(KEY_FLASH_SELECTED_APPS, updated).apply()
    }

    fun shouldFlashForPackage(packageName: String): Boolean {
        if (!isFlashEnabled()) return false
        return if (isFlashAllApps()) {
            true
        } else {
            getFlashSelectedApps().contains(packageName)
        }
    }

    companion object {
        const val PREFS_NAME = "jamask_prefs"
        const val KEY_BANNER_X = "banner_x"
        const val KEY_BANNER_Y = "banner_y"
        const val KEY_BANNER_SCALE = "banner_scale"
        const val KEY_BANNER_DURATION_MS = "banner_duration_ms"
        const val KEY_BANNER_THEME_MODE = "banner_theme_mode"

        const val MIN_BANNER_SCALE = 60
        const val MAX_BANNER_SCALE = 140
        const val DEFAULT_BANNER_SCALE = 100

        const val MIN_DURATION_MS = 1000L
        const val MAX_DURATION_MS = 10000L
        const val DURATION_STEP_MS = 500L
        const val DEFAULT_DURATION_MS = 3500L

        const val THEME_AUTO = 0
        const val THEME_LIGHT = 1
        const val THEME_DARK = 2

        private const val KEY_GLOBAL_APPLY_ALL = "global_apply_all"
        private const val KEY_GLOBAL_SOUND_URI = "global_sound_uri"
        private const val KEY_GLOBAL_SOUND_NAME = "global_sound_name"
        private const val KEY_APP_ENABLED_PREFIX = "app_enabled_"
        private const val KEY_APP_SOUND_URI_PREFIX = "app_sound_uri_"
        private const val KEY_APP_SOUND_NAME_PREFIX = "app_sound_name_"
        private const val KEY_FLASH_ENABLED = "flash_enabled"
        private const val KEY_FLASH_ALL_APPS = "flash_all_apps"
        private const val KEY_FLASH_SELECTED_APPS = "flash_selected_apps"
    }
}
