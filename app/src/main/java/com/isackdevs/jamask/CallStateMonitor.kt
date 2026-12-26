package com.isackdevs.jamask

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat

/**
 * Monitors carrier/SIM call state directly via TelephonyManager so incoming call banners
 * appear with working Accept/Decline buttons even if the status bar is disabled (e.g. OwnDroid)
 * or the dialer uses a non-standard notification.
 */
class CallStateMonitor private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = PrefsManager(appContext)
    private val overlayManager = BannerOverlayManager.getInstance(appContext)
    private val telephonyManager =
        appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val telecomManager =
        appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager

    private var isRegistered = false
    private var api31Callback: Any? = null

    @Suppress("DEPRECATION")
    private var legacyListener: PhoneStateListener? = null

    fun hasReadPhoneState(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

    fun hasAnswerPhoneCalls(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED

    fun startIfPermitted() {
        if (isRegistered) return
        val tm = telephonyManager ?: return
        if (!hasReadPhoneState()) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val callback = Api31CallStateCallback { state -> onCallStateChanged(state) }
                tm.registerTelephonyCallback(ContextCompat.getMainExecutor(appContext), callback)
                api31Callback = callback
                isRegistered = true
            } else {
                registerLegacyListener(tm)
            }
            Log.d(TAG, "CallStateMonitor registered")
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission to register CallStateMonitor", e)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register CallStateMonitor", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun registerLegacyListener(tm: TelephonyManager) {
        val listener = object : PhoneStateListener() {
            @Deprecated("Deprecated in Java")
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                this@CallStateMonitor.onCallStateChanged(state)
            }
        }
        tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
        legacyListener = listener
        isRegistered = true
    }

    fun stop() {
        if (!isRegistered) return
        val tm = telephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = api31Callback as? TelephonyCallback
                if (cb != null) {
                    tm.unregisterTelephonyCallback(cb)
                }
                api31Callback = null
            } else {
                unregisterLegacyListener(tm)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister CallStateMonitor", e)
        } finally {
            isRegistered = false
        }
    }

    @Suppress("DEPRECATION")
    private fun unregisterLegacyListener(tm: TelephonyManager) {
        legacyListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
        legacyListener = null
    }

    private fun onCallStateChanged(state: Int) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> showSimIncomingCallBanner()
            TelephonyManager.CALL_STATE_OFFHOOK,
            TelephonyManager.CALL_STATE_IDLE -> {
                overlayManager.dismissCallByNotificationKey(SIM_CALL_KEY)
                val dialerPkg = try {
                    telecomManager?.defaultDialerPackage
                } catch (_: Exception) {
                    null
                }
                overlayManager.dismissCallsFromPackage(dialerPkg)
            }
        }
    }

    private fun showSimIncomingCallBanner() {
        if (!overlayManager.canDrawOverlays()) return
        if (overlayManager.hasActiveCallBanner()) return

        val x = prefs.getBannerX(dp(10))
        val y = prefs.getBannerY(dp(48))
        val scale = prefs.getBannerScale()
        val theme = prefs.getBannerThemeMode()
        val defaultDialerPkg = try {
            telecomManager?.defaultDialerPackage
        } catch (_: Exception) {
            null
        }
        val dialerIcon = defaultDialerPkg?.let { pkg ->
            try {
                appContext.packageManager.getApplicationIcon(pkg)
            } catch (_: Exception) {
                null
            }
        } ?: ContextCompat.getDrawable(appContext, R.mipmap.ic_launcher_round)

        overlayManager.showIncomingCallBanner(
            notificationKey = SIM_CALL_KEY,
            title = appContext.getString(R.string.incoming_call_fallback),
            message = appContext.getString(R.string.test_call_message),
            icon = dialerIcon,
            appBadgeIcon = null,
            x = x,
            y = y,
            scalePercent = scale,
            themeMode = theme,
            sourcePackage = defaultDialerPkg,
            contentIntent = null,
            acceptIntent = null,
            declineIntent = null,
            acceptFallback = { acceptRingingCall() },
            declineFallback = { endRingingCall() }
        )
    }

    @SuppressLint("MissingPermission")
    private fun acceptRingingCall() {
        if (!hasAnswerPhoneCalls()) {
            openDefaultDialer()
            return
        }
        try {
            @Suppress("DEPRECATION")
            telecomManager?.acceptRingingCall()
        } catch (e: Exception) {
            Log.w(TAG, "acceptRingingCall failed; opening dialer", e)
            openDefaultDialer()
        }
    }

    @SuppressLint("MissingPermission")
    private fun endRingingCall() {
        if (!hasAnswerPhoneCalls()) {
            openDefaultDialer()
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                telecomManager?.endCall()
            } else {
                openDefaultDialer()
            }
        } catch (e: Exception) {
            Log.w(TAG, "endCall failed", e)
        }
    }

    private fun openDefaultDialer() {
        val pkg = try {
            telecomManager?.defaultDialerPackage
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val launch = appContext.packageManager.getLaunchIntentForPackage(pkg) ?: return
            launch.addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            appContext.startActivity(launch)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open dialer $pkg", e)
        }
    }

    private fun dp(value: Int): Int =
        (value * appContext.resources.displayMetrics.density).toInt()

    @RequiresApi(Build.VERSION_CODES.S)
    private class Api31CallStateCallback(
        private val listener: (Int) -> Unit
    ) : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            listener(state)
        }
    }

    companion object {
        private const val TAG = "CallStateMonitor"
        const val SIM_CALL_KEY = "jamask_sim_call"

        @Volatile
        private var instance: CallStateMonitor? = null

        fun getInstance(context: Context): CallStateMonitor =
            instance ?: synchronized(this) {
                instance ?: CallStateMonitor(context).also { instance = it }
            }
    }
}
