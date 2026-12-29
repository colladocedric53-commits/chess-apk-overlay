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
        var castling: String
    ) {
        fun copy(): ChessState {
            val g = Array(8) { r -> grid[r].clone() }
            return ChessState(g, turn, castling)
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
        return ChessState(grid, turn, castling)
    }

    fun toFen(grid: Array<CharArray>, turn: Char, castling: String): String {
        val sb = StringBuilder(64)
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
        sb.append(' ').append(turn).append(' ').append(if (castling.isEmpty()) "-" else castling).append(" - 0 1")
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

        // En passant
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

        // Update castling rights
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
        return toFen(next.grid, next.turn, next.castling)
    }

    private fun sqName(r: Int, f: Int): String = "${'a' + f}${8 - r}"

    fun generateLegalMoves(fen: String): List<LegalMove> {
        val state = parseFen(fen) ?: return emptyList()
        val isWhite = state.turn == 'w'
        val pseudo = mutableListOf<String>()
        val g = state.grid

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
                                if (t != '.' && t.isUpperCase() != isWhite) {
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
                        val dirs = mutableListOf<Pair<Int, Int>>()
                        if (p.lowercaseChar() != 'r') for (i in 0..3) dirs.add(BISH_DR[i] to BISH_DF[i])
                        if (p.lowercaseChar() != 'b') for (i in 0..3) dirs.add(ROOK_DR[i] to ROOK_DF[i])
                        for ((dr, df) in dirs) {
                            var nr = r + dr; var nf = f + df
                            while (nr in 0..7 && nf in 0..7) {
                                val t = g[nr][nf]
                                if (t == '.') {
                                    pseudo.add(from + sqName(nr, nf))
                                } else {
                                    if (t.isUpperCase() != isWhite) pseudo.add(from + sqName(nr, nf))
                                    break
                                }
                                nr += dr; nf += df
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

        val legal = mutableListOf<LegalMove>()
        for (uci in pseudo) {
            val next = applyUci(state, uci) ?: continue
            val fromF = uci[0] - 'a'; val fromR = 8 - (uci[1] - '0')
            val toF = uci[2] - 'a'; val toR = 8 - (uci[3] - '0')
            val piece = g[fromR][fromF]
            val cap = g[toR][toF]
            val promo = if (uci.length > 4) uci[4] else '.'
            val isCastle = (piece == 'K' || piece == 'k') && abs(toF - fromF) == 2
            val check = isInCheck(next.grid, !isWhite)
            val san = formatBasicSan(piece, fromF, toR, toF, cap != '.', promo, isCastle, check)
            legal.add(LegalMove(uci, fromR, fromF, toR, toF, piece, cap, promo, isCastle, check, false, san))
        }
        return legal
    }

    private fun formatBasicSan(
        piece: Char, fromF: Int, toR: Int, toF: Int,
        isCap: Boolean, promo: Char, isCastle: Boolean, isCheck: Boolean
    ): String {
        val suffix = if (isCheck) "+" else ""
        if (isCastle) return (if (toF == 6) "O-O" else "O-O-O") + suffix
        val dst = sqName(toR, toF)
        val pUp = piece.uppercaseChar()
        val sb = StringBuilder()
        if (pUp == 'P') {
            if (isCap) sb.append('a' + fromF).append('x')
            sb.append(dst)
            if (promo != '.') sb.append('=').append(promo.uppercaseChar())
        } else {
            sb.append(pUp)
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
        return formatBasicSan(piece, fromF, toR, toF, isCap, promo, isCastle, check)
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
            val nextFen = toFen(next.grid, next.turn, next.castling)
            if (generateLegalMoves(nextFen).isEmpty()) return "checkmate"
            return "check"
        }
        if (isCap) return "capture"
        if (isCastle) return "castle"
        return "move"
    }
}
