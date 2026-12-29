package com.orsted.overlay

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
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
        fun onFlipTurn()
        fun onStopService()
    }

    private var isMinimized = true
    private var isAuthorized = false
    private var currentTab = 0

    private val headerBar: LinearLayout
    private val logoMark: TextView
    private val titleView: TextView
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

    private val eloCard: LinearLayout
    private val modesCard: LinearLayout
    private val themeCard: LinearLayout
    private val accCard: LinearLayout
    private val outputCard: LinearLayout
    private val sectionLabels = mutableListOf<TextView>()

    private val eloDisplay: TextView
    private val eloTier: TextView
    private val eloSlider: SeekBar
    private val blunderWarn: TextView

    private data class ModePill(
        val container: LinearLayout,
        val label: TextView,
        val track: LinearLayout,
        val thumb: View,
        val getter: () -> Boolean,
        val setter: (Boolean) -> Unit
    )
    private val modePills = mutableListOf<ModePill>()
    private val calBtn: TextView
    private val flipBtn: TextView

    private val keyInput: EditText
    private val pasteBtn: TextView
    private val goBtn: TextView
    private val clearBtn: TextView
    private val supportLink: TextView
    private val expiryInfo: TextView
    private val exitBtn: TextView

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
    private fun alphaColor(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    private fun contrastText(bg: Int): Int {
        val yiq = (Color.red(bg) * 299 + Color.green(bg) * 587 + Color.blue(bg) * 114) / 1000
        return if (yiq >= 128) Color.BLACK else Color.WHITE
    }
    private fun roundBg(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            setStroke(dp(1), stroke)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun makeCard(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        }
    }

    private fun makeSectionLabel(textStr: String): TextView = TextView(context).apply {
        text = textStr.uppercase()
        textSize = 9f
        letterSpacing = 0.08f
        setTypeface(null, Typeface.BOLD)
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
        sectionLabels.add(this)
    }

    private fun makeStyledBtn(textStr: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = textStr
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(9), dp(10), dp(9))
        setOnClickListener { onClick() }
    }

    private fun makeModePill(labelStr: String, getter: () -> Boolean, setter: (Boolean) -> Unit): ModePill {
        val box = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(8), dp(9), dp(8))
        }
        val lbl = TextView(context).apply {
            text = labelStr
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val track = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LayoutParams(dp(32), dp(18))
        }
        val thumb = View(context).apply {
            layoutParams = LayoutParams(dp(14), dp(14))
        }
        track.addView(thumb)
        box.addView(lbl)
        box.addView(track)
        val pill = ModePill(box, lbl, track, thumb, getter, setter)
        box.setOnClickListener {
            setter(!getter())
            styleModePill(pill, prefs.getTheme())
            callbacks.onModesChanged()
        }
        modePills.add(pill)
        return pill
    }

    private fun styleModePill(p: ModePill, t: OverlayTheme) {
        val on = p.getter()
        p.container.background = roundBg(t.surface2, if (on) alphaColor(t.primary, 90) else t.border, 9)
        p.label.setTextColor(if (on) t.text else t.muted)
        p.track.background = roundBg(if (on) t.primary else Color.argb(82, 128, 128, 128), Color.TRANSPARENT, 99)
        p.track.gravity = if (on) (Gravity.CENTER_VERTICAL or Gravity.END) else (Gravity.CENTER_VERTICAL or Gravity.START)
        p.thumb.background = roundBg(Color.WHITE, Color.TRANSPARENT, 99)
    }

    init {
        orientation = VERTICAL
        setPadding(dp(11), dp(7), dp(10), dp(7))

        // Header (exact 1.0.38.js pill layout)
        headerBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        logoMark = TextView(context).apply {
            text = "O"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(6) }
        }
        titleView = TextView(context).apply {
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
            layoutParams = LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(8) }
        }
        val spacer = View(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        }
        toggleBtn = TextView(context).apply {
            text = "+"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(dp(28), dp(28))
            setOnClickListener { toggleExpand() }
        }
        headerBar.addView(logoMark)
        headerBar.addView(titleView)
        headerBar.addView(headerElo)
        headerBar.addView(statusDot)
        headerBar.addView(spacer)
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

        // Expandable content (282dp like 1.0.38.js)
        contentBox = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            layoutParams = LayoutParams(dp(280), LayoutParams.WRAP_CONTENT).apply { topMargin = dp(9) }
        }

        // Tabs
        tabsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            visibility = View.GONE
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(9) }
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

        eloCard = makeCard()
        val eloHead = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val eloLeft = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        eloLeft.addView(makeSectionLabel("Target Strength"))
        eloDisplay = TextView(context).apply {
            textSize = 23f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        }
        eloLeft.addView(eloDisplay)
        eloTier = TextView(context).apply {
            textSize = 9f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), dp(3), dp(6), dp(3))
        }
        eloHead.addView(eloLeft); eloHead.addView(eloTier)
        eloCard.addView(eloHead)

        eloSlider = SeekBar(context).apply {
            max = 20 // 800..2800 step 100
            progress = (prefs.targetElo - 800) / 100
            setPadding(dp(4), dp(6), dp(4), dp(4))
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
        eloCard.addView(eloSlider)

        blunderWarn = TextView(context).apply {
            text = "Humanized Elo Active"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) }
        }
        eloCard.addView(blunderWarn)
        paneFeat.addView(eloCard)

        modesCard = makeCard()
        modesCard.addView(makeSectionLabel("Modes"))
        val pBullet = makeModePill("Bullet", { prefs.useBulletMode }, { prefs.useBulletMode = it })
        val pTurbo = makeModePill("Turbo", { prefs.useTurbo }, { prefs.useTurbo = it })
        val pDelay = makeModePill("Delay", { prefs.useHumanDelay }, { prefs.useHumanDelay = it })
        val pSmooth = makeModePill("Smooth", { prefs.useSmoothMode }, { prefs.useSmoothMode = it })
        val pLite = makeModePill("Lite Mode (No Audio)", { prefs.useLiteMode }, { prefs.useLiteMode = it })

        fun twoColRow(a: View, b: View) = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
            addView(a, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            addView(b, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        modesCard.addView(twoColRow(pBullet.container, pTurbo.container))
        modesCard.addView(twoColRow(pDelay.container, pSmooth.container))
        modesCard.addView(pLite.container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val actionRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        calBtn = makeStyledBtn("Auto-Detect Board") {
            toggleExpand()
            callbacks.onRequestCalibrate()
        }.apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.4f).apply { marginEnd = dp(6) }
        }
        flipBtn = makeStyledBtn("Flip Turn") {
            callbacks.onFlipTurn()
        }.apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        actionRow.addView(calBtn); actionRow.addView(flipBtn)
        modesCard.addView(actionRow)
        paneFeat.addView(modesCard)
        contentBox.addView(paneFeat)

        // Pane 2: Theme
        paneTheme = LinearLayout(context).apply { orientation = VERTICAL; visibility = View.GONE }
        themeCard = makeCard()
        themeCard.addView(makeSectionLabel("Appearance"))
        for ((_, t) in AppConstants.THEMES) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundBg(t.surface, t.border, 9)
                setPadding(dp(11), dp(9), dp(11), dp(9))
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    prefs.themeKey = t.key
                    applyTheme()
                    callbacks.onThemeChanged(t)
                }
            }
            val lbl = TextView(context).apply {
                text = t.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(t.text)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            val sw = View(context).apply {
                background = roundBg(t.primary, Color.TRANSPARENT, 99)
                layoutParams = LayoutParams(dp(14), dp(14))
            }
            row.addView(lbl); row.addView(sw)
            themeCard.addView(row)
        }
        paneTheme.addView(themeCard)
        contentBox.addView(paneTheme)

        // Pane 3: Account
        paneAcc = LinearLayout(context).apply { orientation = VERTICAL }
        accCard = makeCard()
        accCard.addView(makeSectionLabel("License Access"))

        val inputRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) }
        }
        keyInput = EditText(context).apply {
            hint = "ORSTED-XXXX"
            setText(prefs.licenseKey)
            textSize = 12f
            setSingleLine(true)
            setPadding(dp(9), dp(8), dp(9), dp(8))
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
            setOnFocusChangeListener { _, hasFocus -> setOverlayFocusable(hasFocus) }
            setOnClickListener { setOverlayFocusable(true); requestFocus() }
        }
        pasteBtn = makeStyledBtn("Paste") {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val txt = cm.primaryClip?.getItemAt(0)?.text?.toString()?.take(50) ?: ""
            keyInput.setText(txt)
            setOverlayFocusable(false)
            callbacks.onSubmitKey(txt.trim())
        }.apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) }
        }
        goBtn = makeStyledBtn("Go") {
            setOverlayFocusable(false)
            callbacks.onSubmitKey(keyInput.text.toString().trim())
        }
        inputRow.addView(keyInput); inputRow.addView(pasteBtn); inputRow.addView(goBtn)
        accCard.addView(inputRow)

        clearBtn = makeStyledBtn("Clear Saved Key") {
            keyInput.setText("")
            callbacks.onClearKey()
        }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
        }
        accCard.addView(clearBtn)

        exitBtn = makeStyledBtn("Stop Overlay") {
            callbacks.onStopService()
        }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
        }
        accCard.addView(exitBtn)

        supportLink = TextView(context).apply {
            text = "Telegram Support"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(2))
            setOnClickListener {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(AppConstants.SUPPORT_URL)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(i) }
            }
        }
        accCard.addView(supportLink)

        expiryInfo = TextView(context).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
        }
        accCard.addView(expiryInfo)
        paneAcc.addView(accCard)
        contentBox.addView(paneAcc)

        // Output card (exact 1.0.38.js move rows + eval pills)
        outputCard = makeCard().apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        infoText = TextView(context).apply { textSize = 10f; setTypeface(null, Typeface.BOLD) }
        statusText = TextView(context).apply {
            text = "Enter key to start…"
            textSize = 12f
            setPadding(0, dp(5), 0, 0)
        }

        fun makeMoveRow(): Triple<LinearLayout, TextView, TextView> {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) }
            }
            val san = TextView(context).apply {
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            val ev = TextView(context).apply {
                textSize = 11f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(7), dp(2), dp(7), dp(2))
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
        currentTab = idx
        val t = prefs.getTheme()
        val tabs = listOf(tabFeat, tabTheme, tabAcc)
        val panes = listOf(paneFeat, paneTheme, paneAcc)
        for (i in 0..2) {
            val active = (i == idx)
            panes[i].visibility = if (active) View.VISIBLE else View.GONE
            tabs[i].background = if (active) roundBg(t.primary, t.primary, 7) else null
            tabs[i].setTextColor(if (active) contrastText(t.primary) else t.muted)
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
        val t = prefs.getTheme()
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
            evView.setTextColor(
                when {
                    dispEval > 0.0 -> t.primary
                    dispEval < 0.0 -> t.muted
                    else -> t.text
                }
            )
        }
        if (moves.isNotEmpty()) bind(moveRow0, san0, eval0, moves[0], true) else moveRow0.visibility = View.GONE
        if (moves.size > 1) bind(moveRow1, san1, eval1, moves[1], false) else moveRow1.visibility = View.GONE
    }

    fun applyTheme() {
        val t = prefs.getTheme()
        val primarySoft = alphaColor(t.primary, 36)
        val primaryRing = alphaColor(t.primary, 88)
        val btnText = contrastText(t.primary)

        background = roundBg(t.bg, t.border, 16)
        logoMark.setTextColor(t.primary)
        logoMark.background = roundBg(primarySoft, primaryRing, 6)
        titleView.setTextColor(t.text)
        headerElo.setTextColor(t.primary)
        headerElo.background = roundBg(primarySoft, primaryRing, 99)
        toggleBtn.setTextColor(t.text)
        toggleBtn.background = roundBg(t.surface2, t.border, 9)

        tabsRow.background = roundBg(t.surface, t.border, 10)
        listOf(eloCard, modesCard, themeCard, accCard, outputCard).forEach {
            it.background = roundBg(t.surface, t.border, 12)
        }
        sectionLabels.forEach { it.setTextColor(t.muted) }

        eloDisplay.setTextColor(t.text)
        eloTier.setTextColor(t.primary)
        eloTier.background = roundBg(primarySoft, Color.TRANSPARENT, 6)
        eloSlider.thumbTintList = ColorStateList.valueOf(t.primary)
        eloSlider.progressTintList = ColorStateList.valueOf(t.primary)
        eloSlider.progressBackgroundTintList = ColorStateList.valueOf(t.surface2)
        blunderWarn.setTextColor(t.primary)
        blunderWarn.background = roundBg(primarySoft, primaryRing, 7)

        modePills.forEach { styleModePill(it, t) }

        calBtn.setTextColor(btnText)
        calBtn.background = roundBg(t.primary, t.primary, 8)
        flipBtn.setTextColor(t.text)
        flipBtn.background = roundBg(t.surface2, t.border, 8)

        keyInput.setTextColor(t.text)
        keyInput.setHintTextColor(t.muted)
        keyInput.background = roundBg(t.surface2, t.border, 8)
        pasteBtn.setTextColor(t.text)
        pasteBtn.background = roundBg(t.surface2, t.border, 8)
        goBtn.setTextColor(btnText)
        goBtn.background = roundBg(t.primary, t.primary, 8)
        clearBtn.setTextColor(Color.parseColor("#F87171"))
        clearBtn.background = roundBg(Color.TRANSPARENT, Color.argb(165, 239, 68, 68), 8)
        exitBtn.setTextColor(t.muted)
        exitBtn.background = roundBg(t.surface2, t.border, 8)
        supportLink.setTextColor(t.primary)
        expiryInfo.setTextColor(t.primary)

        infoText.setTextColor(t.muted)
        statusText.setTextColor(t.muted)
        moveRow0.background = roundBg(primarySoft, primaryRing, 8)
        moveRow1.background = roundBg(t.surface2, Color.TRANSPARENT, 8)
        san0.setTextColor(t.primary)
        san1.setTextColor(t.text)
        eval0.background = roundBg(t.bg, t.border, 6)
        eval1.background = roundBg(t.bg, t.border, 6)

        if (isAuthorized) selectTab(currentTab)
    }
}
