package com.isackdevs.jamask

import android.app.Notification
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat

class BannerNotificationListener : NotificationListenerService() {

    private lateinit var prefs: PrefsManager
    private lateinit var overlayManager: BannerOverlayManager
    private var activePlayer: MediaPlayer? = null
    private val playerLock = Any()

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(applicationContext)
        overlayManager = BannerOverlayManager.getInstance(applicationContext)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notification = sbn.notification ?: return

        // Ignore ongoing, persistent, foreground service, and duplicate group summary notifications.
        if (sbn.isOngoing) return
        val flags = notification.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        // Check per-app toggle (falls back to Apply to All setting when no override exists).
        if (!prefs.isAppEnabled(pkg)) return

        val extras = notification.extras
        val appLabel = resolveAppLabel(pkg)
        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: notification.tickerText?.toString()?.trim()

        val title = if (!rawTitle.isNullOrEmpty()) rawTitle else appLabel
        val message = if (!rawText.isNullOrEmpty()) rawText else appLabel

        val appIcon = resolveAppIcon(pkg)
        val senderAvatar = resolveSenderAvatar(notification)
        val mainIcon = senderAvatar ?: appIcon
        val badgeIcon = if (senderAvatar != null) appIcon else null

        val defaultX = dp(10)
        val defaultY = dp(48)
        val x = prefs.getBannerX(defaultX)
        val y = prefs.getBannerY(defaultY)
        val scalePercent = prefs.getBannerScale()
        val themeMode = prefs.getBannerThemeMode()
        val durationMs = prefs.getBannerDurationMs()

        // Show adaptive frosted glass banner with pop-down animation and stacking.
        overlayManager.showNotificationBanner(
            title = title,
            message = message,
            icon = mainIcon,
            appBadgeIcon = badgeIcon,
            timeLabel = getString(R.string.preview_time),
            x = x,
            y = y,
            scalePercent = scalePercent,
            themeMode = themeMode,
            durationMs = durationMs,
            sourcePackage = pkg,
            contentIntent = notification.contentIntent
        )

        // Play custom sound immediately if configured (per-app or global Apply to All).
        val soundUriString = prefs.getEffectiveSoundUri(pkg)
        if (!soundUriString.isNullOrBlank()) {
            playCustomSound(soundUriString)
        }
    }

    private fun resolveSenderAvatar(notification: Notification): Drawable? {
        // 1. Try MessagingStyle latest sender icon (WhatsApp, Messages, Telegram, Discord, etc.)
        try {
            val messagingStyle = NotificationCompat.MessagingStyle
                .extractMessagingStyleFromNotification(notification)
            val senderIcon = messagingStyle?.messages?.lastOrNull()?.person?.icon
            if (senderIcon != null) {
                senderIcon.toIcon(applicationContext).loadDrawable(applicationContext)?.let {
                    return it
                }
            }
        } catch (_: Exception) {
            // Fall through to large icon
        }

        // 2. Try standard large icon (profile photo / sender thumbnail)
        try {
            val largeIcon = notification.getLargeIcon()
            if (largeIcon != null) {
                return largeIcon.loadDrawable(applicationContext)
            }
        } catch (_: Exception) {
            // Ignore and fall back to app icon
        }

        return null
    }

    private fun playCustomSound(uriString: String) {
        val uri = try {
            Uri.parse(uriString)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid sound URI: $uriString", e)
            return
        }

        val player = MediaPlayer()
        synchronized(playerLock) {
            releasePlayerLocked(activePlayer)
            activePlayer = player
        }

        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            player.setDataSource(applicationContext, uri)
            player.setOnPreparedListener { mp ->
                try {
                    mp.start()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to start MediaPlayer", e)
                    releasePlayerSafely(mp)
                }
            }
            player.setOnCompletionListener { mp ->
                releasePlayerSafely(mp)
            }
            player.setOnErrorListener { mp, what, extra ->
                Log.w(TAG, "MediaPlayer error what=$what extra=$extra for uri=$uriString")
                releasePlayerSafely(mp)
                true
            }
            player.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to prepare custom sound: $uriString", e)
            releasePlayerSafely(player)
        }
    }

    private fun releasePlayerSafely(player: MediaPlayer) {
        synchronized(playerLock) {
            if (activePlayer === player) {
                activePlayer = null
            }
            releasePlayerLocked(player)
        }
    }

    private fun releasePlayerLocked(player: MediaPlayer?) {
        if (player == null) return
        try {
            if (player.isPlaying) {
                player.stop()
            }
        } catch (_: IllegalStateException) {
            // Ignored
        }
        try {
            player.release()
        } catch (_: Exception) {
            // Ignored
        }
    }

    override fun onDestroy() {
        synchronized(playerLock) {
            releasePlayerLocked(activePlayer)
            activePlayer = null
        }
        super.onDestroy()
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        }
    }

    private fun resolveAppIcon(pkg: String): Drawable? = try {
        packageManager.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "BannerNotifListener"
    }
}
