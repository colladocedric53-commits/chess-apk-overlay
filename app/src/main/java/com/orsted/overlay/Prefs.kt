package com.orsted.overlay

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.provider.Settings

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("orsted_overlay_prefs", Context.MODE_PRIVATE)
    private val appCtx = context.applicationContext

    var targetElo: Int
        get() = sp.getInt("elo", 2800).coerceIn(800, 2800)
        set(v) = sp.edit().putInt("elo", v.coerceIn(800, 2800)).apply()

    var useHumanDelay: Boolean
        get() = sp.getBoolean("delay", false)
        set(v) = sp.edit().putBoolean("delay", v).apply()

    var useSmoothMode: Boolean
        get() = sp.getBoolean("smooth", false)
        set(v) = sp.edit().putBoolean("smooth", v).apply()

    var useTurbo: Boolean
        get() = sp.getBoolean("turbo", false)
        set(v) = sp.edit().putBoolean("turbo", v).apply()

    var useBulletMode: Boolean
        get() = sp.getBoolean("bullet", false)
        set(v) = sp.edit().putBoolean("bullet", v).apply()

    var useLiteMode: Boolean
        get() = sp.getBoolean("lite", false)
        set(v) = sp.edit().putBoolean("lite", v).apply()

    var perfPreset: PerfPreset
        get() = PerfPreset.fromKey(sp.getString("perf_preset", PerfPreset.AUTO.key))
        set(v) = sp.edit().putString("perf_preset", v.key).apply()

    var themeKey: String
        get() = sp.getString("theme_key", "emerald") ?: "emerald"
        set(v) = sp.edit().putString("theme_key", v).apply()

    fun getTheme(): OverlayTheme = AppConstants.THEMES[themeKey] ?: AppConstants.THEMES["emerald"]!!

    var licenseKey: String
        get() = sp.getString("license_key", "") ?: ""
        set(v) = sp.edit().putString("license_key", v.take(50)).apply()

    var validUntil: Long
        get() = sp.getLong("valid_until", 0L)
        set(v) = sp.edit().putLong("valid_until", v).apply()

    var expiryDate: String
        get() = sp.getString("expiry_date", "") ?: ""
        set(v) = sp.edit().putString("expiry_date", v).apply()

    fun getDeviceHwid(): String {
        val saved = sp.getString("hwid_v2", null)
        if (!saved.isNullOrEmpty()) return saved
        val aid = Settings.Secure.getString(appCtx.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val raw = "${Build.MANUFACTURER}|${Build.MODEL}|${Build.BOARD}|$aid|orsted-android-v1"
        var h1 = 0x811c9dc5.toInt()
        var h2 = 0x01000193
        for (ch in raw) {
            val c = ch.code
            h1 = (h1 xor c) * 0x01000193
            h2 = ((h2 + c) * 0x85ebca6b.toInt()) xor (c shl 13)
        }
        val hwid = "osd-" + "%08x%08x".format(h1, h2)
        sp.edit().putString("hwid_v2", hwid).apply()
        return hwid
    }

    fun saveBoardRect(r: Rect) {
        sp.edit()
            .putInt("board_l", r.left)
            .putInt("board_t", r.top)
            .putInt("board_r", r.right)
            .putInt("board_b", r.bottom)
            .apply()
    }

    fun clearBoardRect() {
        sp.edit()
            .remove("board_l")
            .remove("board_t")
            .remove("board_r")
            .remove("board_b")
            .apply()
    }

    fun getBoardRect(): Rect? {
        val l = sp.getInt("board_l", -1)
        val t = sp.getInt("board_t", -1)
        val r = sp.getInt("board_r", -1)
        val b = sp.getInt("board_b", -1)
        return if (l >= 0 && t >= 0 && r > l + 64 && b > t + 64) Rect(l, t, r, b) else null
    }
}
