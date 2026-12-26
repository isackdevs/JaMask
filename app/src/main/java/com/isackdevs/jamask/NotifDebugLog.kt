package com.isackdevs.jamask

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight in-memory ring buffer recording recent notifications and call-detection
 * decisions so users can inspect or copy diagnostics without needing ADB/logcat.
 */
object NotifDebugLog {

    private const val MAX_ENTRIES = 25
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(
        pkg: String,
        decision: String,
        details: String
    ) {
        val timestamp = synchronized(lock) { timeFormat.format(Date()) }
        val line = "[$timestamp] $decision | $pkg\n  $details"
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
    }

    fun getFormattedLog(): String {
        synchronized(lock) {
            if (entries.isEmpty()) {
                return "No notifications captured yet.\n\nReceive a call or message (while JaMask Notification Access is granted), then reopen this log."
            }
            return entries.reversed().joinToString("\n\n")
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }
}
