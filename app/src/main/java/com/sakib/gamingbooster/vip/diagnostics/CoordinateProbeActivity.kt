package com.sakib.gamingbooster.vip.diagnostics

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import java.util.Locale

/**
 * Fullscreen hardware verification probe (LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS)
 * for validating simultaneous real-finger multi-touch coexistence with Shizuku
 * synthetic pointers and verifying zero ACTION_CANCEL interruptions.
 */
class CoordinateProbeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        setContentView(ProbeCanvasView(this))
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private class ProbeCanvasView(context: Context) : View(context) {

        private data class PointerSnapshot(
            val id: Int,
            val x: Float,
            val y: Float,
            val deviceId: Int,
            val dtMs: Long
        )

        private val active = LinkedHashMap<Int, PointerSnapshot>()
        private val eventLog = ArrayDeque<String>()
        private var cancelCount = 0

        private val bgPaint = Paint().apply { color = Color.parseColor("#0D0F14") }
        private val gridPaint = Paint().apply {
            color = Color.parseColor("#1D2330")
            strokeWidth = 2f
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 3f
            style = Paint.Style.STROKE
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6EDF3")
            textSize = 34f
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 26f
        }
        private val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF5252")
            textSize = 30f
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val action = event.actionMasked
            val dt = event.eventTime - event.downTime
            val actionName = MotionEvent.actionToString(action)

            if (action == MotionEvent.ACTION_CANCEL) {
                cancelCount++
                active.clear()
                pushLog("ACTION_CANCEL dev=${event.deviceId} count=${event.pointerCount} dt=${dt}ms")
                invalidate()
                return true
            }

            active.clear()
            for (i in 0 until event.pointerCount) {
                val pid = event.getPointerId(i)
                val skip = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) &&
                    i == event.actionIndex
                if (!skip) {
                    active[pid] = PointerSnapshot(
                        id = pid,
                        x = event.getX(i),
                        y = event.getY(i),
                        deviceId = event.deviceId,
                        dtMs = dt
                    )
                }
            }

            if (action != MotionEvent.ACTION_MOVE) {
                val idx = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
                val pid = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                pushLog(
                    String.format(
                        Locale.US,
                        "%s pid=%d dev=%d (%.0f, %.0f) [norm=%.3f,%.3f] dt=%dms",
                        actionName,
                        pid,
                        event.deviceId,
                        x,
                        y,
                        if (width > 0) x / width else 0f,
                        if (height > 0) y / height else 0f,
                        dt
                    )
                )
            }
            invalidate()
            return true
        }

        private fun pushLog(line: String) {
            eventLog.addFirst(line)
            while (eventLog.size > 12) eventLog.removeLast()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            // Center crosslines
            canvas.drawLine(width / 2f, 0f, width / 2f, height.toFloat(), gridPaint)
            canvas.drawLine(0f, height / 2f, width.toFloat(), height / 2f, gridPaint)

            // Header telemetry
            canvas.drawText(
                "Coordinate & Multi-Touch Probe  |  Display ${width}x${height}  |  Active Pointers: ${active.size}",
                36f,
                56f,
                textPaint
            )
            val statusPaint = if (cancelCount == 0) subPaint else warnPaint
            canvas.drawText(
                "ACTION_CANCEL count: $cancelCount   (Hold two thumbs & fire Volume/Touch macros to verify coexistence)",
                36f,
                96f,
                statusPaint
            )

            // Active touch crosshairs (Cyan for physical 0..9, Indigo for synthetic 10..19)
            for (pt in active.values) {
                crossPaint.color = if (pt.id >= 10) {
                    Color.parseColor("#7C4DFF")
                } else {
                    Color.parseColor("#00E5FF")
                }
                canvas.drawLine(pt.x, 0f, pt.x, height.toFloat(), crossPaint)
                canvas.drawLine(0f, pt.y, width.toFloat(), pt.y, crossPaint)
                canvas.drawCircle(pt.x, pt.y, 48f, crossPaint)
                canvas.drawText(
                    "ID ${pt.id} (dev=${pt.deviceId}) [${pt.x.toInt()},${pt.y.toInt()}]",
                    pt.x + 56f,
                    pt.y - 12f,
                    textPaint
                )
            }

            // Recent event log
            var y = height - 32f
            for (line in eventLog) {
                canvas.drawText(line, 36f, y, subPaint)
                y -= 34f
                if (y < 140f) break
            }
        }
    }
}
