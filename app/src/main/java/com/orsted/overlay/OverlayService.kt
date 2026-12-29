package com.orsted.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.random.Random

class OverlayService : Service(), FloatingPanelView.Callbacks {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_REDETECT = "com.orsted.overlay.ACTION_REDETECT"
        const val ACTION_RESET_TEMPLATES = "com.orsted.overlay.ACTION_RESET_TEMPLATES"
        const val ACTION_STOP = "com.orsted.overlay.ACTION_STOP"
        private const val NOTIF_CHANNEL = "orsted_overlay_ch"
        private const val NOTIF_ID = 1038
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var wm: WindowManager
    private lateinit var powerManager: PowerManager
    private lateinit var prefs: Prefs
    private lateinit var tuning: HardwareTuning
    private lateinit var engine: StockfishEngine
    private lateinit var ponder: TurboPonder
    private lateinit var soundFx: SoundFx
    private lateinit var boardReader: BoardReader

    private var projection: MediaProjection? = null
    private var panelView: FloatingPanelView? = null
    private var arrowView: ArrowOverlayView? = null
    private var arrowParams: WindowManager.LayoutParams? = null
    private var calView: CalibrationOverlayView? = null

    @Volatile private var activeBoardRect: Rect? = null
    @Volatile private var manualRectLocked = false
    private var lastBoardCheckAt = 0L
    private var lastAutoDetectFrameVer = -1L
    private var noBoardStreak = 0
    private var invalidBoardSince = 0L

