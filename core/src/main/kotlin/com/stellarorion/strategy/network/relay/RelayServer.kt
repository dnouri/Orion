package com.stellarorion.strategy.network.relay

import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.PacketStream
import com.stellarorion.strategy.network.transport.PacketWriter
import com.stellarorion.strategy.network.transport.Preface
import com.stellarorion.strategy.network.transport.PrivateTls
import com.stellarorion.strategy.network.transport.TlsIdentity
import com.stellarorion.strategy.network.transport.abort
import com.stellarorion.strategy.network.transport.beforeDeadline
import com.stellarorion.strategy.network.transport.closeQuietly
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

data class RelayLimits(
    val maxConnections: Int = 64,
    val maxPerAddress: Int = 16,
    val maxRooms: Int = 12,
    val maxGuestsPerRoom: Int = MAX_GUESTS,
    val handshakeTimeoutMs: Int = 5_000,
    val frameTimeoutMs: Int = 5_000,
    val idleTimeoutMs: Int = 75_000,
    val maxWriterFrames: Int = 8,
    val maxWriterBytes: Int = MAX_WRITER_BYTES,
    val maxQueuedBytes: Int = 8 * 1024 * 1024,
    val framesPerSecond: Int = 13,
    val burstFrames: Int = 21,
    val bytesPerSecond: Int = 512 * 1024,
    val burstBytes: Int = MAX_WRITER_BYTES
) {
    init {
        require(maxConnections in 1..64 && maxPerAddress in 1..16)
        require(maxRooms in 1..12 && maxGuestsPerRoom in 1..MAX_GUESTS)
        require(handshakeTimeoutMs > 0 && frameTimeoutMs > 0 && idleTimeoutMs > 0)
        require(maxWriterFrames in 1..64 && maxWriterBytes in (Packet.HEADER_BYTES + 1)..MAX_WRITER_BYTES)
        require(maxQueuedBytes in (Packet.HEADER_BYTES + 1)..(8 * 1024 * 1024))
        require(framesPerSecond > 0 && burstFrames > 0 && bytesPerSecond > 0 && burstBytes > 0)
    }
}

