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
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fully automatic, zero-calibration chessboard detector & piece reader.
 * - Auto-detects the chessboard rectangle on any Chess.com screen (Live, Bot, Analysis).
 * - Masks out our own drawn overlay arrow pixels so the arrow can NEVER create fake pieces or freeze the overlay.
 * - Ships with built-in Classic piece templates and silently auto-learns any theme on starting positions.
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
    private var fullScreenPixels = IntArray(0)
    private var boardPixelBuf = IntArray(0)
    private var featureBuf = FloatArray(TPL_LEN)

    // Geometric mask [64][256] marking pixels covered by our own currently drawn arrow
    @Volatile private var activeArrowMask: Array<BooleanArray>? = null

    // Templates: starts populated with BuiltinTemplates (Classic Pieces), refined automatically on starting boards
    private val templates = HashMap<Char, FloatArray>()
    private val templateFile = File(context.filesDir, "piece_templates_v3.bin")
    private var hasAutoLearnedThisSession = false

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
        if (templates.size < 12) {
            templates.clear()
            templates.putAll(BuiltinTemplates.loadDefaultTemplates())
        }
    }

    fun hasTemplates(): Boolean = templates.size == 12

    fun setActiveArrow(coords: IntArray?) {
        if (coords == null || coords.size < 4) {
            activeArrowMask = null
            return
        }
        val sx = coords[0]; val sy = coords[1]
        val ex = coords[2]; val ey = coords[3]
        val x1 = sx + 0.5f; val y1 = sy + 0.5f
        val x2 = ex + 0.5f; val y2 = ey + 0.5f
        val dx = x2 - x1; val dy = y2 - y1
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 0.05f) {
            activeArrowMask = null
            return
        }
        val ux = dx / len; val uy = dy / len
        val mask = Array(64) { BooleanArray(TPL_LEN) }
        for (r in 0..7) {
            for (c in 0..7) {
                val sqMask = mask[r * 8 + c]
                val isFromOrTo = (c == sx && r == sy) || (c == ex && r == ey)
                var idx = 0
                for (gy in 0 until TPL_SIZE) {
                    val py = r + (gy + 0.5f) / TPL_SIZE
                    for (gx in 0 until TPL_SIZE) {
                        val px = c + (gx + 0.5f) / TPL_SIZE
                        var covered = false
                        // Mask thin border ring on from/to squares
                        if (isFromOrTo && (gx == 0 || gx == TPL_SIZE - 1 || gy == 0 || gy == TPL_SIZE - 1)) {
                            covered = true
                        }
                        if (!covered) {
                            val vx = px - x1; val vy = py - y1
                            val proj = vx * ux + vy * uy
                            if (proj in 0.16f..(len + 0.08f)) {
                                val perp = abs(vx * (-uy) + vy * ux)
                                val maxHalf = if (proj >= len - 0.48f) 0.27f else 0.15f
                                if (perp <= maxHalf) covered = true
                            }
                        }
                        sqMask[idx++] = covered
                    }
                }
            }
        }
        activeArrowMask = mask
    }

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

    private fun grabFullBitmapLocked(): Bitmap? {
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
     * Automatically finds the exact pixel-perfect chessboard Rect on screen (Bot game, Live game, Analysis).
     * Returns null if no chessboard is currently visible. Runs in ~2ms off the UI thread.
     */
    fun autoDetectBoard(): Rect? {
        synchronized(captureLock) {
            val bmp = grabFullBitmapLocked() ?: return null
            val w = min(screenW, bmp.width)
            val h = min(screenH, bmp.height)
            if (h <= w + 40) return null

            val needed = w * h
            if (fullScreenPixels.size < needed) fullScreenPixels = IntArray(needed)
            bmp.getPixels(fullScreenPixels, 0, w, 0, 0, w, h)
            val px = fullScreenPixels
            val sq = w / 8f

            val lR = FloatArray(32); val lG = FloatArray(32); val lB = FloatArray(32)
            val dR = FloatArray(32); val dG = FloatArray(32); val dB = FloatArray(32)
            val sqR = FloatArray(64); val sqG = FloatArray(64); val sqB = FloatArray(64)
            val sampleXs = IntArray(8) { c -> ((c + 0.90f) * sq).toInt().coerceIn(0, w - 1) }

            fun median32(a: FloatArray): Float {
                val copy = a.clone()
                copy.sort()
                return (copy[15] + copy[16]) * 0.5f
            }

            fun evalTop(y: Int): Float {
                if (y < 10 || y + w >= h - 10) return -1e9f
                var li = 0; var di = 0
                for (r in 0..7) {
                    val py = (y + (r + 0.08f) * sq).toInt().coerceIn(0, h - 1)
                    val rowOff = py * w
                    for (c in 0..7) {
                        val col = px[rowOff + sampleXs[c]]
                        val rr = ((col shr 16) and 0xFF).toFloat()
                        val gg = ((col shr 8) and 0xFF).toFloat()
                        val bb = (col and 0xFF).toFloat()
                        val k = r * 8 + c
                        sqR[k] = rr; sqG[k] = gg; sqB[k] = bb
                        if ((r + c) % 2 == 0) {
                            lR[li] = rr; lG[li] = gg; lB[li] = bb; li++
                        } else {
                            dR[di] = rr; dG[di] = gg; dB[di] = bb; di++
                        }
                    }
                }
                val mlR = median32(lR); val mlG = median32(lG); val mlB = median32(lB)
                val mdR = median32(dR); val mdG = median32(dG); val mdB = median32(dB)
                val sep = (abs(mlR - mdR) + abs(mlG - mdG) + abs(mlB - mdB)) / 3f
                if (sep < 12f) return -1e9f

                var totalInliers = 0
                var topRankInliers = 0
                var botRankInliers = 0
                for (r in 0..7) {
                    var rIn = 0
                    for (c in 0..7) {
                        val k = r * 8 + c
                        val isLight = ((r + c) % 2 == 0)
                        val tr = if (isLight) mlR else mdR
                        val tg = if (isLight) mlG else mdG
                        val tb = if (isLight) mlB else mdB
                        val dist = (abs(sqR[k] - tr) + abs(sqG[k] - tg) + abs(sqB[k] - tb)) / 3f
                        if (dist < 18f) rIn++
                    }
                    totalInliers += rIn
                    if (r == 0) topRankInliers = rIn
                    if (r == 7) botRankInliers = rIn
                }
                if (topRankInliers < 5 || botRankInliers < 5 || totalInliers < 44) return -1e6f + totalInliers

                var edgeScore = 0f
                for (k in 0..8) {
                    val yk = (y + k * sq).roundToInt().coerceIn(2, h - 2)
                    val offA = (yk + 1) * w
                    val offB = (yk - 2) * w
                    var sum = 0f
                    for (c in 0..7) {
                        val pA = px[offA + sampleXs[c]]
                        val pB = px[offB + sampleXs[c]]
                        sum += (abs(((pA shr 16) and 0xFF) - ((pB shr 16) and 0xFF)) +
                            abs(((pA shr 8) and 0xFF) - ((pB shr 8) and 0xFF)) +
                            abs((pA and 0xFF) - (pB and 0xFF))) / 3f
                    }
                    edgeScore += sum / 8f
                }
                if (edgeScore < 95f) return -1e5f
                return totalInliers * 10f + edgeScore * 1.5f + min(sep, 50f)
            }

            val yMin = (h * 0.10f).toInt()
            val yMax = h - w - (h * 0.05f).toInt()
            var bestY = -1
            var bestSc = -1e8f
            var y = yMin
            while (y <= yMax) {
                val sc = evalTop(y)
                if (sc > bestSc) {
                    bestSc = sc
                    bestY = y
                }
                y += 3
            }
            if (bestY < 0 || bestSc < 500f) return null
            for (fy in (bestY - 4)..(bestY + 4)) {
                val sc = evalTop(fy)
                if (sc > bestSc) {
                    bestSc = sc
                    bestY = fy
                }
            }
            return Rect(0, bestY, w, bestY + w)
        }
    }

    private fun median4(a: Int, b: Int, c: Int, d: Int): Float {
        var v0 = a; var v1 = b; var v2 = c; var v3 = d
        if (v0 > v1) { val t = v0; v0 = v1; v1 = t }
        if (v2 > v3) { val t = v2; v2 = v3; v3 = t }
        if (v0 > v2) { val t = v0; v0 = v2; v2 = t }
        if (v1 > v3) { val t = v1; v1 = v3; v3 = t }
        return (v1 + v2) * 0.5f
    }

    private fun extractSquareFeature(
        pixels: IntArray,
        boardW: Int,
        sqLeft: Int,
        sqTop: Int,
        sqW: Int,
        sqH: Int,
        sqMask: BooleanArray?,
        outFeat: FloatArray
    ): Pair<Float, Float> {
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

        // Median of 4 corners resists coordinate digits and border highlights
        val bgR = median4((c1 shr 16) and 0xFF, (c2 shr 16) and 0xFF, (c3 shr 16) and 0xFF, (c4 shr 16) and 0xFF)
        val bgG = median4((c1 shr 8) and 0xFF, (c2 shr 8) and 0xFF, (c3 shr 8) and 0xFF, (c4 shr 8) and 0xFF)
        val bgB = median4(c1 and 0xFF, c2 and 0xFF, c3 and 0xFF, c4 and 0xFF)

        var fgEnergy = 0f
        var fgCnt = 0
        var lumSum = 0f
        var idx = 0
        for (gy in 0 until TPL_SIZE) {
            val py = sqTop + ((gy + 0.5f) * sqH / TPL_SIZE).toInt()
            val rowOff = py * boardW
            for (gx in 0 until TPL_SIZE) {
                if (sqMask != null && sqMask[idx]) {
                    outFeat[idx] = Float.NaN
                    idx++
                    continue
                }
                val px = sqLeft + ((gx + 0.5f) * sqW / TPL_SIZE).toInt()
                val p = pixels[rowOff + px]
                val dr = ((p shr 16) and 0xFF) - bgR
                val dg = ((p shr 8) and 0xFF) - bgG
                val db = (p and 0xFF) - bgB
                val dist = (abs(dr) + abs(dg) + abs(db)) * 0.3333f
                val lumDiff = 0.299f * dr + 0.587f * dg + 0.114f * db
                outFeat[idx] = if (dist < 16f) 0f else lumDiff / 255f
                if (gx in 3..12 && gy in 3..12) {
                    fgCnt++
                    if (dist >= 22f) {
                        fgEnergy += dist
                        lumSum += lumDiff
                    }
                }
                idx++
            }
        }
        val normEnergy = if (fgCnt > 0) fgEnergy / fgCnt else 0f
        return normEnergy to lumSum
    }

    /**
     * Silently learns/updates all 12 piece templates from a clean starting board (works for ANY piece theme).
     */
    private fun learnTemplatesFromPixelsLocked(pixels: IntArray, bw: Int, bh: Int, bottomIsWhite: Boolean) {
        val sqW = bw / 8f
        val sqH = bh / 8f
        fun sample(row: Int, col: Int): FloatArray {
            val arr = FloatArray(TPL_LEN)
            extractSquareFeature(pixels, bw, (col * sqW).toInt(), (row * sqH).toInt(), sqW.toInt(), sqH.toInt(), null, arr)
            return arr
        }
        fun avg(a: FloatArray, b: FloatArray) = FloatArray(TPL_LEN) { i -> (a[i] + b[i]) * 0.5f }

        val topIsWhite = !bottomIsWhite
        val backRowTop = if (topIsWhite) charArrayOf('R', 'N', 'B', 'K', 'Q', 'B', 'N', 'R') else charArrayOf('r', 'n', 'b', 'q', 'k', 'b', 'n', 'r')
        val backRowBot = if (bottomIsWhite) charArrayOf('R', 'N', 'B', 'Q', 'K', 'B', 'N', 'R') else charArrayOf('r', 'n', 'b', 'k', 'q', 'b', 'n', 'r')
        val pawnTop = if (topIsWhite) 'P' else 'p'
        val pawnBot = if (bottomIsWhite) 'P' else 'p'

        templates[backRowTop[0]] = avg(sample(0, 0), sample(0, 7))
        templates[backRowTop[1]] = avg(sample(0, 1), sample(0, 6))
        templates[backRowTop[2]] = avg(sample(0, 2), sample(0, 5))
        templates[backRowTop[3]] = sample(0, 3)
        templates[backRowTop[4]] = sample(0, 4)

        templates[backRowBot[0]] = avg(sample(7, 0), sample(7, 7))
        templates[backRowBot[1]] = avg(sample(7, 1), sample(7, 6))
        templates[backRowBot[2]] = avg(sample(7, 2), sample(7, 5))
        templates[backRowBot[3]] = sample(7, 3)
        templates[backRowBot[4]] = sample(7, 4)

        templates[pawnTop] = avg(sample(1, 2), sample(1, 5))
        templates[pawnBot] = avg(sample(6, 2), sample(6, 5))

        hasAutoLearnedThisSession = true
        saveTemplates()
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

    fun readBoard(boardRect: Rect): BoardSnapshot? {
        val screenGrid = Array(8) { CharArray(8) { '.' } }
        var whiteOnBottom = 0
        var blackOnBottom = 0
        var occupiedEnds = 0
        var emptyMid = 0
        var topLum = 0f
        var botLum = 0f

        synchronized(captureLock) {
            val bmp = grabFullBitmapLocked() ?: return null
            val l = boardRect.left.coerceIn(0, bmp.width - 1)
            val t = boardRect.top.coerceIn(0, bmp.height - 1)
            val bw = boardRect.width().coerceIn(1, bmp.width - l)
            val bh = boardRect.height().coerceIn(1, bmp.height - t)
            val needed = bw * bh
            if (boardPixelBuf.size < needed) boardPixelBuf = IntArray(needed)
            bmp.getPixels(boardPixelBuf, 0, bw, l, t, bw, bh)

            val sqW = bw / 8f
            val sqH = bh / 8f
            if (sqW < 16f || sqH < 16f) return null
            val mask = activeArrowMask

            for (r in 0..7) {
                val sqTop = (r * sqH).toInt()
                for (c in 0..7) {
                    val sqLeft = (c * sqW).toInt()
                    val sqMask = mask?.get(r * 8 + c)
                    val (fgEnergy, lumSum) = extractSquareFeature(
                        boardPixelBuf, bw, sqLeft, sqTop, sqW.toInt(), sqH.toInt(), sqMask, featureBuf
                    )
                    if (fgEnergy < 8.5f) {
                        screenGrid[r][c] = '.'
                        if (r in 2..5) emptyMid++
                        continue
                    }
                    if (r !in 2..5) {
                        occupiedEnds++
                        if (r <= 1) topLum += lumSum else botLum += lumSum
                    }
                    var bestChar = '.'
                    var bestDist = Float.MAX_VALUE
                    for (pk in PIECE_KEYS) {
                        val tpl = templates[pk] ?: continue
                        var d = 0f
                        var cnt = 0
                        for (i in 0 until TPL_LEN) {
                            val fv = featureBuf[i]
                            if (!fv.isNaN()) {
                                d += abs(fv - tpl[i])
                                cnt++
                            }
                        }
                        if (cnt > 0) {
                            val avgD = d / cnt
                            if (avgD < bestDist) {
                                bestDist = avgD
                                bestChar = pk
                            }
                        }
                    }
                    screenGrid[r][c] = bestChar
                    if (r >= 6 && bestChar != '.') {
                        if (bestChar.isUpperCase()) whiteOnBottom++ else blackOnBottom++
                    }
                }
            }

            // Silent auto-learn: if a clean starting board is visible and no arrow is drawn yet,
            // learn/refine templates for the user's current piece theme automatically!
            if (occupiedEnds == 32 && emptyMid == 32 && mask == null && !hasAutoLearnedThisSession) {
                val bottomIsWhite = botLum > topLum
                learnTemplatesFromPixelsLocked(boardPixelBuf, bw, bh, bottomIsWhite)
            }
        }

        // Stability filter: require 2 consecutive identical frames to filter piece drag/slide animation
        val sig = buildString(64) { for (r in 0..7) append(screenGrid[r]) }
        if (sig != lastRawSig) {
            lastRawSig = sig
            stableCount = 1
            return null
        }
        stableCount++
        if (stableCount < 2) return null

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
            if (diffCount == 1) return null

            val movedColor = detectWhoMoved(prev, canonGrid)
            if (movedColor != null) {
                val candidateTurn = if (movedColor == 'w') 'b' else 'w'
                if (ChessRules.validateGrid(canonGrid, candidateTurn) == 0) {
                    currentTurn = candidateTurn
                    committedGrid = cloneGrid(canonGrid)
                    updateCastlingFlags(canonGrid)
                } else {
                    return null
                }
            } else if (diffCount >= 4) {
                // Big board change (new game, jumped game, or orientation flipped)
                if (whiteOnBottom + blackOnBottom > 0) {
                    val guessWhite = whiteOnBottom >= blackOnBottom
                    if (guessWhite != userIsWhite) {
                        userIsWhite = guessWhite
                        val reCanon = canonicalize(screenGrid, userIsWhite)
                        if (ChessRules.validateGrid(reCanon, 'w') == 0 || ChessRules.validateGrid(reCanon, 'b') == 0) {
                            currentTurn = if (ChessRules.validateGrid(reCanon, 'w') == 0 && ChessRules.validateGrid(reCanon, 'b') != 0) 'w'
                            else if (ChessRules.validateGrid(reCanon, 'b') == 0 && ChessRules.validateGrid(reCanon, 'w') != 0) 'b'
                            else if (userIsWhite) 'w' else 'b'
                            committedGrid = cloneGrid(reCanon)
                            updateCastlingFlags(reCanon)
                            return BoardSnapshot(reCanon, currentTurn, userIsWhite, buildCastlingString(reCanon), true)
                        }
                    }
                }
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