    private val fenCache = LinkedHashMap<String, MoveResult>()
    private var hasValidKey = false
    private var lastFenKey = ""
    private var noMovesFenKey = ""
    private var soundPlayedForFen = ""
    private var currentMoves: List<FinalMove> = emptyList()
    private var inFlight = false
    private var wasMyTurn = false
    private var delayJob: Job? = null
    private var pollJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REDETECT -> {
                if (panelView != null) onRequestCalibrate()
                return START_STICKY
            }
            ACTION_RESET_TEMPLATES -> {
                if (::boardReader.isInitialized) {
                    boardReader.resetLearnedTemplates()
                    boardReader.resetGameState()
                    clearArrowAndState()
                    panelView?.updateStatus("Templates reset", "Open a starting board to learn")
                }
                return START_STICKY
            }
        }

        startForegroundCompat()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)

        if (panelView != null) {
            if (resultCode == Activity.RESULT_OK && resultData != null) {
                attachProjection(resultCode, resultData)
            }
            return START_STICKY
        }

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        prefs = Prefs(this)
        soundFx = SoundFx(this.prefs)

        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        tuning = DeviceProfile.resolve(this, prefs.perfPreset, dm.widthPixels)
        OverlayTelemetry.serviceRunning = true
        OverlayTelemetry.activePresetLabel = tuning.resolvedPreset.label
        OverlayTelemetry.log("Service started • preset=${tuning.resolvedPreset.label} • ${dm.widthPixels}x${dm.heightPixels}")

        boardReader = BoardReader(this, dm.widthPixels, dm.heightPixels, dm.densityDpi, tuning.captureScale)

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            attachProjection(resultCode, resultData)
        }

        engine = StockfishEngine(this, tuning) { status ->
            mainHandler.post { panelView?.updateStatus(null, status) }
        }
        ponder = TurboPonder(engine, prefs, tuning)
        engine.start()

        val savedRect = prefs.getBoardRect()
        if (savedRect != null) {
            activeBoardRect = savedRect
            OverlayTelemetry.lastBoardRect = savedRect
        }
        val initialRect = savedRect ?: Rect(0, dm.heightPixels / 4, dm.widthPixels, dm.heightPixels / 4 + dm.widthPixels)
        attachArrowOverlay(initialRect)
        attachFloatingPanel()

        val savedKey = prefs.licenseKey
        if (savedKey.isEmpty()) {
            panelView?.setAuthState(false)
        } else if (prefs.validUntil > System.currentTimeMillis()) {
            hasValidKey = true
            panelView?.setAuthState(true, prefs.expiryDate)
            panelView?.updateStatus(
                if (savedRect != null) "Board ready" else "Auto-detecting board…",
                "Open any Chess.com or Lichess game"
            )
        } else {
            onSubmitKey(savedKey)
        }

        startBackgroundPollLoop()
        return START_STICKY
    }

    private fun attachProjection(resultCode: Int, resultData: Intent) {
        try { projection?.stop() } catch (_: Exception) {}
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(resultCode, resultData)
        projection = proj
        proj?.let {
            boardReader.startCapture(it) {
                mainHandler.post {
                    panelView?.updateStatus("Capture stopped", "Re-open app to restart")
                    clearArrowAndState()
                }
            }
        }
    }

    private fun startBackgroundPollLoop() {
        pollJob?.cancel()
        pollJob = serviceScope.launch(Dispatchers.Default) {
            while (isActive) {
                val interactive = try { powerManager.isInteractive } catch (_: Exception) { true }
                if (!interactive) {
                    ponder.cancelAll(clearCache = false)
                    delay(650L)
                    continue
                }

                val bullet = prefs.useBulletMode
                val idle = currentMoves.isNotEmpty() || inFlight
                val pollMs = when {
                    bullet && idle -> tuning.bulletPollIdleMs
                    bullet -> tuning.bulletPollActiveMs
                    idle -> tuning.stdPollIdleMs
                    else -> tuning.stdPollActiveMs
                }

                try {
                    if (hasValidKey && calView == null) {
                        val now = System.currentTimeMillis()
                        val hasFrame = boardReader.refreshFrame()
                        val fVer = boardReader.currentFrameVersion()

                        if (!manualRectLocked && hasFrame) {
                            val cur = activeBoardRect
                            if (cur == null) {
                                // Not locked yet: run full scan at most every 1.2s when frame changes
                                if (now - lastBoardCheckAt >= 1200L && fVer != lastAutoDetectFrameVer) {
                                    lastBoardCheckAt = now
                                    lastAutoDetectFrameVer = fVer
                                    val found = boardReader.autoDetectBoard()
                                    if (found != null) {
                                        noBoardStreak = 0
                                        activeBoardRect = found
                                        prefs.saveBoardRect(found)
                                        OverlayTelemetry.lastBoardRect = found
                                        OverlayTelemetry.log("Board locked at ${found.left},${found.top} (${found.width()}px)")
                                        withContext(Dispatchers.Main) {
                                            updateArrowBounds(found)
                                            panelView?.updateStatus("Board locked!", "Reading pieces…")
                                        }
                                    }
                                }
                            } else if (now - lastBoardCheckAt >= 2000L && fVer != lastAutoDetectFrameVer) {
                                // Already locked: ultra-fast O(64px) presence verify; full scan ONLY if board vanished/shifted!
                                lastBoardCheckAt = now
                                lastAutoDetectFrameVer = fVer
                                if (boardReader.isBoardStillPresent(cur)) {
                                    noBoardStreak = 0
                                } else {
                                    val found = boardReader.autoDetectBoard()
                                    if (found != null) {
                                        noBoardStreak = 0
                                        if (abs(cur.top - found.top) > 3 || abs(cur.width() - found.width()) > 3) {
                                            activeBoardRect = found
                                            prefs.saveBoardRect(found)
                                            OverlayTelemetry.lastBoardRect = found
                                            OverlayTelemetry.log("Board shifted to ${found.left},${found.top} (${found.width()}px)")
                                            withContext(Dispatchers.Main) { updateArrowBounds(found) }
                                        }
                                    } else {
                                        noBoardStreak++
                                        if (noBoardStreak >= 2) {
                                            withContext(Dispatchers.Main) { clearArrowAndState() }
                                        }
                                    }
                                }
                            }
                        }

                        val rect = activeBoardRect
                        if (rect != null && hasFrame) {
                            val snap = boardReader.readBoard(rect)
                            if (snap != null) {
                                withContext(Dispatchers.Main) { handleSnapshot(snap) }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
                delay(pollMs)
            }
        }
    }

    private fun clearArrowAndState() {
        delayJob?.cancel()
        currentMoves = emptyList()
        lastFenKey = ""
        noMovesFenKey = ""
        arrowView?.showMove(null, false)
        boardReader.setActiveArrow(null)
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(NOTIF_CHANNEL, "Orsted Chess Overlay", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)

        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openAppIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), piFlags
        )
        val redetectIntent = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_REDETECT), piFlags
        )
        val stopIntent = PendingIntent.getService(
            this, 2, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), piFlags
        )

        val notif = Notification.Builder(this, NOTIF_CHANNEL)
            .setContentTitle("Orsted Chess Overlay v2")
            .setContentText("Active • Tap to open Control Center")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openAppIntent)
            .addAction(Notification.Action.Builder(null, "Re-detect", redetectIntent).build())
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun attachArrowOverlay(rect: Rect) {
        val av = ArrowOverlayView(this)
        av.setThemeColor(prefs.getTheme().arrow, prefs.useSmoothMode)
        val lp = WindowManager.LayoutParams(
            rect.width(), rect.height(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = rect.left
            y = rect.top
        }
        wm.addView(av, lp)
        arrowView = av
        arrowParams = lp
    }

    private fun updateArrowBounds(rect: Rect) {
        val lp = arrowParams ?: return
        val av = arrowView ?: return
        lp.x = rect.left
        lp.y = rect.top
        lp.width = rect.width()
        lp.height = rect.height()
        try {
            wm.updateViewLayout(av, lp)
            av.postInvalidate()
        } catch (_: Exception) {}
    }

    private fun attachFloatingPanel() {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 120
        }
        val pv = FloatingPanelView(this, prefs, wm, lp, this)
        wm.addView(pv, lp)
        panelView = pv
    }

    private fun handleSnapshot(snap: BoardReader.BoardSnapshot) {
        if (snap.isNewGame) {
            fenCache.clear()
            ponder.cancelAll(clearCache = true)
            engine.needsNewGame = true
            soundPlayedForFen = ""
            invalidBoardSince = 0L
            clearArrowAndState()
        }

        val userChar = if (snap.userIsWhite) 'w' else 'b'
        val isMyTurn = (snap.turn == userChar)

        if (!isMyTurn) {
            delayJob?.cancel()
            if (currentMoves.isNotEmpty()) {
                clearArrowAndState()
            }
            if (wasMyTurn) engine.abortActive()
            wasMyTurn = false
            invalidBoardSince = 0L

            if (prefs.useTurbo && ChessRules.validateGrid(snap.grid, snap.turn) == 0) {
                val oppFen = ChessRules.toFen(snap.grid, snap.turn, snap.castling, snap.epSquare)
                OverlayTelemetry.lastFen = oppFen
                ponder.startForOpponentPosition(oppFen, snap.turn)
            }
            return
        }

        wasMyTurn = true
        val vCode = ChessRules.validateGrid(snap.grid, snap.turn)
        if (vCode != 0) {
            val now = System.currentTimeMillis()
            if (invalidBoardSince == 0L) invalidBoardSince = now
            else if (now - invalidBoardSince > 1500L) {
                OverlayTelemetry.lastDiagnosticNote = "Grid validation rejected (code $vCode)"
                panelView?.updateStatus("Waiting for clean board…", "Check alignment (code $vCode)")
            }
            return
        }
        invalidBoardSince = 0L

        if (ChessRules.isInsufficientMaterial(snap.grid)) {
            noMovesFenKey = ChessRules.toFen(snap.grid, snap.turn, snap.castling, snap.epSquare) + "_" + prefs.targetElo
            clearArrowAndState()
            panelView?.updateStatus("game over", "insufficient material")
            return
        }

        val fen = ChessRules.toFen(snap.grid, snap.turn, snap.castling, snap.epSquare)
        OverlayTelemetry.lastFen = fen
        val cacheKey = "${fen}_${prefs.targetElo}"
        if (cacheKey == noMovesFenKey) return
        if (cacheKey == lastFenKey && (currentMoves.isNotEmpty() || inFlight)) return

        analyzeFen(fen, snap.turn, snap.userIsWhite)
    }

    private fun analyzeFen(fen: String, turn: Char, userIsWhite: Boolean) {
        val cacheKey = "${fen}_${prefs.targetElo}"
        delayJob?.cancel()
        lastFenKey = cacheKey

        // Opening book lookup (normalize ep field to '-' for book matching)
        val bookKey = fen.split(" ").let { p -> if (p.size >= 3) "${p[0]} ${p[1]} ${p[2]} - 0 1" else fen }
        AppConstants.OPENING_BOOK[bookKey]?.let { book ->
            val list = listOf(book)
            currentMoves = list
            OverlayTelemetry.lastDiagnosticNote = "Book hit (${book.text})"
            renderResult(list, fen, turn, userIsWhite)
            return
        }

        ponder.cache.remove(cacheKey)?.let { raw ->
            ponder.cancelAll(clearCache = false)
            val built = EloEngine.buildMoveResultFromVariants(
                raw.variants, fen, turn, prefs.targetElo, prefs.useBulletMode
            )
            putCache(cacheKey, built)
            currentMoves = built.finalMoves
            OverlayTelemetry.lastDiagnosticNote = "Turbo hit (0ms)"
            renderResult(built.finalMoves, fen, turn, userIsWhite)
            return
        }

        fenCache[cacheKey]?.let { cached ->
            currentMoves = cached.finalMoves
            OverlayTelemetry.lastDiagnosticNote = "Cache hit"
            renderResult(cached.finalMoves, fen, turn, userIsWhite)
            return
        }

        if (!engine.isReady) {
            lastFenKey = ""
            panelView?.updateStatus("initializing…", "Engine starting…")
            engine.start()
            return
        }

        ponder.cancelAll(clearCache = false)
        inFlight = true
        val userLbl = if (userIsWhite) "White" else "Black"
        val turnLbl = if (turn == 'w') "White" else "Black"
        panelView?.updateStatus("analyzing…", "You: $userLbl • Turn: $turnLbl")

        serviceScope.launch {
            val targetElo = prefs.targetElo
            val bullet = prefs.useBulletMode
            val variants = engine.requestSearch(
                fen,
                EloEngine.getSearchMovetime(targetElo, bullet),
                EloEngine.getDesiredMultiPV(targetElo, bullet),
                false,
                EloEngine.getSearchDepth(targetElo, bullet),
                fastMateStop = bullet
            )
            inFlight = false
            if (lastFenKey != cacheKey) return@launch
            if (variants == null) {
                lastFenKey = ""
                return@launch
            }
            if (variants.isNotEmpty()) {
                val res = EloEngine.buildMoveResultFromVariants(variants, fen, turn, targetElo, bullet)
                putCache(cacheKey, res)
                currentMoves = res.finalMoves
                OverlayTelemetry.lastDiagnosticNote = "Search ok (${OverlayTelemetry.lastSearchMs}ms d${OverlayTelemetry.lastSearchDepth})"
                renderResult(res.finalMoves, fen, turn, userIsWhite)
            } else {
                val legalCount = ChessRules.generateLegalMoves(fen).size
                if (legalCount == 0) {
                    noMovesFenKey = cacheKey
                    currentMoves = emptyList()
                    arrowView?.showMove(null, !userIsWhite)
                    boardReader.setActiveArrow(null)
                    panelView?.updateStatus("game over", "checkmate / draw")
                    engine.needsNewGame = true
                } else {
                    lastFenKey = ""
                }
            }
        }
    }

    private fun renderResult(moves: List<FinalMove>, fen: String, turn: Char, userIsWhite: Boolean) {
        val delayMs = if (prefs.useBulletMode || !prefs.useHumanDelay) 0L else Random.nextLong(600L, 1800L)
        val expectedKey = "${fen}_${prefs.targetElo}"
        val apply = {
            if (lastFenKey == expectedKey) {
                if (moves.isNotEmpty()) {
                    OverlayTelemetry.lastBestMove = "${moves[0].text} (${moves[0].move})"
                    val coords = arrowView?.showMove(moves[0].move, !userIsWhite)
                    boardReader.setActiveArrow(coords)
                    ponder.prepareHint(fen, moves[0])
                    if (fen != soundPlayedForFen) {
                        if (!prefs.useLiteMode && !prefs.useSmoothMode) {
                            soundFx.play(ChessRules.getMoveType(fen, moves[0].move))
                        }
                        soundPlayedForFen = fen
                    }
                }
                val userLbl = if (userIsWhite) "White" else "Black"
                val turnLbl = if (turn == 'w') "White" else "Black"
                panelView?.showMoves(moves, userIsWhite, "You: $userLbl • Turn: $turnLbl")
            }
        }
        if (delayMs > 0L) {
            panelView?.updateStatus("thinking (delay)…")
            delayJob = serviceScope.launch {
                delay(delayMs)
                apply()
            }
        } else {
            apply()
        }
    }

    private fun putCache(key: String, res: MoveResult) {
        fenCache[key] = res
        if (fenCache.size > AppConstants.CACHE_MAX) {
            val firstKey = fenCache.keys.firstOrNull()
            if (firstKey != null) fenCache.remove(firstKey)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            fenCache.clear()
            if (::ponder.isInitialized) ponder.cancelAll(clearCache = true)
            if (::engine.isInitialized) engine.clearHash()
            OverlayTelemetry.log("Low memory trim ($level): cleared caches")
        }
    }

    override fun onSubmitKey(key: String) {
        if (key.isEmpty() || key.length > 50) {
            panelView?.updateStatus("Invalid key length.", "")
            return
        }
        prefs.licenseKey = key
        hasValidKey = false
        panelView?.updateStatus("Validating key…", "")
        serviceScope.launch {
            val res = LicenseClient.validate(key, prefs.getDeviceHwid())
            if (res.ok) {
                hasValidKey = true
                prefs.validUntil = System.currentTimeMillis() + 24L * 60 * 60 * 1000
                if (res.expiresAt != null) prefs.expiryDate = res.expiresAt
                panelView?.setAuthState(true, res.expiresAt)
                panelView?.updateStatus(res.statusMsg, "Auto-detecting board…")
                OverlayTelemetry.log("License validated")
            } else {
                hasValidKey = false
                prefs.validUntil = 0L
                panelView?.setAuthState(false)
                panelView?.updateStatus(res.statusMsg, res.infoMsg)
                OverlayTelemetry.log("License rejected: ${res.statusMsg}")
            }
        }
    }

    override fun onClearKey() {
        prefs.licenseKey = ""
        prefs.validUntil = 0L
        prefs.expiryDate = ""
        hasValidKey = false
        clearArrowAndState()
        panelView?.setAuthState(false)
        panelView?.updateStatus("Cleared.", "")
    }

    override fun onEloChanged(elo: Int, finalChange: Boolean) {
        prefs.targetElo = elo
        if (finalChange) {
            fenCache.clear()
            ponder.cancelAll(clearCache = true)
            lastFenKey = ""; noMovesFenKey = ""
        }
    }

    override fun onModesChanged() {
        if (!prefs.useTurbo) ponder.cancelAll(clearCache = true)
        if (!prefs.useHumanDelay) delayJob?.cancel()
        arrowView?.setThemeColor(prefs.getTheme().arrow, prefs.useSmoothMode)
    }

    override fun onThemeChanged(theme: OverlayTheme) {
        arrowView?.setThemeColor(theme.arrow, prefs.useSmoothMode)
    }

    override fun onFlipTurn() {
        boardReader.flipTurnManual()
        clearArrowAndState()
        panelView?.updateStatus("Turn flipped", "Re-reading board…")
    }

    override fun onRequestCalibrate() {
        manualRectLocked = false
        lastBoardCheckAt = 0L
        lastAutoDetectFrameVer = -1L
        clearArrowAndState()
        serviceScope.launch {
            val found = withContext(Dispatchers.Default) { boardReader.autoDetectBoard() }
            if (found != null) {
                activeBoardRect = found
                prefs.saveBoardRect(found)
                OverlayTelemetry.lastBoardRect = found
                updateArrowBounds(found)
                boardReader.resetGameState()
                panelView?.updateStatus("Board auto-detected!", "Top: ${found.top}px • Size: ${found.width()}px")
                OverlayTelemetry.log("Manual auto-detect locked: ${found.width()}px @ y=${found.top}")
            } else {
                openManualBoxFallback()
            }
        }
    }

    private fun openManualBoxFallback() {
        if (calView != null) return
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val initRect = activeBoardRect ?: prefs.getBoardRect() ?: Rect(0, dm.heightPixels / 4, dm.widthPixels, dm.heightPixels / 4 + dm.widthPixels)
        val cv = CalibrationOverlayView(
            this,
            initRect,
            onConfirmBox = { rect ->
                removeCalibrationView()
                manualRectLocked = true
                activeBoardRect = rect
                prefs.saveBoardRect(rect)
                OverlayTelemetry.lastBoardRect = rect
                updateArrowBounds(rect)
                boardReader.resetGameState()
                clearArrowAndState()
                panelView?.updateStatus("Manual box saved", "Reading board…")
                OverlayTelemetry.log("Manual calibration saved: ${rect.left},${rect.top} (${rect.width()}px)")
            },
            onAutoDetect = {
                removeCalibrationView()
                onRequestCalibrate()
            },
            onCancel = { removeCalibrationView() }
        )
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(cv, lp)
        calView = cv
    }

    private fun removeCalibrationView() {
        calView?.let { runCatching { wm.removeView(it) } }
        calView = null
    }

    override fun onStopService() {
        stopSelf()
    }

    override fun onDestroy() {
        pollJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        removeCalibrationView()
        panelView?.let { runCatching { wm.removeView(it) } }
        arrowView?.let { runCatching { wm.removeView(it) } }
        if (::ponder.isInitialized) ponder.shutdown()
        if (::boardReader.isInitialized) boardReader.stopCapture()
        projection?.stop()
        if (::engine.isInitialized) engine.teardown()
        if (::soundFx.isInitialized) soundFx.release()
        OverlayTelemetry.resetOnStop()
        super.onDestroy()
    }
}
