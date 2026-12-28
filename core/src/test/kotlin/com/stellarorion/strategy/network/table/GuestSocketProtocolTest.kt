package com.stellarorion.strategy.network.table

import com.stellarorion.strategy.domain.model.BattleFormation
import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GalaxySize
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.order.FleetId
import com.stellarorion.strategy.domain.order.FleetOp
import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.order.Reason
import com.stellarorion.strategy.domain.view.GuestSeat
import com.stellarorion.strategy.domain.view.MyDecision
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.network.Decision
import com.stellarorion.strategy.network.GuestFrame
import com.stellarorion.strategy.network.GuestPhase
import com.stellarorion.strategy.network.HostFrame
import com.stellarorion.strategy.network.HostPhase
import com.stellarorion.strategy.network.HostRoute
import com.stellarorion.strategy.network.HostedTable
import com.stellarorion.strategy.network.Invitation
import com.stellarorion.strategy.network.InvitationRoute
import com.stellarorion.strategy.network.MoveResult
import com.stellarorion.strategy.network.PlayerProfile
import com.stellarorion.strategy.network.PlayerTable
import com.stellarorion.strategy.network.TableScreen
import com.stellarorion.strategy.network.TableWire
import com.stellarorion.strategy.network.Tables
import com.stellarorion.strategy.network.WireResult
import com.stellarorion.strategy.network.transport.PacketStream
import com.stellarorion.strategy.network.transport.Preface
import com.stellarorion.strategy.network.transport.PrivateTls
import com.stellarorion.strategy.network.transport.TlsIdentity
import com.stellarorion.strategy.network.transport.abort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ScheduledThreadPoolExecutor
import javax.net.ssl.SSLSocket

class GuestSocketProtocolTest {
    private val timer = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val tables = mutableListOf<PlayerTable>()
    private val guests = mutableListOf<RawGuest>()

    @After
    fun tearDown() {
        guests.forEach { it.close() }
        tables.forEach { it.close() }
        timer.shutdownNow()
    }

    @Test(timeout = 45_000)
    fun rawGuestSocketRejectsWrongTurnForeignAndStaleOrders() = runBlocking {
        val endpoint = ServerSocket(0).use {
            InetSocketAddress(InetAddress.getLoopbackAddress(), it.localPort)
        }
        val host = Tables.host(
            HostRoute.Direct(endpoint, endpoint),
            "Orion",
            PlayerProfile("Host", RaceId.TERRAN)
        )
        tables += host
        val raw = RawGuest.connect(host.invite(GuestSeat.TWO), timer)
        guests += raw
        val application = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(application, Decision.ADMIT))
        assertTrue(raw.next() is HostFrame.Admitted)
        assertTrue(raw.next() is HostFrame.Lobby)
        assertTrue(host.start(RaceId.TERRAN, settings()))

        assertEquals(1L, raw.nextPosition().revision)
        assertTrue(host.playing().move!!.play(Order.EndStrategyTurn).result is MoveResult.Accepted)
        val guestTurn = raw.nextPosition()
        val end = GuestFrame.Submit(1, guestTurn.revision, Order.EndStrategyTurn)
        raw.send(end)
        val ended = raw.nextReply()
        assertTrue(ended.result is WireResult.Accepted)
        raw.send(end.copy(basedOn = ended.positionRevision))
        val changedBase = raw.nextReply()
        assertEquals(WireResult.Rejected(ended.positionRevision, Reason.STALE), changedBase.result)
        assertEquals(ended.positionRevision, changedBase.positionRevision)
        raw.send(end)
        assertEquals(ended.result, raw.nextReply().result)

        val wrong = GuestFrame.Submit(2, ended.positionRevision, Order.EndStrategyTurn)
        raw.send(wrong)
        val wrongTurn = raw.nextReply()
        assertEquals(Reason.WRONG_PHASE, (wrongTurn.result as WireResult.Rejected).reason)
        raw.send(wrong.copy(basedOn = guestTurn.revision))
        assertEquals(WireResult.Rejected(ended.positionRevision, Reason.STALE), raw.nextReply().result)
        raw.send(wrong)
        assertEquals(wrongTurn.result, raw.nextReply().result)

