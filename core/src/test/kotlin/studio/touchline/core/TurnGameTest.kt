package studio.touchline.core

import org.junit.Test


private fun assertTrue(condition: Boolean, message: String = "") = org.junit.Assert.assertTrue(message, condition)
private fun assertFalse(condition: Boolean, message: String = "") = org.junit.Assert.assertFalse(message, condition)
private fun assertNull(value: Any?, message: String = "") = org.junit.Assert.assertNull(message, value)
private fun assertEquals(expected: Any?, actual: Any?, message: String = "") = org.junit.Assert.assertEquals(message, expected, actual)
private fun <T> assertNotNull(value: T?, message: String = ""): T = checkNotNull(value) { message }

class TurnGameTest {
    private fun TurnPosition.playAll(vararg moves: Int): TurnPosition =
        moves.fold(this) { position, move -> assertNotNull(position.play(move), "move $move") }

    @Test fun ticTacToeFindsALine() {
        val won = TicTacToe.start(0).playAll(0, 3, 1, 4, 2) as TicTacToePosition
        assertTrue(won.finished)
        assertEquals(0, won.winner)
        assertEquals(listOf(0, 1, 2), won.line)
        assertNull(won.play(5))
    }

    @Test fun ticTacToeDrawAndIllegalMoves() {
        val draw = TicTacToe.start(0).playAll(0, 1, 2, 4, 3, 5, 7, 6, 8)
        assertTrue(draw.finished)
        assertNull(draw.winner)
        val start = TicTacToe.start(1)
        assertEquals(1, start.turn)
        assertNull(start.play(0, player = 0), "wrong player")
        assertNull(start.play(0, ply = 3), "stale ply")
        assertNull(start.play(9), "off the board")
        assertNull(start.playAll(4).play(4), "occupied")
    }

    @Test fun dotsClaimingABoxKeepsTheTurn() {
        // Box (0,0) has sides 0 (top), 4 (bottom), 20 (left), 21 (right).
        var position: TurnPosition = DotsAndBoxes.start(0)
        position = position.playAll(0, 4, 20)
        assertEquals(1, position.turn, "player 1 closes the box")
        position = position.playAll(21)
        assertEquals(1, position.score(1))
        assertEquals(1, position.turn, "closing a box earns another move")
        assertEquals(1, (position as DotsAndBoxesPosition).owner(0, 0))
    }

    @Test fun dotsSharedSideClosesTwoBoxes() {
        // Boxes (0,0) and (0,1) share the vertical side 21.
        var position: TurnPosition = DotsAndBoxes.start(0)
        val others = listOf(0, 4, 20, 1, 5, 22)
        for (move in others) position = position.play(move, player = position.turn)!!
        val before = position.turn
        position = position.play(21)!!
        assertEquals(2, position.score(before))
        assertEquals(before, position.turn)
    }

    @Test fun dotsFullGameHasAWinnerOrADraw() {
        val finished = DotsAndBoxes.sample(DotsAndBoxes.SIDES)
        assertTrue(finished.finished)
        assertEquals(16, finished.score(0) + finished.score(1))
        assertEquals(DotsAndBoxes.SIDES, finished.moves.size)
    }

    @Test fun reversiOpeningHasFourMoves() {
        val start = Reversi.start(0)
        assertEquals(listOf(19, 26, 37, 44), (0 until Reversi.CELLS).filter(start::legal))
        assertEquals(2, start.score(0))
        assertEquals(2, start.score(1))
    }

    @Test fun reversiFlipsBracketedDiscs() {
        val next = Reversi.start(0).play(19) as ReversiPosition
        assertEquals(4, next.score(0))
        assertEquals(1, next.score(1))
        assertEquals(listOf(27), next.lastFlips)
        assertEquals(1, next.turn)
        assertFalse(next.opponentPassed)
    }

    @Test fun reversiRejectsMovesThatFlipNothing() {
        val start = Reversi.start(0)
        assertNull(start.play(0))
        assertNull(start.play(27), "occupied")
        assertNull(start.play(19, player = 1), "wrong player")
    }

    @Test fun reversiPlayoutsAlwaysEndAndKeepDiscCountsConsistent() {
        for (offset in 0 until 12) {
            var position: TurnPosition = Reversi.start(offset % 2)
            var step = 0
            while (!position.finished) {
                val options = (0 until Reversi.CELLS).filter(position::legal)
                assertTrue(options.isNotEmpty(), "an unfinished game always has a move")
                position = position.play(options[(step * (offset + 3) + offset) % options.size])!!
                step++
                assertEquals(4 + position.moves.size, position.score(0) + position.score(1))
            }
            assertTrue(position.moves.size <= Reversi.maxMoves)
        }
    }

    @Test fun replayRebuildsAPositionAndRejectsCheating() {
        val played = Reversi.sample(12)
        val rebuilt = assertNotNull(Reversi.replay(0, played.moves))
        assertEquals(played.score(0), rebuilt.score(0))
        assertEquals(played.turn, rebuilt.turn)
        assertNull(Reversi.replay(0, listOf(0)), "an illegal first move")
        assertNull(TicTacToe.replay(0, listOf(4, 4)), "an occupied cell")
        assertNull(TicTacToe.replay(2, emptyList()), "a bad first player")
        assertNull(DotsAndBoxes.replay(0, List(41) { it }), "too many moves")
    }

    @Test fun turnMessagesSurviveTheWire() {
        val state = MatchMessage.TurnState("match-1", 3, listOf(4, 0, 8), replyTo = 2)
        assertEquals(state, MatchProtocol.decode(MatchProtocol.encode(state)))
        val move = MatchMessage.TurnMove("match-1", 5, 39)
        assertEquals(move, MatchProtocol.decode(MatchProtocol.encode(move)))
        assertEquals(MatchMessage.TurnSync, MatchProtocol.decode(MatchProtocol.encode(MatchMessage.TurnSync)))
        assertNull(MatchProtocol.decode(MatchProtocol.encode(MatchMessage.TurnMove("match-1", 0, 64))))
        assertNull(MatchProtocol.decode(MatchProtocol.encode(MatchMessage.TurnState("bad id!", 0, emptyList()))))
    }
}
