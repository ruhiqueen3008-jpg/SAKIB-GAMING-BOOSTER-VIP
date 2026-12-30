package com.sakib.gamingbooster.vip.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Zero-allocation custom Canvas semi-circular radial drawer (180 deg, ~136dp radius)
 * driven by ValueAnimator and polar hit-testing (r = hypot, theta = atan2).
 * Theme: Obsidian #0D0F14 + Electric Cyan #00E5FF + Neon Indigo #7C4DFF.
 */
class RadialDrawerView(
    context: Context,
    private val anchorLeft: Boolean,
    private val shizukuReady: Boolean,
    private val onSelectAction: (RadialAction) -> Unit,
    private val onDismiss: () -> Unit
) : View(context) {

    enum class RadialAction(val label: String) {
        EDIT_KEYMAP("Edit"),
        MACROS("Macros"),
        SETTINGS("Settings"),
        RESET_POINTERS("Reset"),
        HOME("Home")
    }

    private val d = resources.displayMetrics.density
    private val outerR = 136f * d
    private val innerR = 44f * d
    private var openProgress = 0f
    private var hoveredIndex = -1

    private val actions = RadialAction.entries
    private val arcPath = Path()
    private val outerRect = RectF()
    private val innerRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE0D0F14.toInt()
        style = Paint.Style.FILL
    }
    private val activeWedgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5500E5FF
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x447C4DFF
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
    }
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF161A22.toInt()
        style = Paint.Style.FILL
    }
    private val statusDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (shizukuReady) Color.parseColor("#00E676") else Color.parseColor("#FFB300")
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F1F5F9")
        textSize = 11.5f * d
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val hubTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        textSize = 11f * d
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    init {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                openProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun centerX(): Float = if (anchorLeft) 0f else width.toFloat()
    private fun centerY(): Float = height / 2f

    // 180-degree semi-circle facing inward from screen edge
    private fun startAngleDeg(): Float = if (anchorLeft) -90f else 90f
    private fun sweepPerWedge(): Float = 180f / actions.size

    override fun onDraw(canvas: Canvas) {
        val cx = centerX()
        val cy = centerY()
        val curOuter = outerR * openProgress
        val curInner = innerR * openProgress
        if (curOuter < 4f) return

        val startA = startAngleDeg()
        outerRect.set(cx - curOuter, cy - curOuter, cx + curOuter, cy + curOuter)
        innerRect.set(cx - curInner, cy - curInner, cx + curInner, cy + curInner)

        // Outer translucent semi-circle background
        arcPath.reset()
        arcPath.arcTo(outerRect, startA, 180f, true)
        arcPath.lineTo(cx, cy)
        arcPath.close()
        canvas.drawPath(arcPath, bgPaint)

        // Highlight hovered wedge
        if (hoveredIndex in actions.indices) {
            val ws = startA + hoveredIndex * sweepPerWedge()
            arcPath.reset()
            arcPath.arcTo(outerRect, ws, sweepPerWedge(), true)
            arcPath.lineTo(cx, cy)
            arcPath.close()
            canvas.drawPath(arcPath, activeWedgePaint)
        }

        // Border arc
        canvas.drawArc(outerRect, startA, 180f, false, borderPaint)

        // Wedge dividers & labels
        val textR = (curInner + curOuter) / 2f + 4f * d
        for (i in actions.indices) {
            val aDeg = startA + i * sweepPerWedge()
            if (i > 0) {
                val rad = Math.toRadians(aDeg.toDouble())
                val x1 = cx + (curInner * cos(rad)).toFloat()
                val y1 = cy + (curInner * sin(rad)).toFloat()
                val x2 = cx + (curOuter * cos(rad)).toFloat()
                val y2 = cy + (curOuter * sin(rad)).toFloat()
                canvas.drawLine(x1, y1, x2, y2, dividerPaint)
            }
            val midDeg = aDeg + sweepPerWedge() / 2f
            val midRad = Math.toRadians(midDeg.toDouble())
            val tx = cx + (textR * cos(midRad)).toFloat()
            val ty = cy + (textR * sin(midRad)).toFloat() + 4f * d
            canvas.drawText(actions[i].label, tx, ty, labelPaint)
        }

        // Center hub circle + Shizuku status dot
        canvas.drawCircle(cx, cy, curInner, hubPaint)
        canvas.drawCircle(cx, cy, curInner, borderPaint)
        val dotX = cx + (if (anchorLeft) 16f * d else -16f * d) * openProgress
        canvas.drawCircle(dotX, cy - 12f * d, 4f * d, statusDotPaint)
        canvas.drawText("×", cx + (if (anchorLeft) 16f * d else -16f * d) * openProgress, cy + 8f * d, hubTextPaint)
    }

    private fun hitTestWedge(x: Float, y: Float): Int {
        val dx = x - centerX()
        val dy = y - centerY()
        val r = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (r < innerR || r > outerR + 12f * d) return -1
        var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        val rel = if (anchorLeft) {
            // [-90 .. +90]
            deg - (-90f)
        } else {
            // [90 .. 270]
            if (deg < 0f) deg += 360f
            deg - 90f
        }
        if (rel < 0f || rel > 180f) return -1
        return (rel / sweepPerWedge()).toInt().coerceIn(0, actions.lastIndex)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_OUTSIDE) {
            onDismiss()
            return true
        }
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val idx = hitTestWedge(event.x, event.y)
                if (idx != hoveredIndex) {
                    hoveredIndex = idx
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val idx = hitTestWedge(event.x, event.y)
                hoveredIndex = -1
                invalidate()
                if (idx in actions.indices) {
                    onSelectAction(actions[idx])
                } else {
                    onDismiss()
                }
                return true
            }
        }
        return false
    }
}
