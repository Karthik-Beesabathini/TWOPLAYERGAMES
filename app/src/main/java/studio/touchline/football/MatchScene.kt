package studio.touchline.football

import com.badlogic.gdx.ApplicationAdapter
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.graphics.glutils.ShapeRenderer
import com.badlogic.gdx.math.Matrix4
import com.badlogic.gdx.math.Vector2
import com.badlogic.gdx.utils.Align
import com.badlogic.gdx.utils.ScreenUtils
import com.badlogic.gdx.utils.viewport.FitViewport
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import studio.touchline.core.Body
import studio.touchline.core.Frame
import studio.touchline.core.FootballMotion
import studio.touchline.core.Hit
import studio.touchline.core.Impact
import studio.touchline.core.Phase
import studio.touchline.core.Pitch
import studio.touchline.core.RematchTalk
import studio.touchline.core.RemoteSmoother

class MatchScene(
    private val mode: Mode,
    private val app: FootballApp,
    private val duration: Int,
    private val quit: () -> Unit,
) : ApplicationAdapter() {
    private val viewport = FitViewport(Pitch.WIDTH, Pitch.HEIGHT)
    private val trace = app.latencyTrace
    private val inputLatency = trace?.let(::InputLatency)
    private var priorRender = 0L
    private val match = MatchController(mode, app, duration)
    private val touches = MatchTouch(viewport, mode, ::canSteer, ::canShoot, ::tap)
    private val stick = Vector2()
    private val layout = GlyphLayout()
    private val flippedProjection = Matrix4()
    private lateinit var shapes: ShapeRenderer
    private lateinit var batch: SpriteBatch
    private lateinit var font: BitmapFont
    private lateinit var feedback: MatchFeedback

    private val display = Array(2) { Vector2() }
    private val displayedBall = Vector2()
    // The guest draws the host's player through this. Host and local matches simulate it directly and need no help.
    private val smoothing = app.options.value.smoothing
    private val rivalSmoother = RemoteSmoother()
    // What the old lerp-to-latest drawing would have shown, kept only to compare against in debug traces.
    private val legacyRival = Vector2()
    private val lastRival = Vector2()
    private val lastLegacyRival = Vector2()
    private var hasLastRival = false
    private val trail = Array(8) { Vector2() }
    private var trailSize = 0
    private var trailNext = 0
    private var trailIn = 0f
    private val bursts = ArrayDeque<Pair<Impact, Float>>(12)
    private var lastMatchId: String? = null
    private var lastTick = -1
    private var lastEvent = 0
    private var lastBallReset = 0
    private val previewedKicks = ArrayDeque<Int>(8)
    private var shownPhase: Phase? = null
    private var wasWaiting = true
    private lateinit var controls: Array<studio.touchline.core.Controls>
    private val localSlot = if (mode == Mode.GUEST) 1 else 0

    override fun create() {
        shapes = ShapeRenderer()
        batch = SpriteBatch()
        font = BitmapFont(Gdx.files.internal("scoreboard.fnt"))
        font.region.texture.setFilter(
            com.badlogic.gdx.graphics.Texture.TextureFilter.Linear,
            com.badlogic.gdx.graphics.Texture.TextureFilter.Linear,
        )
        feedback = MatchFeedback(app)
        if (inputLatency != null) touches.sampledInput = { slot, kick ->
            if (canShoot()) inputLatency.input(slot, kick, display[slot])
        }
        Gdx.input.inputProcessor = touches
    }

    override fun resize(width: Int, height: Int) {
        viewport.update(width, height, true)
        flippedProjection.set(viewport.camera.combined).translate(Pitch.WIDTH, Pitch.HEIGHT, 0f).rotate(0f, 0f, 1f, 180f)
    }

    override fun render() {
        val renderStart = if (trace != null) System.nanoTime() else 0L
        trace?.elapsed("frame_interval_ns", priorRender, now = renderStart)
        priorRender = renderStart
        val delta = Gdx.graphics.deltaTime.coerceIn(0f, 0.05f)
        val currentLinkWait = match.waiting
        if (currentLinkWait && !wasWaiting) touches.clear()
        controls = touches.update(delta)
        match.update(delta, controls)
        val frame = match.frame
        if (frame != null) animate(frame, delta)
        wasWaiting = match.waiting

        ScreenUtils.clear(BACK)
        viewport.apply()
        Gdx.gl.glEnable(GL20.GL_BLEND)
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA)
        shapes.projectionMatrix = viewport.camera.combined
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        drawPitch()
        if (frame != null) {
            drawPlay(frame)
            if (showBallCountdown(frame)) {
                rounded(HEADER, 108f, 411f, 144f, 26f, 9f)
                if (mode == Mode.LOCAL) rounded(HEADER, 108f, 283f, 144f, 26f, 9f)
            }
        }
        drawControls(localSlot, false, frame)
        if (mode == Mode.LOCAL) drawControls(1, true, frame)
        else drawOnlineScoreboard(frame)
        shapes.end()
        drawHud(frame)
        val overlay = overlay(frame)
        if (overlay != null) drawOverlay(overlay)
        Gdx.gl.glDisable(GL20.GL_BLEND)
        if (trace != null) {
            val submitted = System.nanoTime()
            trace.elapsed("frame_cpu_ns", renderStart, now = submitted)
            inputLatency?.frameSubmitted(display, submitted)
            if (mode == Mode.GUEST && frame != null) trace.snapshotDrawn(frame.tick, submitted)
        }
    }

    override fun pause() {
        touches.clear()
        match.setPaused(true)
        feedback.stop()
        trace?.let(app::finishTrace)
    }

    override fun dispose() {
        if (Gdx.input.inputProcessor == touches) Gdx.input.inputProcessor = null
        feedback.dispose()
        font.dispose()
        batch.dispose()
        shapes.dispose()
    }

    fun back() {
        if (match.linkState?.status == LinkStatus.CLOSED || match.frame?.phase == Phase.FINISHED) quit()
        else if (match.linkState?.code != null) app.main { app.nearby.decline() }
        else {
            match.setPaused(!match.paused)
            touches.clear()
        }
    }

    private fun canSteer() = !match.paused && !match.waiting &&
        match.frame?.phase?.let { it != Phase.FINISHED } == true

    private fun canShoot() = canSteer() && match.frame?.phase == Phase.PLAY

    private fun tap(x: Float, y: Float): Boolean {
        val layer = overlay(match.frame)
        if (layer != null) {
            if (x in 62f..298f) {
                if (y in 294f..337f) layer.primary?.invoke()
                if (y in 243f..286f) layer.secondary?.invoke()
                layer.stepper?.let { stepper ->
                    if (y in STEPPER_BOTTOM..STEPPER_TOP) {
                        if (x <= 110f) stepper.shorter() else if (x >= 250f) stepper.longer()
                    }
                }
            }
            return true
        }
        if (x in 151f..209f && (y in 0f..47f || mode == Mode.LOCAL && y in 673f..720f)) {
            back()
            return true
        }
        return false
    }

    private fun animate(frame: Frame, delta: Float) {
        val newMatch = frame.matchId != lastMatchId
        val waiting = match.waiting
        val discontinuity = newMatch || waiting || wasWaiting || frame.phase != shownPhase ||
            frame.tick - lastTick > 30
        if (newMatch) {
            touches.clear(resetKick = true)
            inputLatency?.clear()
            lastEvent = if (mode == Mode.GUEST) frame.events.lastOrNull()?.id ?: 0 else 0
            bursts.clear()
            previewedKicks.clear()
            lastMatchId = frame.matchId
        }
        val ballReset = newMatch || frame.ballResetCount != lastBallReset
        lastBallReset = frame.ballResetCount
        if (discontinuity || ballReset) trailSize = 0
        val preview = match.takePreview()
        val snap = mode != Mode.GUEST || discontinuity
        val mix = (delta * 25f).coerceIn(0f, 1f)
        val now = System.nanoTime() / 1e9
        for (slot in frame.players.indices) {
            val predicted = if (slot == localSlot && mode == Mode.GUEST) match.predictedPlayer else null
            val body = predicted ?: frame.players[slot]
            val position = display[slot]
            if (mode == Mode.GUEST && slot != localSlot) {
                drawRival(frame, body, position, snap, now, mix)
                continue
            }
            val displacement = hypot(position.x - body.x, position.y - body.y)
            if (snap || predicted != null && displacement <= 12f) {
                position.set(body.x, body.y)
            } else {
                position.lerp(stick.set(body.x, body.y), mix)
            }
        }
        val ball = match.predictedBall ?: frame.ball
        if (snap || preview != null || ballReset) displayedBall.set(ball.x, ball.y)
        else displayedBall.lerp(stick.set(ball.x, ball.y), mix)
        trailIn -= delta
        if (trailIn <= 0f) {
            trail[trailNext].set(displayedBall)
            trailNext = (trailNext + 1) % trail.size
            trailSize = (trailSize + 1).coerceAtMost(trail.size)
            trailIn = 0.016f
        }

        val existing = bursts.size
        repeat(existing) {
            val burst = bursts.removeFirst()
            if (burst.second + delta < 0.56f) bursts.addLast(burst.first to burst.second + delta)
        }
        if (preview != null && !waiting) {
            if (previewedKicks.size == 8) previewedKicks.removeFirst()
            previewedKicks.addLast(preview.kick)
            inputLatency?.kickVisible(preview.player, preview.kick, predicted = true)
            playImpact(preview)
        }
        for (event in frame.events) {
            if (event.id <= lastEvent) continue
            lastEvent = event.id
            if (waiting || wasWaiting && mode != Mode.LOCAL) continue
            if (event.type == Hit.KICK) inputLatency?.kickVisible(event.player, event.kick, predicted = false)
            if (mode == Mode.GUEST && event.type == Hit.KICK && event.player == localSlot &&
                previewedKicks.remove(event.kick)) continue
            playImpact(event)
        }
        lastTick = frame.tick
        shownPhase = frame.phase
    }

    /**
     * Keeps the host's player moving through late or bunched snapshots instead of freezing and then jumping.
     * With the Settings switch off it draws the earlier way, easing toward the latest snapshot. Debug traces record
     * the step both methods would take from the same snapshots, whichever is on screen.
     */
    private fun drawRival(frame: Frame, body: Body, position: Vector2, snap: Boolean, now: Double, mix: Float) {
        if (snap) {
            rivalSmoother.snap(body, now)
            legacyRival.set(body.x, body.y)
        } else {
            if (frame.tick != lastTick) rivalSmoother.accept(body, now)
            rivalSmoother.sample(now)
            legacyRival.lerp(stick.set(body.x, body.y), mix)
        }
        if (smoothing) position.set(rivalSmoother.x, rivalSmoother.y) else position.set(legacyRival)
        val capture = trace
        if (capture != null && !snap && hasLastRival && frame.phase == Phase.PLAY) {
            val stepNew = hypot(position.x - lastRival.x, position.y - lastRival.y)
            val stepOld = hypot(legacyRival.x - lastLegacyRival.x, legacyRival.y - lastLegacyRival.y)
            capture.record("rival_step_new_milliunits", (stepNew * 1000).toLong(), frame.tick)
            capture.record("rival_step_old_milliunits", (stepOld * 1000).toLong(), frame.tick)
            if (hypot(body.vx, body.vy) > 20f) {
                if (stepNew < 0.05f) capture.record("rival_freeze_new", 1, frame.tick)
                if (stepOld < 0.05f) capture.record("rival_freeze_old", 1, frame.tick)
            }
        }
        lastRival.set(position)
        lastLegacyRival.set(legacyRival)
        hasLastRival = !snap
    }

    private fun playImpact(event: Impact) {
        if (bursts.size == 12) bursts.removeFirst()
        if (event.type != Hit.WHISTLE) bursts.addLast(event to 0f)
        feedback.play(event, screenX(event.x), mode == Mode.LOCAL || event.player < 0 ||
            localSlot == event.player || event.type == Hit.GOAL)
    }

    private fun drawPitch() {
        val left = Pitch.LEFT
        val right = Pitch.RIGHT
        val bottom = Pitch.BOTTOM
        val top = Pitch.TOP
        val width = right - left
        val height = top - bottom
        rounded(SHADOW, 10f, bottom - 12f, 340f, height + 19f, 12f)
        rounded(RAIL, 11f, bottom - 8f, 338f, height + 16f, 11f)
        for (i in 0..9) fill(if (i % 2 == 0) GRASS else STRIPE, left, bottom + height * i / 10, width, height / 10)
        net(bottom, -1f)
        net(top, 1f)
        line(SOFT_MARK, left - 5f, bottom + 5f, left - 5f, top - 5f, 1.5f)
        line(SOFT_MARK, right + 5f, bottom + 5f, right + 5f, top - 5f, 1.5f)
        line(MARK, left, bottom, left, top, 2f)
        line(MARK, right, bottom, right, top, 2f)
        for (y in listOf(bottom, top)) {
            line(MARK, left, y, 126f, y, 2f)
            line(MARK, 234f, y, right, y, 2f)
            val sign = if (y < Pitch.CENTER_Y) 1f else -1f
            line(SOFT_MARK, 103f, y, 103f, y + sign * 65f, 1.4f)
            line(SOFT_MARK, 257f, y, 257f, y + sign * 65f, 1.4f)
            line(SOFT_MARK, 103f, y + sign * 65f, 257f, y + sign * 65f, 1.4f)
            circle(MARK, 126f, y, Pitch.POST_RADIUS)
            circle(MARK, 234f, y, Pitch.POST_RADIUS)
        }
        line(SOFT_MARK, left + 2f, 360f, right - 2f, 360f, 1.4f)
        ring(SOFT_MARK, 180f, 360f, 43f, 1.5f)
        circle(MARK, 180f, 360f, 2.4f)
    }

    private fun net(goal: Float, sign: Float) {
        val back = goal + sign * 22f
        val side = if (mode == Mode.GUEST) -sign else sign
        val color = if (side < 0) LIME else CORAL
        fill(NET, 126f, minOf(goal, back), 108f, 22f)
        for (x in 126..234 step 12) line(NET_LINES, x.toFloat(), goal, x.toFloat(), back, 1f)
        for (i in 1..2) line(NET_LINES, 126f, goal + sign * 7f * i, 234f, goal + sign * 7f * i, 1f)
        line(color, 126f, back, 234f, back, 2f)
        line(color, 126f, back, 126f, goal, 2f)
        line(color, 234f, back, 234f, goal, 2f)
    }

    private fun drawPlay(frame: Frame) {
        val flight = match.predictedBall ?: frame.ball
        val velocity = hypot(flight.vx, flight.vy)
        if (frame.phase == Phase.PLAY && velocity > 265f) {
            for (i in trailSize - 1 downTo 1) {
                val point = trail[(trailNext - 1 - i + trail.size * 2) % trail.size]
                shapes.setColor(0.91f, 0.99f, 0.72f, (1f - i.toFloat() / trail.size) * 0.31f)
                shapes.circle(screenX(point.x), screenY(point.y), 7f - i * 0.6f, 14)
            }
        }
        for ((slot, body) in frame.players.withIndex()) {
            drawPlayer(slot, if (slot == localSlot) match.predictedPlayer ?: body else body)
        }
        for ((impact, age) in bursts) drawImpact(impact, age)
        val x = screenX(displayedBall.x)
        val y = screenY(displayedBall.y)
        circle(SHADOW, x + 2f, y - 3f, 9.4f)
        circle(CREAM, x, y, 8f)
        shapes.color = INK
        shapes.triangle(x - 3f, y + 3f, x + 3f, y + 2f, x + 1f, y - 3f)
        circle(INK, x - 4f, y - 3f, 1.1f)
        circle(INK, x + 4.5f, y - 2f, 1.2f)
    }

    private fun drawPlayer(slot: Int, body: Body) {
        val color = playerColor(slot)
        val x = screenX(display[slot].x)
        val y = screenY(display[slot].y)
        val charge = controls[slot].charge
        val reach = inRange(slot)
        circle(SHADOW, x + 1f, y - 4f, 20f)
        if (reach) ring(color, x, y, 22f, if (charge > 0f) 1.9f + charge * 1.6f else 1.1f)
        circle(INK, x, y, 17.8f)
        circle(color, x, y, 15.6f)
        circle(if (slot == 0) DARK_LIME else DARK_CORAL, x, y, 11.1f)
        val sign = if (mode == Mode.GUEST) -1f else 1f
        val fx = body.facingX * sign
        val fy = body.facingY * sign
        shapes.color = CREAM
        shapes.triangle(x + 10 * fx, y + 10 * fy, x - 5 * fx - 4.5f * fy, y - 5 * fy + 4.5f * fx,
            x - 5 * fx + 4.5f * fy, y - 5 * fy - 4.5f * fx)
    }

    private fun drawImpact(event: Impact, age: Float) {
        val life = if (event.type == Hit.GOAL) 0.56f else 0.30f
        if (age >= life) return
        val progress = age / life
        val x = screenX(event.x)
        val y = screenY(event.y)
        val tone = if (event.player >= 0) playerColor(event.player) else CREAM
        val count = if (event.type == Hit.GOAL) 18 else 7
        for (i in 0 until count) {
            val angle = i.toFloat() / count * 2f * PI.toFloat() + event.id
            val distance = (16f + progress * (if (event.type == Hit.GOAL) 94f else 39f)) * (0.63f + (i % 3) * 0.18f)
            shapes.setColor(tone.r, tone.g, tone.b, (1f - progress) * 0.82f)
            shapes.circle(x + cos(angle) * distance, y + sin(angle) * distance,
                (if (i % 2 == 0) 2.8f else 1.5f) * (1f - progress * 0.55f), 8)
        }
    }

    private fun inRange(slot: Int) =
        hypot(displayedBall.x - display[slot].x, displayedBall.y - display[slot].y) <= FootballMotion.KICK_REACH

    private fun drawControls(slot: Int, top: Boolean, frame: Frame?) {
        val centerY = if (top) 660f else 60f
        val sx = if (top) 282f else 78f
        val kx = if (top) 78f else 282f
        val color = playerColor(slot)
        val sign = if (top) -1f else 1f
        val close = frame?.phase == Phase.PLAY && inRange(slot)
        rounded(HEADER, 20f, if (top) 607f else 7f, 320f, 106f, 16f)
        circle(NET, sx, centerY, 38f)
        ring(NET_LINES, sx, centerY, 37f, 1.8f)
        ring(RAIL, sx, centerY, 26f, 1f)
        touches.stick(slot, stick)
        val knobX = sx + stick.x * 20f * sign
        val knobY = centerY + stick.y * 20f * sign
        circle(RAIL, knobX, knobY, 18f)
        circle(color, knobX, knobY, 5f)
        circle(if (close) color else NET, kx, centerY, 37f)
        ring(color, kx, centerY, 37f, if (close) 2.7f else 1.5f)
        val charge = controls[slot].charge
        if (charge > 0f) {
            shapes.color = color
            shapes.arc(kx, centerY, 43f, 90f, charge * 360f, 32)
            circle(if (close) color else NET, kx, centerY, 38f)
        }
        if (mode == Mode.LOCAL) {
            rounded(RAIL, 123f, if (top) 619f else 35f, 114f, 66f, 12f)
        } else {
            rounded(RAIL, 148f, 48f, 64f, 24f, 7f)
        }
        val pillY = if (top) 689f else 7f
        rounded(NET_LINES, 150f, pillY, 60f, 24f, 9f)
        rounded(RAIL, 151.5f, pillY + 1.5f, 57f, 21f, 8f)
        // The top player's label is drawn rotated, so its bars sit at the mirrored x.
        val bars = if (top) 191.7f else 160f
        fill(CREAM, bars, pillY + 7f, 2.8f, 10f)
        fill(CREAM, bars + 5.5f, pillY + 7f, 2.8f, 10f)
    }

    private fun drawOnlineScoreboard(frame: Frame?) {
        rounded(HEADER, 20f, 614f, 320f, 99f, 16f)
        rounded(RAIL, 34f, 640f, 81f, 47f, 10f)
        rounded(RAIL, 245f, 640f, 81f, 47f, 10f)
        val fraction = frame?.let { it.seconds / it.duration }?.coerceIn(0f, 1f) ?: 1f
        fill(NET_LINES, 132f, 647f, 96f, 3f)
        fill(if (fraction < 0.2f) CORAL else LIME, 132f, 647f, 96f * fraction, 3f)
    }

    private fun drawHud(frame: Frame?) {
        batch.projectionMatrix = viewport.camera.combined
        batch.begin()
        val timer = when {
            frame?.goldenGoal == true -> "GOLDEN GOAL"
            frame != null -> clock(ceil(frame.seconds).toInt())
            mode == Mode.GUEST -> "--:--"
            else -> clock(duration)
        }
        drawPlayerLabels(localSlot, frame)
        if (mode == Mode.LOCAL) drawLocalScore(localSlot, frame, timer)
        else {
            val quality = match.linkQuality?.let { " $it" }.orEmpty()
            text(if (match.pingMs == null) "NEARBY MATCH$quality" else "LINK ${match.pingMs} MS$quality", 180f, 698f, 11f, MUTED)
            text("YOU", 74f, 677f, 10f, playerColor(localSlot))
            text("RIVAL", 285f, 677f, 10f, playerColor(1 - localSlot))
            text((frame?.scores?.get(localSlot) ?: 0).toString(), 74f, 654f, 23f, CREAM)
            text((frame?.scores?.get(1 - localSlot) ?: 0).toString(), 285f, 654f, 23f, CREAM)
            text(timer, 180f, 674f, if (frame?.goldenGoal == true) 15f else 28f,
                CREAM, maxWidth = 112f)
            text(if (localSlot == 0) "LIME" else "CORAL", 180f, 60f, 14f, playerColor(localSlot))
        }
        if (frame != null && showBallCountdown(frame)) drawBallCountdown(frame)
        if (frame?.phase == Phase.READY && !match.waiting && !match.paused) {
            text(if (frame.goldenGoal) "GOLDEN GOAL" else "KICKOFF", 180f, 405f, 16f, CREAM)
            text(ceil(frame.phaseTime).toInt().toString(), 180f, 358f, 68f, LIME)
        } else if (frame?.phase == Phase.GOAL && !match.waiting && !match.paused) {
            text("GOAL!", 180f, 360f, 66f, playerColor(frame.lastScorer))
        }
        batch.end()
        if (mode == Mode.LOCAL) {
            batch.projectionMatrix = flippedProjection
            batch.begin()
            drawPlayerLabels(1, frame)
            drawLocalScore(1, frame, timer)
            if (frame != null && showBallCountdown(frame)) drawBallCountdown(frame)
            batch.end()
        }
    }

    private fun showBallCountdown(frame: Frame) =
        frame.phase == Phase.PLAY && frame.ballResetIn > 0 && !match.waiting && !match.paused

    private fun drawBallCountdown(frame: Frame) =
        text("BALL RESET IN ${frame.ballResetIn}", 180f, 424f, 13f, LIME)

    private fun clock(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

    private fun drawLocalScore(slot: Int, frame: Frame?, timer: String) {
        text(timer, 180f, 82f, if (frame?.goldenGoal == true) 14f else 23f, CREAM, maxWidth = 100f)
        val own = frame?.scores?.get(slot) ?: 0
        val other = frame?.scores?.get(1 - slot) ?: 0
        text(own.toString(), 152f, 53f, 22f, playerColor(slot))
        text(other.toString(), 208f, 53f, 22f, playerColor(1 - slot))
        text("-", 180f, 53f, 16f, MUTED)
    }

    private fun drawPlayerLabels(slot: Int, frame: Frame?) {
        val close = frame?.phase == Phase.PLAY && inRange(slot)
        text("MOVE", 78f, 14f, 10f, MUTED)
        text("PAUSE", 190f, 19f, 8.5f, CREAM)
        text("KICK", 282f, 61f, 21f, if (close) INK else playerColor(slot))
        text(if (controls[slot].charge > 0f) "RELEASE TO SHOOT" else "HOLD FOR POWER", 282f, 14f, 10f, MUTED)
    }

    /** A row with a shorter and a longer button around the match length. */
    private class Stepper(val label: String, val shorter: () -> Unit, val longer: () -> Unit)

    private data class Overlay(
        val title: String,
        val caption: String,
        val action: String? = null,
        val primary: (() -> Unit)? = null,
        val alternate: String = "Leave match",
        val secondary: (() -> Unit)? = null,
        val stepper: Stepper? = null,
    ) {
        /** Leaving or declining is drawn in coral so it cannot be mistaken for the main action. */
        val danger: Boolean get() = alternate in DANGEROUS
    }

    private fun lengthLabel(seconds: Int) = when {
        seconds < 120 -> "$seconds s"
        seconds % 60 == 0 -> "${seconds / 60} min"
        else -> "${seconds / 60} min ${seconds % 60} s"
    }

    /** The finished-match screen: offer a rematch, wait for an answer, or answer the opponent's offer. */
    private fun finishedOverlay(frame: Frame): Overlay {
        val named = if (frame.winner == 0) "Lime wins" else "Coral wins"
        val result = if (mode == Mode.LOCAL) named else if (frame.winner == localSlot) "You win" else "Opponent wins"
        val score = "${frame.scores[0]}  -  ${frame.scores[1]}   /   FULL TIME"
        val talk = match.talk ?: return Overlay(result, score, secondary = quit, alternate = "Back to lobby")
        val stepper = Stepper(lengthLabel(talk.seconds), { match.rematchAdjust(-1) }, { match.rematchAdjust(1) })
        val offered = lengthLabel(talk.offered).uppercase()
        return when (talk.stage) {
            RematchTalk.Stage.CHOOSING -> Overlay(
                result, if (talk.declined) "OPPONENT DECLINED   /   $score" else score,
                if (mode == Mode.LOCAL) "Rematch" else "Offer rematch", match::rematchMain,
                "Back to lobby", quit, stepper,
            )
            RematchTalk.Stage.OFFERED -> Overlay(
                "Rematch offered", "WAITING FOR YOUR OPPONENT   /   $offered MATCH",
                "Cancel offer", match::rematchCancel, "Back to lobby", quit,
            )
            RematchTalk.Stage.ACCEPTED -> Overlay(
                "Accepted", "WAITING FOR THE HOST TO START   /   $offered MATCH",
                "Cancel", match::rematchCancel, "Back to lobby", quit,
            )
            RematchTalk.Stage.INCOMING -> Overlay(
                "Rematch?", "YOUR OPPONENT OFFERS $offered   /   CHANGE THE TIME TO COUNTER",
                if (talk.seconds == talk.offered) "Accept" else "Counter offer", match::rematchMain,
                "Decline", match::rematchDecline, stepper,
            )
        }
    }

    private fun overlay(frame: Frame?): Overlay? {
        val link = match.linkState
        return when {
            link?.code != null -> Overlay(link.code, "CHECK THE CODE ON BOTH PHONES", "Code matches",
                { app.main { app.nearby.confirm() } }, "Cancel pairing", { app.main { app.nearby.decline() } })
            link?.status == LinkStatus.CLOSED -> Overlay("Connection ended", link.detail,
                "Back to lobby", quit)
            match.paused -> Overlay("Paused", "THE MATCH WILL RESUME TOGETHER",
                "Resume", { match.setPaused(false) }, secondary = quit)
            link?.status != LinkStatus.CONNECTED && mode != Mode.LOCAL ->
                Overlay("Reconnecting", "KEEP BOTH PHONES NEARBY", secondary = quit)
            match.waiting || frame == null ->
                Overlay("Waiting for opponent", "THE MATCH CLOCK IS PAUSED", secondary = quit)
            frame.phase == Phase.FINISHED -> finishedOverlay(frame)
            else -> null
        }
    }

    private fun drawOverlay(overlay: Overlay) {
        Gdx.gl.glEnable(GL20.GL_BLEND)
        batch.projectionMatrix = viewport.camera.combined
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        fill(VEIL, 0f, 0f, 360f, 720f)
        // A panel with a time stepper grows upward so the buttons stay where they always were.
        val lift = if (overlay.stepper != null) STEPPER_LIFT else 0f
        rounded(NET_LINES, 37f, 224f, 286f, 256f + lift, 18f)
        rounded(HEADER, 39f, 226f, 282f, 252f + lift, 17f)
        rounded(LIME, 154f, 452f + lift, 52f, 4f, 2f)
        if (overlay.action != null) {
            if (overlay.primary != null) rounded(DARK_LIME, 62f, 291f, 236f, 43f, 12f)
            rounded(if (overlay.primary == null) NET_LINES else LIME, 62f, 294f, 236f, 43f, 12f)
        }
        if (overlay.secondary != null) {
            rounded(if (overlay.danger) CORAL else NET_LINES, 62f, 243f, 236f, 43f, 12f)
            rounded(RAIL, 63.5f, 244.5f, 233f, 40f, 11f)
        }
        if (overlay.stepper != null) {
            val height = STEPPER_TOP - STEPPER_BOTTOM
            for (x in listOf(62f, 250f)) {
                rounded(LIME, x, STEPPER_BOTTOM, 48f, height, 10f)
                rounded(RAIL, x + 1.5f, STEPPER_BOTTOM + 1.5f, 45f, height - 3f, 9f)
            }
        }
        shapes.end()
        batch.begin()
        text(overlay.title, 180f, 424f + lift, 42f, CREAM, maxWidth = 244f)
        font.data.setScale(13f / font.capHeightAtUnit())
        font.color = MUTED
        font.draw(batch, overlay.caption, 59f, 380f + lift, 242f, Align.center, true)
        overlay.stepper?.let {
            val middle = (STEPPER_BOTTOM + STEPPER_TOP) / 2
            text("-", 86f, middle, 26f, LIME)
            text(it.label, 180f, middle, 21f, CREAM)
            text("+", 274f, middle, 26f, LIME)
            text("MATCH LENGTH", 180f, STEPPER_TOP + 9f, 8.5f, MUTED)
        }
        overlay.action?.let { text(it, 180f, 316f, 21f, if (overlay.primary == null) CREAM else INK) }
        if (overlay.secondary != null) text(overlay.alternate, 180f, 265f, 19f, if (overlay.danger) CORAL else CREAM)
        batch.end()
    }

    private fun screenX(x: Float) = if (mode == Mode.GUEST) Pitch.WIDTH - x else x
    private fun screenY(y: Float) = if (mode == Mode.GUEST) Pitch.HEIGHT - y else y

    private fun text(value: String, x: Float, y: Float, size: Float, color: Color, maxWidth: Float = Float.POSITIVE_INFINITY) {
        font.data.setScale(size / font.capHeightAtUnit())
        font.color = color
        layout.setText(font, value)
        if (layout.width > maxWidth) {
            font.data.setScale(font.data.scaleX * maxWidth / layout.width)
            layout.setText(font, value)
        }
        font.draw(batch, layout, x - layout.width / 2, y + layout.height / 2)
    }

    private fun BitmapFont.capHeightAtUnit() = capHeight / data.scaleY

    private fun fill(color: Color, x: Float, y: Float, w: Float, h: Float) {
        shapes.color = color
        shapes.rect(x, y, w, h)
    }

    private fun rounded(color: Color, x: Float, y: Float, w: Float, h: Float, radius: Float) {
        fill(color, x + radius, y, w - 2 * radius, h)
        fill(color, x, y + radius, radius, h - 2 * radius)
        fill(color, x + w - radius, y + radius, radius, h - 2 * radius)
        shapes.color = color
        shapes.circle(x + radius, y + radius, radius, 16)
        shapes.circle(x + w - radius, y + radius, radius, 16)
        shapes.circle(x + radius, y + h - radius, radius, 16)
        shapes.circle(x + w - radius, y + h - radius, radius, 16)
    }

    private fun circle(color: Color, x: Float, y: Float, radius: Float) {
        shapes.color = color
        shapes.circle(x, y, radius, 30)
    }

    private fun ring(color: Color, x: Float, y: Float, radius: Float, thickness: Float) {
        for (i in 0 until CIRCLE.size - 1) {
            val a = CIRCLE[i]
            val b = CIRCLE[i + 1]
            line(color, x + a.x * radius, y + a.y * radius,
                x + b.x * radius, y + b.y * radius, thickness)
        }
    }

    private fun line(color: Color, x: Float, y: Float, x2: Float, y2: Float, width: Float) {
        shapes.color = color
        shapes.rectLine(x, y, x2, y2, width)
    }

    private fun playerColor(slot: Int) = if (slot == 0) LIME else CORAL

    private fun FootballApp.main(block: () -> Unit) =
        android.os.Handler(android.os.Looper.getMainLooper()).post { block() }

    private companion object {
        // The match-length stepper sits between the caption and the main button, in the 360 by 720 game space.
        const val STEPPER_BOTTOM = 345f
        const val STEPPER_TOP = 381f
        const val STEPPER_LIFT = 56f
        val DANGEROUS = setOf("Leave match", "Decline", "Cancel pairing")
        val CIRCLE = Array(33) { segment ->
            val angle = segment * PI.toFloat() / 16
            Vector2(cos(angle), sin(angle))
        }
        val BACK = Color.valueOf("101321")
        val HEADER = Color.valueOf("1B2034")
        val INK = Color.valueOf("121524")
        val RAIL = Color.valueOf("303650")
        val GRASS = Color.valueOf("244D51")
        val STRIPE = Color.valueOf("2A575A")
        val MARK = Color.valueOf("AFD8CE")
        val SOFT_MARK = Color.valueOf("79B2AE")
        val NET = Color.valueOf("171B2C")
        val NET_LINES = Color.valueOf("535E82")
        val CREAM = Color.valueOf("F8F8E7")
        val MUTED = Color.valueOf("BAC1DA")
        val LIME = Color.valueOf("D6FA73")
        val CORAL = Color.valueOf("FF957C")
        val DARK_LIME = Color.valueOf("668D36")
        val DARK_CORAL = Color.valueOf("AB4F4A")
        val SHADOW = Color(0.02f, 0.08f, 0.05f, 0.65f)
        val VEIL = Color(0.04f, 0.08f, 0.06f, 0.82f)
    }
}
