package studio.touchline.football

import android.app.Application
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.random.Random
import studio.touchline.core.CourierRun

private val Signal = Color(0xffbafa9c)
private val Detour = Color(0xff72dbe9)
private val Block = Color(0xffff806e)
private val TrackDark = Color(0xff101a2c)
private val TrackLight = Color(0xff223758)
private val Grid = Color(0xff597195)
private val RoadGradient = Brush.verticalGradient(listOf(TrackDark, TrackLight, TrackDark))
private val Paper = Color(0xfff1f5ff)
private val LaneNames = listOf("Left lane", "Center lane", "Right lane")

class CourierActivity : ComponentActivity() {
    private val session by viewModels<CourierSession>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as FootballApp
        setContent {
            TouchlineTheme(window, app) { CourierScreen(app, session, ::finish) }
        }
    }

    override fun onPause() {
        session.pause()
        super.onPause()
    }
}

internal class CourierSession(application: Application) : AndroidViewModel(application) {
    enum class Phase { READY, RUNNING, PAUSED, ENDED }

    private val app = application as FootballApp
    var run by mutableStateOf(CourierRun(Random.nextInt()))
        private set
    var phase by mutableStateOf(Phase.READY)
        private set
    var travel by mutableDoubleStateOf(0.0)
        private set
    var lane by mutableIntStateOf(run.lane)
        private set

    // The draw phase reads travel. HUD composition changes only when a gate is crossed.
    var gateCount by mutableIntStateOf(0)
        private set

    fun startOrResume() {
        if (phase == Phase.ENDED) {
            run = CourierRun(Random.nextInt())
            travel = 0.0
            lane = run.lane
            gateCount = 0
        }
        phase = Phase.RUNNING
    }

    fun pause() {
        if (phase == Phase.RUNNING) phase = Phase.PAUSED
    }

    fun choose(next: Int) {
        if (phase != Phase.RUNNING) return
        run.choose(next)
        lane = run.lane
    }

    fun step(seconds: Double): CourierRun.Crossing? {
        if (phase != Phase.RUNNING) return null
        val crossing = run.step(seconds)
        travel = run.distance
        if (crossing != null) gateCount = run.cleared
        if (crossing == CourierRun.Crossing.CRASH) {
            phase = Phase.ENDED
            app.saveCourierBest(run.score)
        }
        return crossing
    }
}

@Composable
private fun CourierScreen(app: FootballApp, session: CourierSession, leave: () -> Unit) {
    val phase = session.phase
    val best by app.courierBest.collectAsStateWithLifecycle()
    val view = LocalView.current
    BackHandler(enabled = phase == CourierSession.Phase.RUNNING, onBack = session::pause)
    LaunchedEffect(phase) {
        if (phase != CourierSession.Phase.RUNNING) return@LaunchedEffect
        var prior = withFrameNanos { it }
        while (session.phase == CourierSession.Phase.RUNNING) {
            val now = withFrameNanos { it }
            val event = session.step((now - prior) / 1_000_000_000.0)
            prior = now
            if (event != null) {
                val options = app.options.value
                if (event == CourierRun.Crossing.SIGNAL && options.sound) {
                    view.playSoundEffect(SoundEffectConstants.CLICK)
                }
                if (options.haptics) {
                    when (event) {
                        CourierRun.Crossing.SIGNAL -> view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        CourierRun.Crossing.CRASH, CourierRun.Crossing.SHIELD ->
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        CourierRun.Crossing.DETOUR -> Unit
                    }
                }
            }
        }
    }

    Scaffold { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            val compact = maxHeight < 460.dp
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    NavButton("‹  Games", onClick = leave)
                    if (compact) {
                        Text(Game.COURIER.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
                    }
                    if (phase == CourierSession.Phase.RUNNING) {
                        NavButton("Pause", onClick = session::pause)
                    }
                }
                if (!compact) {
                    Text(Game.COURIER.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                }
                CourierScores(session, best)
                Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(22.dp)).background(TrackDark)) {
                    Canvas(Modifier.fillMaxSize()) {
                        val run = session.run
                        road(run.gates, session.travel, session.lane, run.shield, phase == CourierSession.Phase.ENDED)
                    }
                    if (phase == CourierSession.Phase.RUNNING) {
                        Row(Modifier.fillMaxSize()) {
                            LaneNames.forEachIndexed { lane, name ->
                                Box(
                                    Modifier.weight(1f).fillMaxHeight()
                                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                                            session.choose(lane)
                                        }.semantics {
                                            contentDescription = name
                                            selected = lane == session.lane
                                        },
                                )
                            }
                        }
                    } else {
                        CourierPanel(phase, session.run.score, compact, session::startOrResume, Modifier.align(Alignment.Center))
                    }
                }
            }
        }
    }
}

@Composable
private fun CourierScores(session: CourierSession, best: Int) {
    val gates = session.gateCount
    val run = session.run
    val progress = when {
        run.shield -> "Shield ready"
        run.streak > 0 -> "Streak ${run.streak}"
        gates == 1 -> "1 gate"
        else -> "$gates gates"
    }
    val record = if (session.phase == CourierSession.Phase.ENDED) maxOf(run.score, best) else best
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CourierMetric("Score", run.score.toString(), Modifier.weight(1f))
        CourierMetric("Best", record.toString(), Modifier.weight(1f))
        CourierMetric("Run", progress, Modifier.weight(1.4f))
    }
}

@Composable
private fun CourierMetric(label: String, value: String, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
        }
    }
}

