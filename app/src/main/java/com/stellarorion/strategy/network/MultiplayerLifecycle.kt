package com.stellarorion.strategy.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

sealed interface MultiplayerLifecycle {
    val generation: Long

    data class Closed(override val generation: Long = 0L) : MultiplayerLifecycle
    data class Opening(override val generation: Long) : MultiplayerLifecycle
    data class Attached(override val generation: Long) : MultiplayerLifecycle
}

internal class MultiplayerLifecycleController {
    private val lock = Any()
    private val _state = MutableStateFlow<MultiplayerLifecycle>(MultiplayerLifecycle.Closed())
    val state: StateFlow<MultiplayerLifecycle> = _state.asStateFlow()

    val generation: Long get() = _state.value.generation

    fun beginOpening(): MultiplayerLifecycle.Opening = synchronized(lock) {
        MultiplayerLifecycle.Opening(generation + 1).also { opening ->
            _state.value = opening
        }
    }

    fun attach(opening: MultiplayerLifecycle.Opening): Boolean = synchronized(lock) {
        if (_state.value !== opening) {
            false
        } else {
            _state.value = MultiplayerLifecycle.Attached(opening.generation)
            true
        }
    }

    fun releaseOpening(opening: MultiplayerLifecycle.Opening): Boolean = synchronized(lock) {
        if (_state.value !== opening) {
            false
        } else {
            _state.value = MultiplayerLifecycle.Closed(opening.generation)
            true
        }
    }

    fun close() = synchronized(lock) {
        _state.value = MultiplayerLifecycle.Closed(generation + 1)
    }

    fun localGeneration(): Long? = synchronized(lock) {
        (_state.value as? MultiplayerLifecycle.Closed)?.generation
    }

    fun isLocalGenerationCurrent(generation: Long): Boolean = synchronized(lock) {
        _state.value == MultiplayerLifecycle.Closed(generation)
    }

    fun runLocal(generation: Long, block: () -> Unit): Boolean = synchronized(lock) {
        if (!isLocalGenerationCurrent(generation)) {
            false
        } else {
            block()
            true
        }
    }

    private fun isOpeningCurrent(opening: MultiplayerLifecycle.Opening): Boolean = synchronized(lock) {
        _state.value === opening
    }

    suspend fun <T> openOwned(
        opening: MultiplayerLifecycle.Opening,
        open: suspend () -> T,
        transfer: (T) -> Boolean,
        close: (T) -> Unit
    ): Boolean {
        var unowned: T? = null
        return try {
            withContext(Dispatchers.IO) {
                val opened = open()
                withContext(NonCancellable) { unowned = opened }
            }
            val opened = unowned ?: return false
            withContext(NonCancellable) {
                isOpeningCurrent(opening) && transfer(opened).also { transferred ->
                    if (transferred) unowned = null
                }
            }
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) throw cancelled
            false
        } catch (_: Exception) {
            false
        } finally {
            val stale = unowned
            unowned = null
            if (stale != null) withContext(NonCancellable) { close(stale) }
        }
    }
}
