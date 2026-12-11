package studio.touchline.football

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.BandwidthInfo
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import studio.touchline.core.DotsAndBoxes
import studio.touchline.core.MatchMessage
import studio.touchline.core.MatchProtocol
import studio.touchline.core.Reversi
import studio.touchline.core.TicTacToe
import studio.touchline.core.TurnRules

enum class Mode { LOCAL, HOST, GUEST }

enum class Game(
    val title: String,
    val room: String? = null,
    val service: String? = null,
    /** Set for the turn-based games that share [TurnSession] and [TurnActivity]. */
    val rules: TurnRules? = null,
) {
    FOOTBALL("Street Football", "Pitch", "studio.touchline.football.match"),
    FOUR("Four in a Row", "Board", "studio.touchline.four.match"),
    TICTACTOE("Tic-Tac-Toe", "Grid", "studio.touchline.tictactoe.match", TicTacToe),
    DOTS("Dots and Boxes", "Boxes", "studio.touchline.dots.match", DotsAndBoxes),
    REVERSI("Reversi", "Discs", "studio.touchline.reversi.match", Reversi),
    COURIER("Pulse Courier");

    val supportsNearby: Boolean get() = service != null

    /** Board games deliver their messages through [NearbyLink.boardMessages] instead of a render loop. */
    val isBoardGame: Boolean get() = this != FOOTBALL && supportsNearby
}
enum class LinkStatus { IDLE, LOOKING, REQUESTING, VERIFY, CONNECTED, RECOVERING, CLOSED }

data class NearbyRoom(val id: String, val label: String)
data class LinkState(
    val status: LinkStatus = LinkStatus.IDLE,
    val mode: Mode = Mode.HOST,
    val name: String = "",
    val rooms: List<NearbyRoom> = emptyList(),
    val code: String? = null,
    val detail: String = "",
    val recovering: Boolean = false,
)

class NearbyLink(private val context: Context) {
    private val client by lazy { Nearby.getConnectionsClient(context) }
    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(LinkState())
    val state = mutableState.asStateFlow()
    private val incoming = ArrayBlockingQueue<MatchMessage>(128)
    private val mutableMessages = MutableStateFlow(0)
    internal val boardMessages = mutableMessages.asStateFlow()
    private var game = Game.FOOTBALL
    private val rooms = linkedMapOf<String, String>()
    private var localToken = ""
    private var peerToken: String? = null
    private var selectedName: String? = null
    private var endpoint: String? = null
    @Volatile private var generation = 0
    private data class QueuedFrame(
        val generation: Int, val bytes: ByteArray, val queuedAt: Long, val sequence: Int,
    )
    private val pendingFrame = AtomicReference<QueuedFrame?>()
    private var inFlightId: Long? = null
    private val flushFrame = Runnable { flushRealtime() }
    private var inFlightAt = 0L
    /** Last [BandwidthInfo.Quality] Nearby reported for the active link; LOW is Bluetooth-class. */
    @Volatile var bandwidthQuality: Int? = null
        private set
    private val trace get() = (context as FootballApp).latencyTrace
    private val frameTimeout = Runnable {
        inFlightId?.let {
            trace?.record("send_callback_timeout", 1)
            finishTransfer(it)
        }
    }

    internal fun recordBandwidth(trace: LatencyTrace) {
        bandwidthQuality?.let { trace.record("nearby_bandwidth_quality", it.toLong()) }
    }
    private var recoveringUntil = 0L
    private var transportReady = false
    private var pendingHello: MatchMessage.Hello? = null
    private var radioActive = false
    private val deadline = Runnable {
        if (recoveringUntil != 0L) closeWith("Connection lost. Return to the lobby to play again.")
    }

    fun available() = GoogleApiAvailability.getInstance()
        .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    fun open(mode: Mode, game: Game = Game.FOOTBALL) {
        check(mode != Mode.LOCAL && game.supportsNearby)
        reset()
        localToken = UUID.randomUUID().toString()
        this.game = game
        val name = "${game.room} " + localToken.take(4).uppercase()
        mutableState.value = LinkState(LinkStatus.LOOKING, mode, name)
        if (!available()) {
            closeWith("Two-phone play requires Google Play services on both phones.")
            return
        }
        startSearch()
    }

