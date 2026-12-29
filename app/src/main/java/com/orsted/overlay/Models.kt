package com.orsted.overlay

import android.graphics.Color

data class MoveVariant(
    val move: String,
    val ponder: String? = null,
    val eval: Double = 0.0,
    val mateIn: Int = 0
)

data class FinalMove(
    val move: String,
    val ponder: String? = null,
    val text: String,
    val eval: Double,
    val isTopMove: Boolean = true,
    val isBook: Boolean = false
)

data class MoveResult(
    val finalMoves: List<FinalMove>,
    val positionEval: Double,
    var deepened: Boolean = false
)

data class OverlayTheme(
    val key: String,
    val label: String,
    val primary: Int,
    val bg: Int,
    val surface: Int,
    val surface2: Int,
    val border: Int,
    val text: Int,
    val muted: Int,
    val arrow: Int
)

object AppConstants {
    const val SERVER_URL = "https://orsted-backend.onrender.com"
    const val SUPPORT_URL = "https://t.me/orstedph"
    const val CLIENT_VERSION = "1.0.24"
    const val CACHE_MAX = 16
    const val TURBO_CACHE_MAX = 24
    const val PONDER_SLICE_MS = 100L

    val THEMES: Map<String, OverlayTheme> = linkedMapOf(
        "emerald" to OverlayTheme(
            "emerald", "Emerald",
            Color.parseColor("#2ECC71"), Color.parseColor("#0C1C14"),
            Color.parseColor("#13281D"), Color.parseColor("#1A3527"),
            Color.argb(46, 46, 204, 113), Color.parseColor("#EEFAF3"),
            Color.parseColor("#8BB39D"), Color.parseColor("#2ECC71")
        ),
        "midnight" to OverlayTheme(
            "midnight", "Midnight",
            Color.parseColor("#81B64C"), Color.parseColor("#141518"),
            Color.parseColor("#1D1F24"), Color.parseColor("#262930"),
            Color.argb(26, 255, 255, 255), Color.parseColor("#F3F4F6"),
            Color.parseColor("#9CA3AF"), Color.parseColor("#81B64C")
        ),
        "amethyst" to OverlayTheme(
            "amethyst", "Amethyst",
            Color.parseColor("#A78BFA"), Color.parseColor("#13101D"),
            Color.parseColor("#1C172B"), Color.parseColor("#26203A"),
            Color.argb(51, 167, 139, 250), Color.parseColor("#F5F3FF"),
            Color.parseColor("#A599C7"), Color.parseColor("#A78BFA")
        ),
        "crimson" to OverlayTheme(
            "crimson", "Crimson",
            Color.parseColor("#F05252"), Color.parseColor("#1C0F11"),
            Color.parseColor("#291518"), Color.parseColor("#361C20"),
            Color.argb(56, 240, 82, 82), Color.parseColor("#FFF1F2"),
            Color.parseColor("#C49095"), Color.parseColor("#F05252")
        ),
        "cyberpunk" to OverlayTheme(
            "cyberpunk", "Cyberpunk",
            Color.parseColor("#00E5FF"), Color.parseColor("#090D14"),
            Color.parseColor("#101826"), Color.parseColor("#172236"),
            Color.argb(56, 0, 229, 255), Color.parseColor("#E6FCFF"),
            Color.parseColor("#7CA7B8"), Color.parseColor("#00E5FF")
        ),
        "light" to OverlayTheme(
            "light", "Light",
            Color.parseColor("#2563EB"), Color.parseColor("#F8FAFC"),
            Color.parseColor("#FFFFFF"), Color.parseColor("#EEF2F6"),
            Color.argb(31, 15, 23, 42), Color.parseColor("#0F172A"),
            Color.parseColor("#64748B"), Color.parseColor("#2563EB")
        )
    )

    val OPENING_BOOK: Map<String, FinalMove> = mapOf(
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1" to FinalMove("e2e4", "e7e5", "e4", 0.3, true, true),
        "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1" to FinalMove("e7e5", "g1f3", "e5", 0.3, true, true),
        "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("g1f3", "b8c6", "Nf3", 0.3, true, true),
        "rnbqkbnr/pppp1ppp/8/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R b KQkq - 0 1" to FinalMove("b8c6", "f1b5", "Nc6", 0.3, true, true)
    )
}
