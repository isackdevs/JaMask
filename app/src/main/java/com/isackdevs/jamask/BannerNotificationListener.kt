package com.isackdevs.jamask

import android.app.Notification
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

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

        // Check per-app toggle state.
        if (!prefs.isAppEnabled(pkg)) return

        val extras = notification.extras
        val appLabel = resolveAppLabel(pkg)
        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: notification.tickerText?.toString()?.trim()

        val title = if (!rawTitle.isNullOrEmpty()) rawTitle else appLabel
        val message = if (!rawText.isNullOrEmpty()) rawText else appLabel
        val icon = resolveAppIcon(pkg)

        val defaultX = dp(16)
        val defaultY = dp(48)
        val x = prefs.getBannerX(defaultX)
        val y = prefs.getBannerY(defaultY)

        // Show custom floating banner overlay.
        overlayManager.showNotificationBanner(
            title = title,
            message = message,
            icon = icon,
            x = x,
            y = y,
            sourcePackage = pkg,
            contentIntent = notification.contentIntent
        )

        // Play custom sound immediately if configured for this app.
        val soundUriString = prefs.getAppSoundUri(pkg)
        if (!soundUriString.isNullOrBlank()) {
            playCustomSound(soundUriString)
        }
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

    private fun resolveAppIcon(pkg: String) = try {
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