    fun join(room: NearbyRoom) {
        if (state.value.mode != Mode.GUEST || endpoint != null || room.id !in rooms) return
        selectedName = room.label
        endpoint = room.id
        mutableState.value = state.value.copy(status = LinkStatus.REQUESTING, detail = "Waiting for the host.")
        val attempt = generation
        client.requestConnection(state.value.name, room.id, lifecycle(attempt), connectionOptions)
            .addOnFailureListener { if (attempt == generation) pairingFailed("Could not reach this match.") }
    }

    fun confirm() {
        val id = endpoint ?: return
        if (state.value.code == null) return
        val attempt = generation
        mutableState.value = state.value.copy(code = null, detail = "Waiting for the other player.")
        client.acceptConnection(id, payloads(attempt)).addOnFailureListener {
            if (attempt == generation) pairingFailed("Could not confirm the connection.")
        }
    }

    fun decline() {
        val id = endpoint ?: return
        client.rejectConnection(id)
        pairingFailed("Pairing declined.")
    }

    fun receive(): MatchMessage? = incoming.poll()

    fun send(message: MatchMessage) {
        val attempt = generation
        val capture = trace
        val queuedAt = if (capture != null) System.nanoTime() else 0L
        val bytes = MatchProtocol.encode(message)
        main.post {
            val id = endpoint ?: return@post
            if (generation == attempt && state.value.status == LinkStatus.CONNECTED) {
                if (message is MatchMessage.Input) {
                    capture?.elapsed("urgent_input_queue_ns", queuedAt, message.value.kick)
                }
                client.sendPayload(id, Payload.fromBytes(bytes))
            }
        }
    }

    /** Keep one transfer in flight and one replaceable update during congestion. */
    fun sendRealtime(message: MatchMessage) {
        if (state.value.status != LinkStatus.CONNECTED) return
        val capture = trace
        val queuedAt = if (capture != null) System.nanoTime() else 0L
        val sequence = LatencyTrace.sequence(message)
        val frame = QueuedFrame(generation, MatchProtocol.encode(message), queuedAt, sequence)
        capture?.elapsed("encode_ns", queuedAt, sequence)
        if (pendingFrame.getAndSet(frame) == null) main.post(flushFrame)
        else capture?.record("pending_replaced", 1, sequence)
    }

    private fun flushRealtime() {
        if (inFlightId != null) return
        val id = endpoint ?: return
        val frame = pendingFrame.getAndSet(null) ?: return
        if (state.value.status != LinkStatus.CONNECTED || frame.generation != generation) return
        val payload = Payload.fromBytes(frame.bytes)
        inFlightId = payload.id
        inFlightAt = if (frame.queuedAt != 0L) System.nanoTime() else 0L
        trace?.elapsed("realtime_send_queue_ns", frame.queuedAt, frame.sequence, inFlightAt)
        client.sendPayload(id, payload).addOnFailureListener { finishTransfer(payload.id) }
        // Releases the slot on SDK/device combinations that miss a terminal callback.
        main.postDelayed(frameTimeout, 240L)
    }

    private fun finishTransfer(id: Long) {
        if (inFlightId != id) return
        main.removeCallbacks(frameTimeout)
        trace?.elapsed("send_slot_hold_ns", inFlightAt)
        inFlightId = null
        flushRealtime()
    }

    private fun clearRealtime() {
        pendingFrame.set(null)
        inFlightId = null
        main.removeCallbacks(flushFrame)
        main.removeCallbacks(frameTimeout)
    }

    fun leave() {
        // A lobby exit is also visible via Nearby's disconnection callback.
        // Send Leave first when an endpoint is still active.
        val id = endpoint
        if (id != null && state.value.status == LinkStatus.CONNECTED) {
            sendTo(id, MatchMessage.Leave)
        }
        reset()
        mutableState.value = LinkState()
    }

