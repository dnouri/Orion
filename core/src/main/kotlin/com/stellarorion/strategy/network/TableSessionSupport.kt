package com.stellarorion.strategy.network

import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.network.relay.RelayClient
import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.PacketStream
import com.stellarorion.strategy.network.transport.PacketWriter
import com.stellarorion.strategy.network.transport.abort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

private const val MAILBOX_CAPACITY = 32
private const val LIFECYCLE_CAPACITY = 32

private data class OwnerEvent(
    val generation: Long,
    val runAfterClose: Boolean = false,
    val action: suspend () -> Unit
)

internal abstract class SessionOwner(
    internal val generation: Long,
    initial: TableScreen
) : Closeable {
    private val ownerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "orion-table-owner").apply { isDaemon = true }
    }
    private val ownerDispatcher = ownerExecutor.asCoroutineDispatcher()
    private val ownerScope = CoroutineScope(SupervisorJob() + ownerDispatcher)
    private val mailbox = Channel<OwnerEvent>(MAILBOX_CAPACITY)
    private val lifecycle = Channel<OwnerEvent>(LIFECYCLE_CAPACITY)
    private val calls = ConcurrentHashMap.newKeySet<CompletableDeferred<*>>()
    private val alive = AtomicBoolean(true)
    private val ownerJob: Job

    @Volatile
    private var ownerThread: Thread? = null

    @Volatile
    private var finalized = false

    protected val timer = ScheduledThreadPoolExecutor(2).apply { removeOnCancelPolicy = true }

    protected val live: Boolean get() = alive.get()
    protected val mutableScreen = MutableStateFlow<TableScreen>(initial)
    val screen: StateFlow<TableScreen> = mutableScreen.asStateFlow()
    protected val mutableChat = MutableStateFlow<List<TableChat>>(emptyList())
    val chat: StateFlow<List<TableChat>> = mutableChat.asStateFlow()

    init {
        ownerJob = ownerScope.launch {
            ownerThread = Thread.currentThread()
            while (!finalized) {
                val event = nextEvent()
                if (event.generation != generation || (!event.runAfterClose && !live)) continue
                try {
                    event.action()
                } catch (_: Exception) {
                    close()
                }
            }
        }
        ownerJob.invokeOnCompletion { close() }
    }

    private suspend fun nextEvent(): OwnerEvent {
        lifecycle.tryReceive().getOrNull()?.let { return it }
        return select {
            lifecycle.onReceive { it }
            mailbox.onReceiveCatching { result ->
                if (result.isClosed && !live) {
                    OwnerEvent(generation, runAfterClose = true) { finishClose() }
                } else {
                    result.getOrThrow()
                }
            }
        }
    }

    protected fun enqueue(event: suspend () -> Unit): Boolean {
        if (!live) return false
        val accepted = mailbox.trySend(OwnerEvent(generation, action = event)).isSuccess
        return accepted && live
    }

    protected fun enqueueLifecycle(event: suspend () -> Unit): Boolean {
        if (!live) return false
        val accepted = lifecycle.trySend(OwnerEvent(generation, action = event)).isSuccess
        if (!accepted && live) close()
        return accepted && live
    }

    protected suspend fun <T> call(event: suspend () -> T): T {
        if (!live) throw closed()
        val result = CompletableDeferred<T>()
        calls += result
        result.invokeOnCompletion { calls -= result }
        if (!live) {
            result.completeExceptionally(closed())
            throw closed()
        }
        try {
            mailbox.send(OwnerEvent(generation) {
                if (!live || result.isCompleted) return@OwnerEvent
                try {
                    result.complete(event())
                } catch (failure: Throwable) {
                    result.completeExceptionally(failure)
                }
            })
            return result.await()
        } catch (failure: Throwable) {
            result.completeExceptionally(failure)
            throw failure
        } finally {
            calls -= result
        }
    }

    protected fun schedule(
        delayMillis: Long,
        lifecycle: Boolean = false,
        event: suspend () -> Unit
    ) {
        try {
            timer.schedule({
                if (lifecycle) enqueueLifecycle(event) else enqueue(event)
            }, delayMillis, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            if (live) close()
        }
    }

    final override fun close() {
        if (!alive.compareAndSet(true, false)) {
            if (Thread.currentThread() === ownerThread && !finalized) finishClose()
            return
        }
        cancelCalls()
        mailbox.cancel()
        if (Thread.currentThread() === ownerThread) {
            finishClose()
        } else {
            lifecycle.trySend(OwnerEvent(generation, runAfterClose = true) { finishClose() })
        }
    }

    private fun cancelCalls() {
        calls.forEach { it.completeExceptionally(closed()) }
    }

    private fun finishClose() {
        if (finalized) return
        finalized = true
        try {
            runCatching { closeResources() }
        } finally {
            cancelCalls()
            mailbox.cancel()
            lifecycle.cancel()
            timer.shutdownNow()
            mutableScreen.value = TableScreen.Closed
            mutableChat.value = emptyList()
            runCatching { ownerScope.cancel() }
            runCatching { ownerDispatcher.close() }
            ownerExecutor.shutdown()
        }
    }

    protected abstract fun closeResources()

    private fun closed() = CancellationException("Table is closed")
}

