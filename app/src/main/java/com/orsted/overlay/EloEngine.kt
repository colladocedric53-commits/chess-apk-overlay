package com.orsted.overlay

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

object EloEngine {
    private val KNIGHT_DR = intArrayOf(-2, -2, -1, -1, 1, 1, 2, 2)
    private val KNIGHT_DF = intArrayOf(-1, 1, -2, 2, -2, 2, -1, 1)
    private val KING_DR = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)
    private val KING_DF = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
    private val ROOK_DR = intArrayOf(-1, 1, 0, 0)
    private val ROOK_DF = intArrayOf(0, 0, -1, 1)
    private val BISH_DR = intArrayOf(-1, -1, 1, 1)
    private val BISH_DF = intArrayOf(-1, 1, -1, 1)

    data class EloProfile(
        val elo: Int,
        val temp: Double,
        val maxWp: Double,
        val maxCp: Double,
        val tackProb: Double,
        val tackCp: Double,
        val recapRate: Double,
        val freeRate: Double,
        val mateD: Int,
        val mateRate: Double,
        val topW: Double
    )

    private val ELO_ANCHORS = listOf(
        EloProfile(800,  0.34,  0.42,  4.5,  0.28, 5.5,  0.72, 0.45, 1, 0.60, 0.55),
        EloProfile(1000, 0.24,  0.28,  3.1,  0.16, 3.8,  0.88, 0.72, 1, 0.82, 0.72),
        EloProfile(1200, 0.15,  0.16,  1.8,  0.08, 2.3,  0.98, 0.90, 2, 0.90, 0.88),
        EloProfile(1400, 0.09,  0.09,  1.1,  0.03, 1.5,  1.00, 0.96, 2, 0.96, 1.00),
        EloProfile(1600, 0.045, 0.045, 0.55, 0.01, 0.8,  1.00, 0.99, 3, 0.99, 1.15),
        EloProfile(1700, 0.028, 0.030, 0.38, 0.00, 0.45, 1.00, 1.00, 4, 1.00, 1.30),
        EloProfile(1900, 0.018, 0.020, 0.24, 0.00, 0.28, 1.00, 1.00, 5, 1.00, 1.50),
        EloProfile(2200, 0.010, 0.012, 0.14, 0.00, 0.16, 1.00, 1.00, 6, 1.00, 1.80),
        EloProfile(2600, 0.004, 0.005, 0.06, 0.00, 0.06, 1.00, 1.00, 8, 1.00, 2.50)
    )

    fun getDesiredMultiPV(targetElo: Int, useBulletMode: Boolean): Int {
        if (targetElo >= 2600) return 1
        if (useBulletMode) {
            if (targetElo >= 2200) return 1
            if (targetElo >= 1500) return 2
            return 3
        }
        if (targetElo >= 1600) return 3
        return 5
    }

    fun getSearchMovetime(targetElo: Int, useBulletMode: Boolean): Long {
        if (useBulletMode) return if (targetElo >= 1600) 55L else 65L
        return if (targetElo >= 1600) 190L else 175L
    }

    fun getSearchDepth(targetElo: Int, useBulletMode: Boolean = false): Int = when {
        targetElo >= 1400 -> if (useBulletMode) (if (targetElo >= 2200) 12 else 11) else 0
        targetElo >= 1300 -> 7
        targetElo >= 1200 -> 6
        targetElo >= 1100 -> 5
        targetElo >= 1000 -> 4
        targetElo >= 900 -> 3
        else -> 2
    }

    fun getEloTierLabel(elo: Int): String = when {
        elo >= 2800 -> "MAX ENGINE"
        elo >= 2400 -> "GRANDMASTER"
        elo >= 2000 -> "MASTER"
        elo >= 1700 -> "EXPERT"
        elo >= 1400 -> "INTERMEDIATE"
        elo >= 1100 -> "CLUB PLAYER"
        else -> "BEGINNER"
    }

    private fun getEloProfile(elo: Int): EloProfile {
        if (elo <= ELO_ANCHORS.first().elo) return ELO_ANCHORS.first()
        if (elo >= ELO_ANCHORS.last().elo) return ELO_ANCHORS.last()
        for (i in 0 until ELO_ANCHORS.size - 1) {
            val a = ELO_ANCHORS[i]
            val b = ELO_ANCHORS[i + 1]
            if (elo in a.elo..b.elo) {
                val t = (elo - a.elo).toDouble() / (b.elo - a.elo).toDouble()
                fun lerp(x: Double, y: Double) = x + (y - x) * t
                return EloProfile(
                    elo, lerp(a.temp, b.temp), lerp(a.maxWp, b.maxWp), lerp(a.maxCp, b.maxCp),
                    lerp(a.tackProb, b.tackProb), lerp(a.tackCp, b.tackCp),
                    lerp(a.recapRate, b.recapRate), lerp(a.freeRate, b.freeRate),
                    lerp(a.mateD.toDouble(), b.mateD.toDouble()).roundToInt(),
                    lerp(a.mateRate, b.mateRate), lerp(a.topW, b.topW)
                )
            }
        }
        return ELO_ANCHORS.last()
    }

    private fun pieceVal(ch: Char): Int = when (ch) {
        'P', 'p' -> 1
        'N', 'n', 'B', 'b' -> 3
        'R', 'r' -> 5
        'Q', 'q' -> 9
        'K', 'k' -> 100
        else -> 0
    }

    private fun lowestAttackerVal(grid: Array<CharArray>, r: Int, f: Int, byWhite: Boolean): Int {
        val pr = if (byWhite) r + 1 else r - 1
        val pawn = if (byWhite) 'P' else 'p'
        if (pr in 0..7) {
            if (f > 0 && grid[pr][f - 1] == pawn) return 1
            if (f < 7 && grid[pr][f + 1] == pawn) return 1
        }
        val kn = if (byWhite) 'N' else 'n'
        for (i in 0..7) {
            val rr = r + KNIGHT_DR[i]; val ff = f + KNIGHT_DF[i]
            if (rr in 0..7 && ff in 0..7 && grid[rr][ff] == kn) return 3
        }
        var minVal = 999
        val bq = if (byWhite) 'B' else 'b'
        val q = if (byWhite) 'Q' else 'q'
        for (i in 0..3) {
            var rr = r + BISH_DR[i]; var ff = f + BISH_DF[i]
            while (rr in 0..7 && ff in 0..7) {
                val c = grid[rr][ff]
                if (c != '.') {
                    if (c == bq) return 3
                    if (c == q && 9 < minVal) minVal = 9
                    break
                }
                rr += BISH_DR[i]; ff += BISH_DF[i]
            }
        }
        val rq = if (byWhite) 'R' else 'r'
        for (i in 0..3) {
            var rr = r + ROOK_DR[i]; var ff = f + ROOK_DF[i]
            while (rr in 0..7 && ff in 0..7) {
                val c = grid[rr][ff]
                if (c != '.') {
                    if (c == rq) return 5
                    if (c == q && 9 < minVal) minVal = 9
                    break
                }
                rr += ROOK_DR[i]; ff += ROOK_DF[i]
            }
        }
        if (minVal < 999) return minVal
        val kg = if (byWhite) 'K' else 'k'
        for (i in 0..7) {
            val rr = r + KING_DR[i]; val ff = f + KING_DF[i]
            if (rr in 0..7 && ff in 0..7 && grid[rr][ff] == kg) return 100
        }
        return 0
    }

    private data class SimInfo(val movedVal: Int, val capVal: Int, val toR: Int, val toF: Int)

    private fun simulateUciMove(src: Array<CharArray>, uci: String, turn: Char): Pair<Array<CharArray>, SimInfo> {
        val dst = Array(8) { r -> src[r].clone() }
        val fromF = uci[0] - 'a'; val fromR = 8 - (uci[1] - '0')
        val toF = uci[2] - 'a'; val toR = 8 - (uci[3] - '0')
        if (fromF !in 0..7 || fromR !in 0..7 || toF !in 0..7 || toR !in 0..7) {
            return dst to SimInfo(0, 0, -1, -1)
        }
        val piece = dst[fromR][fromF]
        var capPiece = dst[toR][toF]
        if ((piece == 'P' || piece == 'p') && fromF != toF && capPiece == '.') {
            capPiece = dst[fromR][toF]
            dst[fromR][toF] = '.'
        }
        if ((piece == 'K' || piece == 'k') && abs(toF - fromF) == 2) {
            if (toF == 6) { dst[fromR][5] = dst[fromR][7]; dst[fromR][7] = '.' }
            else if (toF == 2) { dst[fromR][3] = dst[fromR][0]; dst[fromR][0] = '.' }
        }
        val placed = if (uci.length > 4) {
            if (turn == 'w') uci[4].uppercaseChar() else uci[4].lowercaseChar()
        } else piece
        dst[toR][toF] = placed
        dst[fromR][fromF] = '.'
        return dst to SimInfo(pieceVal(placed), pieceVal(capPiece), toR, toF)
    }

    private fun destinationGiftLoss(simGrid: Array<CharArray>, info: SimInfo, myIsWhite: Boolean): Int {
        if (info.toR < 0) return 0
        val oppAtk = lowestAttackerVal(simGrid, info.toR, info.toF, !myIsWhite)
        if (oppAtk == 0) return 0
        val myDef = lowestAttackerVal(simGrid, info.toR, info.toF, myIsWhite)
        if (myDef == 0 || oppAtk < info.movedVal) return max(0, info.movedVal - info.capVal)
        return 0
    }

    private fun maxHangingPieceLoss(simGrid: Array<CharArray>, myIsWhite: Boolean): Int {
        var maxLoss = 0
        for (r in 0..7) {
            for (f in 0..7) {
                val c = simGrid[r][f]
                if (c == '.' || c.isUpperCase() != myIsWhite) continue
                val v = pieceVal(c)
                if (v < 3 || v == 100) continue
                val oppAtk = lowestAttackerVal(simGrid, r, f, !myIsWhite)
                if (oppAtk == 0) continue
                val myDef = lowestAttackerVal(simGrid, r, f, myIsWhite)
                val loss = if (myDef == 0) v else if (oppAtk < v) (v - oppAtk) else 0
                if (loss > maxLoss) maxLoss = loss
            }
        }
        return maxLoss
    }

    private fun variantRankScore(v: MoveVariant): Double = when {
        v.mateIn > 0 -> 10000.0 - v.mateIn
        v.mateIn < 0 -> -10000.0 - v.mateIn
        else -> v.eval
    }

    private fun effectiveEvalPawns(v: MoveVariant, mateDepth: Int): Double = when {
        v.mateIn > 0 -> if (v.mateIn <= mateDepth) 12.0 else 5.5
        v.mateIn < 0 -> if (v.mateIn >= -mateDepth) -12.0 else -5.5
        else -> v.eval
    }

    private fun evalToWinProb(pawns: Double): Double = when {
        pawns >= 12.0 -> 1.0
        pawns <= -12.0 -> 0.0
        else -> 1.0 / (1.0 + exp(-0.65 * pawns))
    }

    fun buildMoveResultFromVariants(
        rawVariants: List<MoveVariant>,
        fen: String,
        turn: Char,
        targetElo: Int,
        useBulletMode: Boolean
    ): MoveResult {
        val dataVariants = rawVariants.sortedByDescending { variantRankScore(it) }
        val trueBest = dataVariants[0]
        val positionEval = if (turn == 'b') -trueBest.eval else trueBest.eval

        var selectedMove = trueBest
        var isTopMove = true

        if (targetElo < 2800 && dataVariants.size > 1) {
            val prof = getEloProfile(targetElo)
            val myIsWhite = (turn == 'w')
            val evalGrid = ChessRules.parseFen(fen)?.grid

            if (evalGrid != null) {
                val (bestSimGrid, bestSim) = simulateUciMove(evalGrid, trueBest.move, turn)
                val bestGift = destinationGiftLoss(bestSimGrid, bestSim, myIsWhite)
                val bestHang = maxHangingPieceLoss(bestSimGrid, myIsWhite)
                val bestEff = effectiveEvalPawns(trueBest, prof.mateD)
                val secondEff = effectiveEvalPawns(dataVariants[1], prof.mateD)
                val topGap = bestEff - secondEff
                val bestIsSafeCapture = (bestSim.capVal > 0 && bestGift == 0 && bestHang == 0)
                val bestToSq = trueBest.move.substring(2, 4)

                var forceBest = false
                if (trueBest.mateIn > 0 && trueBest.mateIn <= prof.mateD) {
                    if (Random.nextDouble() < prof.mateRate) forceBest = true
                }
                if (!forceBest && targetElo >= 1600 && topGap >= (if (targetElo >= 1700) 0.55 else 0.80)) {
                    forceBest = true
                }
                if (!forceBest && bestIsSafeCapture && bestSim.capVal >= 3 && topGap >= 2.0) {
                    val takeProb = if (useBulletMode) max(0.45, prof.freeRate - 0.05) else prof.freeRate
                    if (Random.nextDouble() < takeProb) forceBest = true
                }

                if (!forceBest) {
                    val bestWp = evalToWinProb(bestEff)
                    val bulletMult = if (useBulletMode) 1.15 else 1.0
                    val allowTacticalOversight = Random.nextDouble() < (prof.tackProb * bulletMult)
                    val allowedCp = if (allowTacticalOversight) prof.tackCp else prof.maxCp
                    val allowedWp = if (allowTacticalOversight) (prof.maxWp * 1.45) else prof.maxWp
                    val mustRecapture = bestIsSafeCapture && (Random.nextDouble() < (if (useBulletMode) max(0.70, prof.recapRate - 0.03) else prof.recapRate))
                    val strictNoGift = (targetElo >= 1100)
                    val strictNoHang = (targetElo >= 1100) && (!useBulletMode || targetElo >= 1200)

                    val cands = mutableListOf(trueBest to prof.topW)

                    for (i in 1 until dataVariants.size) {
                        val v = dataVariants[i]
                        if (v.mateIn < 0 && v.mateIn >= -2 && trueBest.mateIn >= 0 && targetElo >= 1000) continue
                        val eff = effectiveEvalPawns(v, prof.mateD)
                        val cpDrop = max(0.0, bestEff - eff)

                        val (candSimGrid, candSim) = simulateUciMove(evalGrid, v.move, turn)
                        val candGift = destinationGiftLoss(candSimGrid, candSim, myIsWhite)
                        val candHang = maxHangingPieceLoss(candSimGrid, myIsWhite)

                        if (mustRecapture && cpDrop >= 1.35) {
                            val sameTarget = (v.move.substring(2, 4) == bestToSq)
                            val equalOrBetterCap = (candSim.capVal >= bestSim.capVal)
                            if (!sameTarget && !equalOrBetterCap) continue
                        }
                        if (strictNoGift && candGift >= 2 && candGift > bestGift) continue
                        if (targetElo >= 1300 && candGift >= 1 && candGift > bestGift && cpDrop >= 0.8) continue
                        if (strictNoHang && candHang > bestHang + 1) continue

                        val missedWinningShot = (targetElo < 1600 && !bestIsSafeCapture && bestEff >= 1.4 && eff >= -0.35)
                        val effMaxCp = if (missedWinningShot) (allowedCp + 1.1) else allowedCp
                        val effMaxWp = if (missedWinningShot) (allowedWp * 1.6) else allowedWp

                        if (cpDrop > effMaxCp) continue
                        val dWp = max(0.0, bestWp - evalToWinProb(eff))
                        if (dWp > effMaxWp) continue

                        val temp = if (allowTacticalOversight) (prof.temp * 1.25) else prof.temp
                        cands.add(v to exp(-dWp / temp))
                    }

                    if (cands.size > 1) {
                        val sumW = cands.sumOf { it.second }
                        var r = Random.nextDouble() * sumW
                        for ((v, w) in cands) {
                            r -= w
                            if (r <= 0.0) { selectedMove = v; break }
                        }
                        isTopMove = (selectedMove.move == trueBest.move)
                    }
                }
            }
        }

        val secondDisplay = if (isTopMove && dataVariants.size > 1) dataVariants[1] else trueBest
        val selEval = if (turn == 'b') -selectedMove.eval else selectedMove.eval
        val list = mutableListOf(
            FinalMove(
                move = selectedMove.move,
                ponder = selectedMove.ponder,
                text = ChessRules.uciToSan(fen, selectedMove.move),
                eval = selEval,
                isTopMove = isTopMove
            )
        )
        if (secondDisplay.move != selectedMove.move) {
            val altEval = if (turn == 'b') -secondDisplay.eval else secondDisplay.eval
            list.add(
                FinalMove(
                    move = secondDisplay.move,
                    ponder = secondDisplay.ponder,
                    text = ChessRules.uciToSan(fen, secondDisplay.move),
                    eval = altEval,
                    isTopMove = !isTopMove
                )
            )
        }
        return MoveResult(list, positionEval)
    }
}
