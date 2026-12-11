package studio.touchline.core

/**
 * A position in a two-player, turn-based game. Every position is immutable and can be rebuilt by replaying [moves]
 * from the opening, which is how two phones stay in step: they only ever exchange the move list.
 */
interface TurnPosition {
    val moves: List<Int>

    /** Who moves next, 0 or 1. Meaningless once [finished]. */
    val turn: Int
    val finished: Boolean

    /** The winner once finished, or null for a draw. */
    val winner: Int?

    /** The number shown beside a player: discs, boxes, or 1 for a win. */
    fun score(player: Int): Int

    fun legal(move: Int): Boolean

    /** The next position, or null for an illegal move, the wrong player or a stale [ply]. */
    fun play(move: Int, player: Int = turn, ply: Int = moves.size): TurnPosition?
}

/** The rules of one game. Moves are numbers in `0 until moveCount`; what a number means is up to the game. */
interface TurnRules {
    /** Moves are numbered `0 until moveCount`. */
    val moveCount: Int

    /** The most moves one game can contain, used to reject absurd messages. */
    val maxMoves: Int
    fun start(first: Int): TurnPosition

    fun replay(first: Int, moves: List<Int>): TurnPosition? {
        if (first !in 0..1 || moves.size > maxMoves) return null
        var position = start(first)
        for (move in moves) position = position.play(move) ?: return null
        return position
    }

    /** A short, deterministic, legal sequence of moves for menu artwork and tests. */
    fun sample(plies: Int): TurnPosition {
        var position = start(0)
        repeat(plies) { step ->
            if (position.finished) return position
            val options = (0 until moveCount).filter(position::legal)
            position = position.play(options[(step * 7 + 3) % options.size]) ?: return position
        }
        return position
    }
}

private fun winnerOf(first: Int, second: Int): Int? = when {
    first > second -> 0
    second > first -> 1
    else -> null
}

/** Three in a line on a 3 by 3 grid. A move is a cell, numbered row by row. */
object TicTacToe : TurnRules {
    const val SIZE = 3
    const val CELLS = SIZE * SIZE
    override val moveCount = CELLS
    override val maxMoves = CELLS
    override fun start(first: Int): TicTacToePosition = TicTacToePosition(first, emptyList(), IntArray(CELLS) { -1 }, emptyList())
    internal val LINES = listOf(
        listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8),
        listOf(0, 3, 6), listOf(1, 4, 7), listOf(2, 5, 8),
        listOf(0, 4, 8), listOf(2, 4, 6),
    )
}

class TicTacToePosition internal constructor(
    private val first: Int,
    override val moves: List<Int>,
    private val cells: IntArray,
    /** The three winning cells, or empty. */
    val line: List<Int>,
) : TurnPosition {
    override val turn: Int get() = (first + moves.size) % 2
    override val finished: Boolean get() = line.isNotEmpty() || moves.size == TicTacToe.CELLS
    override val winner: Int? get() = line.firstOrNull()?.let { cells[it] }

    /** 0 or 1 for a mark, or -1 for an empty cell. */
    fun cell(index: Int): Int = cells[index]

    override fun score(player: Int) = if (winner == player) 1 else 0
    override fun legal(move: Int) = !finished && move in 0 until TicTacToe.CELLS && cells[move] == -1

    override fun play(move: Int, player: Int, ply: Int): TicTacToePosition? {
        if (player != turn || ply != moves.size || !legal(move)) return null
        val updated = cells.copyOf()
        updated[move] = player
        val won = TicTacToe.LINES.firstOrNull { row -> row.all { updated[it] == player } }.orEmpty()
        return TicTacToePosition(first, moves + move, updated, won)
    }
}

/**
 * Claim boxes by drawing their sides. A 5 by 5 grid of dots makes 4 by 4 boxes. Completing a box scores it and keeps
 * the turn. A move is a side: 0..19 are the horizontal sides row by row (5 rows of 4), 20..39 the vertical sides row by
 * row (4 rows of 5).
 */
object DotsAndBoxes : TurnRules {
    const val BOXES = 4
    const val DOTS = BOXES + 1
    const val HORIZONTAL = DOTS * BOXES
    const val SIDES = HORIZONTAL * 2
    override val moveCount = SIDES
    override val maxMoves = SIDES
    override fun start(first: Int): DotsAndBoxesPosition =
        DotsAndBoxesPosition(first, emptyList(), BooleanArray(SIDES), IntArray(BOXES * BOXES) { -1 }, first)

    /** The four sides of the box in [row], [column]: top, bottom, left, right. */
    fun sidesOf(row: Int, column: Int) = listOf(
        row * BOXES + column,
        (row + 1) * BOXES + column,
        HORIZONTAL + row * DOTS + column,
        HORIZONTAL + row * DOTS + column + 1,
    )

    /** The boxes a side belongs to, as box numbers `row * BOXES + column`. */
    fun boxesOf(side: Int): List<Int> {
        val boxes = mutableListOf<Int>()
        if (side < HORIZONTAL) {
            val row = side / BOXES
            val column = side % BOXES
            if (row > 0) boxes += (row - 1) * BOXES + column
            if (row < BOXES) boxes += row * BOXES + column
        } else {
            val row = (side - HORIZONTAL) / DOTS
            val column = (side - HORIZONTAL) % DOTS
            if (column > 0) boxes += row * BOXES + column - 1
            if (column < BOXES) boxes += row * BOXES + column
        }
        return boxes
    }
}

