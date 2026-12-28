package com.stellarorion.strategy.network.table

import com.stellarorion.strategy.network.SessionOwner
import com.stellarorion.strategy.network.TableScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SessionOwnerTest {
    @Test(timeout = 15_000)
    fun lifecycleWorkRunsWhenTheOrdinaryMailboxIsFull() = runBlocking {
        val owner = ProbeOwner()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        assertTrue(owner.offer {
            entered.complete(Unit)
            release.await()
        })
        entered.await()
        repeat(32) { assertTrue(owner.offer { }) }
        assertFalse(owner.offer { })

        val cleaned = CompletableDeferred<Unit>()
        assertTrue(owner.offerLifecycle { cleaned.complete(Unit) })
        release.complete(Unit)
        withTimeout(5_000) { cleaned.await() }
        owner.close()
        withTimeout(5_000) { owner.finished.await() }
    }

    @Test(timeout = 15_000)
    fun saturatedCloseCompletesEveryCaller() = runBlocking {
        val owner = ProbeOwner()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        assertTrue(owner.offer {
            entered.complete(Unit)
            release.await()
        })
        entered.await()
        repeat(32) { assertTrue(owner.offer { }) }

        val attempts = CountDownLatch(40)
        val callers = List(40) { sequence ->
            async(Dispatchers.Default) {
                attempts.countDown()
                runCatching { owner.execute { sequence } }
            }
        }
        assertTrue(withContext(Dispatchers.IO) { attempts.await(5, TimeUnit.SECONDS) })
        owner.close()
        val results = withTimeout(5_000) { callers.awaitAll() }
        assertTrue(results.all { it.isFailure })
        release.complete(Unit)
        withTimeout(5_000) { owner.finished.await() }
    }

    private class ProbeOwner : SessionOwner(1, TableScreen.Connecting) {
        val finished = CompletableDeferred<Unit>()

        fun offer(event: suspend () -> Unit): Boolean = enqueue(event)
        fun offerLifecycle(event: suspend () -> Unit): Boolean = enqueueLifecycle(event)
        suspend fun <T> execute(event: suspend () -> T): T = call(event)

        override fun closeResources() {
            finished.complete(Unit)
        }
    }
}
