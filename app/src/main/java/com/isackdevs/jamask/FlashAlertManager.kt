package com.isackdevs.jamask

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Drives camera torch blinking for alert notifications using the exact slower cadence:
 *  - Blink 1: ON  for 200 ms
 *  - Gap 1:   OFF for 1000 ms
 *  - Blink 2: ON  for 200 ms
 *  - Gap 2:   OFF for 1000 ms
 *  - Blink 3: ON  for 200 ms
 *  - Final:   OFF
 */
class FlashAlertManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = PrefsManager(appContext)
    private val cameraManager =
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val scheduledSteps = ArrayList<Runnable>()
    private var cachedTorchCameraId: String? = null
    private var torchCameraLookupDone = false
    private var isTorchOnByUs = false

    fun triggerForPackage(packageName: String) {
        if (!prefs.shouldFlashForPackage(packageName)) return
        playPattern()
    }

    fun testFlash() {
        playPattern()
    }

    fun stop() {
        mainHandler.post {
            cancelScheduledSteps()
            setTorch(false)
        }
    }

    private fun playPattern() {
        mainHandler.post {
            val cameraId = resolveTorchCameraId() ?: return@post
            cancelScheduledSteps()

            // Exact timing schedule relative to t = 0 ms:
            //   0 ms    -> ON  (Blink 1 starts)
            //   200 ms  -> OFF (Gap 1 starts, 1000 ms)
            //   1200 ms -> ON  (Blink 2 starts)
            //   1400 ms -> OFF (Gap 2 starts, 1000 ms)
            //   2400 ms -> ON  (Blink 3 starts)
            //   2600 ms -> OFF (Done)
            val steps = listOf(
                0L to true,
                BLINK_ON_MS to false,
                BLINK_ON_MS + GAP_OFF_MS to true,
                BLINK_ON_MS * 2 + GAP_OFF_MS to false,
                BLINK_ON_MS * 2 + GAP_OFF_MS * 2 to true,
                BLINK_ON_MS * 3 + GAP_OFF_MS * 2 to false
            )

            for ((delayMs, turnOn) in steps) {
                val runnable = Runnable {
                    setTorch(turnOn, cameraId)
                }
                scheduledSteps.add(runnable)
                if (delayMs == 0L) {
                    runnable.run()
                } else {
                    mainHandler.postDelayed(runnable, delayMs)
                }
            }
        }
    }

    private fun cancelScheduledSteps() {
        for (runnable in scheduledSteps) {
            mainHandler.removeCallbacks(runnable)
        }
        scheduledSteps.clear()
    }

    private fun resolveTorchCameraId(): String? {
        if (torchCameraLookupDone) return cachedTorchCameraId
        torchCameraLookupDone = true

        val cm = cameraManager ?: return null
        return try {
            var fallbackId: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cachedTorchCameraId = id
                    return id
                }
                if (fallbackId == null) {
                    fallbackId = id
                }
            }
            cachedTorchCameraId = fallbackId
            fallbackId
        } catch (e: Exception) {
            Log.w(TAG, "Failed to inspect camera torch availability", e)
            null
        }
    }

    private fun setTorch(on: Boolean, knownCameraId: String? = null) {
        val cm = cameraManager ?: return
        val cameraId = knownCameraId ?: resolveTorchCameraId() ?: return
        if (!on && !isTorchOnByUs) return
        try {
            cm.setTorchMode(cameraId, on)
            isTorchOnByUs = on
        } catch (e: Exception) {
            Log.w(TAG, "setTorchMode($on) failed", e)
            isTorchOnByUs = false
        }
    }

    companion object {
        private const val TAG = "FlashAlertManager"
        private const val BLINK_ON_MS = 200L
        private const val GAP_OFF_MS = 1000L

        @Volatile
        private var instance: FlashAlertManager? = null

        fun getInstance(context: Context): FlashAlertManager =
            instance ?: synchronized(this) {
                instance ?: FlashAlertManager(context).also { instance = it }
            }
    }
}
