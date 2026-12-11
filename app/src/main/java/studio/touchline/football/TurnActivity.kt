package studio.touchline.football

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.hypot
import studio.touchline.core.DotsAndBoxes
import studio.touchline.core.DotsAndBoxesPosition
import studio.touchline.core.RematchTalk
import studio.touchline.core.Reversi
import studio.touchline.core.ReversiPosition
import studio.touchline.core.TicTacToe
import studio.touchline.core.TicTacToePosition
import studio.touchline.core.TurnPosition

private val Players = listOf(Color(0xffd6fa73), Color(0xffff957c))
private val PlayerNames = listOf("Lime", "Coral")
private val Felt = Color(0xff25234a)
private val FeltLight = Color(0xff3b3678)
private val Chalk = Color(0xfff8f8e7)
private val ReversiGreen = Color(0xff1f6b4a)
private val ReversiLines = Color(0xff124432)

/** Hosts every turn-based game that runs on [TurnSession]. */
class TurnActivity : ComponentActivity() {
    private val session by viewModels<TurnSession>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = Mode.entries.firstOrNull { it.name == intent.getStringExtra(MatchActivity.MODE) }
        val game = Game.entries.firstOrNull { it.name == intent.getStringExtra(GAME) && it.rules != null }
        if (mode == null || game == null) {
            finish()
            return
        }
        val app = application as FootballApp
        session.start(mode, game)
        enableEdgeToEdge()
        setContent {
            TouchlineTheme(window, app) {
                TurnMatch(app, mode, game, session) {
                    session.leave()
                    finish()
                }
            }
        }
    }

    companion object {
        const val GAME = "turn_game"
    }
}

