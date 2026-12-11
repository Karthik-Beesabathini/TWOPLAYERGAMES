package studio.touchline.football

import android.os.SystemClock
import com.google.android.gms.nearby.connection.BandwidthInfo
import java.util.UUID
import studio.touchline.core.Controls
import studio.touchline.core.FootballMatch
import studio.touchline.core.Frame
import studio.touchline.core.GuestPrediction
import studio.touchline.core.Impact
import studio.touchline.core.MatchMessage
import studio.touchline.core.Phase
import studio.touchline.core.Pitch
import studio.touchline.core.RematchTalk
import studio.touchline.core.SendCadence

/** Owns one scene's match state. Only the render thread calls this class. */
class MatchController(private val mode: Mode, private val app: FootballApp, private var duration: Int) {
    private val link = if (mode == Mode.LOCAL) null else app.nearby
    private var match = if (mode == Mode.GUEST) null else newMatch()
    private val trace = app.latencyTrace
    private val prediction = if (mode == Mode.GUEST) {
        GuestPrediction(if (app.options.value.smoothing) GuestPrediction.SMOOTH_BALL_LEAD else GuestPrediction.PLAIN_BALL_LEAD)
    } else null
    private var guestFrame: Frame? = null
    private var reconciledFrame: Frame? = null
    private var preview: Impact? = null
    private val inputs = Array(2) { Controls() }
    private var talkMatch: String? = null
    private var resendIn = 0f
    private var accumulator = 0f
    private val sendCadence = SendCadence(if (mode == Mode.HOST) 36_000_000L else 32_000_000L)
    private var lastSentMoving = false
    private var silence = Float.POSITIVE_INFINITY
    private var remoteAway = false
    private var previousLink = LinkStatus.IDLE
    private var savedId: String? = null
    private var receivedGuestTick = 0
    private var appliedGuestTick = 0
    private var lastSentKick = 0
    private var lastSentEvent = 0
    private var nextPingAt = 0L
    private var pendingPing = 0L

    var pingMs: Int? = null
        private set
    var paused = false
        private set
    var frame: Frame? = match?.frame()
        private set
    val linkState get() = link?.state?.value
    /** Nearby's bandwidth class for the link: LOW is Bluetooth-class, HIGH is Wi-Fi-class. */
    val linkQuality get() = when (link?.bandwidthQuality) {
        BandwidthInfo.Quality.LOW -> "LOW"
        BandwidthInfo.Quality.MEDIUM -> "MID"
        BandwidthInfo.Quality.HIGH -> "HIGH"
        else -> null
    }
    /** The rematch conversation, present only while the finished-match screen is up. */
    var talk: RematchTalk? = null
        private set
    val predictedPlayer get() = prediction?.player
    val predictedBall get() = prediction?.ball
    val waiting get() = mode != Mode.LOCAL &&
        (linkState?.status != LinkStatus.CONNECTED || remoteAway || silence > 1.25f || guestFrame?.away == true)

    fun update(delta: Float, localInputs: Array<Controls>) {
        val status = linkState?.status ?: LinkStatus.IDLE
        if (status != previousLink) {
            silence = Float.POSITIVE_INFINITY
            remoteAway = false
            sendCadence.reset()
            pendingPing = 0
            nextPingAt = 0
            pingMs = null
            previousLink = status
        }
        silence += delta
        while (true) consume(link?.receive() ?: break)
        var sendControls = localInputs[1]
        val simulator = match
        if (simulator != null) {
            inputs[0] = localInputs[0]
            if (mode == Mode.LOCAL) inputs[1] = localInputs[1]
            if (!paused && !waiting) {
                simulator.input(0, inputs[0])
                simulator.input(1, inputs[1])
                advance(delta) {
                    if (mode == Mode.HOST && frame?.phase == Phase.PLAY) {
                        appliedGuestTick = maxOf(appliedGuestTick + 1, receivedGuestTick)
                            .coerceAtMost(receivedGuestTick + 10)
                    }
                    simulator.advance()
                }
            } else {
                accumulator = 0f
            }
            frame = simulator.frame(away = paused || waiting, guestTick = appliedGuestTick)
        } else {
            frame = guestFrame
            val remote = guestFrame
            if (remote != null && prediction != null) {
                val play = !paused && !waiting && remote.phase == Phase.PLAY
                if (remote !== reconciledFrame) {
                    val isNew = reconciledFrame?.matchId != remote.matchId
                    val priorPlayer = if (trace != null && play && !isNew) prediction.player else null
                    val priorBall = if (trace != null && play && !isNew) prediction.ball else null
                    prediction.accept(remote, play)
                    if (priorPlayer != null) prediction.player?.let {
                        trace?.record("player_correction_milliunits",
                            (kotlin.math.hypot(it.x - priorPlayer.x, it.y - priorPlayer.y) * 1000).toLong(), remote.tick)
                    }
                    if (priorBall != null) prediction.ball?.let {
                        trace?.record("ball_correction_milliunits",
                            (kotlin.math.hypot(it.x - priorBall.x, it.y - priorBall.y) * 1000).toLong(), remote.tick)
                    }
                    reconciledFrame = remote
                    if (isNew) {
                        lastSentKick = 0
                        sendCadence.reset()
                        lastSentMoving = false
                        // The touch pad's kick counter is only cleared later in this same frame. Sending it now would
                        // hand the host a high count that every later input, restarting from zero, would fall below,
                        // so the host would ignore the guest and both phones would sit paused.
                        sendControls = Controls()
                    }
                }
                if (play) {
                    advance(delta) {
                        prediction.advance(localInputs[1], remote.players[0])?.let { preview = it }
                    }
                } else {
                    accumulator = 0f
                    prediction.stop(remote)
                    preview = null
                }
            }
        }

        val current = frame
        updateTalk(current, delta)
        if (status == LinkStatus.CONNECTED && current != null) sendUpdate(current, sendControls)
        if (current?.phase == Phase.FINISHED && savedId != current.matchId) {
            savedId = current.matchId
            app.save(current, mode)
        }
    }

