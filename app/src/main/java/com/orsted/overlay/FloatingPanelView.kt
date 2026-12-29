package com.orsted.overlay

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.abs

class FloatingPanelView(
    context: Context,
    private val prefs: Prefs,
    private val wm: WindowManager,
    private val params: WindowManager.LayoutParams,
    private val callbacks: Callbacks
) : LinearLayout(context) {

    interface Callbacks {
        fun onSubmitKey(key: String)
        fun onClearKey()
        fun onEloChanged(elo: Int, finalChange: Boolean)
        fun onModesChanged()
        fun onThemeChanged(theme: OverlayTheme)
        fun onRequestCalibrate()
        fun onStopService()
    }

    private var isMinimized = true
    private var isAuthorized = false

    private val headerBar: LinearLayout
    private val headerElo: TextView
    private val statusDot: View
    private val toggleBtn: TextView
    private val contentBox: LinearLayout
    private val tabsRow: LinearLayout
    private val tabFeat: TextView
    private val tabTheme: TextView
    private val tabAcc: TextView

    private val paneFeat: LinearLayout
    private val paneTheme: LinearLayout
    private val paneAcc: LinearLayout

    private val eloDisplay: TextView
    private val eloTier: TextView
    private val eloSlider: SeekBar
    private val blunderWarn: TextView
    private val bulletSw: Switch
    private val turboSw: Switch
    private val delaySw: Switch
    private val smoothSw: Switch
    private val liteSw: Switch

    private val keyInput: EditText
    private val expiryInfo: TextView

    private val infoText: TextView
    private val statusText: TextView
    private val moveRow0: LinearLayout
    private val san0: TextView
    private val eval0: TextView
    private val moveRow1: LinearLayout
    private val san1: TextView
    private val eval1: TextView

    private var downRawX = 0f; private var downRawY = 0f
    private var startX = 0; private var startY = 0
    private var dragged = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun roundBg(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            setStroke(dp(1), stroke)
            cornerRadius = dp(radiusDp).toFloat()
        }

    init {
        orientation = VERTICAL
        setPadding(dp(10), dp(7), dp(10), dp(7))

        // Header
        headerBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = TextView(context).apply {
            text = "O"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(6) }
        }
        val title = TextView(context).apply {
            text = "orsted"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
        }
        headerElo = TextView(context).apply {
            textSize = 10f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
        }
        statusDot = View(context).apply {
            layoutParams = LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
        }
        toggleBtn = TextView(context).apply {
            text = "+"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(dp(28), dp(28))
            setOnClickListener { toggleExpand() }
        }
        headerBar.addView(logo)
        headerBar.addView(title)
        headerBar.addView(headerElo)
        headerBar.addView(statusDot)
        headerBar.addView(toggleBtn)
        addView(headerBar)

        headerBar.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
                    startX = params.x; startY = params.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) dragged = true
                    params.x = startX + dx
                    params.y = startY + dy
                    try { wm.updateViewLayout(this, params) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) toggleExpand()
                    true
                }
                else -> false
            }
        }

        // Expandable content
        contentBox = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            layoutParams = LayoutParams(dp(276), LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }

        // Tabs
        tabsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            visibility = View.GONE
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        fun makeTab(label: String) = TextView(context).apply {
            text = label
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        tabFeat = makeTab("Engine")
        tabTheme = makeTab("Theme")
        tabAcc = makeTab("Account")
        tabsRow.addView(tabFeat); tabsRow.addView(tabTheme); tabsRow.addView(tabAcc)
        contentBox.addView(tabsRow)

        // Pane 1: Engine
        paneFeat = LinearLayout(context).apply { orientation = VERTICAL; visibility = View.GONE }
        val eloRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        eloDisplay = TextView(context).apply {
            textSize = 22f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        eloTier = TextView(context).apply {
            textSize = 9f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        eloRow.addView(eloDisplay); eloRow.addView(eloTier)
        paneFeat.addView(eloRow)

        eloSlider = SeekBar(context).apply {
            max = 20 // 800..2800 step 100
            progress = (prefs.targetElo - 800) / 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val elo = 800 + p * 100
                    syncEloUI(elo)
                    if (fromUser) callbacks.onEloChanged(elo, false)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    callbacks.onEloChanged(800 + (sb?.progress ?: 20) * 100, true)
                }
            })
        }
        paneFeat.addView(eloSlider)

        blunderWarn = TextView(context).apply {
            text = "Humanized Elo Active"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
            visibility = View.GONE
        }
        paneFeat.addView(blunderWarn)

        fun makeSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch =
            Switch(context).apply {
                text = label
                textSize = 11f
                isChecked = checked
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnCheckedChangeListener { _, isChecked ->
                    onChange(isChecked)
                    callbacks.onModesChanged()
                }
            }

        bulletSw = makeSwitch("Bullet (Fast 60ms)", prefs.useBulletMode) { prefs.useBulletMode = it }
        turboSw = makeSwitch("Turbo (100ms Ponder)", prefs.useTurbo) { prefs.useTurbo = it }
        delaySw = makeSwitch("Human Delay", prefs.useHumanDelay) { prefs.useHumanDelay = it }
        smoothSw = makeSwitch("Smooth Mode", prefs.useSmoothMode) { prefs.useSmoothMode = it }
        liteSw = makeSwitch("Lite (No Audio)", prefs.useLiteMode) { prefs.useLiteMode = it }

        paneFeat.addView(bulletSw)
        paneFeat.addView(turboSw)
        paneFeat.addView(delaySw)
        paneFeat.addView(smoothSw)
        paneFeat.addView(liteSw)

        val calBtn = Button(context).apply {
            text = "Calibrate Icy Sea Board"
            textSize = 11f
            setOnClickListener {
                toggleExpand()
                callbacks.onRequestCalibrate()
            }
        }
        paneFeat.addView(calBtn)
        contentBox.addView(paneFeat)

        // Pane 2: Theme
        paneTheme = LinearLayout(context).apply { orientation = VERTICAL; visibility = View.GONE }
        for ((_, t) in AppConstants.THEMES) {
            val b = Button(context).apply {
                text = t.label
                textSize = 11f
                setTextColor(t.text)
                background = roundBg(t.surface, t.primary, 8)
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(34)).apply { bottomMargin = dp(5) }
                setOnClickListener {
                    prefs.themeKey = t.key
                    applyTheme()
                    callbacks.onThemeChanged(t)
                }
            }
            paneTheme.addView(b)
        }
        contentBox.addView(paneTheme)

        // Pane 3: Account
        paneAcc = LinearLayout(context).apply { orientation = VERTICAL }
        keyInput = EditText(context).apply {
            hint = "ORSTED-XXXX"
            setText(prefs.licenseKey)
            textSize = 12f
            setSingleLine(true)
            setOnFocusChangeListener { _, hasFocus -> setOverlayFocusable(hasFocus) }
            setOnClickListener { setOverlayFocusable(true); requestFocus() }
        }
        paneAcc.addView(keyInput)

        val accBtns = LinearLayout(context).apply { orientation = HORIZONTAL }
        val pasteBtn = Button(context).apply {
            text = "Paste"
            textSize = 11f
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val txt = cm.primaryClip?.getItemAt(0)?.text?.toString()?.take(50) ?: ""
                keyInput.setText(txt)
                setOverlayFocusable(false)
                callbacks.onSubmitKey(txt.trim())
            }
        }
        val goBtn = Button(context).apply {
            text = "Go"
            textSize = 11f
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                setOverlayFocusable(false)
                callbacks.onSubmitKey(keyInput.text.toString().trim())
            }
        }
        accBtns.addView(pasteBtn); accBtns.addView(goBtn)
        paneAcc.addView(accBtns)

        val clearBtn = Button(context).apply {
            text = "Clear Saved Key"
            textSize = 11f
            setOnClickListener {
                keyInput.setText("")
                callbacks.onClearKey()
            }
        }
        paneAcc.addView(clearBtn)

        val supportLink = TextView(context).apply {
            text = "Telegram Support"
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
            setOnClickListener {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(AppConstants.SUPPORT_URL)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(i) }
            }
        }
        paneAcc.addView(supportLink)

        expiryInfo = TextView(context).apply {
            textSize = 11f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        paneAcc.addView(expiryInfo)

        val exitBtn = Button(context).apply {
            text = "Stop Overlay"
            textSize = 11f
            setOnClickListener { callbacks.onStopService() }
        }
        paneAcc.addView(exitBtn)
        contentBox.addView(paneAcc)

        // Output card
        val outputCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        infoText = TextView(context).apply { textSize = 10f }
        statusText = TextView(context).apply { text = "Enter key to start…"; textSize = 12f }

        fun makeMoveRow(): Triple<LinearLayout, TextView, TextView> {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                setPadding(dp(6), dp(5), dp(6), dp(5))
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
            }
            val san = TextView(context).apply {
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            val ev = TextView(context).apply {
                textSize = 11f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }
            row.addView(san); row.addView(ev)
            return Triple(row, san, ev)
        }
        val (r0, s0, e0) = makeMoveRow()
        val (r1, s1, e1) = makeMoveRow()
        moveRow0 = r0; san0 = s0; eval0 = e0
        moveRow1 = r1; san1 = s1; eval1 = e1

        outputCard.addView(infoText)
        outputCard.addView(statusText)
        outputCard.addView(moveRow0)
        outputCard.addView(moveRow1)
        contentBox.addView(outputCard)
        addView(contentBox)

        tabFeat.setOnClickListener { selectTab(0) }
        tabTheme.setOnClickListener { selectTab(1) }
        tabAcc.setOnClickListener { selectTab(2) }

        syncEloUI(prefs.targetElo)
        applyTheme()
    }

    private fun setOverlayFocusable(canFocus: Boolean) {
        params.flags = if (canFocus) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        try { wm.updateViewLayout(this, params) } catch (_: Exception) {}
    }

    private fun toggleExpand() {
        isMinimized = !isMinimized
        contentBox.visibility = if (isMinimized) View.GONE else View.VISIBLE
        toggleBtn.text = if (isMinimized) "+" else "−"
        if (isMinimized) setOverlayFocusable(false)
    }

    private fun selectTab(idx: Int) {
        val t = prefs.getTheme()
        val tabs = listOf(tabFeat, tabTheme, tabAcc)
        val panes = listOf(paneFeat, paneTheme, paneAcc)
        for (i in 0..2) {
            val active = (i == idx)
            panes[i].visibility = if (active) View.VISIBLE else View.GONE
            tabs[i].background = if (active) roundBg(t.primary, t.primary, 7) else null
            tabs[i].setTextColor(if (active) Color.BLACK else t.muted)
        }
    }

    fun setAuthState(valid: Boolean, expiry: String? = null) {
        isAuthorized = valid
        if (valid) {
            tabsRow.visibility = View.VISIBLE
            selectTab(0)
            statusDot.background = roundBg(Color.parseColor("#2ECC71"), Color.parseColor("#2ECC71"), 99)
            if (!expiry.isNullOrEmpty()) {
                expiryInfo.text = "Expires: $expiry"
                expiryInfo.visibility = View.VISIBLE
            }
        } else {
            tabsRow.visibility = View.GONE
            paneFeat.visibility = View.GONE
            paneTheme.visibility = View.GONE
            paneAcc.visibility = View.VISIBLE
            expiryInfo.visibility = View.GONE
            statusDot.background = roundBg(Color.GRAY, Color.GRAY, 99)
        }
    }

    fun syncEloUI(elo: Int) {
        eloDisplay.text = elo.toString()
        eloTier.text = EloEngine.getEloTierLabel(elo)
        headerElo.text = if (elo >= 2800) "MAX" else elo.toString()
        blunderWarn.visibility = if (elo < 2800) View.VISIBLE else View.GONE
    }

    fun updateStatus(status: String?, info: String? = null) {
        if (info != null) infoText.text = info
        if (status != null) {
            statusText.text = status
            statusText.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE
            if (status.isNotEmpty()) {
                moveRow0.visibility = View.GONE
                moveRow1.visibility = View.GONE
            }
        }
    }

    fun showMoves(moves: List<FinalMove>, userIsWhite: Boolean, info: String) {
        infoText.text = info
        statusText.visibility = View.GONE
        fun bind(row: LinearLayout, sanView: TextView, evView: TextView, m: FinalMove, primary: Boolean) {
            row.visibility = View.VISIBLE
            sanView.text = (if (primary) "★ " else "› ") + m.text
            val dispEval = if (userIsWhite) m.eval else -m.eval
            evView.text = when {
                dispEval >= 100.0 -> "+M"
                dispEval <= -100.0 -> "-M"
                dispEval > 0.0 -> "+%.2f".format(dispEval)
                else -> "%.2f".format(dispEval)
            }
        }
        if (moves.isNotEmpty()) bind(moveRow0, san0, eval0, moves[0], true) else moveRow0.visibility = View.GONE
        if (moves.size > 1) bind(moveRow1, san1, eval1, moves[1], false) else moveRow1.visibility = View.GONE
    }

    fun applyTheme() {
        val t = prefs.getTheme()
        background = roundBg(t.bg, t.border, 14)
        headerElo.setTextColor(t.primary)
        headerElo.background = roundBg(t.surface2, t.border, 99)
        toggleBtn.setTextColor(t.text)
        toggleBtn.background = roundBg(t.surface2, t.border, 8)
        tabsRow.background = roundBg(t.surface, t.border, 10)
        eloDisplay.setTextColor(t.text)
        eloTier.setTextColor(t.primary)
        eloTier.background = roundBg(t.surface2, t.border, 6)
        blunderWarn.setTextColor(t.primary)
        blunderWarn.background = roundBg(t.surface2, t.border, 6)
        infoText.setTextColor(t.muted)
        statusText.setTextColor(t.muted)
        san0.setTextColor(t.primary)
        san1.setTextColor(t.text)
        eval0.setTextColor(t.text)
        eval1.setTextColor(t.muted)
        keyInput.setTextColor(t.text)
        keyInput.setHintTextColor(t.muted)
        listOf(bulletSw, turboSw, delaySw, smoothSw, liteSw).forEach { it.setTextColor(t.text) }
        if (isAuthorized) selectTab(0)
    }
}
