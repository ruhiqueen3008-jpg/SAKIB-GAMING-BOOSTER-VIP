package com.sakib.gamingbooster.vip.shizuku

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Compact 24-byte fixed-size binary frame protocol over ParcelFileDescriptor.createSocketPair()
 * for zero-allocation, low-latency data-plane touch injection between the Overlay process
 * and the UID 2000 Shizuku UserService.
 *
 * Frame layout (Little-Endian, 24 bytes):
 *  [0..1]   short magic       = 0x534B ("SK")
 *  [2]      byte  op          = OP_TOUCH_EVENT(1) | OP_TAP(2) | OP_CANCEL_ALL(3)
 *  [3]      byte  pointerId   = 10..19
 *  [4..7]   int   actionOrDur = MotionEvent action (OP_TOUCH_EVENT) or durationMs (OP_TAP)
 *  [8..11]  float x
 *  [12..15] float y
 *  [16..23] long  downTimeMs
 */
object SocketProtocol {
    const val MAGIC: Short = 0x534B
    const val FRAME_SIZE = 24

    const val OP_TOUCH_EVENT: Byte = 1
    const val OP_TAP: Byte = 2
    const val OP_CANCEL_ALL: Byte = 3

    data class Frame(
        val op: Byte,
        val pointerId: Int,
        val actionOrDuration: Int,
        val x: Float,
        val y: Float,
        val downTimeMs: Long
    )

    fun encode(
        op: Byte,
        pointerId: Int,
        actionOrDuration: Int,
        x: Float,
        y: Float,
        downTimeMs: Long
    ): ByteArray {
        val buf = ByteBuffer.allocate(FRAME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(MAGIC)
        buf.put(op)
        buf.put(pointerId.toByte())
        buf.putInt(actionOrDuration)
        buf.putFloat(x)
        buf.putFloat(y)
        buf.putLong(downTimeMs)
        return buf.array()
    }

    fun decode(bytes: ByteArray): Frame? {
        if (bytes.size < FRAME_SIZE) return null
        val buf = ByteBuffer.wrap(bytes, 0, FRAME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.short != MAGIC) return null
        val op = buf.get()
        val pointerId = buf.get().toInt() and 0xFF
        val actionOrDur = buf.int
        val x = buf.float
        val y = buf.float
        val downTimeMs = buf.long
        return Frame(op, pointerId, actionOrDur, x, y, downTimeMs)
    }
}
