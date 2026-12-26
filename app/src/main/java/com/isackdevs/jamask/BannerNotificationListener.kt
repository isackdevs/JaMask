package com.isackdevs.jamask

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.os.BundleCompat
import java.util.Locale

class BannerNotificationListener : NotificationListenerService() {

    private lateinit var prefs: PrefsManager
    private lateinit var overlayManager: BannerOverlayManager
    private var activePlayer: MediaPlayer? = null
    private val playerLock = Any()

    private data class CallActionPair(
        val acceptIntent: PendingIntent?,
        val declineIntent: PendingIntent?,
        val callerName: String?,
        val callerAvatar: Drawable?
    )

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
        val flags = notification.flags
        val extras = notification.extras

        // Ignore duplicate group summary notifications.
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        // Check per-app toggle (enabled automatically for all apps unless user opted out).
        if (!prefs.isAppEnabled(pkg)) return

        // --- 1. Incoming Call Detection (must run BEFORE ongoing/foreground filters!) ---
        val isCallCategory = notification.category == Notification.CATEGORY_CALL
        val callType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            extras?.getInt(Notification.EXTRA_CALL_TYPE, -1) ?: -1
        } else {
            -1
        }

        // If a ringing call transitioned to active/ongoing or screening, dismiss the ringing banner.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (callType == Notification.CallStyle.CALL_TYPE_ONGOING ||
                callType == Notification.CallStyle.CALL_TYPE_SCREENING)
        ) {
            overlayManager.dismissCallByNotificationKey(sbn.key)
            return
        }

        val callActions = extractCallActions(notification, extras)
        val hasIncomingCallActions =
            callActions.acceptIntent != null && callActions.declineIntent != null

        val isIncomingCall = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                callType == Notification.CallStyle.CALL_TYPE_INCOMING -> true
            hasIncomingCallActions && (isCallCategory || sbn.isOngoing || (flags and Notification.FLAG_ONGOING_EVENT) != 0) -> true
            else -> false
        }

        val defaultX = dp(10)
        val defaultY = dp(48)
        val x = prefs.getBannerX(defaultX)
        val y = prefs.getBannerY(defaultY)
        val scalePercent = prefs.getBannerScale()
        val themeMode = prefs.getBannerThemeMode()
        val appLabel = resolveAppLabel(pkg)
        val appIcon = resolveAppIcon(pkg)

        if (isIncomingCall && hasIncomingCallActions) {
            val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?: extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()

            val title = callActions.callerName?.takeIf { it.isNotEmpty() }
                ?: rawTitle?.takeIf { it.isNotEmpty() }
                ?: appLabel
            val message = rawText?.takeIf { it.isNotEmpty() }
                ?: getString(R.string.incoming_call_fallback)

            val callerAvatar = callActions.callerAvatar ?: resolveSenderAvatar(notification)
            val mainIcon = callerAvatar ?: appIcon
            val badgeIcon = if (callerAvatar != null) appIcon else null

            overlayManager.showIncomingCallBanner(
                notificationKey = sbn.key,
                title = title,
                message = message,
                icon = mainIcon,
                appBadgeIcon = badgeIcon,
                x = x,
                y = y,
                scalePercent = scalePercent,
                themeMode = themeMode,
                sourcePackage = pkg,
                contentIntent = notification.contentIntent,
                acceptIntent = callActions.acceptIntent,
                declineIntent = callActions.declineIntent
            )
            return
        }

        // --- 2. Regular Notifications (ignore ongoing/persistent/foreground service items) ---
        if (sbn.isOngoing) return
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return

        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: notification.tickerText?.toString()?.trim()

        val title = if (!rawTitle.isNullOrEmpty()) rawTitle else appLabel
        val message = if (!rawText.isNullOrEmpty()) rawText else appLabel

        val senderAvatar = resolveSenderAvatar(notification)
        val mainIcon = senderAvatar ?: appIcon
        val badgeIcon = if (senderAvatar != null) appIcon else null
        val durationMs = prefs.getBannerDurationMs()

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

        val soundUriString = prefs.getEffectiveSoundUri(pkg)
        if (!soundUriString.isNullOrBlank()) {
            playCustomSound(soundUriString)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        overlayManager.dismissCallByNotificationKey(key)
    }

    private fun extractCallActions(notification: Notification, extras: Bundle?): CallActionPair {
        var acceptIntent: PendingIntent? = null
        var declineIntent: PendingIntent? = null
        var callerName: String? = null
        var callerAvatar: Drawable? = null

        // Android 12+ (API 31+) Notification.CallStyle extras
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && extras != null) {
            acceptIntent = BundleCompat.getParcelable(
                extras,
                Notification.EXTRA_ANSWER_INTENT,
                PendingIntent::class.java
            )
            declineIntent = BundleCompat.getParcelable(
                extras,
                Notification.EXTRA_DECLINE_INTENT,
                PendingIntent::class.java
            )
            val callerPerson = BundleCompat.getParcelable(
                extras,
                Notification.EXTRA_CALL_PERSON,
                Person::class.java
            )
            if (callerPerson != null) {
                callerName = callerPerson.name?.toString()?.trim()
                callerAvatar = try {
                    callerPerson.icon?.loadDrawable(applicationContext)
                } catch (_: Exception) {
                    null
                }
            }
        }

        // Universal fallback for WhatsApp, Telegram, Discord, Messenger, older Phone apps, etc.
        val actions = notification.actions
        if (actions != null) {
            for (action in actions) {
                val intent = action?.actionIntent ?: continue
                val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (label.isEmpty()) continue

                if (acceptIntent == null && ACCEPT_KEYWORDS.any { label.contains(it) }) {
                    acceptIntent = intent
                } else if (declineIntent == null && DECLINE_KEYWORDS.any { label.contains(it) }) {
                    declineIntent = intent
                }
            }
        }

        return CallActionPair(
            acceptIntent = acceptIntent,
            declineIntent = declineIntent,
            callerName = callerName,
            callerAvatar = callerAvatar
        )
    }

    private fun resolveSenderAvatar(notification: Notification): Drawable? {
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

        private val ACCEPT_KEYWORDS = listOf(
            "answer",
            "accept",
            "pick up",
            "pickup",
            "join call",
            "jawab",
            "terima",
            "angkat"
        )

        private val DECLINE_KEYWORDS = listOf(
            "decline",
            "reject",
            "dismiss",
            "ignore",
            "hang up",
            "hangup",
            "end call",
            "deny",
            "tolak",
            "putus",
            "tutup"
        )
    }
}
