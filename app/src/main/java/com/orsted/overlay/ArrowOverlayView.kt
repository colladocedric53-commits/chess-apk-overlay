package com.orsted.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.min
import kotlin.math.sqrt

class ArrowOverlayView(context: Context) : View(context) {
    private var uciMove: String? = null
    private var isFlipped = false
    private var arrowColor = Color.parseColor("#2ECC71")
    private var smoothMode = false

    private val fromStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val toStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(125, 0, 0, 0)
    }
    private val arrowPath = Path()
    private val fromRectF = RectF()
    private val toRectF = RectF()
    private val coordsBuf = IntArray(4)

    init {
        setWillNotDraw(false)
        visibility = VISIBLE
    }

    fun setThemeColor(color: Int, smooth: Boolean) {
        arrowColor = color
        smoothMode = smooth
        fromStrokePaint.color = Color.argb(165, Color.red(color), Color.green(color), Color.blue(color))
        toStrokePaint.color = Color.argb(230, Color.red(color), Color.green(color), Color.blue(color))
        arrowFillPaint.color = Color.argb(215, Color.red(color), Color.green(color), Color.blue(color))
        invalidate()
    }

    /**
     * Updates the displayed move and returns its screen-grid coordinates (sx, sy, ex, ey) or null if cleared.
     */
    fun showMove(uci: String?, flipped: Boolean): IntArray? {
        if (uciMove == uci && isFlipped == flipped) return computeScreenCoords(uci, flipped, false)
        uciMove = uci
        isFlipped = flipped
        invalidate()
        return computeScreenCoords(uci, flipped, false)
    }

    private fun computeScreenCoords(uci: String?, flipped: Boolean, reuseBuf: Boolean): IntArray? {
        if (uci == null || uci.length < 4) return null
        val f1 = uci[0] - 'a'; val r1 = (uci[1] - '1')
        val f2 = uci[2] - 'a'; val r2 = (uci[3] - '1')
        if (f1 !in 0..7 || r1 !in 0..7 || f2 !in 0..7 || r2 !in 0..7) return null
        val sx = if (flipped) (7 - f1) else f1
        val sy = if (flipped) r1 else (7 - r1)
        val ex = if (flipped) (7 - f2) else f2
        val ey = if (flipped) r2 else (7 - r2)
        if (reuseBuf) {
            coordsBuf[0] = sx; coordsBuf[1] = sy; coordsBuf[2] = ex; coordsBuf[3] = ey
            return coordsBuf
        }
        return intArrayOf(sx, sy, ex, ey)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val coords = computeScreenCoords(uciMove, isFlipped, true) ?: return
        if (width <= 0 || height <= 0) return

        val sx = coords[0]; val sy = coords[1]
        val ex = coords[2]; val ey = coords[3]
        val sqW = width / 8f
        val sqH = height / 8f

        val rad = sqW * 0.12f
        val inset = sqW * 0.05f

        fromStrokePaint.strokeWidth = sqW * 0.06f
        fromRectF.set(sx * sqW + inset, sy * sqH + inset, (sx + 1) * sqW - inset, (sy + 1) * sqH - inset)
        canvas.drawRoundRect(fromRectF, rad, rad, fromStrokePaint)

        if (!smoothMode) {
            toStrokePaint.strokeWidth = sqW * 0.08f
            toRectF.set(ex * sqW + inset, ey * sqH + inset, (ex + 1) * sqW - inset, (ey + 1) * sqH - inset)
            canvas.drawRoundRect(toRectF, rad, rad, toStrokePaint)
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
        val startTrim = sqW * 0.24f
        val headLen = min(sqW * 0.40f, len * 0.44f)
        val shaftHalf = sqW * 0.085f
        val headHalf = sqW * 0.21f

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

        arrowStrokePaint.strokeWidth = sqW * 0.04f
        canvas.drawPath(arrowPath, arrowFillPaint)
        canvas.drawPath(arrowPath, arrowStrokePaint)
    }
}
