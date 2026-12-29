package com.orsted.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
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
 * Fast, low-RAM MediaProjection board reader tuned for Chess.com Icy Sea + Classic Pieces.
 * Uses 1-tap starting-position template learning so it adapts cleanly to any screen DPI (e.g. Oppo A5s 720p).
 */
class BoardReader(
    private val context: Context,
    private val screenW: Int,
    private val screenH: Int,
    private val densityDpi: Int
) {
    companion object {
        private const val TPL_SIZE = 20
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

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reusableBitmap: Bitmap? = null

    // Learned 20x20 background-subtracted templates for Classic pieces on Icy Sea
    private val templates = HashMap<Char, FloatArray>()
    private val templateFile = File(context.filesDir, "icysea_classic_templates.bin")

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
        stopCapture()
        imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "OrstedBoardCap",
            screenW, screenH, densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface, null, null
        )
    }

    fun stopCapture() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        virtualDisplay = null
        imageReader = null
    }

    fun grabScreenBitmap(): Bitmap? {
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
            reusableBitmap!!.copyPixelsFromBuffer(buf)
            reusableBitmap
        } catch (_: Exception) {
            null
        } finally {
            img.close()
        }
    }

    /**
     * Extracts a 20x20 background-subtracted luminance signature of a single square.
     * Sampling corner pixels estimates the local Icy Sea (or yellow highlight) background color,
     * making matching invariant to light/dark squares and last-move highlights.
     */
    private fun extractSquareFeature(bmp: Bitmap, sqLeft: Int, sqTop: Int, sqW: Int, sqH: Int): Pair<FloatArray, Float> {
        val feat = FloatArray(TPL_LEN)
        // Estimate square background RGB from its 4 inner corners (away from piece center)
        val mX = (sqW * 0.08f).toInt().coerceAtLeast(1)
        val mY = (sqH * 0.08f).toInt().coerceAtLeast(1)
        val c1 = bmp.getPixel((sqLeft + mX).coerceIn(0, bmp.width - 1), (sqTop + mY).coerceIn(0, bmp.height - 1))
        val c2 = bmp.getPixel((sqLeft + sqW - 1 - mX).coerceIn(0, bmp.width - 1), (sqTop + mY).coerceIn(0, bmp.height - 1))
        val c3 = bmp.getPixel((sqLeft + mX).coerceIn(0, bmp.width - 1), (sqTop + sqH - 1 - mY).coerceIn(0, bmp.height - 1))
        val c4 = bmp.getPixel((sqLeft + sqW - 1 - mX).coerceIn(0, bmp.width - 1), (sqTop + sqH - 1 - mY).coerceIn(0, bmp.height - 1))

        val bgR = (Color.red(c1) + Color.red(c2) + Color.red(c3) + Color.red(c4)) * 0.25f
        val bgG = (Color.green(c1) + Color.green(c2) + Color.green(c3) + Color.green(c4)) * 0.25f
        val bgB = (Color.blue(c1) + Color.blue(c2) + Color.blue(c3) + Color.blue(c4)) * 0.25f

        var fgEnergy = 0f
        var idx = 0
        for (gy in 0 until TPL_SIZE) {
            val py = (sqTop + ((gy + 0.5f) * sqH / TPL_SIZE)).toInt().coerceIn(0, bmp.height - 1)
            for (gx in 0 until TPL_SIZE) {
                val px = (sqLeft + ((gx + 0.5f) * sqW / TPL_SIZE)).toInt().coerceIn(0, bmp.width - 1)
                val p = bmp.getPixel(px, py)
                val dr = Color.red(p) - bgR
                val dg = Color.green(p) - bgG
                val db = Color.blue(p) - bgB
                val dist = (abs(dr) + abs(dg) + abs(db)) / 3f
                // Signed value: positive if brighter than Icy Sea bg (White Classic piece), negative if darker (Black Classic piece / outline)
                val lumDiff = (0.299f * dr + 0.587f * dg + 0.114f * db)
                val v = if (dist < 16f) 0f else lumDiff / 255f
                feat[idx++] = v
                // Focus empty-square energy check on inner 60% of square (avoids rank/file coordinate labels in corners)
                if (gx in 4..15 && gy in 4..15 && dist >= 22f) {
                    fgEnergy += dist
                }
            }
        }
        return feat to (fgEnergy / 144f)
    }

    /**
     * Call once while viewing a starting position (either White or Black at bottom) with Icy Sea + Classic pieces.
     */
    fun calibrateFromStartingBoard(boardRect: Rect, bottomIsWhite: Boolean): Boolean {
        val bmp = grabScreenBitmap() ?: return false
        val sqW = boardRect.width() / 8f
        val sqH = boardRect.height() / 8f
        if (sqW < 16f || sqH < 16f) return false

        fun sample(row: Int, col: Int): FloatArray {
            val l = (boardRect.left + col * sqW).toInt()
            val t = (boardRect.top + row * sqH).toInt()
            return extractSquareFeature(bmp, l, t, sqW.toInt(), sqH.toInt()).first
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
        templates[pawnTop] = sample(1, 3)
        templates[pawnBot] = sample(6, 3)

        saveTemplates()
        resetGameState(bottomIsWhite)
        return templates.size == 12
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

    fun readBoard(boardRect: Rect): BoardSnapshot? {
        if (!hasTemplates()) return null
        val bmp = grabScreenBitmap() ?: return null
        val sqW = boardRect.width() / 8f
        val sqH = boardRect.height() / 8f
        if (sqW < 16f || sqH < 16f) return null

        val screenGrid = Array(8) { CharArray(8) { '.' } }
        var whiteOnBottom = 0
        var blackOnBottom = 0

        for (r in 0..7) {
            for (c in 0..7) {
                val l = (boardRect.left + c * sqW).toInt()
                val t = (boardRect.top + r * sqH).toInt()
                val (feat, fgEnergy) = extractSquareFeature(bmp, l, t, sqW.toInt(), sqH.toInt())
                // Empty Icy Sea square fast skip
                if (fgEnergy < 9.0f) {
                    screenGrid[r][c] = '.'
                    continue
                }
                var bestChar = '.'
                var bestDist = Float.MAX_VALUE
                for (pk in PIECE_KEYS) {
                    val tpl = templates[pk] ?: continue
                    var d = 0f
                    for (i in 0 until TPL_LEN) d += abs(feat[i] - tpl[i])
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

        // Require 2 consecutive identical frames to filter drag/animation frames
        val sig = screenGrid.joinToString("") { String(it) }
        if (sig != lastRawSig) {
            lastRawSig = sig
            stableCount = 1
            return null
        }
        stableCount++
        if (stableCount < 2) return null

        // Check if this is a fresh starting position (auto-detect White vs Black side)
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

        // Convert screen coordinates to canonical chess grid (row 0 = rank 8, col 0 = file a)
        val canonGrid = canonicalize(screenGrid, userIsWhite)

        // Infer turn from diff against previous committed grid
        val prev = committedGrid
        if (prev == null) {
            // Mid-game attach: guess orientation if bottom has mostly white or black
            if (whiteOnBottom + blackOnBottom > 0) {
                userIsWhite = whiteOnBottom >= blackOnBottom
            }
            val fixedCanon = canonicalize(screenGrid, userIsWhite)
            committedGrid = cloneGrid(fixedCanon)
            currentTurn = if (userIsWhite) 'w' else 'b'
            updateCastlingFlags(fixedCanon)
            return BoardSnapshot(fixedCanon, currentTurn, userIsWhite, buildCastlingString(fixedCanon), true)
        }

        if (!gridsEqual(prev, canonGrid)) {
            val movedColor = detectWhoMoved(prev, canonGrid)
            if (movedColor != null) {
                currentTurn = if (movedColor == 'w') 'b' else 'w'
                committedGrid = cloneGrid(canonGrid)
                updateCastlingFlags(canonGrid)
            } else {
                // Big board change (rematch or navigation)
                committedGrid = cloneGrid(canonGrid)
                updateCastlingFlags(canonGrid)
            }
        }

        return BoardSnapshot(canonGrid, currentTurn, userIsWhite, buildCastlingString(canonGrid), false)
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