    fun takePreview(): Impact? = preview.also { preview = null }

    fun setPaused(value: Boolean) {
        if (paused == value) return
        paused = value
        if (mode != Mode.LOCAL) link?.send(MatchMessage.Presence(value))
    }

    /** The big button on the finished-match screen: offer, accept or counter, depending on where the talk stands. */
    fun rematchMain() {
        val current = talk ?: return
        if (waiting) return
        if (mode == Mode.LOCAL) resetMatch(current.seconds) else perform(current.primary())
    }

    fun rematchDecline() {
        val current = talk ?: return
        if (!waiting) perform(current.decline())
    }

    fun rematchCancel() {
        val current = talk ?: return
        if (!waiting) perform(current.cancel())
    }

    fun rematchAdjust(direction: Int) {
        talk?.adjust(direction)
    }

    private fun perform(step: RematchTalk.Step) {
        step.send?.let { link?.send(it) }
        step.start?.let { resetMatch(it) }
    }

    /** Opens the conversation when a match finishes, drops it when a new one starts, and repeats a pending message. */
    private fun updateTalk(current: Frame?, delta: Float) {
        if (current?.phase != Phase.FINISHED) {
            talk = null
            talkMatch = null
            return
        }
        if (talkMatch != current.matchId) {
            talkMatch = current.matchId
            talk = RematchTalk(mode != Mode.GUEST, current.matchId, current.duration)
            resendIn = 0f
        }
        resendIn -= delta
        if (resendIn <= 0f) {
            resendIn = 0.5f
            if (!waiting) talk?.resend()?.let { link?.send(it) }
        }
    }

    private inline fun advance(delta: Float, step: () -> Unit) {
        accumulator += delta
        while (accumulator >= Pitch.STEP) {
            step()
            accumulator -= Pitch.STEP
        }
    }

    private fun sendUpdate(current: Frame, controls: Controls) {
        val now = System.nanoTime()
        val clock = SystemClock.elapsedRealtime()
        if (clock >= nextPingAt) {
            pendingPing = clock
            nextPingAt = clock + 1_750L
            link?.send(MatchMessage.Ping(clock))
        }
        if (mode == Mode.HOST) {
            val event = current.events.lastOrNull()?.id ?: 0
            if (sendCadence.due(now, urgent = event != lastSentEvent)) {
                lastSentEvent = event
                link?.sendRealtime(MatchMessage.Snapshot(current))
            }
            return
        }
        val active = !paused && !waiting && current.phase == Phase.PLAY
        val moving = active && (kotlin.math.abs(controls.x) > 0.08f || kotlin.math.abs(controls.y) > 0.08f)
        val urgentKick = controls.kick > lastSentKick && active
        if (sendCadence.due(now, urgent = urgentKick || lastSentMoving != moving)) {
            lastSentMoving = moving
            lastSentKick = controls.kick
            val input = MatchMessage.Input(current.matchId,
                if (paused || waiting) controls.neutral() else controls, paused, prediction?.tick ?: 0)
            if (urgentKick) link?.send(input) else link?.sendRealtime(input)
        }
    }

    private fun consume(message: MatchMessage) {
        when (message) {
            is MatchMessage.Input -> if (mode == Mode.HOST && message.matchId == match?.id &&
                message.clientTick >= receivedGuestTick && message.value.kick >= inputs[1].kick) {
                inputs[1] = message.value
                receivedGuestTick = message.clientTick
                remoteAway = message.away
                silence = 0f
            }
            is MatchMessage.Snapshot -> if (mode == Mode.GUEST) {
                val old = guestFrame
                if (old == null || old.matchId != message.frame.matchId || message.frame.tick >= old.tick) {
                    guestFrame = message.frame
                    silence = 0f
                }
            }
            // A message that beats this phone's own finished-match screen is dropped; the sender repeats it.
            is MatchMessage.RematchOffer, is MatchMessage.RematchReply, is MatchMessage.RematchCancel ->
                talk?.receive(message)?.let(::perform)
            is MatchMessage.Presence -> {
                remoteAway = message.away
                inputs[1] = inputs[1].neutral()
            }
            is MatchMessage.Ping -> link?.send(MatchMessage.Pong(message.nonce))
            is MatchMessage.Pong -> if (message.nonce == pendingPing) {
                val raw = SystemClock.elapsedRealtime() - pendingPing
                trace?.record("application_rtt_ns", raw * 1_000_000)
                val measured = raw.coerceIn(1, 2000).toInt()
                pingMs = pingMs?.let { (it * 2 + measured) / 3 } ?: measured
            }
            is MatchMessage.Hello, MatchMessage.Leave,
            is MatchMessage.FourMove, is MatchMessage.FourState, MatchMessage.FourSync,
            is MatchMessage.TurnMove, is MatchMessage.TurnState, MatchMessage.TurnSync -> Unit
        }
    }

    private fun resetMatch(seconds: Int = duration) {
        duration = seconds
        talk = null
        talkMatch = null
        accumulator = 0f
        receivedGuestTick = 0
        appliedGuestTick = 0
        lastSentEvent = 0
        sendCadence.reset()
        inputs.fill(Controls())
        match = newMatch()
        frame = match?.frame()
    }

    private fun newMatch() = FootballMatch(UUID.randomUUID().toString(), duration.toFloat())
}
