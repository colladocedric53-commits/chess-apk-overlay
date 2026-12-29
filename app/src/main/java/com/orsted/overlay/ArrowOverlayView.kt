package com.orsted.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.min
import kotlin.math.sqrt

class ArrowOverlayView(context: Context) : View(context) {
    private var uciMove: String? = null
    private var isFlipped = false
    private var arrowColor = Color.parseColor("#2ECC71")
    private var smoothMode = false

    private val fromPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val toFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val toStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(115, 0, 0, 0)
    }
    private val arrowPath = Path()

    fun setThemeColor(color: Int, smooth: Boolean) {
        arrowColor = color
        smoothMode = smooth
        fromPaint.color = Color.argb(52, Color.red(color), Color.green(color), Color.blue(color))
        toFillPaint.color = Color.argb(66, Color.red(color), Color.green(color), Color.blue(color))
        toStrokePaint.color = color
        arrowFillPaint.color = Color.argb(225, Color.red(color), Color.green(color), Color.blue(color))
        invalidate()
    }

    fun showMove(uci: String?, flipped: Boolean) {
        if (uciMove == uci && isFlipped == flipped) return
        uciMove = uci
        isFlipped = flipped
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val uci = uciMove ?: return
        if (uci.length < 4 || width <= 0 || height <= 0) return

        val sqW = width / 8f
        val sqH = height / 8f
        val f1 = uci[0] - 'a'; val r1 = (uci[1] - '1')
        val f2 = uci[2] - 'a'; val r2 = (uci[3] - '1')
        val sx = if (isFlipped) (7 - f1) else f1
        val sy = if (isFlipped) r1 else (7 - r1)
        val ex = if (isFlipped) (7 - f2) else f2
        val ey = if (isFlipped) r2 else (7 - r2)

        val rad = sqW * 0.12f
        canvas.drawRoundRect(sx * sqW, sy * sqH, (sx + 1) * sqW, (sy + 1) * sqH, rad, rad, fromPaint)

        if (!smoothMode) {
            toStrokePaint.strokeWidth = sqW * 0.07f
            canvas.drawRoundRect(ex * sqW, ey * sqH, (ex + 1) * sqW, (ey + 1) * sqH, rad, rad, toFillPaint)
            canvas.drawRoundRect(ex * sqW, ey * sqH, (ex + 1) * sqW, (ey + 1) * sqH, rad, rad, toStrokePaint)
        }

        val x1 = (sx + 0.5f) * sqW
        val y1 = (sy + 0.5f) * sqH
        val x2 = (ex + 0.5f) * sqW
        val y2 = (ey + 0.5f) * sqH
        val dx = x2 - x1; val dy = y2 - y1
        val len = sqrt(dx * dx + dy * dy)
        if (len < 4f) return

        val ux = dx / len; val uy = dy / len
        val px = -uy; val py = ux
        val startTrim = sqW * 0.22f
        val headLen = min(sqW * 0.42f, len * 0.45f)
        val shaftHalf = sqW * 0.095f
        val headHalf = sqW * 0.23f

        val ax = x1 + ux * startTrim; val ay = y1 + uy * startTrim
        val bx = x2 - ux * headLen; val by = y2 - uy * headLen

        arrowPath.reset()
        arrowPath.moveTo(ax + px * shaftHalf, ay + py * shaftHalf)
        arrowPath.lineTo(bx + px * shaftHalf, by + py * shaftHalf)
        arrowPath.lineTo(bx + px * headHalf, by + py * headHalf)
        arrowPath.lineTo(x2, y2)
        arrowPath.lineTo(bx - px * headHalf, by - py * headHalf)
        arrowPath.lineTo(bx - px * shaftHalf, by - py * shaftHalf)
        arrowPath.lineTo(ax - px * shaftHalf, ay - py * shaftHalf)
        arrowPath.close()

        arrowStrokePaint.strokeWidth = sqW * 0.045f
        canvas.drawPath(arrowPath, arrowFillPaint)
        canvas.drawPath(arrowPath, arrowStrokePaint)
    }
}