@Composable
private fun CourierPanel(phase: CourierSession.Phase, score: Int, compact: Boolean, action: () -> Unit, modifier: Modifier) {
    val title = when (phase) {
        CourierSession.Phase.READY -> "Thread the gates"
        CourierSession.Phase.PAUSED -> "Paused"
        CourierSession.Phase.ENDED -> "Run over"
        CourierSession.Phase.RUNNING -> return
    }
    Surface(
        modifier.padding(if (compact) 6.dp else 16.dp).widthIn(max = 320.dp).fillMaxWidth(),
        shape = RoundedCornerShape(20.dp), color = TrackDark.copy(alpha = .97f), contentColor = Paper,
    ) {
        Column(
            Modifier.padding(if (compact) 12.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
            if (phase == CourierSession.Phase.READY) {
                if (compact) {
                    Text("Tap a lane to follow the green diamonds.")
                } else {
                    Text("Tap a lane. Follow the green diamonds, or take the blue openings to stay safe.")
                    Text("Five signals in a row earn a shield.", color = Signal)
                }
            } else if (phase == CourierSession.Phase.ENDED) {
                Text("$score points", color = Signal, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            PrimaryButton(when (phase) {
                CourierSession.Phase.PAUSED -> "Resume"
                CourierSession.Phase.ENDED -> "Play again"
                else -> "Start run"
            }, onClick = action)
        }
    }
}

private fun DrawScope.road(gates: List<CourierRun.Gate>, travel: Double, lane: Int, shield: Boolean, crashed: Boolean) {
    val laneWidth = size.width / CourierRun.LANES
    val crossY = size.height * .77f
    val scale = crossY / 2.05f
    val x = (lane + .5f) * laneWidth
    drawRect(RoadGradient)
    drawRect(Signal.copy(alpha = .07f), Offset(lane * laneWidth, 0f), Size(laneWidth, size.height))
    for (divider in 1 until CourierRun.LANES) {
        drawLine(Grid.copy(alpha = .45f), Offset(divider * laneWidth, 0f),
            Offset(divider * laneWidth, size.height), 1.dp.toPx())
    }
    val gridSpacing = 36.dp.toPx()
    var guideY = ((travel * scale) % gridSpacing).toFloat()
    while (guideY < size.height) {
        drawLine(Grid.copy(alpha = .24f), Offset(0f, guideY), Offset(size.width, guideY), 1.dp.toPx())
        guideY += gridSpacing
    }
    for (trackLane in 0 until CourierRun.LANES) {
        val center = (trackLane + .5f) * laneWidth
        drawLine(Detour.copy(alpha = .48f), Offset(center - laneWidth * .36f, crossY),
            Offset(center + laneWidth * .36f, crossY), 2.dp.toPx(), StrokeCap.Round)
    }
    for (gate in gates) {
        val y = crossY - ((gate.distance - travel) * scale).toFloat()
        if (y < -24.dp.toPx()) continue
        for (trackLane in 0 until CourierRun.LANES) {
            val center = Offset((trackLane + .5f) * laneWidth, y)
            when (trackLane) {
                gate.signalLane -> {
                    drawCircle(Signal.copy(alpha = .16f), 19.dp.toPx(), center)
                    diamond(center, 16.dp.toPx(), Signal)
                }
                gate.detourLane -> drawCircle(Detour, 7.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                else -> {
                    val half = laneWidth * .39f
                    drawLine(Block.copy(alpha = .22f), Offset(center.x - half, y),
                        Offset(center.x + half, y), 15.dp.toPx(), StrokeCap.Round)
                    drawLine(Block, Offset(center.x - half, y), Offset(center.x + half, y), 6.dp.toPx(), StrokeCap.Round)
                }
            }
        }
    }
    val craft = Offset(x, crossY)
    if (shield) drawCircle(Detour, 23.dp.toPx(), craft, style = Stroke(2.dp.toPx()))
    drawLine(if (crashed) Block else Signal.copy(alpha = .47f), craft,
        craft + Offset(0f, 30.dp.toPx()), 5.dp.toPx(), StrokeCap.Round)
    diamond(craft, 21.dp.toPx(), if (crashed) Block else Paper)
    diamond(craft, 8.dp.toPx(), if (crashed) TrackDark else Detour)
}

private fun DrawScope.diamond(at: Offset, length: Float, color: Color) {
    rotate(45f, at) {
        drawRoundRect(color, at - Offset(length / 2, length / 2), Size(length, length), CornerRadius(2.dp.toPx()))
    }
}

@Composable
internal fun CourierCover(best: Int) {
    Surface(shape = RoundedCornerShape(24.dp), color = TrackDark, contentColor = Paper) {
        Row(Modifier.fillMaxWidth().padding(19.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Pulse\nCourier", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
                Text(if (best == 0) "Solo arcade" else "Best  $best", color = Signal, fontFamily = FontFamily.Monospace)
            }
            Canvas(Modifier.weight(.85f).height(150.dp).clip(RoundedCornerShape(16.dp))) {
                road(listOf(CourierRun.Gate(1.22, 1, 0), CourierRun.Gate(2.53, 2, 1)), .55, 1, shield = false, crashed = false)
            }
        }
    }
}

@Composable
internal fun CourierInstructions() {
    Text("How to play", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
    Text("Tap the lane you want to enter. Avoid the coral bars as they cross your ship.")
    Text("Green diamonds add to your streak and score. Blue openings are safe and reset your streak.")
    Text("Five signals in a row earn a shield that takes one hit. The track speeds up with each gate.")
}