internal class TokenBucket(private val ratePerSecond: Int, private val capacity: Int) {
    private var remaining = capacity.toDouble()
    private var last = System.nanoTime()

    fun take(): Boolean {
        val now = System.nanoTime()
        remaining = minOf(capacity.toDouble(), remaining + (now - last) * ratePerSecond / 1_000_000_000.0)
        last = now
        if (remaining < 1.0) return false
        remaining -= 1.0
        return true
    }
}

internal interface HostLink : Closeable {
    val id: Long
    val isOpen: Boolean
    fun offer(packet: Packet): Boolean
}

internal interface ClientLink : Closeable {
    fun offer(packet: Packet): Boolean
}

internal class DirectLink(
    override val id: Long,
    val socket: SSLSocket,
    val stream: PacketStream,
    scope: CoroutineScope,
    private val onClosed: () -> Unit
) : HostLink, ClientLink {
    private val closed = AtomicBoolean()
    private val writer = PacketWriter(scope, stream, onClose = { close() })

    override val isOpen: Boolean get() = !closed.get() && !socket.isClosed

    override fun offer(packet: Packet): Boolean {
        val offered = isOpen && writer.offer(packet)
        if (!offered) close()
        return offered
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { writer.close() }
        runCatching { socket.abort() }
        onClosed()
    }
}

internal class RelayHostLink(
    override val id: Long,
    private val client: RelayClient,
    private val onClosed: () -> Unit
) : HostLink {
    private val closed = AtomicBoolean()

    override val isOpen: Boolean get() = !closed.get()

    override fun offer(packet: Packet): Boolean {
        val offered = isOpen && client.sendGame(packet.kind, packet.body, id)
        if (!offered) close()
        return offered
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { client.removeGuest(id) }
        onClosed()
    }
}

internal class RelayClientLink(
    private val client: RelayClient,
    private val onClosed: () -> Unit
) : ClientLink {
    private val closed = AtomicBoolean()

    override fun offer(packet: Packet): Boolean {
        val offered = !closed.get() && client.sendGame(packet.kind, packet.body)
        if (!offered) close()
        return offered
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { client.close() }
        onClosed()
    }
}

internal data class CachedSubmission(val seq: Long, val order: Order, val result: MoveResult)

internal class HostBinding(val seat: Seat) {
    var sessionGeneration = 0L
    var bindingGeneration = 0L
    var expectedSequence = 1L
    var inFlight = false
    var cache: CachedSubmission? = null
    var cachedPosition: TableScreen.Playing? = null
    val commands = TokenBucket(10, 16)
    val chats = TokenBucket(2, 4)
}