class RelayServer(
    identity: TlsIdentity,
    private val bind: InetSocketAddress,
    private val limits: RelayLimits = RelayLimits(),
    creatorCredential: ByteArray
) : Closeable {
    init {
        require(creatorCredential.size == KEY_BYTES) { "Expected a 32-byte relay creator credential" }
    }

    private class Room(val id: UUID, val keyDigest: ByteArray, val owner: PacketWriter) {
        val guests = mutableMapOf<Long, PacketWriter>()
    }

    private class Membership(val room: Room, val peerId: Long, val writer: PacketWriter) {
        val isOwner get() = peerId == 0L
    }

    private val creatorDigest = MessageDigest.getInstance("SHA-256").digest(creatorCredential)
    private val context = PrivateTls.serverContext(identity)
    private val registry = Any()
    private val connections = mutableMapOf<SSLSocket, PacketWriter?>()
    private val rooms = mutableMapOf<UUID, Room>()
    private var nextPeerId = 1L
    private val bytesAfterOffer = mutableMapOf<PacketWriter, Int>()
    private var closed = false
    private var listener: SSLServerSocket? = null
    private var acceptor: Thread? = null
    private val timer = ScheduledThreadPoolExecutor(2).apply { removeOnCancelPolicy = true }
    private val workers = ThreadPoolExecutor(
        limits.maxConnections * 2, limits.maxConnections * 2, 30, TimeUnit.SECONDS,
        ArrayBlockingQueue(limits.maxConnections * 2)
    ).apply { allowCoreThreadTimeOut(true) }
    private val writers = CoroutineScope(SupervisorJob() + workers.asCoroutineDispatcher())

    val boundAddress: InetSocketAddress get() = synchronized(registry) {
        checkNotNull(listener).localSocketAddress as InetSocketAddress
    }
    val connectionCount: Int get() = synchronized(registry) { connections.size }
    val roomCount: Int get() = synchronized(registry) { rooms.size }
    val guestCount: Int get() = synchronized(registry) { rooms.values.sumOf { it.guests.size } }
    val queuedBytes: Int get() = synchronized(registry) { connections.values.sumOf { it?.queuedBytes ?: 0 } }

    fun start() {
        synchronized(registry) {
            check(!closed && listener == null) { "Relay already started or closed" }
            val socket = PrivateTls.listen(context, bind, backlog = 16)
            listener = socket
            acceptor = Thread({ accept(socket) }, "Orion relay accept").also { it.start() }
        }
    }

    private fun accept(listener: SSLServerSocket) {
        while (!listener.isClosed) {
            val socket = try {
                listener.accept() as SSLSocket
            } catch (_: IOException) {
                return
            }
            val allowed = synchronized(registry) {
                if (closed || connections.size >= limits.maxConnections ||
                    connections.keys.count { it.inetAddress == socket.inetAddress } >= limits.maxPerAddress
                ) false else {
                    connections[socket] = null
                    true
                }
            }
            if (!allowed) {
                socket.abort()
                continue
            }
            try {
                workers.execute { serve(socket) }
            } catch (_: RejectedExecutionException) {
                socket.abort()
                synchronized(registry) { connections.remove(socket) }
            }
        }
    }

    private fun serve(socket: SSLSocket) {
        try {
            socket.sendBufferSize = 64 * 1024
            PrivateTls.handshake(socket, timer, limits.handshakeTimeoutMs)
            PacketStream(socket, Preface.RELAY, timer, limits.handshakeTimeoutMs).use { stream ->
                val packet = socket.beforeDeadline(timer, limits.handshakeTimeoutMs, "Relay hello") {
                    stream.read(limits.handshakeTimeoutMs, limits.frameTimeoutMs) { kind, route ->
                        if (kind == HELLO && route == 0L) MAX_HELLO_BYTES else null
                    }
                }
                val member = Hello.parse(packet.body, creatorDigest)?.let { admit(it, socket, stream) }
                if (member == null) {
                    stream.write(control(REFUSED), limits.frameTimeoutMs)
                    return
                }
                try {
                    if (!member.isOwner) synchronized(member.room) {
                        if (!send(member.room.owner, control(PEER_UP, member.peerId))) return
                    }
                    route(member, stream)
                } finally {
                    leave(member)
                    member.writer.close()
                }
            }
        } catch (_: IOException) {
        } finally {
            socket.closeQuietly()
            synchronized(registry) { connections.remove(socket) }
        }
    }

    private fun admit(hello: Hello, socket: SSLSocket, stream: PacketStream): Membership? {
        while (true) {
            val overloaded = synchronized(registry) {
                if (closed) return null
                val room = rooms[hello.roomId]
                when (hello.role) {
                    Role.OWNER -> if (room != null || rooms.size >= limits.maxRooms) return null
                    Role.GUEST -> if (room == null || room.guests.size >= limits.maxGuestsPerRoom ||
                        !MessageDigest.isEqual(room.keyDigest, hello.keyDigest)
                    ) return null
                }
                overflow(Packet.HEADER_BYTES + 1)?.let { return@synchronized it }
                val writer = PacketWriter(
                    writers, stream, limits.maxWriterFrames, limits.maxWriterBytes, limits.frameTimeoutMs
                )
                connections[socket] = writer
                if (!writer.offer(control(ACCEPTED))) return null
                if (room == null) {
                    val created = Room(hello.roomId, hello.keyDigest, writer)
                    rooms[created.id] = created
                    return Membership(created, 0, writer)
                }
                val id = nextPeerId++
                room.guests[id] = writer
                return Membership(room, id, writer)
            }
            reclaim(overloaded)
        }
    }

    private fun route(member: Membership, stream: PacketStream) {
        val lanes = if (member.isOwner) limits.maxGuestsPerRoom else 1
        val frames = Budget(limits.framesPerSecond, limits.burstFrames, lanes)
        val bytes = Budget(limits.bytesPerSecond, limits.burstBytes, lanes)
        val room = member.room
        while (true) {
            val packet = stream.read(limits.idleTimeoutMs, limits.frameTimeoutMs) { kind, route ->
                when {
                    !frames.take(1) -> null
                    kind == KEEPALIVE && route == 0L -> 1
                    kind == REMOVE_GUEST && member.isOwner && route > 0 -> 1
                    kind == GAME && (if (member.isOwner) route > 0 else route == 0L) -> MAX_ROUTED_BYTES
                    else -> null
                }
            }
            if (!bytes.take(packet.body.size + Packet.HEADER_BYTES)) return
            if (packet.kind != GAME && packet.body[0] != 0.toByte()) return
            if (packet.kind == KEEPALIVE) {
                if (!send(member.writer, packet)) return
                continue
            }
            if (packet.kind == GAME && packet.body.size < 2) return
            val recipient = synchronized(registry) {
                if (rooms[room.id] !== room) return
                if (member.isOwner) room.guests[packet.route] else room.owner
            } ?: continue
            if (packet.kind == REMOVE_GUEST) recipient.close()
            else send(recipient, Packet(GAME, packet.body, member.peerId))
        }
    }

    private fun send(writer: PacketWriter, packet: Packet): Boolean = synchronized(writer) {
        val size = Packet.HEADER_BYTES + packet.body.size
        if (size > limits.maxQueuedBytes || size > limits.maxWriterBytes - writer.queuedBytes) {
            writer.close()
            return false
        }
        while (true) {
            val overloaded = synchronized(registry) {
                if (closed || !writer.job.isActive || writer !in connections.values) return false
                val victim = overflow(size)
                if (victim == null) bytesAfterOffer[writer] = writer.queuedBytes + size
                victim
            } ?: break
            reclaim(overloaded)
            if (overloaded === writer) return false
        }
        try {
            writer.offer(packet)
        } finally {
            synchronized(registry) { bytesAfterOffer.remove(writer) }
        }
    }

    private fun overflow(size: Int): PacketWriter? {
        var total = size
        var largest = 0
        var victim: PacketWriter? = null
        for (writer in connections.values) {
            if (writer == null) continue
            val bytes = bytesAfterOffer[writer] ?: writer.queuedBytes
            total += bytes
            if (bytes > largest) {
                largest = bytes
                victim = writer
            }
        }
        return if (total > limits.maxQueuedBytes) victim else null
    }

    private fun reclaim(writer: PacketWriter) {
        writer.close()
        synchronized(registry) { bytesAfterOffer.remove(writer) }
    }

    private fun leave(member: Membership) {
        val room = member.room
        if (member.isOwner) {
            val guests = synchronized(registry) {
                if (rooms[room.id] !== room || room.owner !== member.writer) return
                rooms.remove(room.id)
                room.guests.values.toList()
            }
            guests.forEach { it.close() }
        } else synchronized(room) {
            synchronized(registry) {
                if (rooms[room.id] !== room || room.guests[member.peerId] !== member.writer) return
                room.guests.remove(member.peerId)
            }
            send(room.owner, control(PEER_DOWN, member.peerId))
        }
    }

    override fun close() {
        val sockets = synchronized(registry) {
            if (closed) return
            closed = true
            rooms.clear()
            connections.keys.toList()
        }
        listener?.closeQuietly()
        sockets.forEach { it.abort() }
        writers.cancel()
        workers.shutdown()
        try {
            acceptor?.join(5_000)
            workers.awaitTermination(5, TimeUnit.SECONDS)
        } finally {
            workers.shutdownNow()
            timer.shutdownNow()
        }
    }

    private class Budget(rate: Int, burst: Int, lanes: Int) {
        private val perNano = rate.toDouble() * lanes / 1_000_000_000
        private val capacity = burst.toDouble() * lanes
        private var remaining = capacity
        private var last = System.nanoTime()

        fun take(cost: Int): Boolean {
            val now = System.nanoTime()
            remaining = minOf(capacity, remaining + (now - last) * perNano) - cost
            last = now
            return remaining >= 0
        }
    }
}
