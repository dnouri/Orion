package com.stellarorion.strategy.network

import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.order.Reason
import com.stellarorion.strategy.domain.view.GuestSeat
import com.stellarorion.strategy.domain.view.MyDecision
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.domain.view.SeatView
import com.stellarorion.strategy.network.relay.RelayClient
import com.stellarorion.strategy.network.relay.RelayEvent
import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.PacketStream
import com.stellarorion.strategy.network.transport.Preface
import com.stellarorion.strategy.network.transport.PrivateTls
import com.stellarorion.strategy.network.transport.TlsIdentity
import com.stellarorion.strategy.network.transport.abort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.EnumMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

private const val DIRECT_SOCKET_LIMIT = 8
private const val DIRECT_PREAUTH_LIMIT = 4
private const val OFFER_LIFETIME_MILLIS = 10 * 60 * 1000L
private const val APPROVAL_LIFETIME_MILLIS = 60 * 1000L
private const val HEARTBEAT_MILLIS = 20 * 1000L
private const val IDLE_MILLIS = 75 * 1000

internal class HostSession internal constructor(
    private val route: HostRoute,
    private val label: String,
    private val profile: PlayerProfile,
    generation: Long
) : SessionOwner(generation, TableScreen.Connecting) {
    private sealed interface Chair {
        data object Vacant : Chair
        data class Offered(val digest: ByteArray, val expiry: Long, val generation: Long) : Chair
        data class Pending(val application: TableApplication, val connection: Connection) : Chair
        data class Bound(val connection: Connection, val profile: PlayerProfile, val binding: HostBinding) : Chair
    }

    private inner class Connection(val link: HostLink) {
        val id = link.id
        val direct = link as? DirectLink
        @Volatile
        var phase = GuestPhase.PREAUTH
    }

    private val ledger = HostLedger()
    private val random = SecureRandom()
    private val chairs = EnumMap<GuestSeat, Chair>(GuestSeat::class.java)
    private val connections = ConcurrentHashMap<Long, Connection>()
    private val hostBinding = HostBinding(Seat.HOST)
    private val mutableApplications = MutableStateFlow<List<TableApplication>>(emptyList())
    val applications: StateFlow<List<TableApplication>> = mutableApplications.asStateFlow()
    private val ids = AtomicLong()
    private var nextApplicationId = 1L
    private var nextOfferGeneration = 1L
    private var started = false
    private var startedSeats = emptySet<GuestSeat>()
    private var identity: TlsIdentity? = null
    private var listener: SSLServerSocket? = null
    private var acceptor: Thread? = null
    private var relay: RelayClient? = null
    private var relayRoomId: ByteArray? = null
    private var relayRoomKey: ByteArray? = null
    private val networkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workers = ThreadPoolExecutor(
        12, 12, 30, TimeUnit.SECONDS, ArrayBlockingQueue(32)
    ).apply { allowCoreThreadTimeOut(true) }
    private val writerScope = CoroutineScope(SupervisorJob() + workers.asCoroutineDispatcher())
    private val socketLock = Any()
    private val directSockets = mutableMapOf<Long, SSLSocket>()
    private val directPreauth = mutableSetOf<Long>()

    lateinit var localEndpoint: InetSocketAddress
        private set

    init {
        GuestSeat.entries.forEach { chairs[it] = Chair.Vacant }
    }

    suspend fun open(): HostSession = withContext(Dispatchers.IO) {
        try {
            when (val current = route) {
                is HostRoute.Direct -> openDirect(current)
                is HostRoute.Relayed -> openRelay(current)
            }
            call {
                mutableScreen.value = lobbyScreen()
            }
            schedule(HEARTBEAT_MILLIS, lifecycle = true, event = ::heartbeat)
            this@HostSession
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun openDirect(route: HostRoute.Direct) {
        val generated = TlsIdentity.generate()
        identity = generated
        val server = PrivateTls.listen(PrivateTls.serverContext(generated), route.bind, backlog = 16)
        listener = server
        localEndpoint = server.localSocketAddress as InetSocketAddress
        acceptor = Thread({ acceptDirect(server) }, "orion-table-accept").apply {
            isDaemon = true
            start()
        }
    }

    private suspend fun openRelay(route: HostRoute.Relayed) {
        localEndpoint = route.address
        val roomId = ByteArray(16).also(random::nextBytes)
        val roomKey = ByteArray(32).also(random::nextBytes)
        relayRoomId = roomId
        relayRoomKey = roomKey
        val credential = route.creatorCredential.copyOf()
        try {
            relay = RelayClient.connectOwner(
                route.address,
                route.pin,
                roomId,
                roomKey,
                credential,
                networkScope,
                timer,
                ::onRelayEvent
            )
        } finally {
            credential.fill(0)
            route.creatorCredential.fill(0)
        }
    }

    private fun acceptDirect(server: SSLServerSocket) {
        while (live && !server.isClosed) {
            val socket = try {
                server.accept() as SSLSocket
            } catch (_: IOException) {
                return
            }
            val id = ids.incrementAndGet()
            val admitted = synchronized(socketLock) {
                if (!live || directSockets.size >= DIRECT_SOCKET_LIMIT || directPreauth.size >= DIRECT_PREAUTH_LIMIT) {
                    false
                } else {
                    directSockets[id] = socket
                    directPreauth += id
                    true
                }
            }
            if (!admitted) {
                socket.abort()
                continue
            }
            try {
                workers.execute { prepareDirect(id, socket) }
            } catch (_: RejectedExecutionException) {
                forgetSocket(id, socket)
            }
        }
    }

    private fun prepareDirect(id: Long, socket: SSLSocket) {
        try {
            PrivateTls.handshake(socket, timer)
            val stream = PacketStream(socket, Preface.GAME, timer)
            val link = DirectLink(id, socket, stream, writerScope) {
                releaseDirect(id)
                enqueueLifecycle { depart(id) }
            }
            if (!enqueue {
                    if (connections.containsKey(id)) return@enqueue
                    val connection = Connection(link)
                    connections[id] = connection
                    startDirectReader(connection, link)
                }
            ) {
                link.close()
            }
        } catch (_: Exception) {
            forgetSocket(id, socket)
        }
    }

    private fun startDirectReader(connection: Connection, link: DirectLink) {
        try {
            workers.execute {
                try {
                    while (live) {
                        val packet = link.stream.read(
                            idleTimeoutMs = if (connection.phase == GuestPhase.PREAUTH) 5_000 else IDLE_MILLIS
                        ) { kind, route -> TableWire.guestLimit(kind, route, connection.phase, direct = true) }
                        val frame = TableWire.decodeGuest(packet, connection.phase, direct = true)
                        if (!enqueue { onGuestFrame(connection, frame) }) {
                            link.close()
                            break
                        }
                        if (frame is GuestFrame.Present) break
                    }
                } catch (_: Exception) {
                    link.close()
                }
            }
        } catch (_: RejectedExecutionException) {
            link.close()
        }
    }

    private fun releaseDirect(id: Long) {
        synchronized(socketLock) {
            directSockets.remove(id)
            directPreauth.remove(id)
        }
    }

    private fun forgetSocket(id: Long, socket: SSLSocket) {
        releaseDirect(id)
        socket.abort()
        enqueueLifecycle { depart(id) }
    }

    private fun onRelayEvent(event: RelayEvent) {
        when (event) {
            is RelayEvent.PeerUp -> enqueueLifecycle { registerRelayPeer(event.peerId) }
            is RelayEvent.PeerDown -> enqueueLifecycle { depart(event.peerId) }
            RelayEvent.Closed -> close()
            is RelayEvent.Game -> {
                if (!enqueue {
                        val connection = connections[event.sourcePeerId] ?: return@enqueue
                        onRelayGame(connection, event)
                    }
                ) {
                    enqueueLifecycle {
                        connections[event.sourcePeerId]?.let { drop(it, notify = true) }
                    }
                }
            }
        }
    }

    private fun registerRelayPeer(peerId: Long) {
        val client = relay ?: return
        if (connections.containsKey(peerId)) {
            close()
            return
        }
        val reference = AtomicReference<Connection?>()
        val link = RelayHostLink(peerId, client) {
            reference.get()?.let { expected -> enqueueLifecycle { depart(expected) } }
        }
        val connection = Connection(link)
        reference.set(connection)
        if (connections.size >= GuestSeat.entries.size) {
            link.offer(TableWire.host(HostFrame.Closed()))
            link.close()
            return
        }
        connections[peerId] = connection
        schedule(5_000, lifecycle = true) {
            if (connections[peerId] === connection && connection.phase == GuestPhase.PREAUTH) {
                drop(connection, notify = true)
            }
        }
    }

    private suspend fun onRelayGame(connection: Connection, event: RelayEvent.Game) {
        if (connections[connection.id] !== connection || !connection.link.isOpen) return
        try {
            val packet = Packet(event.kind, event.body, event.sourcePeerId)
            val frame = TableWire.decodeGuest(packet, connection.phase, direct = false)
            onGuestFrame(connection, frame)
        } catch (_: Exception) {
            drop(connection, notify = true)
        }
    }

    private suspend fun onGuestFrame(connection: Connection, frame: GuestFrame) {
        if (connections[connection.id] !== connection || !connection.link.isOpen) return
        try {
            when (frame) {
                is GuestFrame.Present -> present(connection, frame)
                is GuestFrame.Submit -> {
                    val binding = boundBinding(connection) ?: throw ProtocolException("Submission without admission")
                    submit(binding, frame)
                }
                is GuestFrame.Chat -> {
                    val bound = boundChair(connection) ?: throw ProtocolException("Chat without admission")
                    if (!bound.binding.chats.take()) return
                    broadcastChat(TableChat(bound.binding.seat, bound.profile.name, frame.text))
                }
                is GuestFrame.Pong -> Unit
            }
        } catch (_: Exception) {
            drop(connection, notify = true)
        }
    }

    private suspend fun present(connection: Connection, frame: GuestFrame.Present) {
        if (connection.phase != GuestPhase.PREAUTH) throw ProtocolException("Duplicate presentation")
        val digest = try {
            ticketDigest(frame.ticket)
        } finally {
            frame.ticket.fill(0)
        }
        val selected = GuestSeat.entries.firstOrNull { seat ->
            val offer = chairs[seat] as? Chair.Offered ?: return@firstOrNull false
            offer.expiry > System.currentTimeMillis() && MessageDigest.isEqual(offer.digest, digest)
        }
        if (selected == null) {
            drop(connection, notify = true)
            return
        }
        val offer = chairs[selected] as Chair.Offered
        val application = TableApplication(
            nextApplicationId++, offer.generation, connection.id, generation, selected, frame.profile
        )
        chairs[selected] = Chair.Pending(application, connection)
        connection.phase = GuestPhase.PENDING
        connection.direct?.let { startDirectReader(connection, it) }
        synchronized(socketLock) { directPreauth.remove(connection.id) }
        publishApplications()
        schedule(APPROVAL_LIFETIME_MILLIS, lifecycle = true) {
            val pending = chairs[selected] as? Chair.Pending
            if (pending?.application === application) drop(connection, notify = true)
        }
    }

    suspend fun invite(seat: GuestSeat): Invitation = call {
        check(live) { "Table is closed" }
        check(!started || seat in startedSeats) { "Seat was not part of the started game" }
        when (chairs[seat]) {
            is Chair.Pending, is Chair.Bound -> throw IllegalStateException("Seat is not vacant")
            else -> Unit
        }
        val ticket = ByteArray(32).also(random::nextBytes)
        val expiry = System.currentTimeMillis() + OFFER_LIFETIME_MILLIS
        val generation = nextOfferGeneration++
        chairs[seat] = Chair.Offered(ticketDigest(ticket), expiry, generation)
        val inviteRoute = when (val current = route) {
            is HostRoute.Direct -> InvitationRoute.Direct(
                InetSocketAddress(current.advertised.address, localEndpoint.port),
                identity!!.pin
            )
            is HostRoute.Relayed -> InvitationRoute.Relayed(
                current.address,
                current.pin,
                relayRoomId!!.copyOf(),
                relayRoomKey!!.copyOf()
            )
        }
        Invitation(inviteRoute, ticket, seat, expiry)
    }

    suspend fun decide(application: TableApplication, decision: Decision): Boolean = call {
        val pending = chairs[application.proposedSeat] as? Chair.Pending ?: return@call false
        if (pending.application !== application || pending.application.id != application.id ||
            pending.application.offerGeneration != application.offerGeneration ||
            application.sessionGeneration != generation ||
            pending.connection.id != application.connectionId || connections[application.connectionId] !== pending.connection ||
            !pending.connection.link.isOpen
        ) {
            return@call false
        }
        when (decision) {
            Decision.DECLINE -> drop(pending.connection, notify = true)
            Decision.ADMIT -> admit(pending)
        }
        true
    }

    private suspend fun admit(pending: Chair.Pending) {
        val seat = pending.application.proposedSeat
        val connection = pending.connection
        if (connections[connection.id] !== connection || !connection.link.isOpen || (started && seat !in startedSeats)) {
            drop(connection, notify = true)
            return
        }
        val binding = HostBinding(seat.toSeat())
        var initialPosition: TableScreen.Playing? = null
        if (started) {
            val view = ledger.currentView(binding.seat)
            if (view == null) {
                drop(connection, notify = true)
                return
            }
            val revision = ledger.currentRevision()
            binding.sessionGeneration = ledger.currentSessionGeneration()
            binding.bindingGeneration = ledger.bindSeat(seat.toSeat())
            initialPosition = position(binding, revision, view).also { binding.cachedPosition = it }
        }
        chairs[seat] = Chair.Bound(connection, pending.application.profile, binding)
        connection.phase = if (started) GuestPhase.PLAYING else GuestPhase.LOBBY
        publishApplications()
        if (!connection.link.offer(TableWire.host(HostFrame.Admitted(seat)))) {
            drop(connection, notify = false)
            return
        }
        if (initialPosition != null) {
            sendPosition(connection, initialPosition)
        } else {
            broadcastLobby()
        }
    }

    suspend fun vacate(seat: GuestSeat): Boolean = call {
        when (val chair = chairs[seat]) {
            is Chair.Offered -> {
                chairs[seat] = Chair.Vacant
                true
            }
            is Chair.Pending -> {
                drop(chair.connection, notify = true)
                true
            }
            is Chair.Bound -> {
                drop(chair.connection, notify = true)
                true
            }
            Chair.Vacant, null -> false
        }
    }

    suspend fun start(race: RaceId, settings: GameSettings): Boolean = call {
        if (started || GuestSeat.entries.any { chairs[it] is Chair.Pending }) return@call false
        val races = linkedMapOf<Seat, RaceId>(Seat.HOST to race)
        for (seat in GuestSeat.entries.sortedBy { it.ordinal }) {
            val bound = chairs[seat] as? Chair.Bound ?: continue
            races[seat.toSeat()] = bound.profile.race
        }
        when (val result = ledger.startGame(races, settings, customRace = settings.customRace)) {
            is LedgerStartResult.Failed -> false
            is LedgerStartResult.Started -> {
                for (seat in GuestSeat.entries) {
                    if (chairs[seat] is Chair.Offered) chairs[seat] = Chair.Vacant
                }
                startedSeats = GuestSeat.entries.filter { chairs[it] is Chair.Bound }.toSet()
                started = true
                hostBinding.sessionGeneration = result.sessionGeneration
                hostBinding.bindingGeneration = result.bindings.getValue(Seat.HOST)
                val hostPosition = position(hostBinding, result.revision, result.views.getValue(Seat.HOST))
                hostBinding.cachedPosition = hostPosition
                mutableScreen.value = hostPosition
                for (seat in GuestSeat.entries) {
                    val bound = chairs[seat] as? Chair.Bound ?: continue
                    bound.binding.sessionGeneration = result.sessionGeneration
                    bound.binding.bindingGeneration = result.bindings.getValue(seat.toSeat())
                    bound.connection.phase = GuestPhase.PLAYING
                    val guestPosition = position(bound.binding, result.revision, result.views.getValue(seat.toSeat()))
                    bound.binding.cachedPosition = guestPosition
                    sendPosition(bound.connection, guestPosition)
                }
                true
            }
        }
    }

    suspend fun snapshotForLocalSave(): GameState? = call { ledger.snapshotForLocalSave() }

    suspend fun sendChat(text: String): Boolean {
        if (!live) return false
        return try {
            call {
                if (!live || !validChat(text) || !hostBinding.chats.take()) return@call false
                broadcastChat(TableChat(Seat.HOST, profile.name, text))
                true
            }
        } catch (_: CancellationException) {
            false
        }
    }

    private suspend fun playWindowSuspending(binding: HostBinding, window: MoveWindow, order: Order): MoveReceipt = call {
        check(live && window.ownerGeneration == generation) { "Move window is closed" }
        check(activeBinding(binding.seat) === binding) { "Move window binding is stale" }
        if (window.sequence == 0L) {
            window.sequence = binding.expectedSequence
            window.firstOrder = order
        }
        val first = checkNotNull(window.firstOrder)
        if (first != order) {
            val current = currentPosition(binding)
            return@call MoveReceipt(window.sequence, MoveResult.Rejected(current.revision, Reason.STALE), current)
        }
        submit(binding, GuestFrame.Submit(window.sequence, window.revision, first))
    }

    private suspend fun submit(binding: HostBinding, request: GuestFrame.Submit): MoveReceipt {
        val (seq, basedOn, order) = request
        if (activeBinding(binding.seat) !== binding) throw CancellationException("Binding departed")
        if (!binding.commands.take()) {
            if (binding.seat != Seat.HOST) {
                activeGuestBinding(binding.seat)?.connection?.let { drop(it, notify = true) }
                throw ProtocolException("Command rate exceeded")
            }
            val current = currentPosition(binding)
            return receipt(binding, seq, MoveResult.Rejected(current.revision, Reason.LIMIT), current)
        }
        binding.cache?.let { cached ->
            if (cached.request.seq == seq) {
                val current = currentPosition(binding)
                val result = if (cached.request == request) cached.result
                else MoveResult.Rejected(current.revision, Reason.STALE)
                return receipt(binding, seq, result, current)
            }
        }
        if (binding.inFlight) {
            val current = currentPosition(binding)
            return receipt(binding, seq, MoveResult.Rejected(current.revision, Reason.BUSY), current)
        }
        if (seq != binding.expectedSequence) {
            val current = currentPosition(binding)
            return receipt(binding, seq, MoveResult.Rejected(current.revision, Reason.STALE), current)
        }
        binding.inFlight = true
        val submitted = try {
            ledger.submit(
                binding.seat,
                binding.sessionGeneration,
                binding.bindingGeneration,
                seq,
                basedOn,
                order
            )
        } finally {
            binding.inFlight = false
        }
        binding.expectedSequence++
        when (submitted) {
            is LedgerSubmitResult.Accepted -> {
                val result = MoveResult.Accepted(submitted.revision, submitted.notice)
                binding.cache = CachedSubmission(request, result)
                publishViews(binding.seat, submitted.revision, submitted.views)
                val current = position(binding, submitted.revision, submitted.views.getValue(binding.seat))
                binding.cachedPosition = current
                return receipt(binding, seq, result, current)
            }
            is LedgerSubmitResult.Rejected -> {
                val result = MoveResult.Rejected(submitted.revision, submitted.reason)
                binding.cache = CachedSubmission(request, result)
                val current = currentPosition(binding)
                return receipt(binding, seq, result, current)
            }
        }
    }

    private suspend fun receipt(
        binding: HostBinding,
        seq: Long,
        result: MoveResult,
        position: TableScreen.Playing
    ): MoveReceipt {
        val wire = when (result) {
            is MoveResult.Accepted -> WireResult.Accepted(result.revision, result.notice)
            is MoveResult.Rejected -> WireResult.Rejected(result.revision, result.reason)
        }
        if (binding.seat == Seat.HOST) {
            if (live && activeBinding(binding.seat) === binding) {
                binding.cachedPosition = position
                mutableScreen.value = position
            }
        } else {
            val bound = activeGuestBinding(binding.seat) ?: throw CancellationException("Guest departed")
            val frame = HostFrame.Reply(seq, wire, position.revision, position.view)
            val offered = bound.connection.link.offer(TableWire.host(frame))
            if (!offered) drop(bound.connection, notify = false)
        }
        return MoveReceipt(seq, result, position)
    }

    private fun publishViews(issuer: Seat, revision: Long, views: Map<Seat, SeatView>) {
        if (live) {
            val hostPosition = position(hostBinding, revision, views.getValue(Seat.HOST))
            hostBinding.cachedPosition = hostPosition
            mutableScreen.value = hostPosition
        }
        for (seat in GuestSeat.entries) {
            val bound = chairs[seat] as? Chair.Bound ?: continue
            if (bound.binding.seat == issuer) continue
            val view = views[seat.toSeat()] ?: continue
            val guestPosition = position(bound.binding, revision, view)
            bound.binding.cachedPosition = guestPosition
            sendPosition(bound.connection, guestPosition)
        }
    }

    private fun currentPosition(binding: HostBinding): TableScreen.Playing {
        val cached = binding.cachedPosition ?: throw CancellationException("Game is not active")
        return position(binding, cached.revision, cached.view)
    }

    private fun position(binding: HostBinding, revision: Long, view: SeatView): TableScreen.Playing {
        val move = if (view.public.actingSeat == binding.seat && view.decision !is MyDecision.Waiting) {
            MoveWindow(generation, revision) { window, order -> playWindowSuspending(binding, window, order) }
        } else null
        return TableScreen.Playing(revision, view, move)
    }

    private fun sendPosition(connection: Connection, position: TableScreen.Playing) {
        try {
            if (!connection.link.offer(TableWire.host(HostFrame.Position(position.revision, position.view)))) {
                connection.link.close()
            }
        } catch (_: Exception) {
            connection.link.close()
        }
    }

    private fun broadcastChat(message: TableChat) {
        mutableChat.value = (mutableChat.value + message).takeLast(64)
        for (seat in GuestSeat.entries) {
            val bound = chairs[seat] as? Chair.Bound ?: continue
            try {
                if (!bound.connection.link.offer(TableWire.host(HostFrame.Chat(message)))) bound.connection.link.close()
            } catch (_: Exception) {
                bound.connection.link.close()
            }
        }
    }

    private fun activeBinding(seat: Seat): HostBinding? = when (seat) {
        Seat.HOST -> hostBinding.takeIf { started }
        else -> activeGuestBinding(seat)?.binding
    }

    private fun activeGuestBinding(seat: Seat): Chair.Bound? {
        val guest = seat.toGuestSeatOrNull() ?: return null
        return chairs[guest] as? Chair.Bound
    }

    private fun boundChair(connection: Connection): Chair.Bound? = GuestSeat.entries
        .asSequence()
        .mapNotNull { chairs[it] as? Chair.Bound }
        .firstOrNull { it.connection === connection }

    private fun boundBinding(connection: Connection): HostBinding? = boundChair(connection)?.binding

    private fun lobbyScreen(): TableScreen.Lobby = TableScreen.Lobby(label, Seat.HOST, lobbyPlayers())

    private fun lobbyPlayers(): List<LobbyPlayer> = buildList {
        add(LobbyPlayer(Seat.HOST, profile))
        for (seat in GuestSeat.entries.sortedBy { it.ordinal }) {
            val bound = chairs[seat] as? Chair.Bound ?: continue
            add(LobbyPlayer(seat.toSeat(), bound.profile))
        }
    }

    private fun broadcastLobby() {
        if (!live || started) return
        mutableScreen.value = lobbyScreen()
        val players = lobbyPlayers()
        for (seat in GuestSeat.entries) {
            val bound = chairs[seat] as? Chair.Bound ?: continue
            if (!bound.connection.link.offer(TableWire.host(HostFrame.Lobby(label, players)))) {
                bound.connection.link.close()
            }
        }
    }

    private fun publishApplications() {
        if (!live) return
        mutableApplications.value = GuestSeat.entries.mapNotNull { seat ->
            (chairs[seat] as? Chair.Pending)?.application
        }
    }

    private suspend fun depart(id: Long) {
        releaseDirect(id)
        val connection = connections[id] ?: return
        drop(connection, notify = false)
    }

    private suspend fun depart(connection: Connection) {
        if (connections[connection.id] === connection) drop(connection, notify = false)
    }

    private suspend fun drop(connection: Connection, notify: Boolean) {
        releaseDirect(connection.id)
        if (!connections.remove(connection.id, connection)) {
            connection.link.close()
            return
        }
        if (notify) runCatching { connection.link.offer(TableWire.host(HostFrame.Closed())) }
        connection.link.close()
        var departedSeat: GuestSeat? = null
        for (seat in GuestSeat.entries) {
            when (val chair = chairs[seat]) {
                is Chair.Pending -> if (chair.connection === connection) chairs[seat] = Chair.Vacant
                is Chair.Bound -> if (chair.connection === connection) {
                    chairs[seat] = Chair.Vacant
                    departedSeat = seat
                    if (started) ledger.unbindSeat(seat.toSeat())
                }
                else -> Unit
            }
        }
        departedSeat?.let { seat ->
            broadcastChat(TableChat(Seat.HOST, "Table", "Seat $seat departed. Re-invite that seat or close the table."))
            val current = hostBinding.cachedPosition
            if (current != null) {
                val notice = "Seat $seat departed. Re-invite that seat to resume."
                val view = current.view.copy(myDigest = (current.view.myDigest + notice).takeLast(32))
                val updated = position(hostBinding, current.revision, view)
                hostBinding.cachedPosition = updated
                mutableScreen.value = updated
            }
        }
        publishApplications()
        if (live && !started) broadcastLobby()
    }

    private fun heartbeat() {
        if (!live) return
        for (connection in connections.values) {
            if (connection.phase == GuestPhase.PREAUTH) continue
            try {
                if (!connection.link.offer(TableWire.host(HostFrame.Ping()))) connection.link.close()
            } catch (_: Exception) {
                connection.link.close()
            }
        }
        schedule(HEARTBEAT_MILLIS, lifecycle = true, event = ::heartbeat)
    }

    override fun closeResources() {
        val openConnections = connections.values.toList()
        for (connection in openConnections) {
            runCatching { connection.link.offer(TableWire.host(HostFrame.Closed())) }
            runCatching { connection.link.close() }
        }
        connections.clear()
        runCatching { listener?.close() }
        try {
            acceptor?.join(2_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        runCatching { relay?.close() }
        relay = null
        synchronized(socketLock) {
            directSockets.values.forEach { runCatching { it.abort() } }
            directSockets.clear()
            directPreauth.clear()
        }
        runCatching { ledger.close() }
        relayRoomKey?.fill(0)
        relayRoomId?.fill(0)
        runCatching { networkScope.cancel() }
        runCatching { writerScope.cancel() }
        workers.shutdownNow()
        mutableApplications.value = emptyList()
    }
}