class DotsAndBoxesPosition internal constructor(
    private val first: Int,
    override val moves: List<Int>,
    private val sides: BooleanArray,
    private val owners: IntArray,
    override val turn: Int,
) : TurnPosition {
    override val finished: Boolean get() = moves.size == DotsAndBoxes.SIDES
    override val winner: Int? get() = if (finished) winnerOf(score(0), score(1)) else null

    fun drawn(side: Int): Boolean = sides[side]

    /** 0 or 1 for the box's owner, or -1 while it is open. */
    fun owner(row: Int, column: Int): Int = owners[row * DotsAndBoxes.BOXES + column]

    override fun score(player: Int) = owners.count { it == player }
    override fun legal(move: Int) = !finished && move in 0 until DotsAndBoxes.SIDES && !sides[move]

    override fun play(move: Int, player: Int, ply: Int): DotsAndBoxesPosition? {
        if (player != turn || ply != moves.size || !legal(move)) return null
        val drawn = sides.copyOf().also { it[move] = true }
        val claimed = owners.copyOf()
        var gained = 0
        for (box in DotsAndBoxes.boxesOf(move)) {
            val closed = DotsAndBoxes.sidesOf(box / DotsAndBoxes.BOXES, box % DotsAndBoxes.BOXES).all { drawn[it] }
            if (closed && claimed[box] == -1) {
                claimed[box] = player
                gained++
            }
        }
        return DotsAndBoxesPosition(first, moves + move, drawn, claimed, if (gained > 0) player else 1 - player)
    }
}

/**
 * Reversi on an 8 by 8 board. A move is a square, numbered row by row, that brackets at least one opposing disc. A
 * player with no legal move is passed over automatically, and the game ends when neither can move.
 */
object Reversi : TurnRules {
    const val SIZE = 8
    const val CELLS = SIZE * SIZE
    override val moveCount = CELLS
    override val maxMoves = CELLS - 4
    internal val DIRECTIONS = listOf(-1 to -1, -1 to 0, -1 to 1, 0 to -1, 0 to 1, 1 to -1, 1 to 0, 1 to 1)

    override fun start(first: Int): ReversiPosition {
        val cells = IntArray(CELLS) { -1 }
        cells[27] = 1
        cells[36] = 1
        cells[28] = 0
        cells[35] = 0
        return ReversiPosition(emptyList(), cells, first, finished = false, lastFlips = emptyList(), lastMover = -1)
    }
}

class ReversiPosition internal constructor(
    override val moves: List<Int>,
    private val cells: IntArray,
    override val turn: Int,
    override val finished: Boolean,
    /** The discs turned over by the last move. */
    val lastFlips: List<Int>,
    private val lastMover: Int,
) : TurnPosition {
    override val winner: Int? get() = if (finished) winnerOf(score(0), score(1)) else null

    /** 0 or 1 for a disc, or -1 for an empty square. */
    fun cell(row: Int, column: Int): Int = cells[row * Reversi.SIZE + column]

    override fun score(player: Int) = cells.count { it == player }
    override fun legal(move: Int) = !finished && flipsFor(cells, move, turn).isNotEmpty()

    /** True when the opponent had no legal reply and was passed over, so the player who just moved goes again. */
    val opponentPassed: Boolean get() = !finished && moves.isNotEmpty() && turn == lastMover

    override fun play(move: Int, player: Int, ply: Int): ReversiPosition? {
        if (player != turn || ply != moves.size || finished) return null
        val flips = flipsFor(cells, move, player)
        if (flips.isEmpty()) return null
        val updated = cells.copyOf()
        updated[move] = player
        for (index in flips) updated[index] = player
        val next = when {
            hasMove(updated, 1 - player) -> 1 - player
            hasMove(updated, player) -> player
            else -> -1
        }
        return ReversiPosition(moves + move, updated, if (next == -1) player else next, next == -1, flips, player)
    }

    private companion object {
        fun hasMove(cells: IntArray, player: Int) = (0 until Reversi.CELLS).any { flipsFor(cells, it, player).isNotEmpty() }

        fun flipsFor(cells: IntArray, move: Int, player: Int): List<Int> {
            if (move !in 0 until Reversi.CELLS || cells[move] != -1) return emptyList()
            val flips = mutableListOf<Int>()
            val row = move / Reversi.SIZE
            val column = move % Reversi.SIZE
            for ((dr, dc) in Reversi.DIRECTIONS) {
                val line = mutableListOf<Int>()
                var r = row + dr
                var c = column + dc
                while (r in 0 until Reversi.SIZE && c in 0 until Reversi.SIZE && cells[r * Reversi.SIZE + c] == 1 - player) {
                    line += r * Reversi.SIZE + c
                    r += dr
                    c += dc
                }
                if (line.isNotEmpty() && r in 0 until Reversi.SIZE && c in 0 until Reversi.SIZE &&
                    cells[r * Reversi.SIZE + c] == player) flips += line
            }
            return flips
        }
    }
}
