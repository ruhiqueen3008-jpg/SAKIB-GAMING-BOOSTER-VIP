package com.sakib.gamingbooster.vip.shizuku

import android.view.KeyEvent

data class ParsedVolumeKeyEvent(
    val keyCode: Int,
    val isDown: Boolean
)

/**
 * Parses `getevent -lq` and raw `getevent` lines for hardware Volume Up / Volume Down
 * presses and releases across AOSP and OEM Android 14-16 builds (including Vivo/OriginOS).
 *
 * Examples:
 *  - `/dev/input/event1: EV_KEY KEY_VOLUMEUP DOWN`
 *  - `/dev/input/event2: 0001 0073 00000001`  (0x0073 = 115 = KEY_VOLUMEUP)
 *  - `/dev/input/event2: 0001 0072 00000000`  (0x0072 = 114 = KEY_VOLUMEDOWN)
 */
object VolumeKeyEventParser {
    fun parseLine(line: String): ParsedVolumeKeyEvent? {
        val isKeyEvent = line.contains("EV_KEY") || line.contains(" 0001 ")
        if (!isKeyEvent) return null

        val keyCode = when {
            line.contains("KEY_VOLUMEUP") || line.contains(" 0073 ") -> KeyEvent.KEYCODE_VOLUME_UP
            line.contains("KEY_VOLUMEDOWN") || line.contains(" 0072 ") -> KeyEvent.KEYCODE_VOLUME_DOWN
            else -> return null
        }

        val trimmed = line.trimEnd()
        val isDown = when {
            trimmed.endsWith("DOWN") || trimmed.endsWith("00000001") -> true
            trimmed.endsWith("UP") || trimmed.endsWith("00000000") -> false
            else -> return null
        }
        return ParsedVolumeKeyEvent(keyCode = keyCode, isDown = isDown)
    }
}
