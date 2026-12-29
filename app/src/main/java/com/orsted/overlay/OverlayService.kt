package com.orsted.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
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
        private const val NOTIF_CHANNEL = "orsted_overlay_ch"
        private const val NOTIF_ID = 1038
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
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
    private var lastAutoDetectAt = 0L
    private var noBoardStreak = 0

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
        startForegroundCompat()
        if (panelView != null) return START_STICKY

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = Prefs(this)
        soundFx = SoundFx(this.prefs)

        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        boardReader = BoardReader(this, dm.widthPixels, dm.heightPixels, dm.densityDpi)

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultCode == Activity.RESULT_OK && resultData != null) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = mpm.getMediaProjection(resultCode, resultData)
            projection?.let { boardReader.startCapture(it) }
        }

        engine = StockfishEngine(this) { status ->
            mainHandler.post { panelView?.updateStatus(null, status) }
        }
        ponder = TurboPonder(engine, prefs)
        engine.start()

        val initialRect = prefs.getBoardRect() ?: Rect(0, dm.heightPixels / 4, dm.widthPixels, dm.heightPixels / 4 + dm.widthPixels)
        attachArrowOverlay(initialRect)
        attachFloatingPanel()

        val savedKey = prefs.licenseKey
        if (savedKey.isEmpty()) {
            panelView?.setAuthState(false)
        } else if (prefs.validUntil > System.currentTimeMillis()) {
            hasValidKey = true
            panelView?.setAuthState(true, prefs.expiryDate)
            panelView?.updateStatus("Auto-detecting board…", "Open any Chess.com game")
        } else {
            onSubmitKey(savedKey)
        }

        startBackgroundPollLoop()
        return START_STICKY
    }

    private fun startBackgroundPollLoop() {
        pollJob?.cancel()
        pollJob = serviceScope.launch(Dispatchers.Default) {
            while (isActive) {
                val pollMs = if (prefs.useBulletMode) 60L else 180L
                try {
                    if (hasValidKey && calView == null) {
                        val now = System.currentTimeMillis()
                        // Auto-detect board on startup and periodically (every 1.2s) to track Bot <-> Live shifts automatically!
                        if (!manualRectLocked && (activeBoardRect == null || now - lastAutoDetectAt >= 1200L)) {
                            lastAutoDetectAt = now
                            val found = boardReader.autoDetectBoard()
                            if (found != null) {
                                noBoardStreak = 0
                                val cur = activeBoardRect
                                if (cur == null || abs(cur.top - found.top) > 2 || abs(cur.width() - found.width()) > 2) {
                                    activeBoardRect = found
                                    prefs.saveBoardRect(found)
                                    withContext(Dispatchers.Main) {
                                        updateArrowBounds(found)
                                        if (cur == null) {
                                            panelView?.updateStatus("Board locked!", "Reading pieces…")
                                        }
                                    }
                                }
                            } else {
                                noBoardStreak++
                                if (noBoardStreak >= 3 && activeBoardRect != null) {
                                    // User left the chess board (menu/lobby) -> hide stale arrow
                                    withContext(Dispatchers.Main) { clearArrowAndState() }
                                }
                            }
                        }

                        val rect = activeBoardRect
                        if (rect != null) {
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
        val notif = Notification.Builder(this, NOTIF_CHANNEL)
            .setContentTitle("Orsted Chess Overlay")
            .setContentText("Running arm64 engine over Chess.com")
            .setSmallIcon(android.R.drawable.ic_media_play)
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
        try { wm.updateViewLayout(av, lp) } catch (_: Exception) {}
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

            if (prefs.useTurbo && ChessRules.validateGrid(snap.grid, snap.turn) == 0) {
                val oppFen = ChessRules.toFen(snap.grid, snap.turn, snap.castling)
                ponder.startForOpponentPosition(oppFen, snap.turn)
            }
            return
        }

        wasMyTurn = true
        if (ChessRules.validateGrid(snap.grid, snap.turn) != 0) return

        val fen = ChessRules.toFen(snap.grid, snap.turn, snap.castling)
        val cacheKey = "${fen}_${prefs.targetElo}"
        if (cacheKey == noMovesFenKey) return
        if (cacheKey == lastFenKey && (currentMoves.isNotEmpty() || inFlight)) return

        analyzeFen(fen, snap.turn, snap.userIsWhite)
    }

    private fun analyzeFen(fen: String, turn: Char, userIsWhite: Boolean) {
        val cacheKey = "${fen}_${prefs.targetElo}"
        delayJob?.cancel()
        lastFenKey = cacheKey

        AppConstants.OPENING_BOOK[fen]?.let { book ->
            val list = listOf(book)
            currentMoves = list
            renderResult(list, fen, turn, userIsWhite)
            return
        }

        ponder.cache.remove(cacheKey)?.let { cached ->
            ponder.cancelAll(clearCache = false)
            putCache(cacheKey, cached)
            currentMoves = cached.finalMoves
            renderResult(cached.finalMoves, fen, turn, userIsWhite)
            return
        }

        fenCache[cacheKey]?.let { cached ->
            currentMoves = cached.finalMoves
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
                EloEngine.getSearchDepth(targetElo)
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
                val userLbl = if (userIsWhite) "White" else "Black"
                val turnLbl = if (turn == 'w') "White" else "Black"
                panelView?.showMoves(moves, userIsWhite, "You: $userLbl • Turn: $turnLbl")
                if (moves.isNotEmpty()) {
                    val coords = arrowView?.showMove(moves[0].move, !userIsWhite)
                    boardReader.setActiveArrow(coords)
                    ponder.prepareHint(fen, moves[0])
                    if (fen != soundPlayedForFen) {
                        soundFx.play(ChessRules.getMoveType(fen, moves[0].move))
                        soundPlayedForFen = fen
                    }
                }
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
            } else {
                hasValidKey = false
                prefs.validUntil = 0L
                panelView?.setAuthState(false)
                panelView?.updateStatus(res.statusMsg, res.infoMsg)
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
        // First try instant auto-detect! Only show manual box if user taps again or no board found.
        manualRectLocked = false
        lastAutoDetectAt = 0L
        clearArrowAndState()
        serviceScope.launch {
            val found = withContext(Dispatchers.Default) { boardReader.autoDetectBoard() }
            if (found != null) {
                activeBoardRect = found
                prefs.saveBoardRect(found)
                updateArrowBounds(found)
                boardReader.resetGameState()
                panelView?.updateStatus("Board auto-detected!", "Top: ${found.top}px • Size: ${found.width()}px")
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
                updateArrowBounds(rect)
                boardReader.resetGameState()
                clearArrowAndState()
                panelView?.updateStatus("Manual box saved", "Reading board…")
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
        boardReader.stopCapture()
        projection?.stop()
        engine.teardown()
        soundFx.release()
        super.onDestroy()
    }
}
