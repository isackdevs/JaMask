package com.isackdevs.jamask

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.AudioManager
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
    private lateinit var callStateMonitor: CallStateMonitor
    private var audioManager: AudioManager? = null
    private var activePlayer: MediaPlayer? = null
    private val playerLock = Any()

    private data class CallActionPair(
        val acceptIntent: PendingIntent?,
        val declineIntent: PendingIntent?,
        val declineWasExplicitHangup: Boolean,
        val declineWasIncomingReject: Boolean,
        val callerName: String?,
        val callerAvatar: Drawable?,
        val actionLabels: List<String>
    )

    private data class AlarmActionPair(
        val snoozeIntent: PendingIntent?,
        val stopIntent: PendingIntent?,
        val actionLabels: List<String>
    )

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(applicationContext)
        overlayManager = BannerOverlayManager.getInstance(applicationContext)
        callStateMonitor = CallStateMonitor.getInstance(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        callStateMonitor.startIfPermitted()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        callStateMonitor.startIfPermitted()
        NotifDebugLog.log(packageName, "LISTENER_CONNECTED", "NotificationListenerService bound & ready")
    }

    override fun onListenerDisconnected() {
        isConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        handleNotificationPosted(sbn, null)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        handleNotificationPosted(sbn, rankingMap)
    }

    private fun handleNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notification = sbn.notification ?: return
        val flags = notification.flags
        val extras = notification.extras

        val category = notification.category ?: "none"
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notification.channelId.orEmpty()
        } else {
            ""
        }

        // Resolve human-readable channel name from RankingMap (catches numeric channel IDs like MBWhatsApp's ch=22!)
        val channelName = resolveChannelName(sbn.key, rankingMap)

        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            ?: notification.tickerText?.toString()?.trim()

        val isMissedCall = category == NotificationCompat.CATEGORY_MISSED_CALL
        val isCallCategory = category == Notification.CATEGORY_CALL
        val isGroupSummary = (flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val hasFullScreenIntent = notification.fullScreenIntent != null
        val hasCustomView = @Suppress("DEPRECATION") (
            notification.contentView != null || notification.bigContentView != null
            )
        val isOngoing = sbn.isOngoing ||
            (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        val showChronometer = extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) == true
        val callAudioActive = isCallAudioActive()

        val callType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            extras?.getInt(Notification.EXTRA_CALL_TYPE, -1) ?: -1
        } else {
            -1
        }

        val combinedTextLower = listOfNotNull(
            rawTitle,
            rawText,
            extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            notification.tickerText?.toString()
        ).joinToString(" ").lowercase(Locale.ROOT)

        val channelInfoLower = "$channelId $channelName".lowercase(Locale.ROOT)
        val channelLooksLikeCall = CALL_CHANNEL_KEYWORDS.any { channelInfoLower.contains(it) }
        val textLooksLikeIncomingCall = INCOMING_TEXT_KEYWORDS.any { combinedTextLower.contains(it) }
        val isKnownNoiseTitle = rawTitle.equals("Call Information", ignoreCase = true) ||
            rawTitle.equals("Checking for new messages", ignoreCase = true)

        val diagSummary = "cat=$category ch=$channelId chName=$channelName ong=$isOngoing " +
            "grp=$isGroupSummary fs=$hasFullScreenIntent rv=$hasCustomView chrono=$showChronometer " +
            "callType=$callType audio=$callAudioActive title=${rawTitle.orEmpty()} text=${rawText.orEmpty()}"

        // Ignore duplicate group summary notifications (but log non-system ones for debugging!).
        if (isGroupSummary) {
            if (!isSystemNoisePackage(pkg)) {
                NotifDebugLog.log(pkg, "SKIP_GROUP_SUMMARY", diagSummary)
            }
            return
        }

        val appEnabled = prefs.isAppEnabled(pkg)
        if (!appEnabled) {
            if (!isSystemNoisePackage(pkg)) {
                NotifDebugLog.log(pkg, "SKIP_DISABLED", diagSummary)
            }
            return
        }

        val defaultX = dp(10)
        val defaultY = dp(48)
        val x = prefs.getBannerX(defaultX)
        val y = prefs.getBannerY(defaultY)
        val scalePercent = prefs.getBannerScale()
        val themeMode = prefs.getBannerThemeMode()
        val appLabel = resolveAppLabel(pkg)
        val appIcon = resolveAppIcon(pkg)

        // --- 0. Alarm / Timer Detection (runs BEFORE call detection so alarms never show phone icons!) ---
        val isAlarmCategory = category == Notification.CATEGORY_ALARM
        val channelLooksLikeAlarm = ALARM_CHANNEL_KEYWORDS.any { channelInfoLower.contains(it) }
        val textLooksLikeAlarm = ALARM_TEXT_KEYWORDS.any { combinedTextLower.contains(it) }
        val isAlarmNotification = !isMissedCall &&
            !isCallCategory &&
            callType == -1 &&
            (isAlarmCategory ||
                (channelLooksLikeAlarm && (isOngoing || hasFullScreenIntent)) ||
                (textLooksLikeAlarm && hasFullScreenIntent))

        if (isAlarmNotification) {
            stopActivePlayer()

            val alarmActions = extractAlarmActions(notification)
            val title = rawTitle?.takeIf { it.isNotEmpty() } ?: appLabel
            val message = rawText?.takeIf { it.isNotEmpty() }
                ?: getString(R.string.alarm_fallback_message)
            val alarmIcon = resolveSenderAvatar(notification) ?: appIcon
            val openIntent = notification.contentIntent ?: notification.fullScreenIntent

            NotifDebugLog.log(
                pkg,
                "SHOWN_ALARM",
                "$diagSummary snooze=${alarmActions.snoozeIntent != null} " +
                    "stop=${alarmActions.stopIntent != null} acts=${alarmActions.actionLabels}"
            )

            overlayManager.showAlarmBanner(
                notificationKey = sbn.key,
                title = title,
                message = message,
                icon = alarmIcon,
                appBadgeIcon = null,
                x = x,
                y = y,
                scalePercent = scalePercent,
                themeMode = themeMode,
                sourcePackage = pkg,
                contentIntent = openIntent,
                snoozeIntent = alarmActions.snoozeIntent,
                stopIntent = alarmActions.stopIntent
            )
            FlashAlertManager.getInstance(this).triggerForPackage(pkg)
            return
        }

        // --- 1. Call Detection (runs BEFORE ongoing/foreground filters!) ---
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (callType == Notification.CallStyle.CALL_TYPE_ONGOING ||
                callType == Notification.CallStyle.CALL_TYPE_SCREENING)
        ) {
            NotifDebugLog.log(pkg, "DISMISS_CALL_ONGOING", diagSummary)
            overlayManager.dismissCallByNotificationKey(sbn.key)
            return
        }

        val callActions = if (!isMissedCall) {
            extractCallActions(
                notification = notification,
                extras = extras,
                looksLikeCall = isCallCategory || channelLooksLikeCall || textLooksLikeIncomingCall || callType != -1
            )
        } else {
            null
        }

        val hasAnyCallAction = callActions != null &&
            (callActions.acceptIntent != null || callActions.declineIntent != null)
        val hasBothCallActions = callActions != null &&
            callActions.acceptIntent != null && callActions.declineIntent != null

        // Active ongoing call timer (already answered): chronometer running, or single hang-up button
        // WITHOUT fullScreenIntent / incoming text / reject keyword.
        val isActiveOngoingCallOnly = !isMissedCall &&
            (isCallCategory || callType != -1 || channelLooksLikeCall) &&
            isOngoing &&
            (showChronometer || (
                callActions?.acceptIntent == null &&
                    callActions?.declineWasExplicitHangup == true &&
                    !callActions.declineWasIncomingReject &&
                    !hasFullScreenIntent &&
                    !textLooksLikeIncomingCall
                ))

        if (isActiveOngoingCallOnly) {
            NotifDebugLog.log(
                pkg,
                "SKIP_ACTIVE_CALL",
                "$diagSummary acts=${callActions?.actionLabels}"
            )
            overlayManager.dismissCallByNotificationKey(sbn.key)
            return
        }

        // Broad incoming call detection (works for standard Phone, WhatsApp, MBWhatsApp,
        // Instagram, Telegram, Messenger, Discord, etc.)
        val isIncomingCall = !isMissedCall && !isKnownNoiseTitle && when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                callType == Notification.CallStyle.CALL_TYPE_INCOMING -> true
            isCallCategory && (isOngoing || hasFullScreenIntent || hasAnyCallAction || textLooksLikeIncomingCall || hasCustomView) -> true
            hasBothCallActions -> true
            textLooksLikeIncomingCall && (isOngoing || hasFullScreenIntent || hasAnyCallAction || channelLooksLikeCall || hasCustomView) -> true
            channelLooksLikeCall && isOngoing && (hasFullScreenIntent || hasAnyCallAction || hasCustomView || callAudioActive) -> true
            hasFullScreenIntent && isOngoing && (hasAnyCallAction || hasCustomView || callAudioActive) -> true
            else -> false
        }

        // Prevent double ringtones on ANY call-related alert or while the device is ringing.
        val isCallRelated = !isMissedCall && (
            isIncomingCall ||
                isCallCategory ||
                callType != -1 ||
                hasFullScreenIntent ||
                hasAnyCallAction ||
                channelLooksLikeCall ||
                textLooksLikeIncomingCall ||
                isKnownNoiseTitle ||
                callAudioActive
            )

        if (isIncomingCall && callActions != null) {
            // Stop any custom notification sound immediately when a call rings.
            stopActivePlayer()

            val title = callActions.callerName?.takeIf { it.isNotEmpty() }
                ?: rawTitle?.takeIf { it.isNotEmpty() }
                ?: appLabel
            val message = rawText?.takeIf { it.isNotEmpty() }
                ?: getString(R.string.incoming_call_fallback)

            val callerAvatar = callActions.callerAvatar ?: resolveSenderAvatar(notification)
            val mainIcon = callerAvatar ?: appIcon
            val badgeIcon = if (callerAvatar != null) appIcon else null

            // Fallback to fullScreenIntent if contentIntent is missing so Accept always opens the call screen.
            val openIntent = notification.contentIntent ?: notification.fullScreenIntent

            val details = "$diagSummary acc=${callActions.acceptIntent != null} " +
                "dec=${callActions.declineIntent != null} acts=${callActions.actionLabels}"
            Log.d(TAG, "SHOWN_CALL | $pkg | $details")
            NotifDebugLog.log(pkg, "SHOWN_CALL", details)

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
                contentIntent = openIntent,
                acceptIntent = callActions.acceptIntent,
                declineIntent = callActions.declineIntent
            )
            FlashAlertManager.getInstance(this).triggerForPackage(pkg)
            return
        }

        // Ignore WhatsApp/MBWhatsApp dummy foreground cleanup pings like "Call Information"
        if (isKnownNoiseTitle) {
            NotifDebugLog.log(pkg, "SKIP_NOISE", "$diagSummary acts=${callActions?.actionLabels}")
            return
        }

        // --- 2. Regular Notifications (ignore ongoing/persistent/foreground service items) ---
        if (isOngoing) {
            if (!isSystemNoisePackage(pkg)) {
                NotifDebugLog.log(pkg, "SKIP_ONGOING", "$diagSummary acts=${callActions?.actionLabels}")
            }
            return
        }

        val title = if (!rawTitle.isNullOrEmpty()) rawTitle else appLabel
        val message = if (!rawText.isNullOrEmpty()) rawText else appLabel

        // Suppress repeated system battery/data warnings (show once) and shadow-ban spam bursts (7x -> 10s).
        when (val decision = NotificationSpamGuard.checkAndRecord(
            pkg = pkg,
            category = category,
            channelInfoLower = channelInfoLower,
            title = title,
            combinedTextLower = combinedTextLower
        )) {
            is NotificationSpamGuard.Decision.SuppressSystemWarningOnce -> {
                NotifDebugLog.log(pkg, "SKIP_WARNING_ONCE", "type=${decision.warningType} $diagSummary")
                return
            }
            is NotificationSpamGuard.Decision.SuppressShadowBanned -> {
                NotifDebugLog.log(pkg, "SKIP_SHADOWBAN", "rem=${decision.remainingMs}ms $diagSummary")
                return
            }
            NotificationSpamGuard.Decision.Allow -> Unit
        }

        val senderAvatar = resolveSenderAvatar(notification)
        val mainIcon = senderAvatar ?: appIcon
        val badgeIcon = if (senderAvatar != null) appIcon else null
        val durationMs = prefs.getBannerDurationMs()

        NotifDebugLog.log(
            pkg,
            if (isCallRelated) "SHOWN_NO_SOUND" else "SHOWN_NORMAL",
            "$diagSummary acts=${callActions?.actionLabels}"
        )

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

        // NEVER play a custom notification sound for any call-related alert or while the phone is ringing.
        if (!isCallRelated) {
            val soundUriString = prefs.getEffectiveSoundUri(pkg)
            if (!soundUriString.isNullOrBlank()) {
                playCustomSound(soundUriString)
            }
        }
        FlashAlertManager.getInstance(this).triggerForPackage(pkg)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        overlayManager.dismissCallByNotificationKey(key)
    }

    private fun resolveChannelName(key: String?, rankingMap: RankingMap?): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || key == null || rankingMap == null) {
            return ""
        }
        return try {
            val ranking = Ranking()
            if (rankingMap.getRanking(key, ranking)) {
                ranking.channel?.name?.toString().orEmpty()
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun isSystemNoisePackage(pkg: String): Boolean =
        pkg == "android" || pkg == "com.android.systemui"

    private fun isCallAudioActive(): Boolean {
        val mode = try {
            audioManager?.mode ?: AudioManager.MODE_NORMAL
        } catch (_: Exception) {
            AudioManager.MODE_NORMAL
        }
        return mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
    }

    private fun extractAlarmActions(notification: Notification): AlarmActionPair {
        var snoozeIntent: PendingIntent? = null
        var stopIntent: PendingIntent? = null

        val allActions = ArrayList<Pair<String, PendingIntent>>()
        val seenIntents = HashSet<PendingIntent>()

        notification.actions?.forEach { action ->
            val intent = action?.actionIntent ?: return@forEach
            if (seenIntents.add(intent)) {
                val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                allActions.add(label to intent)
            }
        }
        try {
            NotificationCompat.WearableExtender(notification).actions.forEach { action ->
                val intent = action.actionIntent ?: return@forEach
                if (seenIntents.add(intent)) {
                    val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                    allActions.add(label to intent)
                }
            }
        } catch (_: Exception) {
            // Ignore extender errors
        }

        var matchedSnoozeIdx = -1
        var matchedStopIdx = -1

        for (i in allActions.indices) {
            val (label, intent) = allActions[i]
            if (label.isEmpty()) continue
            if (snoozeIntent == null && ALARM_SNOOZE_KEYWORDS.any { label.contains(it) }) {
                snoozeIntent = intent
                matchedSnoozeIdx = i
            } else if (stopIntent == null && ALARM_STOP_KEYWORDS.any { label.contains(it) }) {
                stopIntent = intent
                matchedStopIdx = i
            }
        }

        // Pair sibling action if an alarm has exactly 2 buttons and only 1 (or 0) matched keywords.
        if (allActions.size == 2) {
            if (snoozeIntent == null && stopIntent != null && matchedStopIdx in 0..1) {
                snoozeIntent = allActions[1 - matchedStopIdx].second
            } else if (stopIntent == null && snoozeIntent != null && matchedSnoozeIdx in 0..1) {
                stopIntent = allActions[1 - matchedSnoozeIdx].second
            } else if (snoozeIntent == null && stopIntent == null) {
                snoozeIntent = allActions[0].second
                stopIntent = allActions[1].second
            }
        } else if (allActions.size == 1 && snoozeIntent == null && stopIntent == null) {
            stopIntent = allActions[0].second
        }

        return AlarmActionPair(
            snoozeIntent = snoozeIntent,
            stopIntent = stopIntent,
            actionLabels = allActions.map { it.first.ifEmpty { "<empty>" } }
        )
    }

    private fun extractCallActions(
        notification: Notification,
        extras: Bundle?,
        looksLikeCall: Boolean
    ): CallActionPair {
        var acceptIntent: PendingIntent? = null
        var declineIntent: PendingIntent? = null
        var declineWasExplicitHangup = false
        var declineWasIncomingReject = false
        var callerName: String? = null
        var callerAvatar: Drawable? = null

        // 1. Android 12+ (API 31+) Notification.CallStyle extras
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
            if (declineIntent != null) {
                declineWasIncomingReject = true
            }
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

        // 2. Collect standard + wearable actions (deduped by PendingIntent)
        val allActions = ArrayList<Pair<String, PendingIntent>>()
        val seenIntents = HashSet<PendingIntent>()

        notification.actions?.forEach { action ->
            val intent = action?.actionIntent ?: return@forEach
            if (seenIntents.add(intent)) {
                val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                allActions.add(label to intent)
            }
        }
        try {
            NotificationCompat.WearableExtender(notification).actions.forEach { action ->
                val intent = action.actionIntent ?: return@forEach
                if (seenIntents.add(intent)) {
                    val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                    allActions.add(label to intent)
                }
            }
        } catch (_: Exception) {
            // Ignore extender errors
        }

        // 3. Keyword match across actions (English + Malay)
        var matchedAcceptIdx = -1
        var matchedDeclineIdx = -1

        for (i in allActions.indices) {
            val (label, intent) = allActions[i]
            if (label.isEmpty()) continue

            if (acceptIntent == null && ACCEPT_KEYWORDS.any { label.contains(it) }) {
                acceptIntent = intent
                matchedAcceptIdx = i
            } else if (declineIntent == null) {
                val isReject = INCOMING_REJECT_KEYWORDS.any { label.contains(it) }
                val isHangup = HANGUP_KEYWORDS.any { label.contains(it) }
                if (isReject || isHangup) {
                    declineIntent = intent
                    matchedDeclineIdx = i
                    if (isReject) declineWasIncomingReject = true
                    if (isHangup) declineWasExplicitHangup = true
                }
            }
        }

        // 4. Smart sibling pairing when exactly 2 actions exist on a call notification
        if (looksLikeCall && allActions.size == 2) {
            if (acceptIntent == null && declineIntent != null && matchedDeclineIdx in 0..1) {
                acceptIntent = allActions[1 - matchedDeclineIdx].second
            } else if (declineIntent == null && acceptIntent != null && matchedAcceptIdx in 0..1) {
                declineIntent = allActions[1 - matchedAcceptIdx].second
                declineWasIncomingReject = true
            } else if (acceptIntent == null && declineIntent == null) {
                declineIntent = allActions[0].second
                acceptIntent = allActions[1].second
                declineWasIncomingReject = true
            }
        }

        return CallActionPair(
            acceptIntent = acceptIntent,
            declineIntent = declineIntent,
            declineWasExplicitHangup = declineWasExplicitHangup,
            declineWasIncomingReject = declineWasIncomingReject,
            callerName = callerName,
            callerAvatar = callerAvatar,
            actionLabels = allActions.map { it.first.ifEmpty { "<empty>" } }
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
                    if (!isCallAudioActive()) {
                        mp.start()
                    } else {
                        releasePlayerSafely(mp)
                    }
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

    private fun stopActivePlayer() {
        synchronized(playerLock) {
            releasePlayerLocked(activePlayer)
            activePlayer = null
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
        isConnected = false
        callStateMonitor.stop()
        stopActivePlayer()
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

        @Volatile
        var isConnected: Boolean = false
            private set

        private val ALARM_CHANNEL_KEYWORDS = listOf(
            "alarm",
            "timer",
            "penggera"
        )

        private val ALARM_TEXT_KEYWORDS = listOf(
            "swipe to stop",
            "alarm",
            "snooze",
            "penggera"
        )

        private val ALARM_SNOOZE_KEYWORDS = listOf(
            "snooze",
            "tunda",
            "later",
            "sleep",
            "5 min",
            "10 min"
        )

        private val ALARM_STOP_KEYWORDS = listOf(
            "dismiss",
            "stop",
            "turn off",
            "switch off",
            "end",
            "cancel",
            "clear",
            "henti",
            "matikan",
            "tutup",
            "batal"
        )

        private val CALL_CHANNEL_KEYWORDS = listOf(
            "call",
            "voip",
            "ring",
            "panggilan"
        )

        private val INCOMING_TEXT_KEYWORDS = listOf(
            "incoming",
            "is calling",
            "calling you",
            "ringing",
            "voice call",
            "video call",
            "audio call",
            "panggilan masuk",
            "panggilan suara",
            "panggilan video",
            "panggilan audio",
            "sedang memanggil",
            "panggilan"
        )

        private val ACCEPT_KEYWORDS = listOf(
            "answer",
            "accept",
            "pick up",
            "pickup",
            "join call",
            "join",
            "connect",
            "receive",
            "jawab",
            "terima",
            "angkat"
        )

        private val INCOMING_REJECT_KEYWORDS = listOf(
            "decline",
            "reject",
            "dismiss",
            "ignore",
            "deny",
            "refuse",
            "tolak"
        )

        private val HANGUP_KEYWORDS = listOf(
            "hang up",
            "hangup",
            "end call",
            "end",
            "leave",
            "cancel",
            "putus",
            "tutup",
            "batal"
        )
    }
}