@Composable
private fun TurnMatch(app: FootballApp, mode: Mode, game: Game, session: TurnSession, leave: () -> Unit) {
    val board = session.position
    val link by app.nearby.state.collectAsStateWithLifecycle()
    val online = mode != Mode.LOCAL
    val localPlayer = if (mode == Mode.HOST) 0 else 1
    val connected = !online || link.status == LinkStatus.CONNECTED
    val ready = !online || connected && session.boardSynced
    val view = LocalView.current
    val finished = board?.finished == true && !session.awaitingMove
    val winner = board?.winner?.takeUnless { session.awaitingMove }
    LaunchedEffect(finished, winner) {
        if (finished && app.options.value.haptics) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    val passed = (board as? ReversiPosition)?.takeIf { it.opponentPassed }
    val status = when {
        online && link.status == LinkStatus.CLOSED -> "Connection closed"
        online && link.status == LinkStatus.IDLE -> "Match ended"
        !connected -> "Reconnecting…"
        !ready || board == null -> "Syncing board…"
        session.awaitingMove -> "Confirming move…"
        finished -> null
        mode == Mode.LOCAL -> "${PlayerNames[board.turn]} to move"
        session.canPlay -> "Your turn"
        else -> "Opponent’s turn"
    }
    val scoresMatter = game != Game.TICTACTOE

    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 530.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    NavButton("‹  Games", onClick = leave)
                    Text(if (online) "Two phones" else "Same phone",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        textAlign = TextAlign.End)
                }
                Text(game.title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayerNames.indices.forEach { player ->
                        val turn = board?.let { it.turn == player && !it.finished && ready && !session.awaitingMove } == true
                        Surface(
                            modifier = Modifier.weight(1f),
                            color = if (turn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.size(16.dp).background(Players[player], CircleShape))
                                Text(PlayerNames[player] + if (online && player == localPlayer) " · You" else "",
                                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text((if (scoresMatter) board?.score(player) ?: 0 else session.tally[player]).toString(),
                                    fontWeight = FontWeight.Black)
                            }
                        }
                    }
                }
                if (scoresMatter && session.tally.sum() > 0) {
                    Text("Series   Lime ${session.tally[0]}  ·  Coral ${session.tally[1]}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                status?.let { Text(it, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                if (passed != null && !finished) {
                    Text("${PlayerNames[1 - passed.turn]} had no legal move and passes.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (finished) TurnResult(game, board, winner, ready, session, mode)
                TurnBoard(game, board, enabled = session.canPlay, interactive = true) { move ->
                    session.play(move)
                    val options = app.options.value
                    if (options.sound) view.playSoundEffect(SoundEffectConstants.CLICK)
                    if (options.haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                if (online && link.detail.isNotBlank() && !connected) {
                    Text(link.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (session.canPlay) {
                    Text(turnHint(game), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (online) PairingDialog(link, app.nearby)
}

private fun turnHint(game: Game) = when (game) {
    Game.TICTACTOE -> "Tap a square to place your mark."
    Game.DOTS -> "Tap between two dots to draw a line."
    Game.REVERSI -> "Tap a marked square to place a disc."
    else -> ""
}

@Composable
private fun TurnResult(game: Game, board: TurnPosition?, winner: Int?, ready: Boolean, session: TurnSession, mode: Mode) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (winner != null) Box(Modifier.size(18.dp).background(Players[winner], CircleShape))
                Text(
                    text = winner?.let { "${PlayerNames[it]} wins!" } ?: "Draw",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Black,
                )
            }
            if (board != null && game != Game.TICTACTOE) {
                Text("Final score   Lime ${board.score(0)}  ·  Coral ${board.score(1)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (ready) TurnRematch(session, mode)
        }
    }
}

@Composable
private fun TurnRematch(session: TurnSession, mode: Mode) {
    val stage = session.offer
    if (mode == Mode.LOCAL || stage == RematchTalk.Stage.CHOOSING) {
        if (session.declined) Text("Your opponent declined the rematch.", color = MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.SemiBold)
        PrimaryButton(if (mode == Mode.LOCAL) "Play again" else "Offer rematch", onClick = session::rematch)
    } else if (stage == RematchTalk.Stage.INCOMING) {
        Text("Your opponent offered a rematch.", fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Accept", onClick = session::rematch, modifier = Modifier.weight(1f))
            OutlineButton("Decline", onClick = session::declineOrCancel,
                modifier = Modifier.weight(1f).heightIn(min = 60.dp), danger = true)
        }
    } else if (stage != null) {
        Text(if (stage == RematchTalk.Stage.OFFERED) "Rematch offered. Waiting for your opponent…" else "Starting rematch…",
            fontWeight = FontWeight.SemiBold)
        OutlineButton("Cancel", onClick = session::declineOrCancel, modifier = Modifier.fillMaxWidth(), danger = true)
    }
}

/** The board for any turn-based game. With [interactive] off it is just a picture, as on the home screen. */
@Composable
private fun TurnBoard(game: Game, board: TurnPosition?, enabled: Boolean, interactive: Boolean, onMove: (Int) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val background = if (game == Game.REVERSI) ReversiGreen else Felt
    val description = when (game) {
        Game.TICTACTOE -> "Tic-Tac-Toe board"
        Game.DOTS -> "Dots and Boxes board"
        else -> "Reversi board"
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(background).semantics { contentDescription = description }) {
        Canvas(
            Modifier.matchParentSize().pointerInput(board, enabled, interactive) {
                if (!interactive || !enabled || board == null) return@pointerInput
                detectTapGestures { point ->
                    val move = when (game) {
                        Game.TICTACTOE -> cellAt(point, size.width.toFloat(), TicTacToe.SIZE)
                        Game.REVERSI -> cellAt(point, size.width.toFloat(), Reversi.SIZE)
                        Game.DOTS -> sideAt(point, size.width.toFloat(), board)
                        else -> null
                    }
                    if (move != null && board.legal(move)) onMove(move)
                }
            },
        ) {
            when (game) {
                Game.TICTACTOE -> (board as? TicTacToePosition)?.let { drawTicTacToe(it) }
                Game.REVERSI -> (board as? ReversiPosition)?.let { drawReversi(it, hints = enabled && interactive) }
                Game.DOTS -> (board as? DotsAndBoxesPosition)?.let { drawDots(it) }
                else -> Unit
            }
        }
    }
}

private fun cellAt(point: Offset, extent: Float, cells: Int): Int? {
    val column = (point.x / extent * cells).toInt()
    val row = (point.y / extent * cells).toInt()
    return if (column in 0 until cells && row in 0 until cells) row * cells + column else null
}

private fun dotPoint(extent: Float, row: Int, column: Int): Offset {
    val margin = extent * DOT_MARGIN
    val step = (extent - 2 * margin) / DotsAndBoxes.BOXES
    return Offset(margin + column * step, margin + row * step)
}

private const val DOT_MARGIN = 0.1f

/** The two dots a side joins, as (row, column) pairs. */
private fun sideEnds(side: Int): Pair<Pair<Int, Int>, Pair<Int, Int>> =
    if (side < DotsAndBoxes.HORIZONTAL) {
        val row = side / DotsAndBoxes.BOXES
        val column = side % DotsAndBoxes.BOXES
        (row to column) to (row to column + 1)
    } else {
        val index = side - DotsAndBoxes.HORIZONTAL
        val row = index / DotsAndBoxes.DOTS
        val column = index % DotsAndBoxes.DOTS
        (row to column) to (row + 1 to column)
    }

private fun sideAt(point: Offset, extent: Float, board: TurnPosition): Int? {
    val reach = extent * (1 - 2 * DOT_MARGIN) / DotsAndBoxes.BOXES * 0.4f
    var best: Int? = null
    var nearest = reach
    for (side in 0 until DotsAndBoxes.SIDES) {
        if (!board.legal(side)) continue
        val (a, b) = sideEnds(side)
        val from = dotPoint(extent, a.first, a.second)
        val to = dotPoint(extent, b.first, b.second)
        val distance = distanceToSegment(point, from, to)
        if (distance < nearest) {
            nearest = distance
            best = side
        }
    }
    return best
}

private fun distanceToSegment(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val length2 = dx * dx + dy * dy
    val t = if (length2 == 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / length2).coerceIn(0f, 1f)
    return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
}

private fun DrawScope.drawTicTacToe(board: TicTacToePosition) {
    val cell = size.width / TicTacToe.SIZE
    val inset = 12.dp.toPx()
    val grid = Chalk.copy(alpha = .35f)
    for (i in 1 until TicTacToe.SIZE) {
        drawLine(grid, Offset(i * cell, inset), Offset(i * cell, size.height - inset), 4.dp.toPx(), StrokeCap.Round)
        drawLine(grid, Offset(inset, i * cell), Offset(size.width - inset, i * cell), 4.dp.toPx(), StrokeCap.Round)
    }
    for (index in 0 until TicTacToe.CELLS) {
        val player = board.cell(index)
        if (player < 0) continue
        val center = Offset((index % TicTacToe.SIZE + .5f) * cell, (index / TicTacToe.SIZE + .5f) * cell)
        val reach = cell * .26f
        val width = 11.dp.toPx()
        if (player == 0) {
            drawLine(Players[0], center - Offset(reach, reach), center + Offset(reach, reach), width, StrokeCap.Round)
            drawLine(Players[0], center - Offset(reach, -reach), center + Offset(reach, -reach), width, StrokeCap.Round)
        } else {
            drawCircle(Players[1], reach * 1.05f, center, style = Stroke(width))
        }
    }
    if (board.line.isNotEmpty()) {
        fun centerOf(index: Int) = Offset((index % TicTacToe.SIZE + .5f) * cell, (index / TicTacToe.SIZE + .5f) * cell)
        drawLine(Felt, centerOf(board.line.first()), centerOf(board.line.last()), 9.dp.toPx(), StrokeCap.Round)
        drawLine(Color.White, centerOf(board.line.first()), centerOf(board.line.last()), 4.dp.toPx(), StrokeCap.Round)
    }
}

private fun DrawScope.drawReversi(board: ReversiPosition, hints: Boolean) {
    val cell = size.width / Reversi.SIZE
    for (i in 1 until Reversi.SIZE) {
        drawLine(ReversiLines, Offset(i * cell, 0f), Offset(i * cell, size.height), 1.5.dp.toPx())
        drawLine(ReversiLines, Offset(0f, i * cell), Offset(size.width, i * cell), 1.5.dp.toPx())
    }
    val last = board.moves.lastOrNull()
    for (row in 0 until Reversi.SIZE) for (column in 0 until Reversi.SIZE) {
        val center = Offset((column + .5f) * cell, (row + .5f) * cell)
        val player = board.cell(row, column)
        val index = row * Reversi.SIZE + column
        if (player >= 0) {
            drawCircle(Color.Black.copy(alpha = .3f), cell * .4f, center + Offset(0f, 2.dp.toPx()))
            drawCircle(Players[player], cell * .4f, center)
            drawCircle(Color.Black.copy(alpha = .22f), cell * .27f, center, style = Stroke(1.dp.toPx()))
            if (index == last) drawCircle(Chalk, cell * .1f, center)
        } else if (hints && board.legal(index)) {
            drawCircle(Players[board.turn].copy(alpha = .55f), cell * .13f, center)
        }
    }
}

private fun DrawScope.drawDots(board: DotsAndBoxesPosition) {
    val extent = size.width
    val step = (extent - 2 * extent * DOT_MARGIN) / DotsAndBoxes.BOXES
    for (row in 0 until DotsAndBoxes.BOXES) for (column in 0 until DotsAndBoxes.BOXES) {
        val owner = board.owner(row, column)
        if (owner < 0) continue
        val corner = dotPoint(extent, row, column)
        val pad = step * .1f
        drawRoundRect(Players[owner].copy(alpha = .9f), corner + Offset(pad, pad), Size(step - 2 * pad, step - 2 * pad),
            androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()))
    }
    val last = board.moves.lastOrNull()
    for (side in 0 until DotsAndBoxes.SIDES) {
        val (a, b) = sideEnds(side)
        val from = dotPoint(extent, a.first, a.second)
        val to = dotPoint(extent, b.first, b.second)
        when {
            side == last -> drawLine(Color.White, from, to, 8.dp.toPx(), StrokeCap.Round)
            board.drawn(side) -> drawLine(Chalk, from, to, 6.dp.toPx(), StrokeCap.Round)
            else -> drawLine(Chalk.copy(alpha = .14f), from, to, 3.dp.toPx(), StrokeCap.Round)
        }
    }
    for (row in 0 until DotsAndBoxes.DOTS) for (column in 0 until DotsAndBoxes.DOTS) {
        drawCircle(Chalk, 6.dp.toPx(), dotPoint(extent, row, column))
    }
}

/** The home-screen card for a turn-based game: its name, a line about it and a small board in play. */
@Composable
internal fun TurnCover(game: Game) {
    val rules = game.rules ?: return
    val preview = remember(game) {
        rules.sample(when (game) {
            Game.TICTACTOE -> 4
            Game.DOTS -> 16
            else -> 9
        })
    }
    val (title, tagline) = when (game) {
        Game.TICTACTOE -> "Tic-Tac-\nToe" to "Three in a line."
        Game.DOTS -> "Dots and\nBoxes" to "Close a box, move again."
        else -> "Reversi" to "Flank discs to flip them."
    }
    Surface(shape = RoundedCornerShape(24.dp), color = Felt, contentColor = Chalk) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
                Text(tagline, color = Players[0])
            }
            Box(Modifier.weight(.9f)) { TurnBoard(game, preview, enabled = false, interactive = false) {} }
        }
    }
}

@Composable
internal fun TurnInstructions(game: Game) {
    Text("How to play", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
    when (game) {
        Game.TICTACTOE -> {
            Text("Take turns placing your mark in an empty square. Lime draws crosses and Coral draws rings.")
            Text("Get three of your marks in a row, across, down or diagonally. A full board with no line is a draw.")
        }
        Game.DOTS -> {
            Text("Take turns drawing one line between two neighbouring dots.")
            Text("Draw the fourth side of a box to claim it in your colour. You then move again, so look for chains.")
            Text("When every line is drawn, the player with more boxes wins.")
        }
        else -> {
            Text("Place a disc so that it traps a row of your opponent's discs between your new disc and another of yours. The trapped discs flip to your colour.")
            Text("Small dots show where you may play. If you have no legal move your turn is skipped.")
            Text("When neither player can move, the player with more discs wins.")
        }
    }
    Text("One phone uses a shared board. On two phones, each player taps when it’s their turn. The player who starts changes on each rematch.")
}
