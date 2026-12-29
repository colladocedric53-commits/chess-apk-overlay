package com.orsted.overlay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class TurboPonder(
    private val engine: StockfishEngine,
    private val prefs: Prefs
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runId = AtomicInteger(0)

    @Volatile var isActive = false
        private set
    @Volatile private var lastPredictedFen = ""

    data class PonderHint(val oppFen: String, val nextMyFen: String)
    @Volatile private var lastHint: PonderHint? = null

    val cache = ConcurrentHashMap<String, MoveResult>()

    fun cancelAll(clearCache: Boolean = false) {
        runId.incrementAndGet()
        isActive = false
        engine.abortPonder()
        if (clearCache) {
            cache.clear()
            lastPredictedFen = ""
            lastHint = null
        }
    }

    fun prepareHint(myFen: String, move: FinalMove) {
        lastHint = null
        if (!prefs.useTurbo || move.ponder.isNullOrEmpty()) return
        val oppFen = ChessRules.applyUciToFen(myFen, move.move) ?: return
        val nextMyFen = ChessRules.applyUciToFen(oppFen, move.ponder) ?: return
        lastHint = PonderHint(oppFen, nextMyFen)
    }

    fun startForOpponentPosition(oppFen: String, oppTurn: Char) {
        if (!prefs.useTurbo || !engine.isReady || isActive) return
        if (oppFen == lastPredictedFen) return
        if (AppConstants.OPENING_BOOK.containsKey(oppFen)) return

        val myRunId = runId.incrementAndGet()
        isActive = true
        lastPredictedFen = oppFen
        cache.clear()

        scope.launch {
            try {
                val targetElo = prefs.targetElo
                val bullet = prefs.useBulletMode
                val mpv = EloEngine.getDesiredMultiPV(targetElo, bullet)
                val dep = EloEngine.getSearchDepth(targetElo)
                val yourTurn = if (oppTurn == 'w') 'b' else 'w'
                val seen = LinkedHashSet<String>()
                val queue = mutableListOf<String>()

                // 1. Priority 0ms PV ponder hint
                val hint = lastHint
                if (hint != null && hint.oppFen == oppFen) {
                    seen.add(hint.nextMyFen)
                    queue.add(hint.nextMyFen)
                    val variants = engine.requestSearch(hint.nextMyFen, AppConstants.PONDER_SLICE_MS, mpv, true, dep)
                    if (runId.get() != myRunId || !isActive) return@launch
                    if (!variants.isNullOrEmpty()) {
                        cache["${hint.nextMyFen}_$targetElo"] =
                            EloEngine.buildMoveResultFromVariants(variants, hint.nextMyFen, yourTurn, targetElo, bullet)
                    }
                }

                // 2. Discover opponent's top 6 replies in one 100ms slice
                val oppVariants = engine.requestSearch(oppFen, AppConstants.PONDER_SLICE_MS, 6, true, 0)
                if (runId.get() != myRunId || !isActive) return@launch
                oppVariants?.forEach { v ->
                    if (queue.size < AppConstants.TURBO_CACHE_MAX) {
                        val nf = ChessRules.applyUciToFen(oppFen, v.move)
                        if (nf != null && seen.add(nf)) queue.add(nf)
                    }
                }

                // 3. Append remaining legal moves (checks/captures/promotions first)
                if (queue.size < AppConstants.TURBO_CACHE_MAX) {
                    val legal = ChessRules.generateLegalMoves(oppFen).sortedByDescending { m ->
                        (if (m.isCheck) 3 else 0) + (if (m.captured != '.') 2 else 0) + (if (m.promotion != '.') 2 else 0)
                    }
                    for (m in legal) {
                        if (queue.size >= AppConstants.TURBO_CACHE_MAX) break
                        val nf = ChessRules.applyUciToFen(oppFen, m.uci)
                        if (nf != null && seen.add(nf)) queue.add(nf)
                    }
                }

                // 4. Pass 1: 100ms slice per reply
                for (nextFen in queue) {
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    val key = "${nextFen}_$targetElo"
                    if (cache.containsKey(key)) continue
                    val variants = engine.requestSearch(nextFen, AppConstants.PONDER_SLICE_MS, mpv, true, dep)
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    if (!variants.isNullOrEmpty()) {
                        cache[key] = EloEngine.buildMoveResultFromVariants(variants, nextFen, yourTurn, targetElo, bullet)
                    }
                }

                // 5. Pass 2: deepen top 6 replies with 200ms slices
                val deepenLimit = minOf(6, queue.size)
                for (i in 0 until deepenLimit) {
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    val nextFen = queue[i]
                    val key = "${nextFen}_$targetElo"
                    if (cache[key]?.deepened == true) continue
                    val variants = engine.requestSearch(nextFen, 200L, mpv, true, dep)
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    if (!variants.isNullOrEmpty()) {
                        val res = EloEngine.buildMoveResultFromVariants(variants, nextFen, yourTurn, targetElo, bullet)
                        res.deepened = true
                        cache[key] = res
                    }
                }
            } finally {
                if (runId.get() == myRunId) isActive = false
            }
        }
    }
}