    private fun startSearch() {
        val attempt = ++generation
        rooms.clear()
        radioActive = true
        mutableState.value = state.value.copy(
            status = if (recoveringUntil != 0L) LinkStatus.RECOVERING else LinkStatus.LOOKING,
            code = null,
            rooms = emptyList(),
            recovering = recoveringUntil != 0L,
            detail = if (recoveringUntil != 0L) "Looking for the same player." else "",
        )
        val service = checkNotNull(game.service)
        if (state.value.mode == Mode.HOST) {
            client.startAdvertising(
                state.value.name, service, lifecycle(attempt),
                AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT)
                    .setConnectionType(ConnectionType.DISRUPTIVE).build(),
            ).addOnFailureListener { if (generation == attempt) searchFailed(it) }
        } else {
            client.startDiscovery(
                service, object : EndpointDiscoveryCallback() {
                    override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) = onMain(attempt) {
                        if (endpoint != null || info.serviceId != service) return@onMain
                        rooms[id] = info.endpointName.take(40)
                        publishRooms()
                        if (recoveringUntil != 0L && selectedName == rooms[id]) {
                            join(NearbyRoom(id, rooms.getValue(id)))
                        }
                    }

                    override fun onEndpointLost(id: String) = onMain(attempt) {
                        rooms.remove(id)
                        publishRooms()
                    }
                }, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build(),
            ).addOnFailureListener { if (generation == attempt) searchFailed(it) }
        }
    }

    private fun lifecycle(attempt: Int) = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) = onMain(attempt) {
            if (endpoint != null && endpoint != id) {
                client.rejectConnection(id)
                return@onMain
            }
            endpoint = id
            mutableState.value = state.value.copy(
                status = LinkStatus.VERIFY,
                code = info.authenticationDigits,
                detail = "Only accept if the code matches on both phones.",
            )
        }

        override fun onConnectionResult(id: String, result: ConnectionResolution) = onMain(attempt) {
            if (id != endpoint) return@onMain
            if (!result.status.isSuccess) {
                pairingFailed("Connection failed. Try pairing again.")
                return@onMain
            }
            transportReady = true
            client.stopAdvertising()
            client.stopDiscovery()
            directHello(id)
            pendingHello?.let { finishHandshake(id, it) }
        }

        override fun onBandwidthChanged(id: String, bandwidthInfo: BandwidthInfo) = onMain(attempt) {
            if (id == endpoint) {
                bandwidthQuality = bandwidthInfo.quality
                trace?.record("nearby_bandwidth_quality", bandwidthInfo.quality.toLong())
            }
        }

        override fun onDisconnected(id: String) = onMain(attempt) {
            if (id != endpoint) return@onMain
            if (peerToken != null) recover() else pairingFailed("The other phone disconnected.")
        }
    }

    private fun payloads(attempt: Int) = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            val capture = trace
            val arrived = if (capture != null) System.nanoTime() else 0L
            onMain(attempt) { handlePayload(id, payload, capture, arrived) }
        }

        private fun handlePayload(id: String, payload: Payload, capture: LatencyTrace?, arrived: Long) {
            if (endpoint != id) return
            val decodeStart = if (capture != null) System.nanoTime() else 0L
            val message = payload.asBytes()?.let(MatchProtocol::decode) ?: return
            if (message is MatchMessage.Input || message is MatchMessage.Snapshot) {
                capture?.elapsed("receive_dispatch_ns", arrived, LatencyTrace.sequence(message), decodeStart)
                capture?.elapsed("decode_ns", decodeStart, LatencyTrace.sequence(message))
            }
            if (message is MatchMessage.Hello) {
                if (transportReady) finishHandshake(id, message) else pendingHello = message
                return
            }
            if (state.value.status != LinkStatus.CONNECTED) return
            if (capture != null && message is MatchMessage.Snapshot) capture.snapshotArrived(message.frame.tick, arrived)
            if (message == MatchMessage.Leave) {
                closeWith("The other player left the match.")
            } else {
                if (!incoming.offer(message)) {
                    incoming.poll()
                    incoming.offer(message)
                }
                if (game.isBoardGame) mutableMessages.value++
            }
        }

        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) = onMain(attempt) {
            if (id == endpoint && update.status != PayloadTransferUpdate.Status.IN_PROGRESS) {
                finishTransfer(update.payloadId)
            }
        }
    }

    private fun directHello(id: String) {
        sendTo(id, MatchMessage.Hello(MatchProtocol.VERSION, localToken)).addOnFailureListener {
            if (id == endpoint && state.value.status != LinkStatus.CONNECTED) {
                pairingFailed("Could not start the match. Pair again.")
            }
        }
    }

    private fun finishHandshake(id: String, hello: MatchMessage.Hello) {
        if (id != endpoint) return
        if (hello.version != MatchProtocol.VERSION) {
            closeWith("Both phones need the same version of ${game.title}.")
            return
        }
        if (peerToken != null && peerToken != hello.token) {
            pairingFailed("This is a different player. Looking for your original match.")
            return
        }
        peerToken = hello.token
        recoveringUntil = 0
        main.removeCallbacks(deadline)
        mutableState.value = state.value.copy(
            status = LinkStatus.CONNECTED, code = null, rooms = emptyList(), detail = "", recovering = false,
        )
    }

    private fun sendTo(id: String, message: MatchMessage) =
        client.sendPayload(id, Payload.fromBytes(MatchProtocol.encode(message)))

    private fun publishRooms() {
        mutableState.value = state.value.copy(rooms = rooms.map { NearbyRoom(it.key, it.value) })
    }

    private fun searchFailed(error: Exception) {
        Log.w("TouchlineNearby", "Nearby discovery or advertising failed (status ${(error as? ApiException)?.statusCode}).")
        if (recoveringUntil != 0L) retrySoon()
        else closeWith("Nearby could not start. Turn on Bluetooth and Wi-Fi, then try again.")
    }

    private fun pairingFailed(detail: String) {
        endpoint?.let(client::disconnectFromEndpoint)
        endpoint = null
        pendingHello = null
        transportReady = false
        if (recoveringUntil != 0L) retrySoon() else closeWith(detail)
    }

    private fun recover() {
        if (recoveringUntil == 0L) {
            recoveringUntil = SystemClock.elapsedRealtime() + 30_000L
            main.postDelayed(deadline, 30_000L)
        }
        incoming.clear()
        endpoint = null
        pendingHello = null
        transportReady = false
        retrySoon()
    }

    private fun retrySoon() {
        val attempt = ++generation
        clearRealtime()
        client.stopAdvertising()
        client.stopDiscovery()
        mutableState.value = state.value.copy(
            status = LinkStatus.RECOVERING, code = null, recovering = true,
            detail = "Looking for your opponent. The match is paused.",
        )
        main.postDelayed({
            if (attempt == generation && recoveringUntil > SystemClock.elapsedRealtime()) startSearch()
        }, 650L)
    }

    private fun closeWith(detail: String) {
        val previous = state.value
        reset()
        mutableState.value = previous.copy(
            status = LinkStatus.CLOSED, code = null, rooms = emptyList(), detail = detail, recovering = false,
        )
    }

    private fun reset() {
        generation++
        clearRealtime()
        bandwidthQuality = null
        main.removeCallbacks(deadline)
        if (radioActive) {
            client.stopAdvertising()
            client.stopDiscovery()
            client.stopAllEndpoints()
        }
        radioActive = false
        endpoint = null
        peerToken = null
        selectedName = null
        recoveringUntil = 0
        pendingHello = null
        transportReady = false
        rooms.clear()
        incoming.clear()
    }

    private fun onMain(attempt: Int, block: () -> Unit) {
        main.post { if (attempt == generation) block() }
    }

    private companion object {
        /**
         * The default BALANCED type only changes Wi-Fi or Bluetooth state "if necessary", which can leave a match on
         * Bluetooth. DISRUPTIVE lets Nearby move to a faster medium and may drop the phone's internet connection,
         * which is acceptable for an offline two-phone match. See docs/NETWORKING.md.
         */
        val connectionOptions: ConnectionOptions = ConnectionOptions.Builder()
            .setConnectionType(ConnectionType.DISRUPTIVE).build()
    }
}
