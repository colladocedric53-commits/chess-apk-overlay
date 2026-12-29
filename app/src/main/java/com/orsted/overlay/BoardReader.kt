package com.orsted.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Next-level background-invariant chessboard detector & piece vision engine.
 * - Captures at half resolution (1/4 RAM & memory bandwidth) on 720p+ phones like Oppo A5s.
 * - Background-invariant (Silhouette IoU + Absolute Interior Luminance) piece classification:
 *   works cleanly whether a white/black piece sits on a light, dark, or highlighted square.
 * - Rejects coordinate digits and Chess.com legal-move dots via geometric span filtering.
 * - Fast O(64px) locked-board presence check avoids repeated full-screen scans.
 * - Legal-move-guided transition tracker snaps noisy single-square reads to exact legal states.
 */
class BoardReader(
    private val context: Context,
    private val screenW: Int,
    private val screenH: Int,
    private val densityDpi: Int,
    captureScale: Int = if (screenW >= 640) 2 else 1
) {
    companion object {
        private const val TPL_SIZE = 16
        private const val TPL_LEN = TPL_SIZE * TPL_SIZE
        private const val TPL_MAGIC = 0x4F525334 // "ORS4"
        private val PIECE_KEYS = charArrayOf('P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')
    }

    data class BoardSnapshot(
        val grid: Array<CharArray>,
        val turn: Char,
        val userIsWhite: Boolean,
        val castling: String,
        val epSquare: String,
        val isNewGame: Boolean,
        val confidencePct: Int
    )

    private class PieceTemplate(
        val sil: FloatArray,
        val luma: FloatArray,
        val interiorLuma: Float
    )

    private data class SquareExtraction(
        val isOccupied: Boolean,
        val interiorLuma: Float,
        val filledArea: Int
    )

    private val capScale: Int = captureScale.coerceIn(1, 2)
    private val capW: Int = (screenW / capScale).coerceAtLeast(320)
    private val capH: Int = (screenH / capScale).coerceAtLeast(320)
    private val capDpi: Int = (densityDpi / capScale).coerceAtLeast(120)

    private val captureLock = Any()
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var activeProjection: MediaProjection? = null

    private var reusableBitmap: Bitmap? = null
    private var hasValidFrame = false
    private var frameVersion = 0L
    private var lastCommittedFrameVersion = -1L
    private var lastCommittedSnapshot: BoardSnapshot? = null

    private var fullScreenPixels = IntArray(0)
    private var boardPixelBuf = IntArray(0)
    private val silBuf = FloatArray(TPL_LEN)
    private val lumaBuf = FloatArray(TPL_LEN)
    private val rowDistBuf = FloatArray(TPL_SIZE)
    private val rowLumaBuf = FloatArray(TPL_SIZE)

    @Volatile private var activeArrowMask: Array<BooleanArray>? = null
    @Volatile private var activeArrowCoords: IntArray? = null

    private val templates = HashMap<Char, PieceTemplate>(12)
    private val templateFile = File(context.filesDir, "piece_templates_v4.bin")
    @Volatile private var hasAutoLearnedThisSession = false
    @Volatile var usingLearnedTemplates: Boolean = false
        private set

    private var lastRawSig = ""
    private var lastRawSigAt = 0L
    private var stableCount = 0
    private var committedGrid: Array<CharArray>? = null
    private var currentTurn = 'w'
    private var currentEpSquare = "-"
    private var userIsWhite = true
    private var crWK = false; private var crBK = false
    private var crWRK = false; private var crWRQ = false
    private var crBRK = false; private var crBRQ = false

    init {
        loadTemplates()
        if (templates.size < 12) {
            loadBuiltinFallbackTemplates()
        }
        OverlayTelemetry.usingLearnedTemplates = usingLearnedTemplates
    }

    private fun loadBuiltinFallbackTemplates() {
        templates.clear()
        val rawMap = BuiltinTemplates.loadDefaultTemplates()
        for ((ch, arr) in rawMap) {
            val sil = FloatArray(TPL_LEN)
            val luma = FloatArray(TPL_LEN)
            val isWhite = ch.isUpperCase()
            val fillLum = if (isWhite) 0.87f else 0.18f
            val edgeLum = if (isWhite) 0.22f else 0.14f
            var topR = 16; var botR = -1
            val minCs = IntArray(TPL_SIZE) { 16 }
            val maxCs = IntArray(TPL_SIZE) { -1 }

            for (r in 0 until TPL_SIZE) {
                for (c in 0 until TPL_SIZE) {
                    if (r <= 1 && c <= 2) continue
                    if (abs(arr[r * TPL_SIZE + c]) > 0.11f) {
                        if (c < minCs[r]) minCs[r] = c
                        if (c > maxCs[r]) maxCs[r] = c
                    }
                }
                if (minCs[r] <= maxCs[r]) {
                    if (r < topR) topR = r
                    if (r > botR) botR = r
                }
            }
            for (r in 0 until TPL_SIZE) {
                if (minCs[r] > maxCs[r]) continue
                for (c in minCs[r]..maxCs[r]) {
                    val idx = r * TPL_SIZE + c
                    sil[idx] = 1f
                    val onBorder = (c == minCs[r] || c == maxCs[r] || r == topR || r == botR)
                    luma[idx] = if (onBorder) edgeLum else fillLum
                }
            }
            templates[ch] = PieceTemplate(sil, luma, fillLum)
        }
        usingLearnedTemplates = false
        hasAutoLearnedThisSession = false
        OverlayTelemetry.usingLearnedTemplates = false
    }

    fun resetLearnedTemplates() {
        synchronized(captureLock) {
            runCatching { if (templateFile.exists()) templateFile.delete() }
            loadBuiltinFallbackTemplates()
            lastCommittedFrameVersion = -1L
            lastCommittedSnapshot = null
        }
        OverlayTelemetry.log("Piece templates reset to built-in silhouettes")
    }

    fun hasCapturedFrame(): Boolean = synchronized(captureLock) { hasValidFrame }
    fun currentFrameVersion(): Long = synchronized(captureLock) { frameVersion }
    fun refreshFrame(): Boolean = synchronized(captureLock) { grabFullBitmapLocked() != null }

    fun setActiveArrow(coords: IntArray?) {
        if (coords == null || coords.size < 4) {
            activeArrowMask = null
            activeArrowCoords = null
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
            activeArrowCoords = null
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
                        // Mask border ring + AA fringe on from/to squares
                        if (isFromOrTo && (gx <= 1 || gx >= TPL_SIZE - 2 || gy <= 1 || gy >= TPL_SIZE - 2)) {
                            covered = true
                        }
                        if (!covered) {
                            val vx = px - x1; val vy = py - y1
                            val proj = vx * ux + vy * uy
                            if (proj in 0.14f..(len + 0.10f)) {
                                val perp = abs(vx * (-uy) + vy * ux)
                                val maxHalf = if (proj >= len - 0.50f) 0.29f else 0.17f
                                if (perp <= maxHalf) covered = true
                            }
                        }
                        sqMask[idx++] = covered
                    }
                }
            }
        }
        activeArrowCoords = coords.clone()
        activeArrowMask = mask
    }

    fun startCapture(projection: MediaProjection, onProjectionStopped: (() -> Unit)? = null) {
        synchronized(captureLock) {
            stopCaptureLocked()
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    synchronized(captureLock) { stopCaptureLocked() }
                    OverlayTelemetry.captureActive = false
                    OverlayTelemetry.log("MediaProjection stopped by system")
                    onProjectionStopped?.invoke()
                }
            }
            projectionCallback = cb
            activeProjection = projection
            try {
                projection.registerCallback(cb, Handler(Looper.getMainLooper()))
            } catch (_: Exception) {}

            imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            virtualDisplay = projection.createVirtualDisplay(
                "OrstedBoardCap",
                capW, capH, capDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface, null, null
            )
            hasValidFrame = false
            frameVersion = 0L
            lastCommittedFrameVersion = -1L
            lastCommittedSnapshot = null
            OverlayTelemetry.captureActive = true
            OverlayTelemetry.log("Capture started (${capW}x${capH}, scale=$capScale)")
        }
    }

    fun stopCapture() {
        synchronized(captureLock) { stopCaptureLocked() }
        OverlayTelemetry.captureActive = false
    }

    private fun stopCaptureLocked() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        projectionCallback?.let { cb ->
            try { activeProjection?.unregisterCallback(cb) } catch (_: Exception) {}
        }
        virtualDisplay = null
        imageReader = null
        projectionCallback = null
        activeProjection = null
        hasValidFrame = false
    }

    private fun grabFullBitmapLocked(): Bitmap? {
        val img = try { imageReader?.acquireLatestImage() } catch (_: Exception) { null }
        if (img != null) {
            try {
                val plane = img.planes[0]
                val buf = plane.buffer
                buf.rewind()
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * capW
                val fullW = capW + rowPadding / pixelStride
                if (reusableBitmap == null || reusableBitmap!!.width != fullW || reusableBitmap!!.height != capH) {
                    reusableBitmap?.recycle()
                    reusableBitmap = Bitmap.createBitmap(fullW, capH, Bitmap.Config.ARGB_8888)
                }
                reusableBitmap!!.copyPixelsFromBuffer(buf)
                hasValidFrame = true
                frameVersion++
            } catch (_: Exception) {
            } finally {
                img.close()
            }
        }
        return if (hasValidFrame) reusableBitmap else null
    }

    /**
     * Ultra-fast O(64px) verification that the locked board Rect still displays an 8x8 checkerboard.
     * Prevents unnecessary full-screen scans during gameplay (~90% CPU reduction on Oppo A5s).
     */
    fun isBoardStillPresent(boardRectScreen: Rect): Boolean {
        synchronized(captureLock) {
            val bmp = grabFullBitmapLocked() ?: return false
            val l = (boardRectScreen.left / capScale).coerceIn(0, bmp.width - 1)
            val t = (boardRectScreen.top / capScale).coerceIn(0, bmp.height - 1)
            val bw = (boardRectScreen.width() / capScale).coerceIn(1, bmp.width - l)
            val bh = (boardRectScreen.height() / capScale).coerceIn(1, bmp.height - t)
            if (bw < 64 || bh < 64) return false

            val sqW = bw / 8f
            val sqH = bh / 8f
            val lR = FloatArray(32); val lG = FloatArray(32); val lB = FloatArray(32)
            val dR = FloatArray(32); val dG = FloatArray(32); val dB = FloatArray(32)
            val sqR = FloatArray(64); val sqG = FloatArray(64); val sqB = FloatArray(64)
            var li = 0; var di = 0
            for (r in 0..7) {
                val py = (t + (r + 0.10f) * sqH).toInt().coerceIn(0, bmp.height - 1)
                for (c in 0..7) {
                    val px = (l + (c + 0.86f) * sqW).toInt().coerceIn(0, bmp.width - 1)
                    val col = bmp.getPixel(px, py)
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
            lR.sort(); lG.sort(); lB.sort(); dR.sort(); dG.sort(); dB.sort()
            val mlR = (lR[15] + lR[16]) * 0.5f; val mlG = (lG[15] + lG[16]) * 0.5f; val mlB = (lB[15] + lB[16]) * 0.5f
            val mdR = (dR[15] + dR[16]) * 0.5f; val mdG = (dG[15] + dG[16]) * 0.5f; val mdB = (dB[15] + dB[16]) * 0.5f
            val sep = (abs(mlR - mdR) + abs(mlG - mdG) + abs(mlB - mdB)) / 3f
            if (sep < 9f) return false

            val tol = max(18f, min(28f, sep * 0.70f))
            var inliers = 0
            for (r in 0..7) {
                for (c in 0..7) {
                    val k = r * 8 + c
                    val isLight = ((r + c) % 2 == 0)
                    val dist = (abs(sqR[k] - if (isLight) mlR else mdR) +
                        abs(sqG[k] - if (isLight) mlG else mdG) +
                        abs(sqB[k] - if (isLight) mlB else mdB)) / 3f
                    if (dist < tol) inliers++
                }
            }
            return inliers >= 38
        }
    }

    /**
     * Automatically finds the chessboard Rect in full-screen pixel coordinates.
     * Verifies both checkerboard color alternation AND horizontal/vertical grid edges.
     */
    fun autoDetectBoard(): Rect? {
        synchronized(captureLock) {
            val bmp = grabFullBitmapLocked() ?: return null
            val w = min(capW, bmp.width)
            val h = min(capH, bmp.height)
            if (h <= w + 16) return null

            val needed = w * h
            if (fullScreenPixels.size < needed) fullScreenPixels = IntArray(needed)
            bmp.getPixels(fullScreenPixels, 0, w, 0, 0, w, h)
            val px = fullScreenPixels

            val lR = FloatArray(32); val lG = FloatArray(32); val lB = FloatArray(32)
            val dR = FloatArray(32); val dG = FloatArray(32); val dB = FloatArray(32)
            val sqR = FloatArray(64); val sqG = FloatArray(64); val sqB = FloatArray(64)
            val sortBuf = FloatArray(32)

            fun median32(a: FloatArray): Float {
                System.arraycopy(a, 0, sortBuf, 0, 32)
                sortBuf.sort()
                return (sortBuf[15] + sortBuf[16]) * 0.5f
            }

            fun searchWithBounds(leftX: Int, boardW: Int): Pair<Int, Float> {
                val sq = boardW / 8f
                val sampleXs = IntArray(8) { c -> (leftX + (c + 0.86f) * sq).toInt().coerceIn(0, w - 1) }

                fun evalTop(y: Int): Float {
                    if (y < 4 || y + boardW >= h - 4) return -1e9f
                    var li = 0; var di = 0
                    for (r in 0..7) {
                        val py = (y + (r + 0.10f) * sq).toInt().coerceIn(0, h - 1)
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
                    if (sep < 10f) return -1e9f

                    var totalInliers = 0
                    var topRankInliers = 0
                    var botRankInliers = 0
                    val tol = max(16f, min(26f, sep * 0.65f))
                    for (r in 0..7) {
                        var rIn = 0
                        for (c in 0..7) {
                            val k = r * 8 + c
                            val isLight = ((r + c) % 2 == 0)
                            val dist = (abs(sqR[k] - if (isLight) mlR else mdR) +
                                abs(sqG[k] - if (isLight) mlG else mdG) +
                                abs(sqB[k] - if (isLight) mlB else mdB)) / 3f
                            if (dist < tol) rIn++
                        }
                        totalInliers += rIn
                        if (r == 0) topRankInliers = rIn
                        if (r == 7) botRankInliers = rIn
                    }
                    if (topRankInliers < 4 || botRankInliers < 4 || totalInliers < 40) return -1e6f + totalInliers

                    // Horizontal rank boundary edges
                    var edgeScore = 0f
                    for (k in 0..8) {
                        val yk = (y + k * sq).roundToInt().coerceIn(2, h - 3)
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
                    if (edgeScore < 42f) return -1e5f

                    // Vertical file boundary edges (rejects horizontal stripes / UI lists)
                    var vEdgeScore = 0f
                    for (k in 1..7) {
                        val xk = (leftX + k * sq).roundToInt().coerceIn(2, w - 3)
                        var sum = 0f
                        for (r in 0..7) {
                            val py = (y + (r + 0.12f) * sq).toInt().coerceIn(0, h - 1)
                            val rowOff = py * w
                            val pA = px[rowOff + xk + 1]
                            val pB = px[rowOff + xk - 2]
                            sum += (abs(((pA shr 16) and 0xFF) - ((pB shr 16) and 0xFF)) +
                                abs(((pA shr 8) and 0xFF) - ((pB shr 8) and 0xFF)) +
                                abs((pA and 0xFF) - (pB and 0xFF))) / 3f
                        }
                        vEdgeScore += sum / 8f
                    }
                    if (vEdgeScore < 28f) return -1e5f

                    return totalInliers * 10f + edgeScore * 1.4f + vEdgeScore * 0.8f + min(sep, 50f)
                }

                val yMin = (h * 0.06f).toInt()
                val yMax = h - boardW - (h * 0.04f).toInt()
                var bestY = -1
                var bestSc = -1e8f
                var y = yMin
                while (y <= yMax) {
                    val sc = evalTop(y)
                    if (sc > bestSc) {
                        bestSc = sc
                        bestY = y
                    }
                    y += 2
                }
                if (bestY < 0 || bestSc < 410f) return -1 to bestSc
                for (fy in (bestY - 3)..(bestY + 3)) {
                    val sc = evalTop(fy)
                    if (sc > bestSc) {
                        bestSc = sc
                        bestY = fy
                    }
                }
                return bestY to bestSc
            }

            // Primary: full-width board (Chess.com mobile app & Lichess mobile)
            val (bestY, bestSc) = searchWithBounds(0, w)
            if (bestY >= 0 && bestSc >= 410f) {
                val topPx = (bestY * capScale).coerceIn(0, screenH - screenW)
                return Rect(0, topPx, screenW, topPx + screenW)
            }

            // Fallback: slightly inset board (mobile web browsers / split-screen)
            val inset = (w * 0.03f).toInt().coerceAtLeast(4)
            val insetW = w - inset * 2
            val (bestY2, bestSc2) = searchWithBounds(inset, insetW)
            if (bestY2 >= 0 && bestSc2 >= 410f) {
                val leftPx = inset * capScale
                val sizePx = insetW * capScale
                val topPx = (bestY2 * capScale).coerceIn(0, screenH - sizePx)
                return Rect(leftPx, topPx, leftPx + sizePx, topPx + sizePx)
            }
            return null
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

    /**
     * Extracts background-invariant filled silhouette + absolute pixel luminance from one square.
     * Row-span filling preserves white-piece interiors even when sitting on bright light squares.
     */
    private fun extractSquareFeature(
        pixels: IntArray,
        boardW: Int,
        sqLeft: Int,
        sqTop: Int,
        sqW: Int,
        sqH: Int,
        sqMask: BooleanArray?,
        outSil: FloatArray,
        outLuma: FloatArray
    ): SquareExtraction {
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

        val bgR = median4((c1 shr 16) and 0xFF, (c2 shr 16) and 0xFF, (c3 shr 16) and 0xFF, (c4 shr 16) and 0xFF)
        val bgG = median4((c1 shr 8) and 0xFF, (c2 shr 8) and 0xFF, (c3 shr 8) and 0xFF, (c4 shr 8) and 0xFF)
        val bgB = median4(c1 and 0xFF, c2 and 0xFF, c3 and 0xFF, c4 and 0xFF)

        var fgEdgeHits = 0
        var filledArea = 0
        var minRow = TPL_SIZE
        var maxRow = -1
        var interiorSum = 0f
        var interiorCnt = 0
        var fallbackSum = 0f
        var fallbackCnt = 0

        for (gy in 0 until TPL_SIZE) {
            val py = sqTop + ((gy + 0.5f) * sqH / TPL_SIZE).toInt()
            val rowOff = py * boardW
            val baseIdx = gy * TPL_SIZE
            var leftFg = TPL_SIZE
            var rightFg = -1

            for (gx in 0 until TPL_SIZE) {
                val idx = baseIdx + gx
                if (sqMask != null && sqMask[idx]) {
                    rowDistBuf[gx] = -1f
                    rowLumaBuf[gx] = 0f
                    continue
                }
                val px = sqLeft + ((gx + 0.5f) * sqW / TPL_SIZE).toInt()
                val p = pixels[rowOff + px]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val dist = (abs(r - bgR) + abs(g - bgG) + abs(b - bgB)) * 0.3333f
                val absLuma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                rowDistBuf[gx] = dist
                rowLumaBuf[gx] = absLuma

                // Ignore rank/file coordinate label corners
                val isCoordCorner = (gy <= 1 && gx <= 2) || (gy >= 14 && gx >= 13)
                if (!isCoordCorner && dist >= 14f) {
                    fgEdgeHits++
                    if (gx < leftFg) leftFg = gx
                    if (gx > rightFg) rightFg = gx
                }
            }

            if (leftFg <= rightFg) {
                if (gy < minRow) minRow = gy
                if (gy > maxRow) maxRow = gy
            }

            for (gx in 0 until TPL_SIZE) {
                val idx = baseIdx + gx
                if (rowDistBuf[gx] < 0f) {
                    outSil[idx] = Float.NaN
                    outLuma[idx] = Float.NaN
                } else if (leftFg <= rightFg && gx in leftFg..rightFg) {
                    outSil[idx] = 1f
                    val lum = rowLumaBuf[gx]
                    outLuma[idx] = lum
                    filledArea++
                    fallbackSum += lum
                    fallbackCnt++
                    if (gy in 4..13 && gx > leftFg && gx < rightFg) {
                        interiorSum += lum
                        interiorCnt++
                    }
                } else {
                    outSil[idx] = 0f
                    outLuma[idx] = 0f
                }
            }
        }

        val spanH = if (maxRow >= minRow) (maxRow - minRow + 1) else 0
        // Rejects empty squares, faint highlights, and Chess.com legal-move dots (small center circles)
        val isOccupied = filledArea >= 28 && spanH >= 6 && fgEdgeHits >= 10
        val meanInterior = when {
            interiorCnt >= 6 -> interiorSum / interiorCnt
            fallbackCnt > 0 -> fallbackSum / fallbackCnt
            else -> 0.5f
        }
        return SquareExtraction(isOccupied, meanInterior, filledArea)
    }

    private fun learnTemplatesFromPixelsLocked(pixels: IntArray, bw: Int, bh: Int, bottomIsWhite: Boolean) {
        val sqW = bw / 8f
        val sqH = bh / 8f
        fun sample(row: Int, col: Int): PieceTemplate {
            val s = FloatArray(TPL_LEN)
            val l = FloatArray(TPL_LEN)
            val ext = extractSquareFeature(pixels, bw, (col * sqW).toInt(), (row * sqH).toInt(), sqW.toInt(), sqH.toInt(), null, s, l)
            return PieceTemplate(s, l, ext.interiorLuma)
        }
        fun avg(list: List<PieceTemplate>): PieceTemplate {
            val inv = 1f / list.size
            val s = FloatArray(TPL_LEN) { i ->
                var acc = 0f; for (t in list) acc += t.sil[i]; acc * inv
            }
            val l = FloatArray(TPL_LEN) { i ->
                var acc = 0f; for (t in list) acc += t.luma[i]; acc * inv
            }
            var intSum = 0f; for (t in list) intSum += t.interiorLuma
            return PieceTemplate(s, l, intSum * inv)
        }

        val topIsWhite = !bottomIsWhite
        val backRowTop = if (topIsWhite) charArrayOf('R', 'N', 'B', 'K', 'Q', 'B', 'N', 'R') else charArrayOf('r', 'n', 'b', 'q', 'k', 'b', 'n', 'r')
        val backRowBot = if (bottomIsWhite) charArrayOf('R', 'N', 'B', 'Q', 'K', 'B', 'N', 'R') else charArrayOf('r', 'n', 'b', 'k', 'q', 'b', 'n', 'r')
        val pawnTop = if (topIsWhite) 'P' else 'p'
        val pawnBot = if (bottomIsWhite) 'P' else 'p'

        templates[backRowTop[0]] = avg(listOf(sample(0, 0), sample(0, 7)))
        templates[backRowTop[1]] = avg(listOf(sample(0, 1), sample(0, 6)))
        templates[backRowTop[2]] = avg(listOf(sample(0, 2), sample(0, 5)))
        templates[backRowTop[3]] = sample(0, 3)
        templates[backRowTop[4]] = sample(0, 4)

        templates[backRowBot[0]] = avg(listOf(sample(7, 0), sample(7, 7)))
        templates[backRowBot[1]] = avg(listOf(sample(7, 1), sample(7, 6)))
        templates[backRowBot[2]] = avg(listOf(sample(7, 2), sample(7, 5)))
        templates[backRowBot[3]] = sample(7, 3)
        templates[backRowBot[4]] = sample(7, 4)

        // Average 4 pawns (2 light squares + 2 dark squares) for ultra-clean pawn template
        templates[pawnTop] = avg(listOf(sample(1, 1), sample(1, 2), sample(1, 5), sample(1, 6)))
        templates[pawnBot] = avg(listOf(sample(6, 1), sample(6, 2), sample(6, 5), sample(6, 6)))

        hasAutoLearnedThisSession = true
        usingLearnedTemplates = true
        OverlayTelemetry.usingLearnedTemplates = true
        saveTemplates()
        OverlayTelemetry.log("Auto-learned 12 theme templates (bottom=${if (bottomIsWhite) "White" else "Black"})")
    }

    private fun saveTemplates() {
        try {
            DataOutputStream(templateFile.outputStream().buffered()).use { out ->
                out.writeInt(TPL_MAGIC)
                out.writeInt(templates.size)
                for ((k, tpl) in templates) {
                    out.writeChar(k.code)
                    out.writeFloat(tpl.interiorLuma)
                    for (v in tpl.sil) out.writeFloat(v)
                    for (v in tpl.luma) out.writeFloat(v)
                }
            }
        } catch (_: Exception) {}
    }

    private fun loadTemplates() {
        if (!templateFile.exists()) return
        try {
            DataInputStream(templateFile.inputStream().buffered()).use { inp ->
                val magic = inp.readInt()
                if (magic != TPL_MAGIC) return
                val count = inp.readInt()
                if (count != 12) return
                templates.clear()
                repeat(count) {
                    val k = inp.readChar()
                    val intLum = inp.readFloat()
                    val sil = FloatArray(TPL_LEN) { inp.readFloat() }
                    val lum = FloatArray(TPL_LEN) { inp.readFloat() }
                    templates[k] = PieceTemplate(sil, lum, intLum)
                }
                usingLearnedTemplates = (templates.size == 12)
            }
        } catch (_: Exception) {
            templates.clear()
            usingLearnedTemplates = false
        }
    }

    fun resetGameState(isWhite: Boolean = userIsWhite) {
        userIsWhite = isWhite
        currentTurn = 'w'
        currentEpSquare = "-"
        committedGrid = null
        lastRawSig = ""
        lastRawSigAt = 0L
        stableCount = 0
        lastCommittedFrameVersion = -1L
        lastCommittedSnapshot = null
        crWK = false; crBK = false
        crWRK = false; crWRQ = false
        crBRK = false; crBRQ = false
    }

    fun flipTurnManual() {
        currentTurn = if (currentTurn == 'w') 'b' else 'w'
        currentEpSquare = "-"
        lastCommittedFrameVersion = -1L
        lastCommittedSnapshot = null
    }

    private fun classifyGridLocked(
        pixels: IntArray,
        bw: Int,
        bh: Int,
        mask: Array<BooleanArray>?,
        outGrid: Array<CharArray>
    ): IntArray {
        val sqW = bw / 8f
        val sqH = bh / 8f
        var whiteOnBottom = 0
        var blackOnBottom = 0
        var occupiedEnds = 0
        var emptyMid = 0
        var topLumSum = 0f; var topLumCnt = 0
        var botLumSum = 0f; var botLumCnt = 0
        var confSum = 0f; var confCnt = 0

        for (r in 0..7) {
            val sqTop = (r * sqH).toInt()
            for (c in 0..7) {
                val sqLeft = (c * sqW).toInt()
                val sqMask = mask?.get(r * 8 + c)
                val ext = extractSquareFeature(
                    pixels, bw, sqLeft, sqTop, sqW.toInt(), sqH.toInt(), sqMask, silBuf, lumaBuf
                )
                if (!ext.isOccupied) {
                    outGrid[r][c] = '.'
                    if (r in 2..5) emptyMid++
                    continue
                }
                if (r !in 2..5) {
                    occupiedEnds++
                    if (r <= 1) { topLumSum += ext.interiorLuma; topLumCnt++ }
                    else { botLumSum += ext.interiorLuma; botLumCnt++ }
                }

                var bestChar = '.'
                var bestScore = Float.MAX_VALUE
                for (pk in PIECE_KEYS) {
                    val tpl = templates[pk] ?: continue
                    var inter = 0f
                    var union = 0f
                    var lumDiff = 0f
                    var lumCnt = 0
                    for (i in 0 until TPL_LEN) {
                        val sObs = silBuf[i]
                        if (sObs.isNaN()) continue
                        val sTpl = tpl.sil[i]
                        inter += min(sObs, sTpl)
                        union += max(sObs, sTpl)
                        if (sObs > 0.5f && sTpl > 0.5f) {
                            lumDiff += abs(lumaBuf[i] - tpl.luma[i])
                            lumCnt++
                        }
                    }
                    val silDist = if (union > 1f) (1f - inter / union) else 1f
                    val avgLumDist = if (lumCnt > 0) (lumDiff / lumCnt) else 0.5f
                    val colorDist = abs(ext.interiorLuma - tpl.interiorLuma)
                    val score = silDist * 0.52f + avgLumDist * 0.24f + colorDist * 0.24f
                    if (score < bestScore) {
                        bestScore = score
                        bestChar = pk
                    }
                }
                outGrid[r][c] = bestChar
                confSum += (1f - bestScore).coerceIn(0f, 1f)
                confCnt++
                if (r >= 6 && bestChar != '.') {
                    if (bestChar.isUpperCase()) whiteOnBottom++ else blackOnBottom++
                }
            }
        }
        val avgBot = if (botLumCnt > 0) botLumSum / botLumCnt else 0.5f
        val avgTop = if (topLumCnt > 0) topLumSum / topLumCnt else 0.5f
        val confPct = if (confCnt > 0) ((confSum / confCnt) * 100f).roundToInt().coerceIn(0, 100) else 0
        return intArrayOf(whiteOnBottom, blackOnBottom, occupiedEnds, emptyMid, if (avgBot > avgTop) 1 else 0, confPct)
    }

    fun readBoard(boardRectScreen: Rect): BoardSnapshot? {
        val screenGrid = Array(8) { CharArray(8) { '.' } }
        var whiteOnBottom: Int
        var blackOnBottom: Int
        var confPct: Int
        var curFrameVer: Long

        synchronized(captureLock) {
            val bmp = grabFullBitmapLocked() ?: return null
            curFrameVer = frameVersion

            if (curFrameVer == lastCommittedFrameVersion && lastCommittedSnapshot != null) {
                return lastCommittedSnapshot!!.copy(isNewGame = false)
            }

            val l = (boardRectScreen.left / capScale).coerceIn(0, bmp.width - 1)
            val t = (boardRectScreen.top / capScale).coerceIn(0, bmp.height - 1)
            val bw = (boardRectScreen.width() / capScale).coerceIn(1, bmp.width - l)
            val bh = (boardRectScreen.height() / capScale).coerceIn(1, bmp.height - t)
            val needed = bw * bh
            if (boardPixelBuf.size < needed) boardPixelBuf = IntArray(needed)
            bmp.getPixels(boardPixelBuf, 0, bw, l, t, bw, bh)

            if (bw / 8f < 12f || bh / 8f < 12f) return null
            val mask = activeArrowMask

            var stats = classifyGridLocked(boardPixelBuf, bw, bh, mask, screenGrid)
            val occupiedEnds = stats[2]
            val emptyMid = stats[3]
            val bottomIsWhiteHint = stats[4] == 1

            // Auto-learn any custom Chess.com / Lichess theme on clean starting board
            if (occupiedEnds >= 30 && emptyMid >= 30 && mask == null && !hasAutoLearnedThisSession) {
                learnTemplatesFromPixelsLocked(boardPixelBuf, bw, bh, bottomIsWhiteHint)
                stats = classifyGridLocked(boardPixelBuf, bw, bh, null, screenGrid)
            }
            whiteOnBottom = stats[0]
            blackOnBottom = stats[1]
            confPct = stats[5]
        }

        OverlayTelemetry.lastConfidencePct = confPct

        // Stability filter: require 2 matching reads OR >=55ms unchanged frame
        val now = System.currentTimeMillis()
        val sig = buildString(64) { for (r in 0..7) append(screenGrid[r]) }
        if (sig != lastRawSig) {
            lastRawSig = sig
            lastRawSigAt = now
            stableCount = 1
            return null
        }
        stableCount++
        if (stableCount < 2 && now - lastRawSigAt < 55L) return null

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
                OverlayTelemetry.log("New game detected (user=${if (detectedWhite) "White" else "Black"})")
            }
            val snap = BoardSnapshot(gridCanon, 'w', userIsWhite, "KQkq", "-", isNewGame, confPct)
            lastCommittedFrameVersion = curFrameVer
            lastCommittedSnapshot = snap
            return snap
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
            currentEpSquare = "-"
            committedGrid = cloneGrid(fixedCanon)
            updateCastlingFlags(fixedCanon)
            val snap = BoardSnapshot(fixedCanon, currentTurn, userIsWhite, buildCastlingString(fixedCanon), "-", true, confPct)
            lastCommittedFrameVersion = curFrameVer
            lastCommittedSnapshot = snap
            return snap
        }

        if (!gridsEqual(prev, canonGrid)) {
            val diffCount = countDiffSquares(prev, canonGrid)
            if (diffCount == 1) return null

            // Primary: legal-move-guided transition tracker (snaps 1-sq vision glitches & tracks castling/ep)
            val prevCastling = buildCastlingString(prev)
            val match = ChessRules.findMatchingLegalTransition(prev, currentTurn, prevCastling, canonGrid, currentEpSquare)
            if (match != null) {
                currentTurn = match.nextState.turn
                currentEpSquare = match.nextState.epSquare
                committedGrid = cloneGrid(match.nextState.grid)
                updateCastlingFlags(match.nextState.grid)
                val snap = BoardSnapshot(
                    cloneGrid(match.nextState.grid),
                    currentTurn,
                    userIsWhite,
                    buildCastlingString(match.nextState.grid),
                    currentEpSquare,
                    false,
                    confPct
                )
                lastCommittedFrameVersion = curFrameVer
                lastCommittedSnapshot = snap
                return snap
            }

            // Secondary: fallback for big board jumps, analysis scrubbing, or board orientation flips
            val movedColor = detectWhoMoved(prev, canonGrid)
            if (movedColor != null) {
                val candidateTurn = if (movedColor == 'w') 'b' else 'w'
                if (ChessRules.validateGrid(canonGrid, candidateTurn) == 0) {
                    currentTurn = candidateTurn
                    currentEpSquare = "-"
                    committedGrid = cloneGrid(canonGrid)
                    updateCastlingFlags(canonGrid)
                } else {
                    return null
                }
            } else if (diffCount >= 4) {
                if (whiteOnBottom + blackOnBottom > 0) {
                    val guessWhite = whiteOnBottom >= blackOnBottom
                    if (guessWhite != userIsWhite) {
                        userIsWhite = guessWhite
                        val reCanon = canonicalize(screenGrid, userIsWhite)
                        val wOk = ChessRules.validateGrid(reCanon, 'w') == 0
                        val bOk = ChessRules.validateGrid(reCanon, 'b') == 0
                        if (wOk || bOk) {
                            currentTurn = when {
                                wOk && !bOk -> 'w'
                                bOk && !wOk -> 'b'
                                else -> if (userIsWhite) 'w' else 'b'
                            }
                            currentEpSquare = "-"
                            committedGrid = cloneGrid(reCanon)
                            updateCastlingFlags(reCanon)
                            val snap = BoardSnapshot(reCanon, currentTurn, userIsWhite, buildCastlingString(reCanon), "-", true, confPct)
                            lastCommittedFrameVersion = curFrameVer
                            lastCommittedSnapshot = snap
                            return snap
                        }
                    }
                }
                val wOk = ChessRules.validateGrid(canonGrid, 'w') == 0
                val bOk = ChessRules.validateGrid(canonGrid, 'b') == 0
                if (wOk || bOk) {
                    if (wOk && !bOk) currentTurn = 'w'
                    else if (bOk && !wOk) currentTurn = 'b'
                    currentEpSquare = "-"
                    committedGrid = cloneGrid(canonGrid)
                    updateCastlingFlags(canonGrid)
                } else {
                    return null
                }
            } else {
                return null
            }
        }

        val snap = BoardSnapshot(cloneGrid(committedGrid!!), currentTurn, userIsWhite, buildCastlingString(committedGrid!!), currentEpSquare, false, confPct)
        lastCommittedFrameVersion = curFrameVer
        lastCommittedSnapshot = snap
        return snap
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
        return matches >= 13 && midEmpty >= 30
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
