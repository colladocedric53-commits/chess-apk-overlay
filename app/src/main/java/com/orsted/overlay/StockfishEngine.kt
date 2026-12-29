package com.orsted.overlay

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class StockfishEngine(
    private val context: Context,
    private val tuning: HardwareTuning,
    private val onStatusChange: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val uciInfoRegex = Regex(
        """ depth (\d+).* multipv (\d+).* score (cp|mate) (-?\d+).*?(?: nps (\d+))?.* pv ([a-h][1-8][a-h][1-8][qrbn]?)(?: ([a-h][1-8][a-h][1-8][qrbn]?))?"""
    )

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    @Volatile var isReady = false
        private set
    @Volatile private var isBusy = false
    @Volatile private var stopSent = false
    @Volatile private var earlyFinish = false
    @Volatile var needsNewGame = false

    private var lastMultiPV = 0
    private var restartBackoffCount = 0
    private var nextAllowedStartAt = 0L
    private val variants = ConcurrentHashMap<Int, MoveVariant>()

    private data class SearchReq(
        val fen: String,
        val movetimeMs: Long,
        val multipv: Int,
        val depth: Int,
        var isPonder: Boolean,
        val fastMateStop: Boolean,
        val startedAtMs: Long = System.currentTimeMillis(),
        val deferreds: MutableList<CompletableDeferred<List<MoveVariant>?>> = mutableListOf(),
        var softJob: Job? = null,
        var hardJob: Job? = null
    ) {
        fun completeAll(res: List<MoveVariant>?) {
            softJob?.cancel()
            hardJob?.cancel()
            deferreds.forEach { if (!it.isCompleted) it.complete(res) }
        }
    }

    private var activeReq: SearchReq? = null
    private var queuedReq: SearchReq? = null

    fun start() {
        synchronized(lock) {
            if (process != null) return
            val now = System.currentTimeMillis()
            if (now < nextAllowedStartAt) return
            updateStatus("Starting native Stockfish…")
            try {
                val bin = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
                if (!bin.exists()) {
                    updateStatus("libstockfish.so missing")
                    OverlayTelemetry.log("Missing libstockfish.so in ${context.applicationInfo.nativeLibraryDir}")
                    return
                }
                val proc = ProcessBuilder(bin.absolutePath)
                    .redirectErrorStream(true)
                    .start()
                process = proc
                writer = proc.outputStream.bufferedWriter()
                reader = proc.inputStream.bufferedReader()

                Thread({
                    try {
                        while (true) {
                            val line = reader?.readLine() ?: break
                            handleLine(line)
                        }
                    } catch (_: Exception) {
                    } finally {
                        synchronized(lock) {
                            if (process === proc) {
                                teardownLocked()
                                restartBackoffCount++
                                val delayMs = (1000L * (1L shl minOf(restartBackoffCount, 4)))
                                nextAllowedStartAt = System.currentTimeMillis() + delayMs
                                OverlayTelemetry.log("Stockfish process exited; retry cooldown ${delayMs}ms")
                            }
                        }
                    }
                }, "StockfishReader").start()

                sendLocked("uci")
            } catch (e: Exception) {
                updateStatus("Engine error: ${e.message}")
                OverlayTelemetry.log("Engine start failed: ${e.message}")
                teardownLocked()
            }
        }
    }

    private fun updateStatus(s: String) {
        OverlayTelemetry.engineStatus = s
        onStatusChange(s)
    }

    fun teardown() {
        synchronized(lock) { teardownLocked() }
        scope.cancel()
    }

    fun clearHash() {
        synchronized(lock) {
            if (isReady && !isBusy) {
                sendLocked("setoption name Clear Hash")
            } else {
                needsNewGame = true
            }
        }
    }

    private fun teardownLocked() {
        activeReq?.completeAll(null); activeReq = null
        queuedReq?.completeAll(null); queuedReq = null
        try { writer?.write("quit\n"); writer?.flush() } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        process = null; writer = null; reader = null
        isReady = false; isBusy = false; stopSent = false; earlyFinish = false; lastMultiPV = 0
        variants.clear()
    }

    fun abortPonder() {
        synchronized(lock) {
            if (queuedReq?.isPonder == true) {
                queuedReq?.completeAll(null)
                queuedReq = null
            }
            if (activeReq?.isPonder == true && !stopSent) {
                stopSent = true
                earlyFinish = false
                sendLocked("stop")
            }
        }
    }

    fun abortActive() {
        synchronized(lock) {
            if (isBusy && !stopSent) {
                stopSent = true
                earlyFinish = false
                sendLocked("stop")
            }
        }
    }

    suspend fun requestSearch(
        fen: String,
        movetimeMs: Long,
        multipv: Int,
        isPonder: Boolean,
        depthLimit: Int,
        fastMateStop: Boolean = false
    ): List<MoveVariant>? {
        val deferred = CompletableDeferred<List<MoveVariant>?>()
        synchronized(lock) {
            if (!isReady || process == null) return null
            val act = activeReq
            if (act != null && !stopSent && act.fen == fen && act.multipv == multipv && (act.depth == depthLimit || !isPonder)) {
                if (!isPonder) act.isPonder = false
                act.deferreds.add(deferred)
                return@synchronized
            }
            val q = queuedReq
            if (q != null && q.fen == fen && q.multipv == multipv && q.depth == depthLimit) {
                if (!isPonder) q.isPonder = false
                q.deferreds.add(deferred)
                return@synchronized
            }
            if (isPonder && ((isBusy && !stopSent) || queuedReq != null)) {
                return null
            }
            queuedReq?.completeAll(null)
            queuedReq = SearchReq(fen, movetimeMs, multipv, depthLimit, isPonder, fastMateStop, System.currentTimeMillis(), mutableListOf(deferred))
            if (isBusy) {
                if (!stopSent) {
                    stopSent = true
                    earlyFinish = false
                    sendLocked("stop")
                }
            } else {
                dispatchNextLocked()
            }
        }
        return deferred.await()
    }

    private fun sendLocked(cmd: String) {
        try {
            writer?.write(cmd)
            writer?.newLine()
            writer?.flush()
        } catch (_: Exception) {}
    }

    private fun dispatchNextLocked() {
        if (!isReady || process == null || isBusy || queuedReq == null) return
        val req = queuedReq!!
        queuedReq = null
        activeReq = req
        isBusy = true
        stopSent = false
        earlyFinish = false
        variants.clear()

        if (needsNewGame) {
            sendLocked("ucinewgame")
            needsNewGame = false
        }
        if (req.multipv != lastMultiPV) {
            sendLocked("setoption name MultiPV value ${req.multipv}")
            lastMultiPV = req.multipv
        }
        sendLocked("position fen ${req.fen}")
        if (req.depth > 0) sendLocked("go depth ${req.depth} movetime ${req.movetimeMs}")
        else sendLocked("go movetime ${req.movetimeMs}")

        val softMs = req.movetimeMs + (if (req.isPonder) 1200L else 3000L)
        req.softJob = scope.launch {
            delay(softMs)
            synchronized(lock) {
                if (activeReq !== req) return@launch
                stopSent = true
                earlyFinish = false
                sendLocked("stop")
                req.hardJob = scope.launch {
                    delay(2500L)
                    synchronized(lock) {
                        if (activeReq !== req) return@launch
                        teardownLocked()
                        start()
                    }
                }
            }
        }
    }

    private fun handleLine(line: String) {
        if (line == "uciok") {
            synchronized(lock) {
                sendLocked("setoption name Threads value ${tuning.stockfishThreads}")
                sendLocked("setoption name Hash value ${tuning.stockfishHashMb}")
                sendLocked("setoption name Ponder value false")
                sendLocked("isready")
            }
            return
        }
        if (line == "readyok") {
            synchronized(lock) {
                isReady = true
                restartBackoffCount = 0
                updateStatus("Engine Ready (arm64 • ${tuning.stockfishThreads}T/${tuning.stockfishHashMb}M)")
                OverlayTelemetry.log("Stockfish ready (${tuning.stockfishThreads}T, ${tuning.stockfishHashMb}MB)")
                dispatchNextLocked()
            }
            return
        }
        if (activeReq != null && !stopSent && line.contains(" pv ") && line.contains(" multipv ")) {
            val m = uciInfoRegex.find(line)
            if (m != null) {
                val depth = m.groupValues[1].toIntOrNull() ?: 0
                val idx = m.groupValues[2].toIntOrNull() ?: return
                val isMate = m.groupValues[3] == "mate"
                val rawScore = m.groupValues[4].toIntOrNull() ?: 0
                val nps = m.groupValues[5].toLongOrNull() ?: 0L
                val evalScore = if (isMate) (if (rawScore > 0) 100.0 else -100.0) else rawScore / 100.0
                val mv = m.groupValues[6]
                val ponder = m.groupValues[7].ifEmpty { null }
                variants[idx] = MoveVariant(mv, ponder, evalScore, if (isMate) rawScore else 0)

                val act = activeReq
                if (act != null && !act.isPonder && idx == 1) {
                    OverlayTelemetry.lastSearchDepth = depth
                    if (nps > 0L) OverlayTelemetry.lastSearchNps = nps
                }
                if (act != null && act.fastMateStop && !act.isPonder && act.multipv == 1 && idx == 1 && isMate && rawScore in 1..2 && depth >= 4) {
                    synchronized(lock) {
                        if (activeReq === act && !stopSent) {
                            earlyFinish = true
                            stopSent = true
                            sendLocked("stop")
                        }
                    }
                }
            }
            return
        }
        if (line.startsWith("bestmove")) {
            val finished: SearchReq?
            val wasAborted: Boolean
            val res: List<MoveVariant>
            synchronized(lock) {
                finished = activeReq
                wasAborted = stopSent && !earlyFinish
                activeReq = null
                isBusy = false
                stopSent = false
                earlyFinish = false
                res = (1..8).mapNotNull { variants[it] }
                variants.clear()
                dispatchNextLocked()
            }
            if (finished != null && !finished.isPonder && !wasAborted) {
                OverlayTelemetry.lastSearchMs = (System.currentTimeMillis() - finished.startedAtMs).coerceAtLeast(1L)
            }
            finished?.completeAll(if (wasAborted) null else res)
        }
    }
}
