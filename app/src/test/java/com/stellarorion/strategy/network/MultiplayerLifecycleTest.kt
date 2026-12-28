package com.stellarorion.strategy.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MultiplayerLifecycleTest {
    @Test
    fun controlledOpeningReservesBeforeIoAndKeepsGenerationOnAttachment() = runBlocking {
        val lifecycle = MultiplayerLifecycleController()
        val offlineGeneration = lifecycle.localGeneration()!!
        val openStarted = CompletableDeferred<Unit>()
        val openedResource = CompletableDeferred<FakeResource>()
        var localChanges = 0

        val opening = lifecycle.beginOpening()

        assertFalse(openStarted.isCompleted)
        assertEquals(MultiplayerLifecycle.Opening(opening.generation), lifecycle.state.value)
        assertNull(lifecycle.localGeneration())
        assertFalse(lifecycle.runLocal(offlineGeneration) { localChanges++ })
        assertFalse(lifecycle.runLocal(opening.generation) { localChanges++ })

        val openingResult = async {
            lifecycle.openOwned(
                opening = opening,
                open = {
                    openStarted.complete(Unit)
                    openedResource.await()
                },
                transfer = { lifecycle.attach(opening) },
                close = { it.closed = true }
            )
        }
        openStarted.await()
        assertEquals(MultiplayerLifecycle.Opening(opening.generation), lifecycle.state.value)
        assertNull(lifecycle.localGeneration())

        val resource = FakeResource()
        openedResource.complete(resource)

        assertTrue(openingResult.await())
        assertEquals(MultiplayerLifecycle.Attached(opening.generation), lifecycle.state.value)
        assertEquals(opening.generation, lifecycle.generation)
        assertNull(lifecycle.localGeneration())
        assertFalse(lifecycle.runLocal(opening.generation) { localChanges++ })
        assertFalse(resource.closed)
        assertEquals(0, localChanges)

        lifecycle.close()
        val closedGeneration = lifecycle.localGeneration()!!
        assertTrue(closedGeneration > opening.generation)
        assertTrue(lifecycle.runLocal(closedGeneration) { localChanges++ })
        assertEquals(1, localChanges)
    }

    @Test
    fun failedOpeningStaysReservedUntilItsOwnFailureReleasesIt() = runBlocking {
        val lifecycle = MultiplayerLifecycleController()
        val opening = lifecycle.beginOpening()
        var localChanges = 0

        val opened = lifecycle.openOwned<FakeResource>(
            opening = opening,
            open = { throw IOException("delimited failure") },
            transfer = { true },
            close = { it.closed = true }
        )

        assertFalse(opened)
        assertEquals(MultiplayerLifecycle.Opening(opening.generation), lifecycle.state.value)
        assertNull(lifecycle.localGeneration())
        assertFalse(lifecycle.runLocal(opening.generation) { localChanges++ })
        assertTrue(lifecycle.releaseOpening(opening))
        assertEquals(MultiplayerLifecycle.Closed(opening.generation), lifecycle.state.value)

        val offlineGeneration = lifecycle.localGeneration()!!
        assertTrue(lifecycle.runLocal(offlineGeneration) { localChanges++ })
        assertEquals(1, localChanges)
    }

    @Test
    fun tableClosingDuringOpenLetsCallerReleaseOpening() = runBlocking {
        val lifecycle = MultiplayerLifecycleController()
        val opening = lifecycle.beginOpening()

        val opened = lifecycle.openOwned<FakeResource>(
            opening = opening,
            open = { throw CancellationException("Table is closed") },
            transfer = { error("No table to transfer") },
            close = { error("No table to close") }
        )

        assertFalse(opened)
        assertTrue(lifecycle.releaseOpening(opening))
        assertEquals(MultiplayerLifecycle.Closed(opening.generation), lifecycle.state.value)
    }

    @Test
    fun callerCancellationPropagatesAndClosesResource() = runBlocking {
        val lifecycle = MultiplayerLifecycleController()
        val opening = lifecycle.beginOpening()
        val openStarted = CompletableDeferred<Unit>()
        val finishOpen = CompletableDeferred<Unit>()
        val resource = FakeResource()
        var openingReturned = false
        val caller = async {
            lifecycle.openOwned(
                opening = opening,
                open = {
                    withContext(NonCancellable) {
                        openStarted.complete(Unit)
                        finishOpen.await()
                    }
                    resource
                },
                transfer = { error("Cancelled caller must not transfer the table") },
                close = { it.closed = true }
            )
            openingReturned = true
        }
        openStarted.await()
        caller.cancel()
        finishOpen.complete(Unit)
        caller.join()

        assertTrue(caller.isCancelled)
        assertFalse(openingReturned)
        assertTrue(resource.closed)
    }

    @Test
    fun staleCompletionAndCleanupCannotReleaseAttachedReplacement() = runBlocking {
        val lifecycle = MultiplayerLifecycleController()
        val first = lifecycle.beginOpening()
        val firstStarted = CompletableDeferred<Unit>()
        val firstResource = CompletableDeferred<FakeResource>()
        var attached: FakeResource? = null

        val firstResult = async {
            lifecycle.openOwned(
                opening = first,
                open = {
                    firstStarted.complete(Unit)
                    firstResource.await()
                },
                transfer = { resource ->
                    lifecycle.attach(first).also { didAttach ->
                        if (didAttach) attached = resource
                    }
                },
                close = { it.closed = true }
            )
        }
        firstStarted.await()

        val replacement = lifecycle.beginOpening()
        val replacementResource = FakeResource()
        val replacementOpened = lifecycle.openOwned(
            opening = replacement,
            open = { replacementResource },
            transfer = { resource ->
                lifecycle.attach(replacement).also { didAttach ->
                    if (didAttach) attached = resource
                }
            },
            close = { it.closed = true }
        )
        assertTrue(replacementOpened)
        assertSame(replacementResource, attached)

        val staleResource = FakeResource()
        firstResource.complete(staleResource)

        assertFalse(firstResult.await())
        assertTrue(staleResource.closed)
        assertFalse(replacementResource.closed)
        assertFalse(lifecycle.releaseOpening(first))
        assertEquals(MultiplayerLifecycle.Attached(replacement.generation), lifecycle.state.value)
        assertSame(replacementResource, attached)
        assertNull(lifecycle.localGeneration())
        assertFalse(lifecycle.runLocal(first.generation) { attached = null })
        assertSame(replacementResource, attached)
    }

    @Test
    fun staleFailureCannotReleaseNewerOpening() = runBlocking {
        val lifecycle = MultiplayerLifecycleController()
        val first = lifecycle.beginOpening()
        val firstStarted = CompletableDeferred<Unit>()
        val failFirst = CompletableDeferred<Unit>()

        val firstResult = async {
            lifecycle.openOwned<FakeResource>(
                opening = first,
                open = {
                    firstStarted.complete(Unit)
                    failFirst.await()
                    throw IOException("late failure")
                },
                transfer = { true },
                close = { it.closed = true }
            )
        }
        firstStarted.await()
        val replacement = lifecycle.beginOpening()
        failFirst.complete(Unit)

        assertFalse(firstResult.await())
        assertFalse(lifecycle.releaseOpening(first))
        assertEquals(MultiplayerLifecycle.Opening(replacement.generation), lifecycle.state.value)
        assertNull(lifecycle.localGeneration())
        assertTrue(lifecycle.releaseOpening(replacement))
        assertEquals(MultiplayerLifecycle.Closed(replacement.generation), lifecycle.state.value)
    }

    @Test
    fun staleLocalStartLoadAndImportCannotCommitAfterFailureOrClose() {
        val lifecycle = MultiplayerLifecycleController()
        val startGeneration = lifecycle.localGeneration()!!
        var starts = 0
        var loads = 0
        var imports = 0

        val failedOpening = lifecycle.beginOpening()
        assertTrue(lifecycle.releaseOpening(failedOpening))
        assertFalse(lifecycle.runLocal(startGeneration) { starts++ })

        val loadGeneration = lifecycle.localGeneration()!!
        assertTrue(lifecycle.runLocal(loadGeneration) { loads++ })
        val importGeneration = lifecycle.localGeneration()!!
        lifecycle.beginOpening()
        lifecycle.close()

        assertFalse(lifecycle.runLocal(loadGeneration) { loads++ })
        assertFalse(lifecycle.runLocal(importGeneration) { imports++ })
        assertEquals(0, starts)
        assertEquals(1, loads)
        assertEquals(0, imports)

        val nextStartGeneration = lifecycle.localGeneration()!!
        assertTrue(lifecycle.runLocal(nextStartGeneration) { starts++ })
        assertTrue(lifecycle.runLocal(nextStartGeneration) { imports++ })
        assertEquals(1, starts)
        assertEquals(1, imports)
    }

    private class FakeResource {
        var closed = false
    }
}
