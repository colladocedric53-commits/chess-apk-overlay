package com.orsted.overlay

import kotlin.math.abs

object ChessRules {
    private val KNIGHT_DR = intArrayOf(-2, -2, -1, -1, 1, 1, 2, 2)
    private val KNIGHT_DF = intArrayOf(-1, 1, -2, 2, -2, 2, -1, 1)
    private val KING_DR = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)
    private val KING_DF = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
    private val ROOK_DR = intArrayOf(-1, 1, 0, 0)
    private val ROOK_DF = intArrayOf(0, 0, -1, 1)
    private val BISH_DR = intArrayOf(-1, -1, 1, 1)
    private val BISH_DF = intArrayOf(-1, 1, -1, 1)

    data class ChessState(
        val grid: Array<CharArray>,
        var turn: Char,
        var castling: String,
        var epSquare: String = "-"
    ) {
        fun copy(): ChessState {
            val g = Array(8) { r -> grid[r].clone() }
            return ChessState(g, turn, castling, epSquare)
        }
    }

    data class LegalMove(
        val uci: String,
        val fromR: Int,
        val fromF: Int,
        val toR: Int,
        val toF: Int,
        val piece: Char,
        val captured: Char,
        val promotion: Char,
        val isCastle: Boolean,
        val isCheck: Boolean,
        val isMate: Boolean,
        val san: String
    )

    data class TransitionMatch(
        val nextState: ChessState,
        val movedColor: Char,
        val mismatch: Int,
        val uci: String
    )

    fun parseFen(fen: String): ChessState? {
        val parts = fen.trim().split(" ")
        if (parts.size < 2) return null
        val rows = parts[0].split("/")
        if (rows.size != 8) return null
        val grid = Array(8) { CharArray(8) { '.' } }
        for (r in 0..7) {
            var f = 0
            for (ch in rows[r]) {
                if (ch in '1'..'8') {
                    f += (ch - '0')
                } else {
                    if (f >= 8) return null
                    grid[r][f++] = ch
                }
            }
            if (f != 8) return null
        }
        val turn = if (parts[1] == "b") 'b' else 'w'
        val castling = if (parts.size >= 3) parts[2] else "-"
        val ep = if (parts.size >= 4) parts[3] else "-"
        return ChessState(grid, turn, castling, ep)
    }

    fun toFen(grid: Array<CharArray>, turn: Char, castling: String, epSquare: String = "-"): String {
        val sb = StringBuilder(68)
        for (r in 0..7) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (f in 0..7) {
                val c = grid[r][f]
                if (c == '.') {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(c)
                }
            }
            if (empty > 0) sb.append(empty)
        }
        sb.append(' ').append(turn)
            .append(' ').append(if (castling.isEmpty()) "-" else castling)
            .append(' ').append(if (epSquare.isEmpty()) "-" else epSquare)
            .append(" 0 1")
        return sb.toString()
    }

    fun isSquareAttacked(grid: Array<CharArray>, r: Int, f: Int, byWhite: Boolean): Boolean {
        val pr = if (byWhite) r + 1 else r - 1
        val pawn = if (byWhite) 'P' else 'p'
        if (pr in 0..7) {
            if (f > 0 && grid[pr][f - 1] == pawn) return true
            if (f < 7 && grid[pr][f + 1] == pawn) return true
        }
        val kn = if (byWhite) 'N' else 'n'
        for (i in 0..7) {
            val rr = r + KNIGHT_DR[i]
            val ff = f + KNIGHT_DF[i]
            if (rr in 0..7 && ff in 0..7 && grid[rr][ff] == kn) return true
        }
        val kg = if (byWhite) 'K' else 'k'
        for (i in 0..7) {
            val rr = r + KING_DR[i]
            val ff = f + KING_DF[i]
            if (rr in 0..7 && ff in 0..7 && grid[rr][ff] == kg) return true
        }
        val rq = if (byWhite) 'R' else 'r'
        val q = if (byWhite) 'Q' else 'q'
        for (i in 0..3) {
            var rr = r + ROOK_DR[i]
            var ff = f + ROOK_DF[i]
            while (rr in 0..7 && ff in 0..7) {
                val c = grid[rr][ff]
                if (c != '.') {
                    if (c == rq || c == q) return true
                    break
                }
                rr += ROOK_DR[i]
                ff += ROOK_DF[i]
            }
        }
        val bq = if (byWhite) 'B' else 'b'
        for (i in 0..3) {
            var rr = r + BISH_DR[i]
            var ff = f + BISH_DF[i]
            while (rr in 0..7 && ff in 0..7) {
                val c = grid[rr][ff]
                if (c != '.') {
                    if (c == bq || c == q) return true
                    break
                }
                rr += BISH_DR[i]
                ff += BISH_DF[i]
            }
        }
        return false
    }

    fun validateGrid(grid: Array<CharArray>, turn: Char): Int {
        var wK = 0; var bK = 0
        var wKr = -1; var wKf = -1; var bKr = -1; var bKf = -1
        var wN = 0; var bN = 0; var wP = 0; var bP = 0
        for (r in 0..7) {
            for (f in 0..7) {
                val c = grid[r][f]
                if (c == '.') continue
                val upper = c.isUpperCase()
                if (upper) wN++ else bN++
                when (c) {
                    'K' -> { wK++; wKr = r; wKf = f }
                    'k' -> { bK++; bKr = r; bKf = f }
                    'P', 'p' -> {
                        if (upper) wP++ else bP++
                        if (r == 0 || r == 7) return 2
                    }
                }
            }
        }
        if (wK != 1 || bK != 1) return 1
        if (wN > 16 || bN > 16 || wP > 8 || bP > 8) return 3
        val orr = if (turn == 'w') bKr else wKr
        val off = if (turn == 'w') bKf else wKf
        if (isSquareAttacked(grid, orr, off, turn == 'w')) return 4
        return 0
    }

    fun isInsufficientMaterial(grid: Array<CharArray>): Boolean {
        var minors = 0
        for (r in 0..7) {
            for (f in 0..7) {
                when (grid[r][f].lowercaseChar()) {
                    '.', 'k' -> {}
                    'n', 'b' -> minors++
                    else -> return false
                }
            }
        }
        return minors <= 1
    }

    fun findKing(grid: Array<CharArray>, isWhite: Boolean): Pair<Int, Int>? {
        val target = if (isWhite) 'K' else 'k'
        for (r in 0..7) for (f in 0..7) if (grid[r][f] == target) return r to f
        return null
    }

    fun isInCheck(grid: Array<CharArray>, isWhite: Boolean): Boolean {
        val k = findKing(grid, isWhite) ?: return false
        return isSquareAttacked(grid, k.first, k.second, !isWhite)
    }

    fun applyUci(state: ChessState, uci: String): ChessState? {
        if (uci.length < 4) return null
        val fromF = uci[0] - 'a'
        val fromR = 8 - (uci[1] - '0')
        val toF = uci[2] - 'a'
        val toR = 8 - (uci[3] - '0')
        if (fromF !in 0..7 || fromR !in 0..7 || toF !in 0..7 || toR !in 0..7) return null
        val next = state.copy()
        val p = next.grid[fromR][fromF]
        if (p == '.') return null
        val isWhite = p.isUpperCase()
        if ((state.turn == 'w') != isWhite) return null

        // En passant capture
        if ((p == 'P' || p == 'p') && fromF != toF && next.grid[toR][toF] == '.') {
            next.grid[fromR][toF] = '.'
        }
        // Castling rook shift
        if ((p == 'K' || p == 'k') && abs(toF - fromF) == 2) {
            if (toF == 6) {
                next.grid[fromR][5] = next.grid[fromR][7]
                next.grid[fromR][7] = '.'
            } else if (toF == 2) {
                next.grid[fromR][3] = next.grid[fromR][0]
                next.grid[fromR][0] = '.'
            }
        }
        val placed = if (uci.length > 4) {
            if (isWhite) uci[4].uppercaseChar() else uci[4].lowercaseChar()
        } else p
        next.grid[toR][toF] = placed
        next.grid[fromR][fromF] = '.'

        if (isInCheck(next.grid, isWhite)) return null

        // En passant target square on two-step pawn advance
        next.epSquare = if ((p == 'P' || p == 'p') && abs(toR - fromR) == 2) {
            sqName((fromR + toR) / 2, fromF)
        } else "-"

        var cr = next.castling
        if (p == 'K') cr = cr.replace("K", "").replace("Q", "")
        if (p == 'k') cr = cr.replace("k", "").replace("q", "")
        if ((fromR == 7 && fromF == 7) || (toR == 7 && toF == 7)) cr = cr.replace("K", "")
        if ((fromR == 7 && fromF == 0) || (toR == 7 && toF == 0)) cr = cr.replace("Q", "")
        if ((fromR == 0 && fromF == 7) || (toR == 0 && toF == 7)) cr = cr.replace("k", "")
        if ((fromR == 0 && fromF == 0) || (toR == 0 && toF == 0)) cr = cr.replace("q", "")
        next.castling = if (cr.isEmpty() || cr == "-") "-" else cr
        next.turn = if (state.turn == 'w') 'b' else 'w'
        return next
    }

    fun applyUciToFen(fen: String, uci: String): String? {
        val st = parseFen(fen) ?: return null
        val next = applyUci(st, uci) ?: return null
        return toFen(next.grid, next.turn, next.castling, next.epSquare)
    }

    private fun sqName(r: Int, f: Int): String = "${'a' + f}${8 - r}"

    private fun generatePseudoUci(state: ChessState): List<String> {
        val isWhite = state.turn == 'w'
        val pseudo = ArrayList<String>(40)
        val g = state.grid
        val epF = if (state.epSquare.length == 2) state.epSquare[0] - 'a' else -1
        val epR = if (state.epSquare.length == 2) 8 - (state.epSquare[1] - '0') else -1

        for (r in 0..7) {
            for (f in 0..7) {
                val p = g[r][f]
                if (p == '.' || p.isUpperCase() != isWhite) continue
                val from = sqName(r, f)
                when (p.lowercaseChar()) {
                    'p' -> {
                        val dir = if (isWhite) -1 else 1
                        val startR = if (isWhite) 6 else 1
                        val promoR = if (isWhite) 0 else 7
                        val r1 = r + dir
                        if (r1 in 0..7 && g[r1][f] == '.') {
                            if (r1 == promoR) {
                                for (pr in charArrayOf('q', 'r', 'b', 'n')) pseudo.add(from + sqName(r1, f) + pr)
                            } else {
                                pseudo.add(from + sqName(r1, f))
                                val r2 = r + 2 * dir
                                if (r == startR && g[r2][f] == '.') pseudo.add(from + sqName(r2, f))
                            }
                        }
                        for (df in intArrayOf(-1, 1)) {
                            val nf = f + df
                            if (r1 in 0..7 && nf in 0..7) {
                                val t = g[r1][nf]
                                val isEp = (r1 == epR && nf == epF && g[r][nf] == (if (isWhite) 'p' else 'P'))
                                if ((t != '.' && t.isUpperCase() != isWhite) || isEp) {
                                    if (r1 == promoR) {
                                        for (pr in charArrayOf('q', 'r', 'b', 'n')) pseudo.add(from + sqName(r1, nf) + pr)
                                    } else {
                                        pseudo.add(from + sqName(r1, nf))
                                    }
                                }
                            }
                        }
                    }
                    'n' -> {
                        for (i in 0..7) {
                            val nr = r + KNIGHT_DR[i]; val nf = f + KNIGHT_DF[i]
                            if (nr in 0..7 && nf in 0..7) {
                                val t = g[nr][nf]
                                if (t == '.' || t.isUpperCase() != isWhite) pseudo.add(from + sqName(nr, nf))
                            }
                        }
                    }
                    'b', 'r', 'q' -> {
                        val lc = p.lowercaseChar()
                        if (lc != 'r') {
                            for (i in 0..3) {
                                var nr = r + BISH_DR[i]; var nf = f + BISH_DF[i]
                                while (nr in 0..7 && nf in 0..7) {
                                    val t = g[nr][nf]
                                    if (t == '.') pseudo.add(from + sqName(nr, nf))
                                    else {
                                        if (t.isUpperCase() != isWhite) pseudo.add(from + sqName(nr, nf))
                                        break
                                    }
                                    nr += BISH_DR[i]; nf += BISH_DF[i]
                                }
                            }
                        }
                        if (lc != 'b') {
                            for (i in 0..3) {
                                var nr = r + ROOK_DR[i]; var nf = f + ROOK_DF[i]
                                while (nr in 0..7 && nf in 0..7) {
                                    val t = g[nr][nf]
                                    if (t == '.') pseudo.add(from + sqName(nr, nf))
                                    else {
                                        if (t.isUpperCase() != isWhite) pseudo.add(from + sqName(nr, nf))
                                        break
                                    }
                                    nr += ROOK_DR[i]; nf += ROOK_DF[i]
                                }
                            }
                        }
                    }
                    'k' -> {
                        for (i in 0..7) {
                            val nr = r + KING_DR[i]; val nf = f + KING_DF[i]
                            if (nr in 0..7 && nf in 0..7) {
                                val t = g[nr][nf]
                                if (t == '.' || t.isUpperCase() != isWhite) pseudo.add(from + sqName(nr, nf))
                            }
                        }
                        if (!isInCheck(g, isWhite)) {
                            val homeR = if (isWhite) 7 else 0
                            val ksChar = if (isWhite) 'K' else 'k'
                            val qsChar = if (isWhite) 'Q' else 'q'
                            if (r == homeR && f == 4) {
                                if (state.castling.contains(ksChar) && g[homeR][5] == '.' && g[homeR][6] == '.' &&
                                    !isSquareAttacked(g, homeR, 5, !isWhite) && !isSquareAttacked(g, homeR, 6, !isWhite)) {
                                    pseudo.add(from + sqName(homeR, 6))
                                }
                                if (state.castling.contains(qsChar) && g[homeR][3] == '.' && g[homeR][2] == '.' && g[homeR][1] == '.' &&
                                    !isSquareAttacked(g, homeR, 3, !isWhite) && !isSquareAttacked(g, homeR, 2, !isWhite)) {
                                    pseudo.add(from + sqName(homeR, 2))
                                }
                            }
                        }
                    }
                }
            }
        }
        return pseudo
    }

    fun generateLegalMoves(fen: String): List<LegalMove> {
        val state = parseFen(fen) ?: return emptyList()
        return generateLegalMovesFromState(state)
    }

    fun generateLegalMovesFromState(state: ChessState): List<LegalMove> {
        val isWhite = state.turn == 'w'
        val g = state.grid
        val pseudo = generatePseudoUci(state)
        val legal = ArrayList<LegalMove>(pseudo.size)
        for (uci in pseudo) {
            val next = applyUci(state, uci) ?: continue
            val fromF = uci[0] - 'a'; val fromR = 8 - (uci[1] - '0')
            val toF = uci[2] - 'a'; val toR = 8 - (uci[3] - '0')
            val piece = g[fromR][fromF]
            val cap = g[toR][toF]
            val isEp = (piece == 'P' || piece == 'p') && fromF != toF && cap == '.'
            val promo = if (uci.length > 4) uci[4] else '.'
            val isCastle = (piece == 'K' || piece == 'k') && abs(toF - fromF) == 2
            val check = isInCheck(next.grid, !isWhite)
            val san = formatSan(piece, fromR, fromF, toR, toF, cap != '.' || isEp, promo, isCastle, check, false, "")
            legal.add(LegalMove(uci, fromR, fromF, toR, toF, piece, cap, promo, isCastle, check, false, san))
        }
        return legal
    }

    private fun hasAnyLegalMove(state: ChessState): Boolean {
        for (uci in generatePseudoUci(state)) {
            if (applyUci(state, uci) != null) return true
        }
        return false
    }

    private fun gridMismatch(a: Array<CharArray>, b: Array<CharArray>): Int {
        var n = 0
        for (r in 0..7) {
            val ra = a[r]; val rb = b[r]
            for (c in 0..7) if (ra[c] != rb[c]) n++
        }
        return n
    }

    /**
     * Finds the legal chess transition from prevGrid that best explains the observed grid.
     * Tolerates up to 1 single-square vision glitch (mismatch <= 1) and checks both 1-ply
     * (expected turn, then opposite turn) and exact 2-ply exchanges for fast Bullet moves.
     */
    fun findMatchingLegalTransition(
        prevGrid: Array<CharArray>,
        prevTurn: Char,
        prevCastling: String,
        obsGrid: Array<CharArray>,
        epSquare: String = "-"
    ): TransitionMatch? {
        fun searchOnePly(turn: Char): TransitionMatch? {
            val st = ChessState(prevGrid, turn, prevCastling, epSquare)
            var best: TransitionMatch? = null
            var bestDist = 99
            var tieCount = 0
            for (uci in generatePseudoUci(st)) {
                val next = applyUci(st, uci) ?: continue
                val d = gridMismatch(next.grid, obsGrid)
                if (d < bestDist) {
                    bestDist = d
                    best = TransitionMatch(next, turn, d, uci)
                    tieCount = 1
                    if (d == 0) return best
                } else if (d == bestDist) {
                    tieCount++
                }
            }
            // Accept 1-square noise tolerance only when unambiguous
            if (best != null && bestDist == 1 && tieCount == 1) return best
            return null
        }

        // 1. Expected turn 1-ply
        searchOnePly(prevTurn)?.let { return it }

        // 2. Opposite turn 1-ply (recovers if turn was out of sync by 1 half-move)
        val otherTurn = if (prevTurn == 'w') 'b' else 'w'
        searchOnePly(otherTurn)?.let { return it }

        // 3. Exact 2-ply match for ultra-fast Bullet move+premove between two polls
        val rawDiff = gridMismatch(prevGrid, obsGrid)
        if (rawDiff in 2..6) {
            val st0 = ChessState(prevGrid, prevTurn, prevCastling, epSquare)
            for (uci1 in generatePseudoUci(st0)) {
                val st1 = applyUci(st0, uci1) ?: continue
                // Prune branches that cannot possibly reach obsGrid in 1 more ply (max 4 squares changed per move)
                if (gridMismatch(st1.grid, obsGrid) > 4) continue
                for (uci2 in generatePseudoUci(st1)) {
                    val st2 = applyUci(st1, uci2) ?: continue
                    if (gridMismatch(st2.grid, obsGrid) == 0) {
                        return TransitionMatch(st2, st1.turn, 0, uci2)
                    }
                }
            }
        }
        return null
    }

    private fun formatSan(
        piece: Char, fromR: Int, fromF: Int, toR: Int, toF: Int,
        isCap: Boolean, promo: Char, isCastle: Boolean, isCheck: Boolean, isMate: Boolean,
        disambig: String
    ): String {
        val suffix = when {
            isMate -> "#"
            isCheck -> "+"
            else -> ""
        }
        if (isCastle) return (if (toF == 6) "O-O" else "O-O-O") + suffix
        val dst = sqName(toR, toF)
        val pUp = piece.uppercaseChar()
        val sb = StringBuilder(8)
        if (pUp == 'P') {
            if (isCap) sb.append('a' + fromF).append('x')
            sb.append(dst)
            if (promo != '.') sb.append('=').append(promo.uppercaseChar())
        } else {
            sb.append(pUp).append(disambig)
            if (isCap) sb.append('x')
            sb.append(dst)
        }
        sb.append(suffix)
        return sb.toString()
    }

    fun uciToSan(fen: String, uci: String): String {
        val state = parseFen(fen) ?: return uci
        val next = applyUci(state, uci) ?: return uci
        val fromF = uci[0] - 'a'; val fromR = 8 - (uci[1] - '0')
        val toF = uci[2] - 'a'; val toR = 8 - (uci[3] - '0')
        val piece = state.grid[fromR][fromF]
        val isCap = state.grid[toR][toF] != '.' || ((piece == 'P' || piece == 'p') && fromF != toF)
        val promo = if (uci.length > 4) uci[4] else '.'
        val isCastle = (piece == 'K' || piece == 'k') && abs(toF - fromF) == 2
        val check = isInCheck(next.grid, next.turn == 'w')
        val mate = check && !hasAnyLegalMove(next)

        var disambig = ""
        val pUp = piece.uppercaseChar()
        if (pUp != 'P' && pUp != 'K') {
            var samePieceOther = false
            var sameFile = false
            var sameRank = false
            for (cand in generatePseudoUci(state)) {
                if (cand == uci || cand.length < 4) continue
                val cf = cand[0] - 'a'; val cr = 8 - (cand[1] - '0')
                val tf = cand[2] - 'a'; val tr = 8 - (cand[3] - '0')
                if (tf == toF && tr == toR && state.grid[cr][cf] == piece) {
                    if (applyUci(state, cand) != null) {
                        samePieceOther = true
                        if (cf == fromF) sameFile = true
                        if (cr == fromR) sameRank = true
                    }
                }
            }
            if (samePieceOther) {
                disambig = when {
                    !sameFile -> "${'a' + fromF}"
                    !sameRank -> "${8 - fromR}"
                    else -> "${'a' + fromF}${8 - fromR}"
                }
            }
        }
        return formatSan(piece, fromR, fromF, toR, toF, isCap, promo, isCastle, check, mate, disambig)
    }

    fun getMoveType(fen: String, uci: String): String {
        val state = parseFen(fen) ?: return "move"
        val next = applyUci(state, uci) ?: return "move"
        val fromF = uci[0] - 'a'; val fromR = 8 - (uci[1] - '0')
        val toF = uci[2] - 'a'; val toR = 8 - (uci[3] - '0')
        val piece = state.grid[fromR][fromF]
        val isCap = state.grid[toR][toF] != '.' || ((piece == 'P' || piece == 'p') && fromF != toF)
        val isCastle = (piece == 'K' || piece == 'k') && abs(toF - fromF) == 2
        val check = isInCheck(next.grid, next.turn == 'w')
        if (check) {
            if (!hasAnyLegalMove(next)) return "checkmate"
            return "check"
        }
        if (isCap) return "capture"
        if (isCastle) return "castle"
        return "move"
    }
}
