package com.orsted.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessRulesAndEloTest {

    @Test
    fun openingStartHas20LegalMoves() {
        val fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        val moves = ChessRules.generateLegalMoves(fen)
        assertEquals(20, moves.size)
    }

    @Test
    fun legalTransitionSnapsSingleSquareNoise() {
        val start = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")!!
        val afterE4 = ChessRules.applyUci(start, "e2e4")!!
        // Inject a 1-square vision glitch on a8 (e.g. rook briefly misread as queen)
        val noisy = Array(8) { r -> afterE4.grid[r].clone() }
        noisy[0][0] = 'q'

        val match = ChessRules.findMatchingLegalTransition(start.grid, 'w', "KQkq", noisy)
        assertNotNull(match)
        assertEquals("e2e4", match!!.uci)
        assertEquals('b', match.nextState.turn)
        assertEquals("e3", match.nextState.epSquare)
        assertEquals('r', match.nextState.grid[0][0])
    }

    @Test
    fun legalTransitionDetectsTwoPlyBulletExchange() {
        val start = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")!!
        val st1 = ChessRules.applyUci(start, "e2e4")!!
        val st2 = ChessRules.applyUci(st1, "e7e5")!!

        val match = ChessRules.findMatchingLegalTransition(start.grid, 'w', "KQkq", st2.grid)
        assertNotNull(match)
        assertEquals('w', match!!.nextState.turn)
        assertEquals("e6", match.nextState.epSquare)
    }

    @Test
    fun sanDisambiguationAndCheckmateSuffix() {
        // Two white knights on b1 and f3 can both jump to d2
        val fenDisambig = "4k3/8/8/8/8/5N2/8/1N2K3 w - - 0 1"
        assertEquals("Nbd2", ChessRules.uciToSan(fenDisambig, "b1d2"))
        assertEquals("Nfd2", ChessRules.uciToSan(fenDisambig, "f3d2"))

        // Fool's mate checkmate suffix '#'
        val fenMate = "rnbqkbnr/pppp1ppp/8/4p3/6P1/5P2/PPPPP2P/RNBQKBNR b KQkq - 0 1"
        assertEquals("Qh4#", ChessRules.uciToSan(fenMate, "d8h4"))
        assertEquals("checkmate", ChessRules.getMoveType(fenMate, "d8h4"))
    }

    @Test
    fun insufficientMaterialDetectedCorrectly() {
        val kk = ChessRules.parseFen("4k3/8/8/8/8/8/8/4K3 w - - 0 1")!!
        val kbk = ChessRules.parseFen("4k3/8/8/8/8/8/4B3/4K3 w - - 0 1")!!
        val krk = ChessRules.parseFen("4k3/8/8/8/8/8/4R3/4K3 w - - 0 1")!!
        assertTrue(ChessRules.isInsufficientMaterial(kk.grid))
        assertTrue(ChessRules.isInsufficientMaterial(kbk.grid))
        assertTrue(!ChessRules.isInsufficientMaterial(krk.grid))
    }

    @Test
    fun eloEngineBulletSearchBudgetsStayCompact() {
        assertEquals(1, EloEngine.getDesiredMultiPV(2800, true))
        assertEquals(1, EloEngine.getDesiredMultiPV(2200, true))
        assertTrue(EloEngine.getSearchMovetime(2800, true) <= 60L)
        assertTrue(EloEngine.getSearchDepth(2800, true) in 10..12)
        assertNull(ChessRules.parseFen("invalid"))
    }
}
