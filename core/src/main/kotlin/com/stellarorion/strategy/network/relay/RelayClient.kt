package com.stellarorion.strategy.network.relay

import com.stellarorion.strategy.network.transport.CertificatePin
import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.PacketStream
import com.stellarorion.strategy.network.transport.PacketWriter
import com.stellarorion.strategy.network.transport.Preface
import com.stellarorion.strategy.network.transport.PrivateTls
import com.stellarorion.strategy.network.transport.abort
import com.stellarorion.strategy.network.transport.beforeDeadline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.util.Collections
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean

sealed interface RelayEvent {
    data class PeerUp(val peerId: Long) : RelayEvent
    data class PeerDown(val peerId: Long) : RelayEvent
    class Game(val sourcePeerId: Long, val kind: Int, val body: ByteArray) : RelayEvent
    data object Closed : RelayEvent
}

/** TLS ends at the trusted relay. A peer ID identifies a connection, not a game seat. */
class RelayClient private constructor(
    private val role: Role,
    private val stream: PacketStream,
    scope: CoroutineScope,
    private val onEvent: (RelayEvent) -> Unit
) : Closeable {
    private val closed = AtomicBoolean()
    private val guests = Collections.synchronizedSet(mutableSetOf<Long>())
    private val io = scope + Dispatchers.IO
    private val writer = PacketWriter(io, stream, maxBytes = MAX_WRITER_BYTES)
    private val heartbeat = io.launch {
        while (isActive) {
            delay(20_000)
            if (!writer.offer(control(KEEPALIVE))) break
        }
    }
    private val reader = io.launch {
        try {
            while (isActive) {
                val packet = stream.read { kind, route ->
                    when {
                        kind == KEEPALIVE && route == 0L -> 1
                        role == Role.OWNER && route > 0 && (kind == PEER_UP || kind == PEER_DOWN) -> 1
                        kind == GAME && liveRoute(route) -> MAX_ROUTED_BYTES
                        else -> null
                    }
                }
                if (packet.kind != GAME && packet.body[0] != 0.toByte()) throw ProtocolException("Invalid relay control")
                val event = when (packet.kind) {
                    PEER_UP -> {
                        if (guests.size >= MAX_GUESTS || !guests.add(packet.route)) throw ProtocolException("Invalid guest")
                        RelayEvent.PeerUp(packet.route)
                    }
                    PEER_DOWN -> {
                        if (!guests.remove(packet.route)) throw ProtocolException("Unknown guest")
                        RelayEvent.PeerDown(packet.route)
                    }
                    GAME -> {
                        val body = packet.body
                        if (body.size < 2) throw ProtocolException("Empty game packet")
                        RelayEvent.Game(packet.route, body[0].toInt() and 255, body.copyOfRange(1, body.size))
                    }
                    else -> continue
                }
                if (isActive && !closed.get()) onEvent(event)
            }
        } catch (_: IOException) {
        }
    }

    init {
        reader.invokeOnCompletion { finish(remote = true) }
    }

    private fun liveRoute(peerId: Long) = when (role) {
        Role.OWNER -> peerId in guests
        Role.GUEST -> peerId == 0L
    }

    fun sendGame(kind: Int, body: ByteArray, targetPeerId: Long = 0): Boolean {
        if (closed.get() || !liveRoute(targetPeerId) || kind !in 0..255 || body.size !in 1..MAX_GAME_BYTES) return false
        return writer.offer(Packet(GAME, byteArrayOf(kind.toByte()) + body, targetPeerId))
    }

    /** True means the request was queued. PeerDown confirms that the relay released the slot. */
    fun removeGuest(peerId: Long): Boolean {
        if (closed.get() || role != Role.OWNER || peerId !in guests) return false
        return writer.offer(control(REMOVE_GUEST, peerId))
    }

    override fun close() = finish(remote = false)

    private fun finish(remote: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        heartbeat.cancel()
        writer.close()
        reader.cancel()
        if (remote && io.isActive) onEvent(RelayEvent.Closed)
    }

    companion object {
        fun connectOwner(
            address: InetSocketAddress,
            pin: CertificatePin,
            roomId: ByteArray,
            roomKey: ByteArray,
            creatorCredential: ByteArray,
            scope: CoroutineScope,
            timer: ScheduledExecutorService,
            onEvent: (RelayEvent) -> Unit
        ): RelayClient = connect(Role.OWNER, address, pin, roomId, roomKey, creatorCredential, scope, timer, onEvent)

        fun connectGuest(
            address: InetSocketAddress,
            pin: CertificatePin,
            roomId: ByteArray,
            roomKey: ByteArray,
            scope: CoroutineScope,
            timer: ScheduledExecutorService,
            onEvent: (RelayEvent) -> Unit
        ): RelayClient = connect(Role.GUEST, address, pin, roomId, roomKey, ByteArray(0), scope, timer, onEvent)

        private fun connect(
            role: Role,
            address: InetSocketAddress,
            pin: CertificatePin,
            roomId: ByteArray,
            roomKey: ByteArray,
            creatorCredential: ByteArray,
            scope: CoroutineScope,
            timer: ScheduledExecutorService,
            onEvent: (RelayEvent) -> Unit
        ): RelayClient {
            scope.ensureActive()
            val hello = Hello.encode(role, roomId, roomKey, creatorCredential)
            val pending = Job(scope.coroutineContext[Job])
            try {
                val socket = PrivateTls.connect(address, pin, timer) { connecting ->
                    pending.invokeOnCompletion { if (it != null) connecting.abort() }
                }
                try {
                    val stream = PacketStream(socket, Preface.RELAY, timer)
                    val reply = socket.beforeDeadline(timer, 5_000, "Relay membership") {
                        stream.write(hello)
                        stream.read(idleTimeoutMs = 5_000) { kind, route ->
                            if ((kind == ACCEPTED || kind == REFUSED) && route == 0L) 1 else null
                        }
                    }
                    if (reply.kind != ACCEPTED || reply.body[0] != 0.toByte()) {
                        throw ProtocolException("Relay refused room membership")
                    }
                    scope.ensureActive()
                    return RelayClient(role, stream, scope, onEvent)
                } catch (failure: Throwable) {
                    socket.abort()
                    throw failure
                }
            } finally {
                hello.body.fill(0)
                pending.complete()
            }
        }
    }
}
