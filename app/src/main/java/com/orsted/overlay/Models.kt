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
    const val CACHE_MAX = 20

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
        // Starting position
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1" to FinalMove("e2e4", "e7e5", "e4", 0.30, true, true),
        // 1.e4 e5 complexes (Ruy Lopez, Italian, Scotch, Petrov)
        "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1" to FinalMove("e7e5", "g1f3", "e5", 0.25, true, true),
        "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("g1f3", "b8c6", "Nf3", 0.30, true, true),
        "rnbqkbnr/pppp1ppp/8/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R b KQkq - 0 1" to FinalMove("b8c6", "f1b5", "Nc6", 0.25, true, true),
        "r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 0 1" to FinalMove("f1b5", "a7a6", "Bb5", 0.30, true, true),
        "r1bqkbnr/pppp1ppp/2n5/1B2p3/4P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 0 1" to FinalMove("a7a6", "b5a4", "a6", 0.25, true, true),
        "r1bqkbnr/1ppp1ppp/p1n5/1B2p3/4P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 0 1" to FinalMove("b5a4", "g8f6", "Ba4", 0.30, true, true),
        "r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 0 1" to FinalMove("g8f6", "d2d3", "Nf6", 0.20, true, true),
        "r1bqkbnr/pppp1ppp/2n5/4p3/3PP3/5N2/PPP2PPP/RNBQKB1R b KQkq - 0 1" to FinalMove("e5d4", "f3d4", "exd4", 0.20, true, true),
        "rnbqkb1r/pppp1ppp/5n2/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 0 1" to FinalMove("f3e5", "d7d6", "Nxe5", 0.30, true, true),
        "r1bqkbnr/pppp1ppp/2n5/4p3/4P3/2N5/PPPP1PPP/R1BQKBNR b KQkq - 0 1" to FinalMove("g8f6", "g1f3", "Nf6", 0.15, true, true),
        // Sicilian
        "rnbqkbnr/pp1ppppp/8/2p5/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("g1f3", "d7d6", "Nf3", 0.30, true, true),
        "rnbqkbnr/pp1ppppp/8/2p5/4P3/5N2/PPPP1PPP/RNBQKB1R b KQkq - 0 1" to FinalMove("d7d6", "d2d4", "d6", 0.25, true, true),
        "rnbqkbnr/pp2pppp/3p4/2p5/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 0 1" to FinalMove("d2d4", "c5d4", "d4", 0.35, true, true),
        "rnbqkbnr/pp2pppp/3p4/2p5/3PP3/5N2/PPP2PPP/RNBQKB1R b KQkq - 0 1" to FinalMove("c5d4", "f3d4", "cxd4", 0.30, true, true),
        "rnbqkbnr/pp2pppp/3p4/8/3pP3/5N2/PPP2PPP/RNBQKB1R w KQkq - 0 1" to FinalMove("f3d4", "g8f6", "Nxd4", 0.35, true, true),
        "r1bqkbnr/pp1ppppp/2n5/2p5/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 0 1" to FinalMove("d2d4", "c5d4", "d4", 0.35, true, true),
        "rnbqkbnr/pp1p1ppp/4p3/2p5/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 0 1" to FinalMove("d2d4", "c5d4", "d4", 0.35, true, true),
        // French, Caro-Kann, Scandinavian, Pirc
        "rnbqkbnr/pppp1ppp/4p3/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("d2d4", "d7d5", "d4", 0.30, true, true),
        "rnbqkbnr/pppp1ppp/4p3/8/3PP3/8/PPP2PPP/RNBQKBNR b KQkq - 0 1" to FinalMove("d7d5", "b1c3", "d5", 0.25, true, true),
        "rnbqkbnr/ppp2ppp/4p3/3p4/3PP3/8/PPP2PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("b1c3", "g8f6", "Nc3", 0.30, true, true),
        "rnbqkbnr/pp1ppppp/2p5/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("d2d4", "d7d5", "d4", 0.30, true, true),
        "rnbqkbnr/pp1ppppp/2p5/8/3PP3/8/PPP2PPP/RNBQKBNR b KQkq - 0 1" to FinalMove("d7d5", "b1c3", "d5", 0.25, true, true),
        "rnbqkbnr/pp2pppp/2p5/3p4/3PP3/8/PPP2PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("b1c3", "d5e4", "Nc3", 0.30, true, true),
        "rnbqkbnr/ppp1pppp/8/3p4/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("e4d5", "d8d5", "exd5", 0.50, true, true),
        "rnbqkbnr/ppp1pppp/8/3P4/8/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1" to FinalMove("d8d5", "b1c3", "Qxd5", 0.45, true, true),
        "rnbqkbnr/ppp1pppp/3p4/8/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 1" to FinalMove("d2d4", "g8f6", "d4", 0.40, true, true),
        // 1.d4 complexes (QG, Indian, London)
        "rnbqkbnr/pppppppp/8/8/3P4/8/PPP1PPPP/RNBQKBNR b KQkq - 0 1" to FinalMove("g8f6", "c2c4", "Nf6", 0.20, true, true),
        "rnbqkb1r/pppppppp/5n2/8/3P4/8/PPP1PPPP/RNBQKBNR w KQkq - 0 1" to FinalMove("c2c4", "e7e6", "c4", 0.30, true, true),
        "rnbqkb1r/pppppppp/5n2/8/2PP4/8/PP2PPPP/RNBQKBNR b KQkq - 0 1" to FinalMove("e7e6", "g1f3", "e6", 0.25, true, true),
        "rnbqkb1r/pppp1ppp/4pn2/8/2PP4/8/PP2PPPP/RNBQKBNR w KQkq - 0 1" to FinalMove("g1f3", "d7d5", "Nf3", 0.30, true, true),
        "rnbqkbnr/ppp1pppp/8/3p4/3P4/8/PPP1PPPP/RNBQKBNR w KQkq - 0 1" to FinalMove("c2c4", "e7e6", "c4", 0.30, true, true),
        "rnbqkbnr/ppp1pppp/8/3p4/2PP4/8/PP2PPPP/RNBQKBNR b KQkq - 0 1" to FinalMove("e7e6", "b1c3", "e6", 0.25, true, true),
        "rnbqkbnr/ppp2ppp/4p3/3p4/2PP4/8/PP2PPPP/RNBQKBNR w KQkq - 0 1" to FinalMove("b1c3", "g8f6", "Nc3", 0.30, true, true),
        "rnbqkb1r/pppppppp/5n2/8/3P1B2/8/PPP1PPPP/RN1QKBNR b KQkq - 0 1" to FinalMove("d7d5", "e2e3", "d5", 0.10, true, true),
        "rnbqkbnr/ppp1pppp/8/3p4/3P1B2/8/PPP1PPPP/RN1QKBNR b KQkq - 0 1" to FinalMove("g8f6", "e2e3", "Nf6", 0.10, true, true),
        // 1.c4, 1.Nf3, 1.b3
        "rnbqkbnr/pppppppp/8/8/2P5/8/PP1PPPPP/RNBQKBNR b KQkq - 0 1" to FinalMove("e7e5", "b1c3", "e5", 0.15, true, true),
        "rnbqkbnr/pppppppp/8/8/8/5N2/PPPPPPPP/RNBQKB1R b KQkq - 0 1" to FinalMove("d7d5", "d2d4", "d5", 0.15, true, true),
        "rnbqkbnr/pppppppp/8/8/8/1P6/P1PPPPPP/RNBQKBNR b KQkq - 0 1" to FinalMove("e7e5", "c1b2", "e5", 0.00, true, true)
    )
}
