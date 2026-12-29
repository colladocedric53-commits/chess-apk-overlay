package com.orsted.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs

/**
 * Fast, low-RAM MediaProjection board reader.
 * Works with any Chess.com theme (Icy Sea + Classic, Green + Neo, etc.) via 1-tap starting-board learning.
 * Uses a single bulk Bitmap.getPixels() call on the board rect (~2-3ms total on Oppo A5s) off the UI thread.
 */
class BoardReader(
    private val context: Context,
    private val screenW: Int,
    private val screenH: Int,
    private val densityDpi: Int
) {
    companion object {
        private const val TPL_SIZE = 16
        private const val TPL_LEN = TPL_SIZE * TPL_SIZE
        private val PIECE_KEYS = charArrayOf('P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')
    }

    data class BoardSnapshot(
        val grid: Array<CharArray>,
        val turn: Char,
        val userIsWhite: Boolean,
        val castling: String,
        val isNewGame: Boolean
    )

    private val captureLock = Any()
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reusableBitmap: Bitmap? = null
    private var pixelBuf = IntArray(0)
    private var featureBuf = FloatArray(TPL_LEN)

    // Learned 16x16 background-subtracted templates
    private val templates = HashMap<Char, FloatArray>()
    private val templateFile = File(context.filesDir, "piece_templates_v2.bin")

    // Stability & game state tracking
    private var lastRawSig = ""
    private var stableCount = 0
    private var committedGrid: Array<CharArray>? = null
    private var currentTurn = 'w'
    private var userIsWhite = true
    private var crWK = false; private var crBK = false
    private var crWRK = false; private var crWRQ = false
    private var crBRK = false; private var crBRQ = false

    init {
        loadTemplates()
    }

    fun hasTemplates(): Boolean = templates.size == 12

    fun startCapture(projection: MediaProjection) {
        synchronized(captureLock) {
            stopCaptureLocked()
            imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
            virtualDisplay = projection.createVirtualDisplay(
                "OrstedBoardCap",
                screenW, screenH, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface, null, null
            )
        }
    }

    fun stopCapture() {
        synchronized(captureLock) { stopCaptureLocked() }
    }

    private fun stopCaptureLocked() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        virtualDisplay = null
        imageReader = null
    }

    private fun grabBoardPixelsLocked(rect: Rect): Pair<IntArray, Pair<Int, Int>>? {
        val img = try { imageReader?.acquireLatestImage() } catch (_: Exception) { null } ?: return null
        return try {
            val plane = img.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenW
            val fullW = screenW + rowPadding / pixelStride
            if (reusableBitmap == null || reusableBitmap!!.width != fullW || reusableBitmap!!.height != screenH) {
                reusableBitmap?.recycle()
                reusableBitmap = Bitmap.createBitmap(fullW, screenH, Bitmap.Config.ARGB_8888)
            }
            val bmp = reusableBitmap!!
            bmp.copyPixelsFromBuffer(buf)

            val l = rect.left.coerceIn(0, bmp.width - 1)
            val t = rect.top.coerceIn(0, bmp.height - 1)
            val w = rect.width().coerceIn(1, bmp.width - l)
            val h = rect.height().coerceIn(1, bmp.height - t)
            val needed = w * h
            if (pixelBuf.size < needed) pixelBuf = IntArray(needed)
            bmp.getPixels(pixelBuf, 0, w, l, t, w, h)
            pixelBuf to (w to h)
        } catch (_: Exception) {
            null
        } finally {
            img.close()
        }
    }

    private fun extractSquareFeature(
        pixels: IntArray,
        boardW: Int,
        sqLeft: Int,
        sqTop: Int,
        sqW: Int,
        sqH: Int,
        outFeat: FloatArray
    ): Float {
        val mX = (sqW * 0.08f).toInt().coerceAtLeast(1)
        val mY = (sqH * 0.08f).toInt().coerceAtLeast(1)
        val xL = sqLeft + mX
        val xR = sqLeft + sqW - 1 - mX
        val yT = sqTop + mY
        val yB = sqTop + sqH - 1 - mY

        val c1 = pixels[yT * boardW + xL]
        val c2 = pixels[yT * boardW + xR]
        val c3 = pixels[yB * boardW + xL]
        val c4 = pixels[yB * boardW + xR]

        val bgR = (((c1 shr 16) and 0xFF) + ((c2 shr 16) and 0xFF) + ((c3 shr 16) and 0xFF) + ((c4 shr 16) and 0xFF)) * 0.25f
        val bgG = (((c1 shr 8) and 0xFF) + ((c2 shr 8) and 0xFF) + ((c3 shr 8) and 0xFF) + ((c4 shr 8) and 0xFF)) * 0.25f
        val bgB = ((c1 and 0xFF) + (c2 and 0xFF) + (c3 and 0xFF) + (c4 and 0xFF)) * 0.25f

        var fgEnergy = 0f
        var idx = 0
        for (gy in 0 until TPL_SIZE) {
            val py = sqTop + ((gy + 0.5f) * sqH / TPL_SIZE).toInt()
            val rowOff = py * boardW
            for (gx in 0 until TPL_SIZE) {
                val px = sqLeft + ((gx + 0.5f) * sqW / TPL_SIZE).toInt()
                val p = pixels[rowOff + px]
                val dr = ((p shr 16) and 0xFF) - bgR
                val dg = ((p shr 8) and 0xFF) - bgG
                val db = (p and 0xFF) - bgB
                val dist = (abs(dr) + abs(dg) + abs(db)) * 0.3333f
                val lumDiff = 0.299f * dr + 0.587f * dg + 0.114f * db
                outFeat[idx++] = if (dist < 16f) 0f else lumDiff / 255f
                if (gx in 3..12 && gy in 3..12 && dist >= 22f) {
                    fgEnergy += dist
                }
            }
        }
        return fgEnergy * 0.01f // divided by 100 inner pixels
    }

    /**
     * Learns all 12 piece templates from a STARTING position (either White or Black at bottom).
     * Rejects mid-game boards so corrupted templates are never saved.
     */
    fun calibrateFromStartingBoard(boardRect: Rect, bottomIsWhite: Boolean): Pair<Boolean, String> {
        synchronized(captureLock) {
            val grabbed = grabBoardPixelsLocked(boardRect) ?: return false to "No frame yet — retry"
            val (pixels, dims) = grabbed
            val (bw, bh) = dims
            val sqW = bw / 8f
            val sqH = bh / 8f
            if (sqW < 16f || sqH < 16f) return false to "Box too small"

            // Sanity check: ranks 3-6 (rows 2..5) must be empty, and rows 0,1,6,7 must have pieces
            var occupiedEnds = 0
            var emptyMid = 0
            val tmp = FloatArray(TPL_LEN)
            for (r in 0..7) {
                for (c in 0..7) {
                    val e = extractSquareFeature(pixels, bw, (c * sqW).toInt(), (r * sqH).toInt(), sqW.toInt(), sqH.toInt(), tmp)
                    if (r in 2..5) {
                        if (e < 10f) emptyMid++
                    } else {
                        if (e >= 8f) occupiedEnds++
                    }
                }
            }
            if (occupiedEnds < 28 || emptyMid < 28) {
                return false to "Not a starting board! Open a new game / starting position first."
            }

            fun sample(row: Int, col: Int): FloatArray {
                val arr = FloatArray(TPL_LEN)
                extractSquareFeature(pixels, bw, (col * sqW).toInt(), (row * sqH).toInt(), sqW.toInt(), sqH.toInt(), arr)
                return arr
            }

            val topIsWhite = !bottomIsWhite
            val backRowTop = if (topIsWhite) charArrayOf('R', 'N', 'B', 'K', 'Q', 'B', 'N', 'R') else charArrayOf('r', 'n', 'b', 'q', 'k', 'b', 'n', 'r')
            val backRowBot = if (bottomIsWhite) charArrayOf('R', 'N', 'B', 'Q', 'K', 'B', 'N', 'R') else charArrayOf('r', 'n', 'b', 'k', 'q', 'b', 'n', 'r')
            val pawnTop = if (topIsWhite) 'P' else 'p'
            val pawnBot = if (bottomIsWhite) 'P' else 'p'

            templates.clear()
            for (c in 0..7) {
                templates[backRowTop[c]] = sample(0, c)
                templates[backRowBot[c]] = sample(7, c)
            }
            // Average two pawns on light & dark squares for extra robustness
            fun avg(a: FloatArray, b: FloatArray) = FloatArray(TPL_LEN) { i -> (a[i] + b[i]) * 0.5f }
            templates[pawnTop] = avg(sample(1, 3), sample(1, 4))
            templates[pawnBot] = avg(sample(6, 3), sample(6, 4))

            saveTemplates()
            resetGameState(bottomIsWhite)
            return (templates.size == 12) to "Board & pieces calibrated!"
        }
    }

    private fun saveTemplates() {
        try {
            DataOutputStream(templateFile.outputStream().buffered()).use { out ->
                out.writeInt(templates.size)
                for ((k, arr) in templates) {
                    out.writeChar(k.code)
                    for (v in arr) out.writeFloat(v)
                }
            }
        } catch (_: Exception) {}
    }

    private fun loadTemplates() {
        if (!templateFile.exists()) return
        try {
            DataInputStream(templateFile.inputStream().buffered()).use { inp ->
                val count = inp.readInt()
                templates.clear()
                repeat(count) {
                    val k = inp.readChar()
                    val arr = FloatArray(TPL_LEN) { inp.readFloat() }
                    templates[k] = arr
                }
            }
        } catch (_: Exception) {
            templates.clear()
        }
    }

    fun resetGameState(isWhite: Boolean = userIsWhite) {
        userIsWhite = isWhite
        currentTurn = 'w'
        committedGrid = null
        lastRawSig = ""
        stableCount = 0
        crWK = false; crBK = false
        crWRK = false; crWRQ = false
        crBRK = false; crBRQ = false
    }

    fun flipTurnManual() {
        currentTurn = if (currentTurn == 'w') 'b' else 'w'
    }

    fun readBoard(boardRect: Rect, bulletMode: Boolean): BoardSnapshot? {
        if (!hasTemplates()) return null
        val screenGrid = Array(8) { CharArray(8) { '.' } }
        var whiteOnBottom = 0
        var blackOnBottom = 0

        synchronized(captureLock) {
            val grabbed = grabBoardPixelsLocked(boardRect) ?: return null
            val (pixels, dims) = grabbed
            val (bw, bh) = dims
            val sqW = bw / 8f
            val sqH = bh / 8f
            if (sqW < 16f || sqH < 16f) return null

            for (r in 0..7) {
                val sqTop = (r * sqH).toInt()
                for (c in 0..7) {
                    val sqLeft = (c * sqW).toInt()
                    val fgEnergy = extractSquareFeature(pixels, bw, sqLeft, sqTop, sqW.toInt(), sqH.toInt(), featureBuf)
                    if (fgEnergy < 8.5f) {
                        screenGrid[r][c] = '.'
                        continue
                    }
                    var bestChar = '.'
                    var bestDist = Float.MAX_VALUE
                    for (pk in PIECE_KEYS) {
                        val tpl = templates[pk] ?: continue
                        var d = 0f
                        for (i in 0 until TPL_LEN) d += abs(featureBuf[i] - tpl[i])
                        if (d < bestDist) {
                            bestDist = d
                            bestChar = pk
                        }
                    }
                    screenGrid[r][c] = bestChar
                    if (r >= 6 && bestChar != '.') {
                        if (bestChar.isUpperCase()) whiteOnBottom++ else blackOnBottom++
                    }
                }
            }
        }

        // Stability filter: 2 identical frames required (120ms in bullet, 360ms in normal)
        val sig = buildString(64) { for (r in 0..7) append(screenGrid[r]) }
        if (sig != lastRawSig) {
            lastRawSig = sig
            stableCount = 1
            return null
        }
        stableCount++
        val neededFrames = if (bulletMode) 2 else 2
        if (stableCount < neededFrames) return null

        // Auto-detect fresh starting position (White or Black at bottom)
        val isStartWhite = isStartingLayout(screenGrid, bottomIsWhite = true)
        val isStartBlack = isStartingLayout(screenGrid, bottomIsWhite = false)
        var isNewGame = false
        if (isStartWhite || isStartBlack) {
            val detectedWhite = isStartWhite
            val gridCanon = canonicalize(screenGrid, detectedWhite)
            if (committedGrid == null || !gridsEqual(committedGrid!!, gridCanon) || userIsWhite != detectedWhite) {
                resetGameState(detectedWhite)
                committedGrid = cloneGrid(gridCanon)
                isNewGame = true
            }
            return BoardSnapshot(gridCanon, 'w', userIsWhite, "KQkq", isNewGame)
        }

        val canonGrid = canonicalize(screenGrid, userIsWhite)
        val prev = committedGrid
        if (prev == null) {
            if (whiteOnBottom + blackOnBottom > 0) userIsWhite = whiteOnBottom >= blackOnBottom
            val fixedCanon = canonicalize(screenGrid, userIsWhite)
            // Validate which turn is legal if one king is in check
            val wOk = ChessRules.validateGrid(fixedCanon, 'w') == 0
            val bOk = ChessRules.validateGrid(fixedCanon, 'b') == 0
            currentTurn = when {
                wOk && !bOk -> 'w'
                bOk && !wOk -> 'b'
                else -> if (userIsWhite) 'w' else 'b'
            }
            committedGrid = cloneGrid(fixedCanon)
            updateCastlingFlags(fixedCanon)
            return BoardSnapshot(fixedCanon, currentTurn, userIsWhite, buildCastlingString(fixedCanon), true)
        }

        if (!gridsEqual(prev, canonGrid)) {
            val diffCount = countDiffSquares(prev, canonGrid)
            // Ignore impossible 1-square flicker (e.g. finger/tooltip covering 1 square)
            if (diffCount == 1) return null

            val movedColor = detectWhoMoved(prev, canonGrid)
            if (movedColor != null) {
                val candidateTurn = if (movedColor == 'w') 'b' else 'w'
                // Verify position is valid before committing
                if (ChessRules.validateGrid(canonGrid, candidateTurn) == 0) {
                    currentTurn = candidateTurn
                    committedGrid = cloneGrid(canonGrid)
                    updateCastlingFlags(canonGrid)
                } else {
                    return null
                }
            } else if (diffCount >= 4) {
                // Likely rematch, takeback, or jumped position
                val wOk = ChessRules.validateGrid(canonGrid, 'w') == 0
                val bOk = ChessRules.validateGrid(canonGrid, 'b') == 0
                if (wOk || bOk) {
                    if (wOk && !bOk) currentTurn = 'w'
                    else if (bOk && !wOk) currentTurn = 'b'
                    committedGrid = cloneGrid(canonGrid)
                    updateCastlingFlags(canonGrid)
                } else {
                    return null
                }
            } else {
                return null
            }
        }

        return BoardSnapshot(canonGrid, currentTurn, userIsWhite, buildCastlingString(canonGrid), false)
    }

    private fun countDiffSquares(a: Array<CharArray>, b: Array<CharArray>): Int {
        var n = 0
        for (r in 0..7) for (c in 0..7) if (a[r][c] != b[r][c]) n++
        return n
    }

    private fun isStartingLayout(sg: Array<CharArray>, bottomIsWhite: Boolean): Boolean {
        var matches = 0
        for (c in 0..7) {
            val pTop = sg[1][c]
            val pBot = sg[6][c]
            if (bottomIsWhite) {
                if (pTop == 'p') matches++
                if (pBot == 'P') matches++
            } else {
                if (pTop == 'P') matches++
                if (pBot == 'p') matches++
            }
        }
        var midEmpty = 0
        for (r in 2..5) for (c in 0..7) if (sg[r][c] == '.') midEmpty++
        return matches >= 14 && midEmpty >= 30
    }

    private fun canonicalize(screenGrid: Array<CharArray>, bottomIsWhite: Boolean): Array<CharArray> {
        if (bottomIsWhite) return cloneGrid(screenGrid)
        return Array(8) { r -> CharArray(8) { c -> screenGrid[7 - r][7 - c] } }
    }

    private fun detectWhoMoved(prev: Array<CharArray>, curr: Array<CharArray>): Char? {
        var whiteAppeared = 0
        var blackAppeared = 0
        for (r in 0..7) {
            for (c in 0..7) {
                val p = prev[r][c]
                val n = curr[r][c]
                if (p != n && n != '.') {
                    if (n.isUpperCase()) whiteAppeared++ else blackAppeared++
                }
            }
        }
        return when {
            whiteAppeared > 0 && blackAppeared == 0 -> 'w'
            blackAppeared > 0 && whiteAppeared == 0 -> 'b'
            else -> null
        }
    }

    private fun updateCastlingFlags(g: Array<CharArray>) {
        if (g[7][4] != 'K') crWK = true
        if (g[7][7] != 'R') crWRK = true
        if (g[7][0] != 'R') crWRQ = true
        if (g[0][4] != 'k') crBK = true
        if (g[0][7] != 'r') crBRK = true
        if (g[0][0] != 'r') crBRQ = true
    }

    private fun buildCastlingString(g: Array<CharArray>): String {
        val sb = StringBuilder(4)
        if (!crWK) {
            if (!crWRK && g[7][7] == 'R') sb.append('K')
            if (!crWRQ && g[7][0] == 'R') sb.append('Q')
        }
        if (!crBK) {
            if (!crBRK && g[0][7] == 'r') sb.append('k')
            if (!crBRQ && g[0][0] == 'r') sb.append('q')
        }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    private fun cloneGrid(g: Array<CharArray>) = Array(8) { r -> g[r].clone() }
    private fun gridsEqual(a: Array<CharArray>, b: Array<CharArray>): Boolean {
        for (r in 0..7) for (c in 0..7) if (a[r][c] != b[r][c]) return false
        return true
    }
}
