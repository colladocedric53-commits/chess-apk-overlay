package com.orsted.overlay

import android.graphics.Rect
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Lightweight in-process telemetry bridge so MainActivity can render live engine,
 * vision, and capture diagnostics without IPC overhead.
 */
object OverlayTelemetry {
    private val lock = Any()
    private val logRing = ArrayDeque<String>(40)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile var serviceRunning: Boolean = false
    @Volatile var captureActive: Boolean = false
    @Volatile var engineStatus: String = "Standby"
    @Volatile var lastBoardRect: Rect? = null
    @Volatile var lastFen: String = ""
    @Volatile var lastBestMove: String = ""
    @Volatile var lastSearchDepth: Int = 0
    @Volatile var lastSearchMs: Long = 0L
    @Volatile var lastSearchNps: Long = 0L
    @Volatile var usingLearnedTemplates: Boolean = false
    @Volatile var lastConfidencePct: Int = 0
    @Volatile var activePresetLabel: String = "Eco (A5s)"
    @Volatile var lastDiagnosticNote: String = "Idle"

    fun log(msg: String) {
        synchronized(lock) {
            if (logRing.size >= 40) logRing.removeFirst()
            logRing.addLast("[${timeFmt.format(Date())}] $msg")
        }
    }

    fun exportDiagnosticReport(deviceLabel: String): String {
        val sb = StringBuilder()
        sb.appendLine("=== Orsted Overlay v2.0.0 Diagnostics ===")
        sb.appendLine("Device: $deviceLabel")
        sb.appendLine("Preset: $activePresetLabel")
        sb.appendLine("Service: ${if (serviceRunning) "RUNNING" else "STOPPED"} | Capture: ${if (captureActive) "LIVE" else "OFF"}")
        sb.appendLine("Engine: $engineStatus | Depth: $lastSearchDepth | ${lastSearchMs}ms | ${lastSearchNps} nps")
        sb.appendLine("Vision: ${if (usingLearnedTemplates) "Auto-Learned Theme" else "Built-in Silhouettes"} | Conf: ${lastConfidencePct}%")
        val r = lastBoardRect
        sb.appendLine("Board Rect: ${if (r != null) "${r.left},${r.top} (${r.width()}x${r.height()})" else "none"}")
        sb.appendLine("Last FEN: ${lastFen.ifEmpty { "none" }}")
        sb.appendLine("Last Move: ${lastBestMove.ifEmpty { "none" }} | Note: $lastDiagnosticNote")
        sb.appendLine("--- Recent Events ---")
        synchronized(lock) {
            for (entry in logRing) sb.appendLine(entry)
        }
        return sb.toString()
    }

    fun resetOnStop() {
        serviceRunning = false
        captureActive = false
        engineStatus = "Standby"
        lastDiagnosticNote = "Stopped"
    }
}
