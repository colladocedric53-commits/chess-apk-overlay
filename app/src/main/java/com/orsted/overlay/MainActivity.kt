package com.orsted.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    companion object {
        private const val REQ_OVERLAY = 1001
        private const val REQ_CAPTURE = 1002
        private const val REQ_NOTIF = 1003
    }

    private lateinit var prefs: Prefs
    private val uiHandler = Handler(Looper.getMainLooper())
    private var refreshPosted = false

    // Palette matching Orsted Emerald identity
    private val colBg = Color.parseColor("#08140E")
    private val colCard = Color.parseColor("#102319")
    private val colCard2 = Color.parseColor("#173224")
    private val colPrimary = Color.parseColor("#2ECC71")
    private val colPrimarySoft = Color.argb(38, 46, 204, 113)
    private val colPrimaryRing = Color.argb(95, 46, 204, 113)
    private val colBorder = Color.argb(46, 46, 204, 113)
    private val colText = Color.parseColor("#EEFAF3")
    private val colMuted = Color.parseColor("#8BB39D")
    private val colWarn = Color.parseColor("#F59E0B")
    private val colWarnSoft = Color.argb(36, 245, 158, 11)
    private val colDanger = Color.parseColor("#F87171")
    private val colDangerSoft = Color.argb(32, 248, 113, 113)
    private val colBtnDark = Color.parseColor("#04130A")

    // Live UI references
    private lateinit var statusPill: TextView
    private lateinit var primaryBtn: TextView
    private lateinit var stopBtn: TextView
    private lateinit var presetSummaryText: TextView
    private val presetChips = LinkedHashMap<PerfPreset, TextView>()

    private lateinit var overlayBadge: TextView
    private lateinit var batteryBadge: TextView
    private lateinit var engineBinBadge: TextView
    private lateinit var visionBadge: TextView

    private lateinit var diagEngineLine: TextView
    private lateinit var diagBoardLine: TextView
    private lateinit var diagMoveLine: TextView
    private lateinit var diagFenLine: TextView
    private lateinit var redetectBtn: TextView

    private val refreshTick = object : Runnable {
        override fun run() {
            refreshDashboard()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundBg(fill: Int, stroke: Int, radiusDp: Int, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            if (stroke != Color.TRANSPARENT) setStroke(dp(strokeDp), stroke)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundBg(colCard, colBorder, 14)
        setPadding(dp(14), dp(13), dp(14), dp(13))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    }

    private fun makeSectionTitle(title: String): TextView = TextView(this).apply {
        text = title.uppercase()
        textSize = 10f
        letterSpacing = 0.10f
        setTypeface(null, Typeface.BOLD)
        setTextColor(colMuted)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    }

    private fun makeActionButton(
        label: String,
        bg: Int,
        stroke: Int,
        fg: Int,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        setTextColor(fg)
        gravity = Gravity.CENTER
        background = roundBg(bg, stroke, 10)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(colBg)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(24))
        }

        // 1. Hero Header Card
        val heroCard = makeCard().apply {
            background = roundBg(colCard, colPrimaryRing, 16)
        }
        val heroTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logoBadge = TextView(this).apply {
            text = "O"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colPrimary)
            gravity = Gravity.CENTER
            background = roundBg(colPrimarySoft, colPrimaryRing, 11)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "ORSTED OVERLAY"
            textSize = 17f
            letterSpacing = 0.04f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colText)
        })
        titleCol.addView(TextView(this).apply {
            text = "v2.0.0 • Native ARM64 Vision + Stockfish"
            textSize = 11f
            setTextColor(colMuted)
        })
        statusPill = TextView(this).apply {
            text = "STANDBY"
            textSize = 10f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(9), dp(4), dp(9), dp(4))
        }
        heroTop.addView(logoBadge)
        heroTop.addView(titleCol)
        heroTop.addView(statusPill)
        heroCard.addView(heroTop)

        val deviceChip = TextView(this).apply {
            text = DeviceProfile.shortDeviceLabel(this@MainActivity)
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
            setTextColor(colPrimary)
            background = roundBg(colPrimarySoft, colBorder, 8)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        heroCard.addView(deviceChip)
        root.addView(heroCard)

        // 2. Quick Launch & Controls Card
        val launchCard = makeCard()
        launchCard.addView(makeSectionTitle("Overlay Control"))

        val ctaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        primaryBtn = makeActionButton("Start Floating Overlay", colPrimary, colPrimary, colBtnDark) {
            beginStartFlow()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f)
        }
        stopBtn = makeActionButton("Stop", colDangerSoft, colDanger, colDanger) {
            stopService(Intent(this, OverlayService::class.java))
            refreshDashboard()
        }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f).apply {
                marginStart = dp(8)
            }
        }
        ctaRow.addView(primaryBtn)
        ctaRow.addView(stopBtn)
        launchCard.addView(ctaRow)

        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val openChessBtn = makeActionButton("Open Chess.com", colCard2, colBorder, colText) {
            launchAppOrUrl("com.chess", "https://www.chess.com/play/online")
        }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }
        val openLichessBtn = makeActionButton("Open Lichess", colCard2, colBorder, colText) {
            launchAppOrUrl("org.lichess.mobileapp", "https://lichess.org")
        }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        quickRow.addView(openChessBtn)
        quickRow.addView(openLichessBtn)
        launchCard.addView(quickRow)
        root.addView(launchCard)

        // 3. Hardware Performance Profile Card
        val perfCard = makeCard()
        perfCard.addView(makeSectionTitle("Performance Profile"))
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        for (preset in PerfPreset.values()) {
            val chip = TextView(this).apply {
                text = preset.label
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (preset != PerfPreset.MAX_SPEED) dp(5) else 0
                }
                setOnClickListener {
                    prefs.perfPreset = preset
                    refreshPresetUI()
                    Toast.makeText(
                        this@MainActivity,
                        "Profile set to ${preset.label} (applies on next overlay start)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            presetChips[preset] = chip
            chipRow.addView(chip)
        }
        perfCard.addView(chipRow)
        presetSummaryText = TextView(this).apply {
            textSize = 11f
            setTextColor(colMuted)
        }
        perfCard.addView(presetSummaryText)
        root.addView(perfCard)

        // 4. System Readiness Checklist Card
        val checkCard = makeCard()
        checkCard.addView(makeSectionTitle("System Readiness"))

        fun makeCheckRow(label: String, onClick: (() -> Unit)? = null): Pair<LinearLayout, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundBg(colCard2, colBorder, 9)
                setPadding(dp(11), dp(9), dp(11), dp(9))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) }
                if (onClick != null) setOnClickListener { onClick() }
            }
            val lbl = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(colText)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badge = TextView(this).apply {
                textSize = 10f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(8), dp(3), dp(8), dp(3))
            }
            row.addView(lbl)
            row.addView(badge)
            return row to badge
        }

        val (rOverlay, bOverlay) = makeCheckRow("Display Over Other Apps") {
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(i, REQ_OVERLAY)
        }
        overlayBadge = bOverlay
        checkCard.addView(rOverlay)

        val (rBat, bBat) = makeCheckRow("Background Battery Protection") {
            requestBatteryExemption()
        }
        batteryBadge = bBat
        checkCard.addView(rBat)

        val (rBin, bBin) = makeCheckRow("Native Stockfish ARM64")
        engineBinBadge = bBin
        checkCard.addView(rBin)

        val (rVis, bVis) = makeCheckRow("Piece Vision Templates") {
            resetVisionTemplates()
        }
        visionBadge = bVis
        checkCard.addView(rVis)

        checkCard.addView(TextView(this).apply {
            text = "Tip: Tap Piece Vision Templates above if you switch Chess.com piece themes."
            textSize = 10f
            setTextColor(colMuted)
        })
        root.addView(checkCard)

        // 5. Live Telemetry & Diagnostics Card
        val diagCard = makeCard()
        diagCard.addView(makeSectionTitle("Live Telemetry & Vision"))

        fun makeDiagLine(): TextView = TextView(this).apply {
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
            setTextColor(colText)
            setPadding(0, dp(2), 0, dp(2))
        }
        diagEngineLine = makeDiagLine()
        diagBoardLine = makeDiagLine()
        diagMoveLine = makeDiagLine()
        diagFenLine = makeDiagLine().apply { setTextColor(colMuted); textSize = 10f }

        diagCard.addView(diagEngineLine)
        diagCard.addView(diagBoardLine)
        diagCard.addView(diagMoveLine)
        diagCard.addView(diagFenLine)

        val diagBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        redetectBtn = makeActionButton("Re-detect Board", colCard2, colBorder, colPrimary) {
            if (OverlayTelemetry.serviceRunning) {
                startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_REDETECT))
                Toast.makeText(this, "Scanning for chessboard…", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Start the overlay first.", Toast.LENGTH_SHORT).show()
            }
        }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }
        val copyDiagBtn = makeActionButton("Copy Diagnostics", colCard2, colBorder, colText) {
            val report = OverlayTelemetry.exportDiagnosticReport(DeviceProfile.shortDeviceLabel(this))
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Orsted Diagnostics", report))
            Toast.makeText(this, "Diagnostics copied to clipboard.", Toast.LENGTH_SHORT).show()
        }.apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        diagBtns.addView(redetectBtn)
        diagBtns.addView(copyDiagBtn)
        diagCard.addView(diagBtns)
        root.addView(diagCard)

        scroll.addView(root)
        setContentView(scroll)

        refreshPresetUI()
        refreshDashboard()
    }

    override fun onResume() {
        super.onResume()
        refreshDashboard()
        if (!refreshPosted) {
            refreshPosted = true
            uiHandler.postDelayed(refreshTick, 1000L)
        }
    }

    override fun onPause() {
        super.onPause()
        refreshPosted = false
        uiHandler.removeCallbacks(refreshTick)
    }

    private fun styleBadge(tv: TextView, label: String, ok: Boolean) {
        tv.text = label
        if (ok) {
            tv.setTextColor(colPrimary)
            tv.background = roundBg(colPrimarySoft, colPrimaryRing, 99)
        } else {
            tv.setTextColor(colWarn)
            tv.background = roundBg(colWarnSoft, colWarn, 99)
        }
    }

    private fun refreshPresetUI() {
        val current = prefs.perfPreset
        for ((p, tv) in presetChips) {
            val selected = (p == current)
            tv.background = roundBg(
                if (selected) colPrimary else colCard2,
                if (selected) colPrimary else colBorder,
                9
            )
            tv.setTextColor(if (selected) colBtnDark else colMuted)
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(dm)
        val tuning = DeviceProfile.resolve(this, current, dm.widthPixels)
        val capDesc = if (tuning.captureScale > 1) "Half-Res (4x lighter)" else "Full-Res"
        presetSummaryText.text =
            "Active: ${tuning.resolvedPreset.label} • ${tuning.stockfishThreads}T / ${tuning.stockfishHashMb}MB Hash • $capDesc"
    }

    private fun refreshDashboard() {
        val running = OverlayTelemetry.serviceRunning
        statusPill.text = if (running) "ACTIVE" else "STANDBY"
        statusPill.setTextColor(if (running) colPrimary else colMuted)
        statusPill.background = roundBg(
            if (running) colPrimarySoft else colCard2,
            if (running) colPrimaryRing else colBorder,
            99
        )

        primaryBtn.text = if (running) "Restart Capture" else "Start Floating Overlay"
        stopBtn.visibility = if (running) View.VISIBLE else View.GONE

        val canDraw = Settings.canDrawOverlays(this)
        styleBadge(overlayBadge, if (canDraw) "GRANTED" else "ENABLE", canDraw)

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batIgnored = try { pm.isIgnoringBatteryOptimizations(packageName) } catch (_: Exception) { false }
        styleBadge(batteryBadge, if (batIgnored) "UNRESTRICTED" else "TAP TO FIX", batIgnored)

        val sfBin = File(applicationInfo.nativeLibraryDir, "libstockfish.so")
        val sfOk = sfBin.exists() && sfBin.length() > 0L
        val sfMb = if (sfOk) "%.1fMB".format(sfBin.length() / (1024f * 1024f)) else "MISSING"
        styleBadge(engineBinBadge, if (sfOk) "READY ($sfMb)" else "MISSING", sfOk)

        val tplFile = File(filesDir, "piece_templates_v4.bin")
        val learned = tplFile.exists() || OverlayTelemetry.usingLearnedTemplates
        styleBadge(visionBadge, if (learned) "LEARNED (RESET)" else "BUILT-IN", true)

        val depthStr = if (OverlayTelemetry.lastSearchDepth > 0) "d${OverlayTelemetry.lastSearchDepth} • ${OverlayTelemetry.lastSearchMs}ms" else "idle"
        diagEngineLine.text = "Engine : ${OverlayTelemetry.engineStatus} ($depthStr)"

        val r = OverlayTelemetry.lastBoardRect ?: prefs.getBoardRect()
        val rectStr = if (r != null) "${r.width()}px @ y=${r.top}" else "not locked yet"
        val confStr = if (OverlayTelemetry.lastConfidencePct > 0) " • ${OverlayTelemetry.lastConfidencePct}% conf" else ""
        diagBoardLine.text = "Board  : $rectStr$confStr"

        val mv = OverlayTelemetry.lastBestMove.ifEmpty { "—" }
        diagMoveLine.text = "Move   : $mv • ${OverlayTelemetry.lastDiagnosticNote}"

        val fen = OverlayTelemetry.lastFen.ifEmpty { "FEN: waiting for board…" }
        diagFenLine.text = fen
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) {
                Toast.makeText(this, "Background protection is already enabled.", Toast.LENGTH_SHORT).show()
                return
            }
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(i)
        } catch (_: Exception) {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun resetVisionTemplates() {
        runCatching { File(filesDir, "piece_templates_v4.bin").delete() }
        prefs.clearBoardRect()
        if (OverlayTelemetry.serviceRunning) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_RESET_TEMPLATES))
        }
        OverlayTelemetry.usingLearnedTemplates = false
        OverlayTelemetry.lastBoardRect = null
        refreshDashboard()
        Toast.makeText(this, "Templates & saved board reset. Open a starting board to re-learn.", Toast.LENGTH_SHORT).show()
    }

    private fun launchAppOrUrl(pkg: String, fallbackUrl: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launch) }
        } else {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { startActivity(web) }
        }
    }

    private fun beginStartFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Enable 'Display over other apps' for Orsted Overlay", Toast.LENGTH_LONG).show()
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(i, REQ_OVERLAY)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OVERLAY) {
            refreshDashboard()
            if (Settings.canDrawOverlays(this)) beginStartFlow()
        } else if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                val svc = Intent(this, OverlayService::class.java).apply {
                    putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(OverlayService.EXTRA_RESULT_DATA, data)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc)
                } else {
                    startService(svc)
                }
                moveTaskToBack(true)
            } else {
                Toast.makeText(this, "Screen capture permission is required to read the board.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
