package com.stellarorion.strategy.network.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.IOException

/** The caller supplies a scope for blocking I/O. Both limits include the in-flight frame. */
class PacketWriter(
    scope: CoroutineScope,
    private val stream: PacketStream,
    private val maxFrames: Int = 8,
    private val maxBytes: Int = 1024 * 1024,
    private val writeTimeoutMs: Int = 5_000,
    private val onClose: () -> Unit = {}
) : Closeable {
    init {
        require(maxFrames > 0 && maxBytes > Packet.HEADER_BYTES && writeTimeoutMs > 0)
    }

    private val packets = Channel<Packet>(maxFrames)
    private val lock = Any()
    private var closed = false
    private var frames = 0

    @Volatile
    var queuedBytes = 0
        private set

    @Volatile
    var lastProgressNanos = System.nanoTime()
        private set

    val job: Job = scope.launch {
        try {
            for (packet in packets) {
                stream.write(packet, writeTimeoutMs)
                synchronized(lock) {
                    if (closed) return@launch
                    frames--
                    queuedBytes -= Packet.HEADER_BYTES + packet.body.size
                    lastProgressNanos = System.nanoTime()
                }
            }
        } catch (_: IOException) {
            // A failed peer must not cancel the caller's other connections.
        }
    }

    init {
        job.invokeOnCompletion { close() }
    }

    fun offer(packet: Packet): Boolean {
        synchronized(lock) {
            if (closed) return false
            if (frames < maxFrames && packet.body.size <= maxBytes - queuedBytes - Packet.HEADER_BYTES) {
                val snapshot = Packet(packet.kind, packet.body.copyOf(), packet.route)
                if (frames++ == 0) lastProgressNanos = System.nanoTime()
                queuedBytes += Packet.HEADER_BYTES + snapshot.body.size
                if (packets.trySend(snapshot).isSuccess) return true
            }
        }
        close()
        return false
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            frames = 0
            queuedBytes = 0
        }
        packets.cancel()
        stream.close()
        onClose()
    }
}