        val hostTurn = host.playing { it.revision == ended.positionRevision && it.move != null }
        assertTrue(hostTurn.move!!.play(Order.EndStrategyTurn).result is MoveResult.Accepted)
        val nextGuestTurn = raw.nextPosition()
        val hostFleet = host.snapshotForLocalSave()!!.fleets.first { it.empireId == "emp_host" }.id
        raw.send(GuestFrame.Submit(
            3,
            nextGuestTurn.revision,
            Order.Fleet(FleetId(hostFleet), FleetOp.Formation(BattleFormation.WEDGE))
        ))
        val foreign = raw.nextReply()
        assertEquals(Reason.UNAVAILABLE, (foreign.result as WireResult.Rejected).reason)

        raw.send(GuestFrame.Submit(4, guestTurn.revision, Order.EndStrategyTurn))
        val stale = raw.nextReply()
        assertEquals(Reason.STALE, (stale.result as WireResult.Rejected).reason)
    }

    @Test(timeout = 45_000)
    fun duplicateBurstIsBoundedAndCannotStallTheHost() = runBlocking {
        val endpoint = ServerSocket(0).use {
            InetSocketAddress(InetAddress.getLoopbackAddress(), it.localPort)
        }
        val host = Tables.host(
            HostRoute.Direct(endpoint, endpoint),
            "Orion",
            PlayerProfile("Host", RaceId.TERRAN)
        )
        tables += host
        val raw = RawGuest.connect(host.invite(GuestSeat.TWO), timer)
        guests += raw
        val application = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(application, Decision.ADMIT))
        assertTrue(raw.next() is HostFrame.Admitted)
        assertTrue(raw.next() is HostFrame.Lobby)
        assertTrue(host.start(RaceId.TERRAN, settings()))
        raw.nextPosition()
        assertTrue(host.playing().move!!.play(Order.EndStrategyTurn).result is MoveResult.Accepted)
        val guestTurn = raw.nextPosition()
        raw.send(GuestFrame.Submit(1, guestTurn.revision, Order.EndStrategyTurn))
        assertTrue(raw.nextReply().result is WireResult.Accepted)

        var replies = 0
        var closed = false
        try {
            var attempts = 0
            while (!closed && attempts++ < 64) {
                raw.send(GuestFrame.Submit(1, guestTurn.revision, Order.EndStrategyTurn))
                when (val frame = raw.next()) {
                    is HostFrame.Reply -> {
                        assertTrue(frame.result is WireResult.Accepted)
                        replies++
                    }
                    is HostFrame.Closed -> closed = true
                    else -> error("Unexpected frame $frame")
                }
            }
        } catch (_: IOException) {
            closed = true
        }
        assertTrue("The abusive peer must be disconnected", closed)
        assertTrue("Receipts must be bounded by ingress budget", replies in 1..32)
        assertTrue(host.screen.value is TableScreen.Playing)
        withTimeout(10_000) {
            while (runCatching { host.invite(GuestSeat.TWO) }.isFailure) delay(20)
        }
    }

    @Test(timeout = 45_000)
    fun joinedGuestClosesOnMalformedHostViewWithoutPublishingIt() = runBlocking {
        val endpoint = ServerSocket(0).use {
            InetSocketAddress(InetAddress.getLoopbackAddress(), it.localPort)
        }
        val host = Tables.host(
            HostRoute.Direct(endpoint, endpoint),
            "Orion",
            PlayerProfile("Host", RaceId.TERRAN)
        )
        tables += host
        assertTrue(host.start(RaceId.TERRAN, settings()))
        val valid = host.playing().view.copy(seat = Seat.TWO, decision = MyDecision.Waiting)
        val malformed = valid.copy(chart = valid.chart + valid.chart.first())

        val identity = TlsIdentity.generate()
        val server = PrivateTls.listen(
            PrivateTls.serverContext(identity),
            InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
            backlog = 1
        )
        val release = CompletableDeferred<Unit>()
        val fakeHost = launch(Dispatchers.IO) {
            server.accept().let { socket ->
                socket as SSLSocket
                PrivateTls.handshake(socket, timer)
                PacketStream(socket, Preface.GAME, timer).use { stream ->
                    val present = stream.read { kind, route ->
                        TableWire.guestLimit(kind, route, GuestPhase.PREAUTH, direct = true)
                    }
                    TableWire.decodeGuest(present, GuestPhase.PREAUTH, direct = true)
                    stream.write(TableWire.host(HostFrame.Admitted(GuestSeat.TWO)))
                    stream.write(TableWire.host(HostFrame.Position(1, malformed)))
                    release.await()
                }
            }
        }
        try {
            val address = server.localSocketAddress as InetSocketAddress
            val invitation = Invitation(
                InvitationRoute.Direct(address, identity.pin),
                ByteArray(32) { 7 },
                GuestSeat.TWO,
                System.currentTimeMillis() + 60_000
            )
            val joined = Tables.join(invitation, PlayerProfile("Guest", RaceId.PSILON))
            tables += joined
            joined.screen.await { it is TableScreen.Closed }
            assertTrue(joined.screen.value !is TableScreen.Playing)
        } finally {
            release.complete(Unit)
            fakeHost.join()
            server.close()
        }
    }

    private fun settings() = GameSettings(
        galaxySize = GalaxySize.SMALL,
        aiCount = 0,
        randomEventsEnabled = false,
        enableCrisis = false
    )

    private class RawGuest private constructor(
        private val socket: SSLSocket,
        private val stream: PacketStream
    ) {
        private var phase = HostPhase.AWAITING

        fun send(frame: GuestFrame) = stream.write(TableWire.guest(frame))

        fun next(): HostFrame {
            while (true) {
                val packet = stream.read { kind, route ->
                    TableWire.hostLimit(kind, route, phase, direct = true)
                }
                val frame = TableWire.decodeHost(packet, phase, direct = true)
                when (frame) {
                    is HostFrame.Ping -> send(GuestFrame.Pong())
                    is HostFrame.Admitted -> {
                        phase = HostPhase.ADMITTED
                        return frame
                    }
                    is HostFrame.Position -> {
                        phase = HostPhase.PLAYING
                        return frame
                    }
                    else -> return frame
                }
            }
        }

        fun nextPosition(): HostFrame.Position {
            while (true) {
                when (val frame = next()) {
                    is HostFrame.Position -> return frame
                    else -> error("Expected a position, received $frame")
                }
            }
        }

        fun nextReply(): HostFrame.Reply {
            while (true) {
                when (val frame = next()) {
                    is HostFrame.Reply -> return frame
                    else -> error("Expected a reply, received $frame")
                }
            }
        }

        fun close() {
            runCatching { stream.close() }
            socket.abort()
        }

        companion object {
            fun connect(invitation: Invitation, timer: ScheduledThreadPoolExecutor): RawGuest {
                val route = invitation.route as InvitationRoute.Direct
                val socket = PrivateTls.connect(route.address, route.pin, timer)
                val stream = PacketStream(socket, Preface.GAME, timer)
                val guest = RawGuest(socket, stream)
                val present = GuestFrame.Present(
                    invitation.ticketBytes(),
                    PlayerProfile("Raw guest", RaceId.PSILON)
                )
                try {
                    guest.send(present)
                } finally {
                    present.ticket.fill(0)
                }
                return guest
            }
        }
    }
}

private suspend fun <T> StateFlow<T>.await(predicate: (T) -> Boolean): T = withTimeout(10_000) {
    first(predicate)
}

private suspend fun HostedTable.playing(
    predicate: (TableScreen.Playing) -> Boolean = { true }
): TableScreen.Playing = screen.await {
    it is TableScreen.Playing && predicate(it)
} as TableScreen.Playing
