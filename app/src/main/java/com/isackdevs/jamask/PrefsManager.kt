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

    fun isAppEnabled(packageName: String): Boolean =
        prefs.getBoolean(KEY_APP_ENABLED_PREFIX + packageName, false)

    fun setAppEnabled(packageName: String, enabled: Boolean) {
        prefs.edit()
            .putBoolean(KEY_APP_ENABLED_PREFIX + packageName, enabled)
            .apply()
    }

    fun getAppSoundUri(packageName: String): String? =
        prefs.getString(KEY_APP_SOUND_URI_PREFIX + packageName, null)

    fun getAppSoundName(packageName: String): String? =
        prefs.getString(KEY_APP_SOUND_NAME_PREFIX + packageName, null)

    fun setAppSound(packageName: String, uri: String, displayName: String) {
        prefs.edit()
            .putString(KEY_APP_SOUND_URI_PREFIX + packageName, uri)
            .putString(KEY_APP_SOUND_NAME_PREFIX + packageName, displayName)
            .apply()
    }

    fun clearAppSound(packageName: String) {
        prefs.edit()
            .remove(KEY_APP_SOUND_URI_PREFIX + packageName)
            .remove(KEY_APP_SOUND_NAME_PREFIX + packageName)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "jamask_prefs"
        const val KEY_BANNER_X = "banner_x"
        const val KEY_BANNER_Y = "banner_y"
        private const val KEY_APP_ENABLED_PREFIX = "app_enabled_"
        private const val KEY_APP_SOUND_URI_PREFIX = "app_sound_uri_"
        private const val KEY_APP_SOUND_NAME_PREFIX = "app_sound_name_"
    }
}
