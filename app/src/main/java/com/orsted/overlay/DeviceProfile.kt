package com.orsted.overlay

import android.app.ActivityManager
import android.content.Context
import android.os.Build

enum class PerfPreset(val key: String, val label: String, val subtitle: String) {
    AUTO("auto", "Auto", "Detects RAM & CPU automatically"),
    ECO("eco", "Eco (A5s)", "1 thread • 8MB hash • Low RAM & cool"),
    BALANCED("balanced", "Balanced", "2 threads • 16MB hash • Smooth"),
    MAX_SPEED("max", "Max Speed", "2 threads • 16MB hash • Fastest poll");

    companion object {
        fun fromKey(k: String?): PerfPreset = values().firstOrNull { it.key == k } ?: AUTO
    }
}

data class HardwareTuning(
    val resolvedPreset: PerfPreset,
    val totalRamGb: Float,
    val cpuCores: Int,
    val isLowRamDevice: Boolean,
    val stockfishThreads: Int,
    val stockfishHashMb: Int,
    val captureScale: Int,
    val bulletPollActiveMs: Long,
    val bulletPollIdleMs: Long,
    val stdPollActiveMs: Long,
    val stdPollIdleMs: Long,
    val ponderMaxBullet: Int,
    val ponderMaxStd: Int,
    val ponderSliceBulletMs: Long,
    val ponderSliceStdMs: Long,
    val ponderDeepenBulletMs: Long,
    val ponderDeepenStdMs: Long,
    val ponderYieldMs: Long
)

object DeviceProfile {
    fun detectTotalRamGb(context: Context): Float {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            mi.totalMem / (1024f * 1024f * 1024f)
        } catch (_: Exception) {
            4.0f
        }
    }

    fun resolve(context: Context, requested: PerfPreset, screenW: Int): HardwareTuning {
        val ramGb = detectTotalRamGb(context)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val am = runCatching { context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager }.getOrNull()
        val lowRam = (am?.isLowRamDevice == true) || ramGb <= 4.4f

        val effective = if (requested == PerfPreset.AUTO) {
            if (lowRam) PerfPreset.ECO else PerfPreset.BALANCED
        } else {
            requested
        }

        val capScale = if (screenW >= 640) 2 else 1

        return when (effective) {
            PerfPreset.ECO, PerfPreset.AUTO -> HardwareTuning(
                resolvedPreset = PerfPreset.ECO,
                totalRamGb = ramGb,
                cpuCores = cores,
                isLowRamDevice = lowRam,
                stockfishThreads = 1,
                stockfishHashMb = 8,
                captureScale = capScale,
                bulletPollActiveMs = 65L,
                bulletPollIdleMs = 135L,
                stdPollActiveMs = 190L,
                stdPollIdleMs = 310L,
                ponderMaxBullet = 6,
                ponderMaxStd = 10,
                ponderSliceBulletMs = 48L,
                ponderSliceStdMs = 75L,
                ponderDeepenBulletMs = 85L,
                ponderDeepenStdMs = 135L,
                ponderYieldMs = 16L
            )
            PerfPreset.BALANCED -> HardwareTuning(
                resolvedPreset = PerfPreset.BALANCED,
                totalRamGb = ramGb,
                cpuCores = cores,
                isLowRamDevice = lowRam,
                stockfishThreads = minOf(2, cores),
                stockfishHashMb = 16,
                captureScale = capScale,
                bulletPollActiveMs = 55L,
                bulletPollIdleMs = 115L,
                stdPollActiveMs = 160L,
                stdPollIdleMs = 260L,
                ponderMaxBullet = 8,
                ponderMaxStd = 14,
                ponderSliceBulletMs = 55L,
                ponderSliceStdMs = 85L,
                ponderDeepenBulletMs = 100L,
                ponderDeepenStdMs = 160L,
                ponderYieldMs = 10L
            )
            PerfPreset.MAX_SPEED -> HardwareTuning(
                resolvedPreset = PerfPreset.MAX_SPEED,
                totalRamGb = ramGb,
                cpuCores = cores,
                isLowRamDevice = lowRam,
                stockfishThreads = minOf(2, cores),
                stockfishHashMb = 16,
                captureScale = capScale,
                bulletPollActiveMs = 45L,
                bulletPollIdleMs = 95L,
                stdPollActiveMs = 135L,
                stdPollIdleMs = 220L,
                ponderMaxBullet = 10,
                ponderMaxStd = 16,
                ponderSliceBulletMs = 60L,
                ponderSliceStdMs = 95L,
                ponderDeepenBulletMs = 115L,
                ponderDeepenStdMs = 180L,
                ponderYieldMs = 6L
            )
        }
    }

    fun shortDeviceLabel(context: Context): String {
        val ram = detectTotalRamGb(context)
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        return "$model • %.1fGB RAM • arm64".format(ram)
    }
}
