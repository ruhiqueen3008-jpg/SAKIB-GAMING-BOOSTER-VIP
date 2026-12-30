package com.sakib.gamingbooster.vip.shizuku

import androidx.annotation.Keep

/**
 * JNI bridge to libnative_input.so (16 KB ELF page-aligned).
 * Provides:
 *  - Hardware evdev capability probing
 *  - Exclusive Volume EVIOCGRAB + minimal /dev/uinput pass-through (zero HUD flash)
 *  - Safe Physical Touch Reader (streams slots 0..9 in-process to ShizukuInputUserService
 *    for unified InputManagerGlobal composition with synthetic slots 10..19 — ZERO /dev/uinput
 *    touchscreen and ZERO ACTION_CANCEL aim freezes)
 *  - Native clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME)
 */
@Keep
object NativeEvdevBridge {

    const val PROBE_VOLUME_READABLE  = 1 shl 0
    const val PROBE_VOLUME_GRABBABLE = 1 shl 1
    const val PROBE_UINPUT_WRITABLE  = 1 shl 2
    const val PROBE_TOUCH_GRABBABLE  = 1 shl 3

    @Volatile
    var isLoaded: Boolean = false
        private set

    init {
        isLoaded = runCatching {
            System.loadLibrary("native_input")
            true
        }.getOrDefault(false)
    }

    @Keep
    interface NativeVolumeCallback {
        fun onNativeVolumeKey(keyCode: Int, isDown: Boolean)
        fun onNativeEmergencyUngrab()
    }

    @Keep
    interface NativeTouchCallback {
        fun onPhysicalTouchFrame(
            count: Int,
            slotIds: IntArray,
            normXs: FloatArray,
            normYs: FloatArray,
            portraitPanel: Boolean
        )
    }

    fun probeCapabilitiesSafe(): Int = if (isLoaded) {
        runCatching { nativeProbeCapabilities() }.getOrDefault(0)
    } else 0

    fun startVolumeGrabSafe(
        callback: NativeVolumeCallback,
        suppressVolUp: Boolean,
        suppressVolDown: Boolean
    ): Boolean = if (isLoaded) {
        runCatching { nativeStartVolumeGrab(callback, suppressVolUp, suppressVolDown) }.getOrDefault(false)
    } else false

    fun updateVolumeSuppressionSafe(suppressVolUp: Boolean, suppressVolDown: Boolean) {
        if (isLoaded) {
            runCatching { nativeUpdateVolumeSuppression(suppressVolUp, suppressVolDown) }
        }
    }

    fun stopVolumeGrabSafe() {
        if (isLoaded) {
            runCatching { nativeStopVolumeGrab() }
        }
    }

    fun startTouchReaderSafe(callback: NativeTouchCallback): Boolean = if (isLoaded) {
        runCatching { nativeStartTouchReader(callback) }.getOrDefault(false)
    } else false

    fun stopTouchReaderSafe() {
        if (isLoaded) {
            runCatching { nativeStopTouchReader() }
        }
    }

    fun isTouchReaderActiveSafe(): Boolean = if (isLoaded) {
        runCatching { nativeIsTouchReaderActive() }.getOrDefault(false)
    } else false

    fun sleepUntilMonotonicNsSafe(targetNs: Long): Boolean {
        if (!isLoaded) return false
        return runCatching {
            nativeSleepUntilMonotonicNs(targetNs)
            true
        }.getOrDefault(false)
    }

    fun monotonicNowNsSafe(): Long = if (isLoaded) {
        runCatching { nativeMonotonicNowNs() }.getOrDefault(System.nanoTime())
    } else System.nanoTime()

    private external fun nativeProbeCapabilities(): Int
    private external fun nativeStartVolumeGrab(
        callback: NativeVolumeCallback,
        suppressVolUp: Boolean,
        suppressVolDown: Boolean
    ): Boolean
    private external fun nativeUpdateVolumeSuppression(suppressVolUp: Boolean, suppressVolDown: Boolean)
    private external fun nativeStopVolumeGrab()
    private external fun nativeStartTouchReader(callback: NativeTouchCallback): Boolean
    private external fun nativeStopTouchReader()
    private external fun nativeIsTouchReaderActive(): Boolean
    private external fun nativeSleepUntilMonotonicNs(targetMonotonicNs: Long)
    private external fun nativeMonotonicNowNs(): Long
}
