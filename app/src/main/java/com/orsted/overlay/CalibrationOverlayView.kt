package com.orsted.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class CalibrationOverlayView(
    context: Context,
    initialRect: Rect,
    private val onConfirmBox: (Rect) -> Unit,
    private val onAutoDetect: () -> Unit,
    private val onCancel: () -> Unit
) : FrameLayout(context) {

    private var boxLeft = initialRect.left.toFloat()
    private var boxTop = initialRect.top.toFloat()
    private var boxSize = initialRect.width().toFloat().coerceAtLeast(240f)

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
        color = Color.parseColor("#2ECC71")
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(150, 46, 204, 113)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2ECC71")
    }

    private var mode = 0
    private var lastX = 0f
    private var lastY = 0f

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun pill(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1), stroke)
        cornerRadius = dp(9).toFloat()
    }

    init {
        setWillNotDraw(false)
        setBackgroundColor(Color.argb(90, 0, 0, 0))

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F00C1C14"))
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        val title = TextView(context).apply {
            text = "Board auto-detects automatically. Only adjust manually if needed:"
            setTextColor(Color.parseColor("#EEFAF3"))
            textSize = 11f
        }

        fun makeBtn(label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(context).apply {
            text = label
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            gravity = Gravity.CENTER
            background = pill(bg, Color.argb(70, 46, 204, 113))
            setPadding(dp(6), dp(10), dp(6), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        row.addView(makeBtn("Auto-Detect", Color.parseColor("#2ECC71"), Color.parseColor("#04130A")) { onAutoDetect() })
        row.addView(makeBtn("Save Box", Color.parseColor("#1A3527"), Color.parseColor("#EEFAF3")) { onConfirmBox(currentRect()) })
        row.addView(makeBtn("Cancel", Color.parseColor("#291518"), Color.parseColor("#F87171")) { onCancel() })

        bar.addView(title)
        bar.addView(row)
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
        canvas.drawCircle(r, b, 30f, handlePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                val r = boxLeft + boxSize
                val b = boxTop + boxSize
                mode = when {
                    abs(x - r) < 72 && abs(y - b) < 72 -> 2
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
