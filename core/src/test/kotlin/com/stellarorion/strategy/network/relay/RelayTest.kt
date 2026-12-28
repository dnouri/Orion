package com.stellarorion.strategy.network.relay

import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.PacketStream
import com.stellarorion.strategy.network.transport.Preface
import com.stellarorion.strategy.network.transport.PrivateTls
import com.stellarorion.strategy.network.transport.TlsIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

class RelayTest {
    private val timer = ScheduledThreadPoolExecutor(2).apply { removeOnCancelPolicy = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val servers = mutableListOf<RelayServer>()
    private val clients = mutableListOf<RelayClient>()
    private val address get() = servers.last().boundAddress

    @After
    fun stop() {
        clients.forEach { it.close() }
        servers.forEach { it.close() }
        scope.cancel()
        timer.shutdownNow()
    }

    @Test(timeout = 15_000)
    fun ownerAndTwoGuestsExchangeOpaqueFramesWithRelayStampedSources() {
        start()
        val room = Room()
        val owner = owner(room)
        val one = guest(room)
        val first = owner.up()
        val two = guest(room)
        val second = owner.up()
        assertNotEquals(first, second)
        val bytes = byteArrayOf(0, -1, 7)
        assertFalse(one.client.sendGame(7, bytes, second))
        assertFalse(owner.client.sendGame(7, bytes))
        assertFalse(owner.client.sendGame(7, bytes, Long.MAX_VALUE))
        assertFalse(one.client.sendGame(256, bytes))
        assertFalse(one.client.sendGame(7, ByteArray(0)))
        assertFalse(one.client.sendGame(7, ByteArray(512 * 1024 + 1)))
        assertTrue(one.client.sendGame(0, bytes))
        owner.game(first, 0, bytes)
        assertTrue(two.client.sendGame(255, bytes))
        owner.game(second, 255, bytes)
        val view = ByteArray(512 * 1024) { it.toByte() }
        assertTrue(owner.client.sendGame(8, view, second))
        assertTrue(owner.client.sendGame(9, bytes, first))
        one.game(0, 9, bytes)
        two.game(0, 8, view)
    }

    @Test(timeout = 15_000)
    fun wrongPinKeyRoomVersionAndSecondOwnerFailBeforeMembership() {
        val relay = start()
        val room = Room()
        val owner = owner(room)
        assertThrows(SSLHandshakeException::class.java) {
            RelayClient.connectGuest(address, TlsIdentity.generate().pin, room.id, room.key, scope, timer) {}
        }
        assertThrows(ProtocolException::class.java) { guest(Room()) }
        assertThrows(ProtocolException::class.java) { guest(Room(room.id)) }
        assertThrows(ProtocolException::class.java) { owner(room) }
        assertThrows(IllegalArgumentException::class.java) { owner(Room(ByteArray(15))) }
        assertThrows(IllegalArgumentException::class.java) { guest(Room(room.id, ByteArray(31))) }
        for (request in listOf(hello(room, version = 99), hello(room, role = 99), hello(Room(room.id)), hello(Room()))) {
            raw { socket, stream ->
                stream.write(request)
                val refused = stream.read { _, _ -> 1 }
                assertEquals(3, refused.kind)
                assertEquals(0L, refused.route)
                assertArrayEquals(byteArrayOf(0), refused.body)
                expectClosed(socket)
            }
        }
        val guest = guest(room)
        exchange(owner, guest, owner.up())
        assertEquals(1, relay.roomCount)
        await { relay.connectionCount == 2 }
    }

    @Test(timeout = 15_000)
    fun guestDepartureRemovesOnlyThatBindingAndItsIdIsNotReused() {
        val relay = start()
        val room = Room()
        val owner = owner(room)
        val first = guest(room)
        val departed = owner.up()
        val second = guest(room)
        val remaining = owner.up()
        first.close()
        first.close()
        assertEquals(RelayEvent.PeerDown(departed), owner.next())
        val replacement = guest(room)
        val fresh = owner.up()
        assertNotEquals(departed, fresh)
        assertFalse(owner.client.sendGame(1, byteArrayOf(7), departed))
        exchange(owner, second, remaining)
        exchange(owner, replacement, fresh)
        await { relay.connectionCount == 3 && relay.guestCount == 2 }
    }

    @Test(timeout = 15_000)
    fun ownerDepartureClosesAllOfItsGuestsWithoutPromotionOrStaleRoomCleanup() {
        val relay = start()
        val other = ActiveRoom()
        val room = Room()
        val firstOwner = owner(room)
        val one = guest(room)
        val two = guest(room)
        firstOwner.up()
        firstOwner.up()
        firstOwner.close()
        assertEquals(RelayEvent.Closed, one.next())
        assertEquals(RelayEvent.Closed, two.next())
        assertFalse(one.client.sendGame(1, byteArrayOf(1)))
        assertThrows(ProtocolException::class.java) { guest(room) }
        val replacement = Room(room.id)
        val secondOwner = owner(replacement)
        assertThrows(ProtocolException::class.java) { guest(room) }
        val newGuest = guest(replacement)
        exchange(secondOwner, newGuest, secondOwner.up())
        other.check()
        await { relay.roomCount == 2 && relay.connectionCount == 4 }
    }

    @Test(timeout = 15_000)
    fun invitationCannotCreateARoomAfterTheOwnerLeaves() {
        val relay = start()
        val room = Room()
        val owner = owner(room)
        val formerGuest = guest(room)
        owner.up()
        owner.close()
        assertEquals(RelayEvent.Closed, formerGuest.next())
        val missing = hello(room, role = 1)
        for (request in listOf(missing, Packet(1, missing.body + room.key))) {
            raw { socket, stream ->
                stream.write(request)
                assertEquals(3, stream.read { _, _ -> 1 }.kind)
                expectClosed(socket)
            }
        }
        assertEquals(0, relay.roomCount)
        val replacement = Room(room.id)
        val nextOwner = owner(replacement)
        assertThrows(ProtocolException::class.java) { guest(room) }
        exchange(nextOwner, guest(replacement), nextOwner.up())
    }

    @Test(timeout = 15_000)
    fun creatorCredentialHasAFixedSizeAndCannotBeSharedAsARoomKey() {
        assertThrows(IllegalArgumentException::class.java) {
            RelayServer(identity, InetSocketAddress(0), creatorCredential = ByteArray(31))
        }
        start()
        assertThrows(IllegalArgumentException::class.java) { owner(Room(), ByteArray(33)) }
        assertThrows(ProtocolException::class.java) { owner(Room(), random(32)) }
        assertThrows(ProtocolException::class.java) { owner(Room(key = creatorCredential)) }
        ActiveRoom().check()
    }

    @Test(timeout = 15_000)
    fun ownerCanReleaseOnlyItsOwnGuestSlotAndTheRemovedSocketCloses() {
        val relay = start(RelayLimits(maxGuestsPerRoom = 2))
        val other = ActiveRoom()
        val room = Room()
        val owner = owner(room)
        val kept = guest(room)
        val remaining = owner.up()
        rawGuest(room) { socket, _ ->
            val evicted = owner.up()
            assertThrows(ProtocolException::class.java) { guest(room) }
            assertFalse(kept.client.removeGuest(evicted))
            assertFalse(owner.client.removeGuest(other.id))
            assertFalse(owner.client.removeGuest(0))
            assertTrue(owner.client.removeGuest(evicted))
            expectClosed(socket)
            assertEquals(RelayEvent.PeerDown(evicted), owner.next())
            assertFalse(owner.client.removeGuest(evicted))
            await { relay.guestCount == 2 && relay.connectionCount == 4 }
            val replacement = guest(room)
            val fresh = owner.up()
            assertNotEquals(evicted, fresh)
            exchange(owner, replacement, fresh)
            exchange(owner, kept, remaining)
            other.check()
        }
    }

    @Test(timeout = 15_000)
    fun roleSwitchesAndGuestToGuestRoutesCloseOnlyTheSender() {
        start()
        val active = ActiveRoom()
        val room = Room()
        val owner = owner(room)
        val admitted = guest(room)
        val recipient = owner.up()
        for (packet in listOf(
            hello(Room(), role = 1), hello(room), Packet(6, byteArrayOf(1, 2), recipient),
            Packet(8, byteArrayOf(0), recipient)
        )) {
            rawGuest(room) { socket, stream ->
                val offender = owner.up()
                writeForDisconnect(stream, packet)
                expectClosed(socket)
                assertEquals(RelayEvent.PeerDown(offender), owner.next())
            }
            exchange(owner, admitted, recipient)
        }
        active.check()
    }

    @Test(timeout = 15_000)
    fun ownerCannotBroadcastWithAnEmptyRoute() {
        start()
        val room = Room()
        raw { socket, stream ->
            stream.write(Packet(1, hello(room, role = 1).body + creatorCredential))
            assertEquals(2, stream.read { _, _ -> 1 }.kind)
            val guest = guest(room)
            assertEquals(4, stream.read { _, _ -> 1 }.kind)
            writeForDisconnect(stream, Packet(6, byteArrayOf(1, 2), 0))
            expectClosed(socket)
            assertEquals(RelayEvent.Closed, guest.next())
        }
    }

    @Test(timeout = 15_000)
    fun startingAHelloDoesNotExtendItsHandshakeDeadline() {
        val relay = start(RelayLimits(handshakeTimeoutMs = 600))
        raw { socket, _ ->
            socket.outputStream.write(1)
            expectClosed(socket)
        }
        await { relay.connectionCount == 0 }
    }

    @Test(timeout = 15_000)
    fun oversizedGameHeaderIsRejectedWithoutWaitingForABody() {
        start()
        val active = ActiveRoom()
        val room = Room()
        val owner = owner(room)
        rawGuest(room) { socket, _ ->
            val id = owner.up()
            socket.outputStream.write(header(512 * 1024 + 2))
            expectClosed(socket)
            assertEquals(RelayEvent.PeerDown(id), owner.next())
        }
        active.check()
    }

    @Test(timeout = 15_000)
    fun partialFrameAndSilentMemberLoseTheirSlots() {
        val relay = start(RelayLimits(frameTimeoutMs = 300, idleTimeoutMs = 1_000))
        val room = Room()
        val owner = owner(room)
        rawGuest(room) { socket, _ ->
            val id = owner.up()
            socket.outputStream.write(header(32))
            expectClosed(socket)
            assertEquals(RelayEvent.PeerDown(id), owner.next())
        }
        assertEquals(RelayEvent.Closed, owner.next())
        await { relay.roomCount == 0 && relay.connectionCount == 0 }
    }

    @Test(timeout = 15_000)
    fun frameRateAbuseDoesNotStarveAnIndependentRoom() {
        start(RelayLimits(framesPerSecond = 1, burstFrames = 1))
        val healthy = ActiveRoom()
        val room = Room()
        val owner = owner(room)
        rawGuest(room) { socket, stream ->
            val id = owner.up()
            stream.write(Packet(6, byteArrayOf(3, 5)))
            stream.write(Packet(6, byteArrayOf(3, 6)))
            expectClosed(socket)
            owner.game(id, 3, byteArrayOf(5))
            assertEquals(RelayEvent.PeerDown(id), owner.next())
        }
        healthy.check()
    }

    @Test(timeout = 15_000)
    fun byteRateAbuseDoesNotStarveAnIndependentRoom() {
        start(RelayLimits(bytesPerSecond = 1, burstBytes = 15))
        val healthy = ActiveRoom()
        val room = Room()
        val owner = owner(room)
        rawGuest(room) { socket, stream ->
            val id = owner.up()
            stream.write(Packet(6, byteArrayOf(1, 2, 3)))
            expectClosed(socket)
            assertEquals(RelayEvent.PeerDown(id), owner.next())
        }
        healthy.check()
    }

    @Test(timeout = 15_000)
    fun writerAndServerByteLimitsIncludeTheHeaderAndDoNotCloseOtherRooms() {
        for (limits in listOf(RelayLimits(maxWriterBytes = 64), RelayLimits(maxQueuedBytes = 64))) {
            val relay = start(limits)
            val healthy = ActiveRoom()
            val room = ActiveRoom()
            assertTrue(room.owner.client.sendGame(2, ByteArray(51), room.id))
            assertEquals(RelayEvent.PeerDown(room.id), room.owner.next())
            assertEquals(RelayEvent.Closed, room.guest.next())
            healthy.check()
            await { relay.queuedBytes == 0 }
            relay.close()
        }
    }

    @Test(timeout = 15_000)
    fun nonReadingGuestCannotBlockAnotherRoomOrRetainItsWriteBudget() {
        val relay = start(RelayLimits(frameTimeoutMs = 1_000))
        val healthy = ActiveRoom()
        val room = Room()
        val owner = owner(room)
        rawGuest(room, receiveBuffer = 1_024) { _, _ ->
            val id = owner.up()
            assertTrue(owner.client.sendGame(9, ByteArray(512 * 1024), id))
            await { relay.queuedBytes >= 512 * 1024 }
            healthy.check()
            assertEquals(RelayEvent.PeerDown(id), owner.next())
            await { relay.queuedBytes == 0 }
        }
        healthy.check()
    }

    @Test(timeout = 15_000)
    fun fullGlobalQueueReclaimsASlowGuestWhileAnotherRoomExchangesFrames() {
        val body = ByteArray(512 * 1024)
        val frameBytes = 13 + 1 + body.size
        val relay = start(RelayLimits(maxQueuedBytes = 2 * frameBytes))
        val healthy = ActiveRoom()
        val room = Room()
        val owner = owner(room)
        rawGuest(room, receiveBuffer = 1_024) { _, _ ->
            val first = owner.up()
            rawGuest(room, receiveBuffer = 1_024) { _, _ ->
                val second = owner.up()
                assertTrue(owner.client.sendGame(9, body, first))
                assertTrue(owner.client.sendGame(9, body, second))
                await { relay.queuedBytes == 2 * frameBytes }
                healthy.check()
                val removed = (owner.next() as RelayEvent.PeerDown).peerId
                assertTrue(removed == first || removed == second)
                await { relay.connectionCount == 4 && relay.queuedBytes == frameBytes }
                healthy.check()
                assertEquals(frameBytes, relay.queuedBytes)
            }
        }
        await { relay.queuedBytes == 0 }
        healthy.check()
    }

    @Test(timeout = 15_000)
    fun reclaimingABlockedOwnerDissolvesOnlyThatRoomAndAllowsNewMembers() {
        val body = ByteArray(512 * 1024)
        val frameBytes = 13 + 1 + body.size
        val relay = start(RelayLimits(maxQueuedBytes = frameBytes))
        val healthy = ActiveRoom()
        val room = Room()
        raw(receiveBuffer = 1_024) { _, stream ->
            stream.write(Packet(1, hello(room, role = 1).body + creatorCredential))
            assertEquals(2, stream.read { _, _ -> 1 }.kind)
            val guest = guest(room)
            assertEquals(4, stream.read { _, _ -> 1 }.kind)
            assertTrue(guest.client.sendGame(9, body))
            await { relay.queuedBytes == frameBytes }
            val next = ActiveRoom()
            assertEquals(RelayEvent.Closed, guest.next())
            await { relay.roomCount == 2 && relay.connectionCount == 4 }
            next.check()
            healthy.check()
        }
    }

    @Test(timeout = 15_000)
    fun roomAndGuestLimitsFailClosedAndReleaseCapacityAfterDeparture() {
        val relay = start(RelayLimits(maxRooms = 1, maxGuestsPerRoom = 1))
        val room = Room()
        val owner = owner(room)
        val guest = guest(room)
        val id = owner.up()
        assertThrows(ProtocolException::class.java) { owner(Room()) }
        assertThrows(ProtocolException::class.java) { guest(room) }
        exchange(owner, guest, id)
        guest.close()
        assertEquals(RelayEvent.PeerDown(id), owner.next())
        val next = guest(room)
        exchange(owner, next, owner.up())
        owner.close()
        assertEquals(RelayEvent.Closed, next.next())
        await { relay.roomCount == 0 }
        ActiveRoom().check()
    }

    @Test(timeout = 15_000)
    fun pendingTlsSocketsCountAgainstBothGlobalAndAddressCapsAndExpire() {
        for (limits in listOf(
            RelayLimits(maxConnections = 1, handshakeTimeoutMs = 800),
            RelayLimits(maxPerAddress = 1, handshakeTimeoutMs = 800)
        )) {
            val relay = start(limits)
            Socket().use { stalled ->
                stalled.connect(address)
                await { relay.connectionCount == 1 }
                Socket().use { excess ->
                    excess.connect(address)
                    expectClosed(excess)
                }
                assertEquals(1, relay.connectionCount)
                expectClosed(stalled)
                await { relay.connectionCount == 0 }
            }
            owner(Room())
            assertEquals(1, relay.roomCount)
            relay.close()
        }
    }

    @Test(timeout = 15_000)
    fun shutdownReleasesListenerConnectionsPendingHandshakesAndAllRooms() {
        val relay = start()
        val active = ActiveRoom()
        Socket().use { pending ->
            pending.connect(address)
            await { relay.connectionCount == 3 }
            val bound = address
            relay.close()
            relay.close()
            expectClosed(pending)
            assertEquals(RelayEvent.Closed, active.owner.next())
            assertEquals(RelayEvent.Closed, active.guest.next())
            assertEquals(0, relay.roomCount)
            assertEquals(0, relay.connectionCount)
            assertEquals(0, relay.queuedBytes)
            assertThrows(IOException::class.java) { Socket().use { it.connect(bound, 500) } }
        }
    }

    @Test(timeout = 15_000)
    fun cancellingTheCallingScopeClosesItsLiveConnections() {
        val relay = start()
        val active = ActiveRoom()
        scope.cancel()
        await { relay.connectionCount == 0 && relay.roomCount == 0 }
        assertFalse(active.guest.client.sendGame(1, byteArrayOf(1)))
    }

    private fun start(limits: RelayLimits = RelayLimits()) = RelayServer(
        identity, InetSocketAddress(InetAddress.getLoopbackAddress(), 0), limits, creatorCredential
    ).also { servers.add(it); it.start() }

    private class Room(val id: ByteArray = random(16), val key: ByteArray = random(32))

    private fun owner(room: Room, credential: ByteArray = creatorCredential) = Peer { events ->
        RelayClient.connectOwner(address, identity.pin, room.id, room.key, credential, scope, timer, events)
    }

    private fun guest(room: Room) = Peer { events ->
        RelayClient.connectGuest(address, identity.pin, room.id, room.key, scope, timer, events)
    }

    private inner class ActiveRoom {
        private val room = Room()
        val owner = owner(room)
        val guest = guest(room)
        val id = owner.up()
        fun check() = exchange(owner, guest, id)
    }

    private fun exchange(owner: Peer, guest: Peer, id: Long) {
        assertTrue(guest.client.sendGame(42, byteArrayOf(2)))
        owner.game(id, 42, byteArrayOf(2))
        assertTrue(owner.client.sendGame(43, byteArrayOf(3), id))
        guest.game(0, 43, byteArrayOf(3))
    }

    private inner class Peer(connect: ((RelayEvent) -> Unit) -> RelayClient) : Closeable {
        private val events = LinkedBlockingQueue<RelayEvent>()
        val client = connect { events.add(it) }.also(clients::add)
        fun next(): RelayEvent = events.poll(3, TimeUnit.SECONDS) ?: error("Missing relay event")
        fun up() = (next() as RelayEvent.PeerUp).peerId.also { assertTrue(it > 0) }
        fun game(peerId: Long, kind: Int, bytes: ByteArray) {
            val event = next() as RelayEvent.Game
            assertEquals(peerId, event.sourcePeerId)
            assertEquals(kind, event.kind)
            assertArrayEquals(bytes, event.body)
        }
        override fun close() = client.close()
    }

    private fun rawGuest(room: Room, receiveBuffer: Int? = null, block: (SSLSocket, PacketStream) -> Unit) =
        raw(receiveBuffer) { socket, stream ->
            stream.write(hello(room))
            assertEquals(2, stream.read { _, _ -> 1 }.kind)
            block(socket, stream)
        }

    private fun raw(receiveBuffer: Int? = null, block: (SSLSocket, PacketStream) -> Unit) {
        PrivateTls.connect(address, identity.pin, timer) { socket ->
            if (receiveBuffer != null) socket.receiveBufferSize = receiveBuffer
        }.use { socket ->
            PacketStream(socket, Preface.RELAY, timer).use { block(socket, it) }
        }
    }

    private fun hello(room: Room, version: Int = Preface.MAJOR, role: Int = 2) =
        Packet(1, byteArrayOf(version.toByte(), role.toByte()) + room.id + room.key)

    private fun header(length: Int) = ByteBuffer.allocate(13).put(6).putInt(length).putLong(0).array()

    private fun writeForDisconnect(stream: PacketStream, packet: Packet) {
        try {
            stream.write(packet)
        } catch (_: IOException) {
        }
    }

    private fun expectClosed(socket: Socket) {
        if (socket.isClosed) return
        try {
            socket.soTimeout = 2_000
            val input = socket.getInputStream()
            if (socket is SSLSocket) {
                assertEquals(-1, input.read())
            } else {
                // A plain socket can observe JSSE's TLS alerts before EOF.
                val tail = input.readNBytes(15)
                assertTrue(tail.isEmpty() || tail.size <= 14 && tail[0] == 21.toByte())
            }
        } catch (_: SocketException) {
        } catch (_: SSLException) {
        }
    }

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition()) {
            if (System.nanoTime() >= end) fail("Relay condition timed out")
            Thread.sleep(5)
        }
    }

    private companion object {
        val identity = TlsIdentity.generate()
        val random = SecureRandom()
        val creatorCredential = random(32)
        fun random(size: Int) = ByteArray(size).also(random::nextBytes)
    }
}
