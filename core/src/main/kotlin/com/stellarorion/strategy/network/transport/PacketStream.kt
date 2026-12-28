package com.stellarorion.strategy.network.transport

import java.io.Closeable
import java.io.DataInputStream
import java.net.ProtocolException
import java.net.SocketException
import java.nio.ByteBuffer
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

enum class Preface(val magic: String) {
    GAME("ORNG"),
    RELAY("ORNR");

    companion object {
        const val MAJOR = 2
    }
}

class Packet(val kind: Int, val body: ByteArray, val route: Long = 0) {
    init {
        require(kind in 0..255 && body.isNotEmpty())
    }

    internal companion object {
        const val HEADER_BYTES = 13
    }
}

/** Both peers exchange the preface before either can send a packet. Use one reader and one writer. */
class PacketStream(
    private val socket: SSLSocket,
    private val preface: Preface,
    private val timer: ScheduledExecutorService,
    prefaceTimeoutMs: Int = 5_000
) : Closeable {
    private val input = DataInputStream(socket.inputStream)
    private val output = socket.outputStream
    private enum class State { OPEN, WRITING, CLOSED }
    private val state = AtomicReference(State.OPEN)

    init {
        socket.beforeDeadline(timer, prefaceTimeoutMs, "Protocol preface") {
            val expected = preface.magic.toByteArray(Charsets.US_ASCII) + Preface.MAJOR.toByte()
            output.write(expected)
            output.flush()
            val received = ByteArray(expected.size)
            input.readFully(received)
            if (!received.contentEquals(expected)) {
                throw ProtocolException("Expected ${preface.magic} protocol version ${Preface.MAJOR}")
            }
        }
    }

    /** Return null for kinds or routes forbidden in the current direction and phase. */
    fun read(
        idleTimeoutMs: Int = 75_000,
        frameTimeoutMs: Int = 5_000,
        maxBodyBytes: (kind: Int, route: Long) -> Int?
    ): Packet {
        val kind = socket.beforeDeadline(timer, idleTimeoutMs, "Idle connection") { input.readUnsignedByte() }
        return socket.beforeDeadline(timer, frameTimeoutMs, "Frame") {
            val length = input.readInt()
            val route = input.readLong()
            checkRoute(route)
            val limit = maxBodyBytes(kind, route) ?: throw ProtocolException("Unexpected packet kind or route")
            // Negative Ints represent unsigned lengths larger than any JVM byte array.
            if (length <= 0 || length > limit) throw ProtocolException("Invalid packet body length")
            Packet(kind, ByteArray(length).also(input::readFully), route)
        }
    }

    fun write(packet: Packet, timeoutMs: Int = 5_000) {
        if (!state.compareAndSet(State.OPEN, State.WRITING)) throw SocketException("Stream closed or busy")
        try {
            socket.beforeDeadline(timer, timeoutMs, "Frame write") {
                checkRoute(packet.route)
                val header = ByteBuffer.allocate(Packet.HEADER_BYTES)
                    .put(packet.kind.toByte()).putInt(packet.body.size).putLong(packet.route)
                output.write(header.array())
                output.write(packet.body)
                output.flush()
            }
        } finally {
            state.compareAndSet(State.WRITING, State.OPEN)
        }
    }

    private fun checkRoute(route: Long) {
        if (preface == Preface.GAME && route != 0L) throw ProtocolException("Direct packets cannot have a route")
    }

    override fun close() {
        when (state.getAndSet(State.CLOSED)) {
            State.WRITING -> socket.abort()
            State.OPEN -> socket.closeQuietly()
            State.CLOSED -> Unit
        }
    }
}
