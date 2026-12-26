package com.isackdevs.jamask

import android.graphics.drawable.Drawable

data class AppInfo(
    val packageName: String,
    val appName: String,
    val icon: Drawable?,
    val isEnabled: Boolean,
    val soundUri: String?,
    val soundName: String?
)
