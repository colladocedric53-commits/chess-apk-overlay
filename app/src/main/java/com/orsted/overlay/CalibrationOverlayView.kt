package com.orsted.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

class CalibrationOverlayView(
    context: Context,
    initialRect: Rect,
    private val onConfirm: (Rect, Boolean) -> Unit,
    private val onCancel: () -> Unit
) : FrameLayout(context) {

    private var boxLeft = initialRect.left.toFloat()
    private var boxTop = initialRect.top.toFloat()
    private var boxSize = initialRect.width().toFloat().coerceAtLeast(240f)

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.parseColor("#2ECC71")
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(120, 46, 204, 113)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2ECC71")
    }

    private var mode = 0 // 1 = drag, 2 = resize
    private var lastX = 0f
    private var lastY = 0f

    init {
        setWillNotDraw(false)
        setBackgroundColor(Color.argb(80, 0, 0, 0))

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E60C1C14"))
            setPadding(24, 18, 24, 18)
        }
        val title = TextView(context).apply {
            text = "Align green 8x8 box to Chess.com Icy Sea board (starting position), then tap your color:"
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 0)
        }
        val btnW = Button(context).apply {
            text = "Save (White)"
            setOnClickListener { onConfirm(currentRect(), true) }
        }
        val btnB = Button(context).apply {
            text = "Save (Black)"
            setOnClickListener { onConfirm(currentRect(), false) }
        }
        val btnC = Button(context).apply {
            text = "Cancel"
            setOnClickListener { onCancel() }
        }
        btnRow.addView(btnW)
        btnRow.addView(btnB)
        btnRow.addView(btnC)
        bar.addView(title)
        bar.addView(btnRow)

        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun currentRect(): Rect = Rect(
        boxLeft.toInt(),
        boxTop.toInt(),
        (boxLeft + boxSize).toInt(),
        (boxTop + boxSize).toInt()
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = boxLeft + boxSize
        val b = boxTop + boxSize
        canvas.drawRect(boxLeft, boxTop, r, b, borderPaint)
        val step = boxSize / 8f
        for (i in 1..7) {
            canvas.drawLine(boxLeft + i * step, boxTop, boxLeft + i * step, b, gridPaint)
            canvas.drawLine(boxLeft, boxTop + i * step, r, boxTop + i * step, gridPaint)
        }
        // Bottom-right resize handle
        canvas.drawCircle(r, b, 26f, handlePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                val r = boxLeft + boxSize
                val b = boxTop + boxSize
                mode = when {
                    kotlin.math.abs(x - r) < 60 && kotlin.math.abs(y - b) < 60 -> 2
                    x in boxLeft..r && y in boxTop..b -> 1
                    else -> 0
                }
                lastX = x; lastY = y
                return mode != 0
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastX; val dy = y - lastY
                lastX = x; lastY = y
                if (mode == 1) {
                    boxLeft = (boxLeft + dx).coerceIn(0f, max(0f, width - boxSize))
                    boxTop = (boxTop + dy).coerceIn(0f, max(0f, height - boxSize))
                } else if (mode == 2) {
                    val delta = (dx + dy) * 0.5f
                    val maxSize = min(width - boxLeft, height - boxTop)
                    boxSize = (boxSize + delta).coerceIn(220f, maxSize)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                mode = 0
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
