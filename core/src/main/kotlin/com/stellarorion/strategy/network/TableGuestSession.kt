package com.stellarorion.strategy.network

import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.order.Reason
import com.stellarorion.strategy.domain.view.MyDecision
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.domain.view.SeatView
import com.stellarorion.strategy.network.relay.RelayClient
import com.stellarorion.strategy.network.relay.RelayEvent
import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.PacketStream
import com.stellarorion.strategy.network.transport.Preface
import com.stellarorion.strategy.network.transport.PrivateTls
import com.stellarorion.strategy.network.transport.abort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import java.net.ProtocolException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

private const val RECEIPT_TIMEOUT_MILLIS = 15 * 1000L

private class GuestBinding {
    var nextSequence = 1L
    var inFlight = false
    val chats = TokenBucket(2, 4)
}

internal class GuestSession internal constructor(
    private val invitation: Invitation,
    private val profile: PlayerProfile,
    generation: Long
) : SessionOwner(generation, TableScreen.Connecting) {
    private val binding = GuestBinding()
    private val networkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workers = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8))
    private val writerScope = CoroutineScope(SupervisorJob() + workers.asCoroutineDispatcher())
    private var link: ClientLink? = null
    private var directLink: DirectLink? = null
    private var relay: RelayClient? = null
    private var connectingSocket: SSLSocket? = null
    private var phase = HostPhase.AWAITING
    private var assignedSeat: Seat? = null
    private var lastRevision = 0L
    private var pending: CompletableDeferred<MoveReceipt>? = null
    private var pendingSeq = 0L

    suspend fun open(): GuestSession = withContext(Dispatchers.IO) {
        try {
            when (val route = invitation.route) {
                is InvitationRoute.Direct -> openDirect(route)
                is InvitationRoute.Relayed -> openRelay(route)
            }
            val present = GuestFrame.Present(invitation.ticketBytes(), profile)
            try {
                check(link!!.offer(TableWire.guest(present))) { "Could not present invitation" }
            } finally {
                present.ticket.fill(0)
                invitation.consumeSecrets()
            }
            call {
                if (mutableScreen.value is TableScreen.Connecting) {
                    mutableScreen.value = TableScreen.AwaitingApproval
                }
            }
            directLink?.let { startDirectReader(it) }
            this@GuestSession
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun openDirect(route: InvitationRoute.Direct) {
        val socket = PrivateTls.connect(route.address, route.pin, timer) { connectingSocket = it }
        try {
            val stream = PacketStream(socket, Preface.GAME, timer)
            val direct = DirectLink(0, socket, stream, writerScope) { close() }
            directLink = direct
            link = direct
            connectingSocket = null
        } catch (failure: Throwable) {
            connectingSocket = null
            socket.abort()
            throw failure
        }
    }

    private fun openRelay(route: InvitationRoute.Relayed) {
        val client = RelayClient.connectGuest(
            route.address,
            route.pin,
            route.roomId,
            route.roomKey,
            networkScope,
            timer,
            ::onRelayEvent
        )
        relay = client
        link = RelayClientLink(client) { close() }
    }

    private fun startDirectReader(direct: DirectLink) {
        try {
            workers.execute {
                try {
                    while (live) {
                        val packet = direct.stream.read { kind, route ->
                            TableWire.hostLimit(kind, route, phase, direct = true)
                        }
                        val frame = TableWire.decodeHost(packet, phase, direct = true)
                        if (!enqueue { onHostFrame(frame) }) {
                            direct.close()
                            break
                        }
                        if (frame is HostFrame.Admitted) break
                    }
                } catch (_: Exception) {
                    direct.close()
                }
            }
        } catch (_: RejectedExecutionException) {
            direct.close()
        }
    }

    private fun onRelayEvent(event: RelayEvent) {
        if (!enqueue {
                when (event) {
                    is RelayEvent.Game -> {
                        try {
                            val frame = TableWire.decodeHost(
                                Packet(event.kind, event.body, 0), phase, direct = false
                            )
                            onHostFrame(frame)
                        } catch (_: Exception) {
                            close()
                        }
                    }
                    RelayEvent.Closed -> close()
                    else -> close()
                }
            }
        ) {
            close()
        }
    }

    private suspend fun onHostFrame(frame: HostFrame) {
        when (frame) {
            is HostFrame.Admitted -> {
                if (phase != HostPhase.AWAITING) throw ProtocolException("Duplicate admission")
                assignedSeat = frame.seat.toSeat()
                phase = HostPhase.ADMITTED
                directLink?.let { startDirectReader(it) }
            }
            is HostFrame.Lobby -> {
                val seat = assignedSeat ?: throw ProtocolException("Lobby before admission")
                if (frame.players.none { it.seat == seat }) throw ProtocolException("Lobby omitted this seat")
                mutableScreen.value = TableScreen.Lobby(frame.label, seat, frame.players)
            }
            is HostFrame.Position -> publishPosition(frame.revision, frame.view)
            is HostFrame.Reply -> reply(frame)
            is HostFrame.Chat -> {
                mutableChat.value = (mutableChat.value + frame.message).takeLast(64)
            }
            is HostFrame.Closed -> close()
            is HostFrame.Ping -> {
                if (link?.offer(TableWire.guest(GuestFrame.Pong())) != true) close()
            }
        }
    }

    private fun publishPosition(revision: Long, view: SeatView): TableScreen.Playing {
        val seat = assignedSeat ?: throw ProtocolException("Position before admission")
        if (view.seat != seat || revision < lastRevision) throw ProtocolException("Wrong seat or stale position")
        lastRevision = revision
        phase = HostPhase.PLAYING
        val move = if (view.public.actingSeat == seat && view.decision !is MyDecision.Waiting) {
            MoveWindow(generation, revision, ::play)
        } else null
        val position = TableScreen.Playing(revision, view, move)
        mutableScreen.value = position
        return position
    }

    private suspend fun reply(frame: HostFrame.Reply) {
        val waiting = pending
        if (waiting == null || frame.seq != pendingSeq || frame.seq <= 0) {
            close()
            return
        }
        if (frame.result.revision > frame.positionRevision) {
            close()
            return
        }
        val position = publishPosition(frame.positionRevision, frame.view)
        val result = when (val wire = frame.result) {
            is WireResult.Accepted -> MoveResult.Accepted(wire.revision, wire.notice)
            is WireResult.Rejected -> MoveResult.Rejected(wire.revision, wire.reason)
        }
        pending = null
        binding.inFlight = false
        waiting.complete(MoveReceipt(frame.seq, result, position))
    }

    private suspend fun play(window: MoveWindow, order: Order): MoveReceipt {
        var waiting: CompletableDeferred<MoveReceipt>? = null
        val immediate = call<MoveReceipt?> {
            check(live && window.ownerGeneration == generation && phase != HostPhase.AWAITING) { "Move window is closed" }
            if (window.sequence != 0L && window.firstOrder != order) {
                val current = mutableScreen.value as? TableScreen.Playing
                    ?: throw CancellationException("Table is closed")
                return@call MoveReceipt(
                    window.sequence,
                    MoveResult.Rejected(current.revision, Reason.STALE),
                    current
                )
            }
            if (binding.inFlight) throw IllegalStateException("A command is already outstanding")
            if (window.sequence == 0L) {
                window.sequence = binding.nextSequence++
                window.firstOrder = order
            }
            val first = checkNotNull(window.firstOrder)
            binding.inFlight = true
            val result = CompletableDeferred<MoveReceipt>()
            pending = result
            pendingSeq = window.sequence
            try {
                val submit = GuestFrame.Submit(window.sequence, window.revision, first)
                if (link?.offer(TableWire.guest(submit)) != true) throw CancellationException("Table is closed")
                schedule(RECEIPT_TIMEOUT_MILLIS, lifecycle = true) {
                    if (pending === result) {
                        pending = null
                        binding.inFlight = false
                        result.completeExceptionally(CancellationException("Timed out waiting for the host receipt"))
                        close()
                    }
                }
            } catch (failure: Throwable) {
                pending = null
                binding.inFlight = false
                throw failure
            }
            waiting = result
            null
        }
        if (immediate != null) return immediate
        return checkNotNull(waiting).await()
    }

    suspend fun sendChat(text: String): Boolean {
        if (!live) return false
        return try {
            call {
                if (!live || phase == HostPhase.AWAITING || !validChat(text) || !binding.chats.take()) return@call false
                link?.offer(TableWire.guest(GuestFrame.Chat(text))) == true
            }
        } catch (_: CancellationException) {
            false
        }
    }

    override fun closeResources() {
        pending?.completeExceptionally(CancellationException("Table is closed"))
        pending = null
        binding.inFlight = false
        runCatching { connectingSocket?.abort() }
        connectingSocket = null
        runCatching { directLink?.close() }
        runCatching { relay?.close() }
        directLink = null
        relay = null
        link = null
        runCatching { networkScope.cancel() }
        runCatching { writerScope.cancel() }
        workers.shutdownNow()
    }
}
