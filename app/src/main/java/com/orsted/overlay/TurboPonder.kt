package com.orsted.overlay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class TurboPonder(
    private val engine: StockfishEngine,
    private val prefs: Prefs,
    private val tuning: HardwareTuning
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runId = AtomicInteger(0)

    @Volatile var isActive = false
        private set
    @Volatile private var lastPredictedFen = ""

    data class PonderHint(val oppFen: String, val nextMyFen: String)
    data class RawPonderEntry(val variants: List<MoveVariant>, val turn: Char, var deepened: Boolean = false)

    @Volatile private var lastHint: PonderHint? = null

    val cache = ConcurrentHashMap<String, RawPonderEntry>()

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

    fun shutdown() {
        cancelAll(clearCache = true)
        scope.cancel()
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
                val maxQueue = if (bullet) tuning.ponderMaxBullet else tuning.ponderMaxStd
                val sliceMs = if (bullet) tuning.ponderSliceBulletMs else tuning.ponderSliceStdMs
                val deepenMs = if (bullet) tuning.ponderDeepenBulletMs else tuning.ponderDeepenStdMs
                val yieldMs = tuning.ponderYieldMs
                val mpv = EloEngine.getDesiredMultiPV(targetElo, bullet)
                val baseDep = EloEngine.getSearchDepth(targetElo, bullet)
                val pass1Dep = if (baseDep > 0) maxOf(2, baseDep - 1) else (if (bullet) 9 else 10)
                val pass2Dep = if (baseDep > 0) baseDep else (if (bullet) 11 else 12)
                val yourTurn = if (oppTurn == 'w') 'b' else 'w'
                val seen = LinkedHashSet<String>()
                val queue = mutableListOf<String>()

                // 1. Priority 0ms PV ponder hint
                val hint = lastHint
                if (hint != null && hint.oppFen == oppFen) {
                    seen.add(hint.nextMyFen)
                    queue.add(hint.nextMyFen)
                    val variants = engine.requestSearch(hint.nextMyFen, sliceMs, mpv, true, pass1Dep)
                    if (runId.get() != myRunId || !isActive) return@launch
                    if (!variants.isNullOrEmpty()) {
                        cache["${hint.nextMyFen}_$targetElo"] = RawPonderEntry(variants, yourTurn, false)
                    }
                    delay(yieldMs)
                }

                // 2. Discover opponent's top 3 (Bullet) / 4 (Standard) replies
                val oppMultiPv = if (bullet) 3 else 4
                val oppVariants = engine.requestSearch(oppFen, sliceMs, oppMultiPv, true, if (bullet) 8 else 9)
                if (runId.get() != myRunId || !isActive) return@launch
                oppVariants?.forEach { v ->
                    if (queue.size < maxQueue) {
                        val nf = ChessRules.applyUciToFen(oppFen, v.move)
                        if (nf != null && seen.add(nf)) queue.add(nf)
                    }
                }

                // 3. Top forcing replies (checks/captures/promotions first) up to tight cap
                if (queue.size < maxQueue) {
                    val legal = ChessRules.generateLegalMoves(oppFen).sortedByDescending { m ->
                        (if (m.isCheck) 3 else 0) + (if (m.captured != '.') 2 else 0) + (if (m.promotion != '.') 2 else 0)
                    }
                    for (m in legal) {
                        if (queue.size >= maxQueue) break
                        val nf = ChessRules.applyUciToFen(oppFen, m.uci)
                        if (nf != null && seen.add(nf)) queue.add(nf)
                    }
                }

                // 4. Pass 1: fast slices with yield so UI/capture stays silky smooth
                for (nextFen in queue) {
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    val key = "${nextFen}_$targetElo"
                    if (cache.containsKey(key) || AppConstants.OPENING_BOOK.containsKey(nextFen)) continue
                    val variants = engine.requestSearch(nextFen, sliceMs, mpv, true, pass1Dep)
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    if (!variants.isNullOrEmpty()) {
                        cache[key] = RawPonderEntry(variants, yourTurn, false)
                    }
                    delay(yieldMs)
                }

                // 5. Pass 2: deepen top 3 (Bullet) / 4 (Standard) replies
                val deepenLimit = minOf(if (bullet) 3 else 4, queue.size)
                for (i in 0 until deepenLimit) {
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    val nextFen = queue[i]
                    val key = "${nextFen}_$targetElo"
                    if (cache[key]?.deepened == true) continue
                    val variants = engine.requestSearch(nextFen, deepenMs, mpv, true, pass2Dep)
                    if (runId.get() != myRunId || !isActive || !prefs.useTurbo) return@launch
                    if (!variants.isNullOrEmpty()) {
                        cache[key] = RawPonderEntry(variants, yourTurn, true)
                    }
                    delay(yieldMs)
                }
            } finally {
                if (runId.get() == myRunId) isActive = false
            }
        }
    }
}
