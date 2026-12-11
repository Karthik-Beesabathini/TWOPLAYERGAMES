package studio.touchline.football

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import studio.touchline.core.FourPosition
import studio.touchline.core.RematchTalk

private val DiscColors = listOf(Color(0xffd6fa73), Color(0xffff957c))
private val DiscNames = listOf("Lime", "Coral")
private val BoardDark = Color(0xff25234a)
private val BoardLight = Color(0xff5a4bb2)
private val Slot = Color(0xff282343)

class FourActivity : ComponentActivity() {
    private val session by viewModels<FourSession>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = Mode.entries.firstOrNull { it.name == intent.getStringExtra(MatchActivity.MODE) }
        if (mode == null) {
            finish()
            return
        }
        val app = application as FootballApp
        session.start(mode)
        enableEdgeToEdge()
        setContent {
            TouchlineTheme(window, app) {
                FourMatch(app, mode, session) {
                    session.leave()
                    finish()
                }
            }
        }
    }
}

@Composable
private fun FourMatch(app: FootballApp, mode: Mode, session: FourSession, leave: () -> Unit) {
    val board = session.position
    val link by app.nearby.state.collectAsStateWithLifecycle()
    val online = mode != Mode.LOCAL
    val localDisc = if (mode == Mode.HOST) 0 else 1
    val connected = !online || link.status == LinkStatus.CONNECTED
    val ready = !online || connected && session.boardSynced
    val view = LocalView.current
    val finished = board?.finished == true && !session.awaitingMove
    val winner = board?.winner?.takeUnless { session.awaitingMove }
    LaunchedEffect(winner) {
        if (winner != null && app.options.value.haptics) {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }
    val status = when {
        online && link.status == LinkStatus.CLOSED -> "Connection closed"
        online && link.status == LinkStatus.IDLE -> "Match ended"
        !connected -> "Reconnecting…"
        !ready || board == null -> "Syncing board…"
        session.awaitingMove -> "Confirming drop…"
        finished -> null
        mode == Mode.LOCAL -> "${DiscNames[board.turn]} to move"
        session.canPlay -> "Your turn"
        else -> "Opponent’s turn"
    }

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
                Text(Game.FOUR.title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DiscNames.forEachIndexed { player, name ->
                        val turn = board?.let { it.turn == player && !it.finished && ready && !session.awaitingMove } == true
                        Surface(
                            modifier = Modifier.weight(1f),
                            color = if (turn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.size(16.dp).background(DiscColors[player], CircleShape))
                                Text(name + if (online && player == localDisc) " · You" else "",
                                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(session.tally[player].toString(), fontWeight = FontWeight.Black)
                            }
                        }
                    }
                }
                status?.let { Text(it, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                if (finished) FourResult(winner, ready, session, mode)
                FourBoard(board, animate = true, enabled = session.canPlay, showWin = finished) { column ->
                    session.drop(column)
                    val options = app.options.value
                    if (options.sound) view.playSoundEffect(SoundEffectConstants.CLICK)
                    if (options.haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                if (online && link.detail.isNotBlank() && !connected) {
                    Text(link.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (session.canPlay) {
                    Text("Tap a column to drop your disc.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (online) PairingDialog(link, app.nearby)
}

@Composable
private fun FourResult(winner: Int?, ready: Boolean, session: FourSession, mode: Mode) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (winner != null) Box(Modifier.size(18.dp).background(DiscColors[winner], CircleShape))
                Text(
                    text = winner?.let { "${DiscNames[it]} wins!" } ?: "Draw",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Black,
                )
            }
            if (ready) FourRematch(session, mode)
        }
    }
}

@Composable
private fun FourRematch(session: FourSession, mode: Mode) {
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

@Composable
private fun FourBoard(board: FourPosition?, animate: Boolean, enabled: Boolean, showWin: Boolean = false, drop: (Int) -> Unit) {
    val fall = remember { Animatable(1f) }
    var previousPly by remember { mutableIntStateOf(board?.moves?.size ?: 0) }
    val ply = board?.moves?.size ?: 0
    LaunchedEffect(board?.moves) {
        val animateDrop = animate && ply == previousPly + 1
        fall.snapTo(if (animateDrop) 0f else 1f)
        previousPly = ply
        if (animateDrop) fall.animateTo(1f, tween(220, easing = FastOutLinearInEasing))
    }
    val shape = RoundedCornerShape(20.dp)
    Box(Modifier.fillMaxWidth().aspectRatio(7f / 6f).clip(shape)
        .background(Brush.verticalGradient(listOf(BoardLight, BoardDark))).padding(6.dp)) {
        Canvas(Modifier.matchParentSize()) {
            val cellWidth = size.width / FourPosition.COLUMNS
            val cellHeight = size.height / FourPosition.ROWS
            val radius = minOf(cellWidth, cellHeight) * 0.39f
            val line = if (showWin && previousPly == ply && fall.value == 1f) board?.winningCells.orEmpty() else emptyList()
            val lastColumn = board?.moves?.lastOrNull()
            val lastRow = lastColumn?.let { column ->
                (0 until FourPosition.ROWS).firstOrNull { row -> board.cell(column, row) != FourPosition.EMPTY }
            }
            for (row in 0 until FourPosition.ROWS) for (column in 0 until FourPosition.COLUMNS) {
                val center = Offset((column + 0.5f) * cellWidth, (row + 0.5f) * cellHeight)
                drawCircle(Slot, radius, center)
                drawCircle(Color.White.copy(alpha = .13f), radius, center, style = Stroke(1.dp.toPx()))
            }
            for (row in 0 until FourPosition.ROWS) for (column in 0 until FourPosition.COLUMNS) {
                val player = board?.cell(column, row) ?: FourPosition.EMPTY
                if (player == FourPosition.EMPTY) continue
                val latest = row == lastRow && column == lastColumn
                val y = (row + 0.5f) * cellHeight
                val center = Offset((column + 0.5f) * cellWidth, if (latest) -radius + (y + radius) * fall.value else y)
                val color = DiscColors[player]
                drawCircle(color, radius * .91f, center)
                drawCircle(Color.Black.copy(alpha = .20f), radius * .70f, center, style = Stroke(1.dp.toPx()))
                if (row * FourPosition.COLUMNS + column in line) {
                    drawCircle(Color.White, radius, center, style = Stroke(2.dp.toPx()))
                }
            }
            if (line.isNotEmpty()) {
                fun centerOf(cell: Int) = Offset(
                    (cell % FourPosition.COLUMNS + 0.5f) * cellWidth,
                    (cell / FourPosition.COLUMNS + 0.5f) * cellHeight,
                )
                val start = centerOf(line.first())
                val end = centerOf(line.last())
                drawLine(Slot, start, end, 6.dp.toPx(), StrokeCap.Round)
                drawLine(Color.White, start, end, 3.dp.toPx(), StrokeCap.Round)
            }
        }
        if (animate) {
            Row(Modifier.matchParentSize()) {
                for (column in 0 until FourPosition.COLUMNS) {
                    val pieces = (FourPosition.ROWS - 1 downTo 0).mapNotNull { row ->
                        board?.cell(column, row)?.let(DiscNames::getOrNull)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()
                        .clickable(enabled = enabled && board?.canDrop(column) == true, role = Role.Button) { drop(column) }
                        .semantics {
                            contentDescription = "Column ${column + 1}, " +
                                if (pieces.isEmpty()) "empty" else pieces.joinToString(", ") + ", bottom to top"
                        })
                }
            }
        }
    }
}

@Composable
internal fun FourCover() {
    val preview = remember { FourPosition.replay(0, listOf(3, 2, 3, 4, 2, 1, 4, 1, 3)) }
    Surface(shape = RoundedCornerShape(24.dp), color = BoardDark, contentColor = Color(0xfffbf7ff)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Four in\na Row", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
                Text("Drop four. Block theirs.", color = DiscColors[0])
            }
            Box(Modifier.weight(.9f)) { FourBoard(preview, animate = false, enabled = false) {} }
        }
    }
}

@Composable
internal fun FourInstructions() {
    Text("How to play", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
    Text("Take turns tapping a column. Your disc falls into its lowest open slot.")
    Text("Connect four of your discs horizontally, vertically or diagonally. A full board with no winner is a draw.")
    Text("One phone uses a shared board. On two phones, each player taps when it’s their turn. The starting color changes on each rematch.")
}
