package com.isackdevs.jamask

import android.app.Notification
import android.os.SystemClock
import java.util.Locale

/**
 * Prevents noisy system warning loops and notification spam bursts:
 * 1. System battery/power-saving warnings and mobile data warnings show only ONCE
 *    per cooldown window (even as battery percentage ticks down 20% -> 19% -> 18%...).
 * 2. If the same notification shows 7 times in a row without stopping (<= 15s between posts),
 *    it is temporarily shadow-banned for 10 seconds.
 */
object NotificationSpamGuard {

    sealed class Decision {
        data object Allow : Decision()
        data class SuppressSystemWarningOnce(val warningType: String) : Decision()
        data class SuppressShadowBanned(val key: String, val remainingMs: Long) : Decision()
    }

    private const val BATTERY_WARNING_COOLDOWN_MS = 2L * 60L * 60L * 1000L // 2 hours
    private const val DATA_WARNING_COOLDOWN_MS = 6L * 60L * 60L * 1000L // 6 hours
    private const val STREAK_GAP_RESET_MS = 15_000L // 15s pause resets consecutive streak
    private const val SHADOW_BAN_THRESHOLD = 7
    private const val SHADOW_BAN_DURATION_MS = 10_000L // 10 seconds

    private val DIGIT_RUN_REGEX = Regex("\\d+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val SYSTEM_WARNING_EXACT_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.providers.telephony",
        "com.google.android.apps.turbo",
        "com.samsung.android.lool",
        "com.samsung.android.sm_cn"
    )

    private val SYSTEM_WARNING_PREFIXES = listOf(
        "com.android.systemui",
        "com.samsung.android.",
        "com.miui.",
        "com.xiaomi.",
        "com.coloros.",
        "com.oplus.",
        "com.huawei.",
        "com.vivo.",
        "com.oneplus.",
        "com.nothing."
    )

    private val BATTERY_WARNING_KEYWORDS = listOf(
        "power saving",
        "power-saving",
        "battery saver",
        "low battery",
        "battery low",
        "battery at ",
        "battery level",
        "remaining battery",
        "battery is low",
        "battery running low",
        "turn on power saving",
        "bateri lemah",
        "jimat bateri",
        "penjimatan bateri"
    )

    private val DATA_WARNING_KEYWORDS = listOf(
        "data warning",
        "mobile data warning",
        "data usage warning",
        "data limit",
        "data usage",
        "warning about data",
        "data used",
        "amaran data",
        "had data",
        "penggunaan data"
    )

    // Keyed by warningType -> elapsedRealtime when last allowed
    private val lastSystemWarningShownAt = HashMap<String, Long>()

    // Keyed by streakKey -> elapsedRealtime when shadow-ban expires
    private val shadowBannedUntil = HashMap<String, Long>()

    private var lastStreakKey: String? = null
    private var lastStreakShownAt: Long = 0L
    private var streakCount: Int = 0

    @Synchronized
    fun checkAndRecord(
        pkg: String,
        category: String,
        channelInfoLower: String,
        title: String,
        combinedTextLower: String
    ): Decision {
        val now = SystemClock.elapsedRealtime()

        // Clean up any expired shadow-bans lazily.
        shadowBannedUntil.entries.removeAll { it.value <= now }

        // --- Rule 1: System battery / data warnings show only once ---
        val warningType = classifySystemWarning(pkg, category, channelInfoLower, combinedTextLower)
        if (warningType != null) {
            val cooldown = if (warningType == TYPE_DATA_WARNING) {
                DATA_WARNING_COOLDOWN_MS
            } else {
                BATTERY_WARNING_COOLDOWN_MS
            }
            val lastShown = lastSystemWarningShownAt[warningType]
            if (lastShown != null && (now - lastShown) < cooldown) {
                return Decision.SuppressSystemWarningOnce(warningType)
            }
            lastSystemWarningShownAt[warningType] = now
            return Decision.Allow
        }

        // --- Rule 2: Shadow-ban repeating notification after 7x in a row for 10s ---
        val normalizedTitle = normalize(title)
        val streakKey = "$pkg|$normalizedTitle"

        val bannedUntil = shadowBannedUntil[streakKey]
        if (bannedUntil != null && now < bannedUntil) {
            return Decision.SuppressShadowBanned(streakKey, bannedUntil - now)
        }

        if (streakKey == lastStreakKey && (now - lastStreakShownAt) <= STREAK_GAP_RESET_MS) {
            streakCount += 1
        } else {
            lastStreakKey = streakKey
            streakCount = 1
        }
        lastStreakShownAt = now

        if (streakCount >= SHADOW_BAN_THRESHOLD) {
            shadowBannedUntil[streakKey] = now + SHADOW_BAN_DURATION_MS
            // Reset streak so once the 10s shadow-ban lifts it starts fresh.
            lastStreakKey = null
            streakCount = 0
        }

        return Decision.Allow
    }

    private fun classifySystemWarning(
        pkg: String,
        category: String,
        channelInfoLower: String,
        combinedTextLower: String
    ): String? {
        val isSystemPkg = isSystemWarningPackage(pkg) || category == Notification.CATEGORY_SYSTEM
        if (!isSystemPkg) return null

        val searchable = "$channelInfoLower $combinedTextLower"
        return when {
            DATA_WARNING_KEYWORDS.any { searchable.contains(it) } -> TYPE_DATA_WARNING
            BATTERY_WARNING_KEYWORDS.any { searchable.contains(it) } -> TYPE_BATTERY_WARNING
            else -> null
        }
    }

    private fun isSystemWarningPackage(pkg: String): Boolean {
        if (SYSTEM_WARNING_EXACT_PACKAGES.contains(pkg)) return true
        return SYSTEM_WARNING_PREFIXES.any { pkg.startsWith(it) }
    }

    private fun normalize(text: String): String =
        text.trim()
            .lowercase(Locale.ROOT)
            .replace(DIGIT_RUN_REGEX, "#")
            .replace(WHITESPACE_REGEX, " ")

    private const val TYPE_BATTERY_WARNING = "battery_warning"
    private const val TYPE_DATA_WARNING = "data_warning"
}
