package com.stellarorion.strategy.network.table

import com.stellarorion.strategy.domain.model.BattleFormation
import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GalaxySize
import com.stellarorion.strategy.domain.model.HullSize
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.order.BlueprintSpec
import com.stellarorion.strategy.domain.order.ColonyOp
import com.stellarorion.strategy.domain.order.ComponentId
import com.stellarorion.strategy.domain.order.DisplayName
import com.stellarorion.strategy.domain.order.EmpireOp
import com.stellarorion.strategy.domain.order.FleetId
import com.stellarorion.strategy.domain.order.FleetOp
import com.stellarorion.strategy.domain.order.MarketSide
import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.order.Project
import com.stellarorion.strategy.domain.order.Reason
import com.stellarorion.strategy.domain.order.Resource
import com.stellarorion.strategy.domain.order.TaxPercent
import com.stellarorion.strategy.domain.view.GuestSeat
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.network.Decision
import com.stellarorion.strategy.network.HostFrame
import com.stellarorion.strategy.network.HostPhase
import com.stellarorion.strategy.network.HostRoute
import com.stellarorion.strategy.network.Invitation
import com.stellarorion.strategy.network.InvitationRoute
import com.stellarorion.strategy.network.MoveResult
import com.stellarorion.strategy.network.MoveWindow
import com.stellarorion.strategy.network.PlayerProfile
import com.stellarorion.strategy.network.PlayerTable
import com.stellarorion.strategy.network.TableScreen
import com.stellarorion.strategy.network.TableWire
import com.stellarorion.strategy.network.Tables
import com.stellarorion.strategy.network.relay.RelayServer
import com.stellarorion.strategy.network.transport.TlsIdentity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

@RunWith(Parameterized::class)
class TableLoopbackTest(private val mode: Mode) {
    enum class Mode { DIRECT, RELAY }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun modes() = Mode.entries.toList()
    }

    private val relayIdentity = TlsIdentity.generate()
    private val creatorCredential = ByteArray(32) { (it + 1).toByte() }
    private var relay: RelayServer? = null
    private val tables = mutableListOf<PlayerTable>()

    @After
    fun tearDown() {
        tables.forEach { it.close() }
        relay?.close()
    }

    @Test(timeout = 45_000)
    fun privateInvitationsApprovalOrdersPrivateViewsAndDepartureWorkEndToEnd() = runBlocking {
        val host = host()
        val fourInvite = host.invite(GuestSeat.FOUR)
        val twoInvite = host.invite(GuestSeat.TWO)
        assertNotEquals(fourInvite.forSharing(), twoInvite.forSharing())
        assertFalse(fourInvite.toString().contains(fourInvite.forSharing()))

        val two = join(twoInvite, "Mira", RaceId.PSILON)
        val four = join(fourInvite, "Dax", RaceId.DRACONIS)
        assertNull((two.screen.value as? TableScreen.Playing))
        assertNull((four.screen.value as? TableScreen.Playing))
        val applications = host.applications.await { it.size == 2 }
        assertEquals(setOf(GuestSeat.TWO, GuestSeat.FOUR), applications.map { it.proposedSeat }.toSet())
        assertFalse("Pending applications must block start", host.start(RaceId.TERRAN, settings()))

        val fourApplication = applications.single { it.proposedSeat == GuestSeat.FOUR }
        val twoApplication = applications.single { it.proposedSeat == GuestSeat.TWO }
        assertTrue(host.decide(fourApplication, Decision.ADMIT))
        assertTrue(host.decide(twoApplication, Decision.ADMIT))
        assertFalse("A stale approval must not admit a replacement", host.decide(fourApplication, Decision.ADMIT))
        assertEquals(Seat.TWO, two.lobby().seat)
        assertEquals(Seat.FOUR, four.lobby().seat)

        assertTrue(two.sendChat("Ready for seat two"))
        val guestChat = host.chat.await { messages -> messages.any { it.text == "Ready for seat two" } }
            .single { it.text == "Ready for seat two" }
        assertEquals(Seat.TWO, guestChat.seat)
        assertEquals("Mira", guestChat.name)
        assertFalse("Chat is limited to 256 UTF-8 bytes", two.sendChat("x".repeat(257)))
        repeat(3) { assertTrue(two.sendChat("Burst $it")) }
        assertFalse("Chat burst limit must reject excess", two.sendChat("Over budget"))
        assertTrue(host.sendChat("Welcome"))
        four.chat.await { messages -> messages.any { it.seat == Seat.HOST && it.text == "Welcome" } }

        assertTrue(host.start(RaceId.TERRAN, settings().copy(humanPlayerCount = 99)))
        val started = host.playing()
        assertEquals(3, host.snapshotForLocalSave()!!.settings.humanPlayerCount)
        assertEquals(Seat.HOST, started.view.seat)
        assertNotNull(started.move)
        assertNull(two.playing().move)
        assertNull(four.playing().move)

        val blueprint = BlueprintSpec.from(
            DisplayName.parse("HOST_PRIVATE_SENTINEL"),
            HullSize.DESTROYER,
            listOf(ComponentId("engine_nuclear"), ComponentId("weapon_laser"))
        )
        val createOrder = Order.Empire(EmpireOp.Blueprint(blueprint))
        val createWindow = started.move!!
        val created = createWindow.play(createOrder)
        assertTrue(created.result is MoveResult.Accepted)
        val duplicate = createWindow.play(createOrder)
        assertTrue(duplicate.result is MoveResult.Accepted)
        assertEquals(created.seq, duplicate.seq)
        assertEquals(created.position.revision, duplicate.position.revision)

        val reused = createWindow.play(Order.Empire(EmpireOp.Tax(TaxPercent.from(44))))
        assertEquals(Reason.STALE, (reused.result as MoveResult.Rejected).reason)
        assertEquals(created.position.revision, reused.position.revision)

        val design = created.position.view.me.designs.single { it.spec.name.text == "HOST_PRIVATE_SENTINEL" }
        val colony = created.position.view.ownColonies.first()
        val queued = created.position.move!!.play(
            Order.Colony(colony.id, ColonyOp.Enqueue(Project.Blueprint(design.id)))
        )
        assertTrue(queued.result is MoveResult.Accepted)
        val taxed = queued.position.move!!.play(Order.Empire(EmpireOp.Tax(TaxPercent.from(17))))
        assertTrue(taxed.result is MoveResult.Accepted)
        val hostEnded = taxed.position.move!!.play(Order.EndStrategyTurn)
        assertTrue(hostEnded.result is MoveResult.Accepted)

        val twoTurn = two.playing { it.view.public.actingSeat == Seat.TWO && it.move != null }
        val hostFleetId = host.snapshotForLocalSave()!!.fleets.first { it.empireId == "emp_host" }.id
        val foreign = twoTurn.move!!.play(
            Order.Fleet(FleetId(hostFleetId), FleetOp.Formation(BattleFormation.WEDGE))
        )
        assertEquals(Reason.UNAVAILABLE, (foreign.result as MoveResult.Rejected).reason)
        assertEquals(twoTurn.revision, foreign.position.revision)
        val beforePurchase = foreign.position.view.me.wallet
        val bought = foreign.position.move!!.play(Order.Empire(EmpireOp.Market(Resource.ALLOYS, MarketSide.BUY)))
        assertTrue(bought.result is MoveResult.Accepted)
        val afterPurchase = beforePurchase.copy(bc = beforePurchase.bc - 80, alloys = beforePurchase.alloys + 40)
        assertEquals(afterPurchase, bought.position.view.me.wallet)
        val buyer = host.snapshotForLocalSave()!!.empires.single { it.id == "emp_two" }
        assertEquals(afterPurchase.bc, buyer.bc)
        assertEquals(afterPurchase.alloys, buyer.alloys)

        val guestSpec = BlueprintSpec.from(DisplayName.parse("Mira's escort"), HullSize.DESTROYER, blueprint.components)
        val designed = bought.position.move!!.play(Order.Empire(EmpireOp.Blueprint(guestSpec)))
        assertTrue(designed.result is MoveResult.Accepted)
        val guestDesign = designed.position.view.me.designs.single { it.spec == guestSpec }
        assertEquals(125, guestDesign.quote.cost)
        val guestColony = designed.position.view.ownColonies.single()
        val project = Project.Blueprint(guestDesign.id)
        val guestQueue = designed.position.move!!.play(Order.Colony(guestColony.id, ColonyOp.Enqueue(project)))
        assertTrue(guestQueue.result is MoveResult.Accepted)
        assertEquals(project, guestQueue.position.view.ownColonies.single().building?.project)
        val rushed = guestQueue.position.move!!.play(Order.Colony(guestColony.id, ColonyOp.Rush))
        assertTrue(rushed.result is MoveResult.Accepted)
        assertEquals(afterPurchase.bc - 250, rushed.position.view.me.wallet.bc)
        val guestTaxed = rushed.position.move!!.play(Order.Empire(EmpireOp.Tax(TaxPercent.from(31))))
        assertTrue(guestTaxed.result is MoveResult.Accepted)
        val twoEnded = guestTaxed.position.move!!.play(Order.EndStrategyTurn)
        assertTrue(twoEnded.result is MoveResult.Accepted)

        val fourTurn = four.playing { it.view.public.actingSeat == Seat.FOUR && it.move != null }
        assertTrue(fourTurn.move!!.play(Order.EndStrategyTurn).result is MoveResult.Accepted)
        host.playing { it.view.public.actingSeat == Seat.HOST && it.move != null }

        val world = host.snapshotForLocalSave()!!
        assertEquals(2, world.turn)
        assertEquals(3, world.settings.humanPlayerCount)
        val hostEmpire = world.empires.single { it.id == "emp_host" }
        assertEquals(17, hostEmpire.taxRate)
        assertTrue(hostEmpire.customDesigns.any { it.name == "HOST_PRIVATE_SENTINEL" })
        val queuedDesign = hostEmpire.customDesigns.single { it.name == "HOST_PRIVATE_SENTINEL" }
        assertTrue(world.systems.flatMap { it.planets }.any { it.currentBuild?.designId == queuedDesign.id })
        val twoEmpire = world.empires.single { it.id == "emp_two" }
        assertEquals(31, twoEmpire.taxRate)
        assertEquals(afterPurchase.alloys - 35 + 3, twoEmpire.alloys)
        assertEquals(guestDesign.id.value, twoEmpire.customDesigns.single().id)
        assertEquals(1, world.fleets.filter { it.empireId == twoEmpire.id }.flatMap { it.ships }
            .single { it.designId == guestDesign.id.value }.count)
        assertTrue(guestDesign.id.value !in hostEmpire.customDesigns.map { it.id })

        val receivedTwoPosition = two.playing()
        val twoFrame = TableWire.host(HostFrame.Position(receivedTwoPosition.revision, receivedTwoPosition.view))
        val twoFrameText = twoFrame.body.toString(Charsets.UTF_8)
        assertFalse("A guest frame must not contain the host's private design", twoFrameText.contains("HOST_PRIVATE_SENTINEL"))
        assertEquals(Seat.TWO, two.playing().view.seat)
        assertEquals(Seat.FOUR, four.playing().view.seat)

        two.close()
        val replacementInvite = eventuallyInvitation(host, GuestSeat.TWO)
        assertNotEquals(twoInvite.forSharing(), replacementInvite.forSharing())
        host.close()
        four.screen.await { it is TableScreen.Closed }
        assertTrue(four.sendChat("closed").not())
    }

    @Test(timeout = 35_000)
    fun directPortZeroPublishesTheBoundPortAndFreezesTheStartedRoster() = runBlocking {
        if (mode != Mode.DIRECT) return@runBlocking
        val loopback = InetAddress.getLoopbackAddress()
        val hosted = Tables.host(
            HostRoute.Direct(InetSocketAddress(loopback, 0), InetSocketAddress(loopback, 0)),
            "Orion",
            profile("Host", RaceId.TERRAN)
        )
        tables += hosted
        assertTrue(hosted.localEndpoint.port > 0)

        val invitation = hosted.invite(GuestSeat.TWO)
        val direct = invitation.route as InvitationRoute.Direct
        assertEquals(hosted.localEndpoint.port, direct.address.port)
        assertEquals(loopback, direct.address.address)
        val guest = join(invitation, "Mira", RaceId.PSILON)
        val application = hosted.applications.await { it.size == 1 }.single()
        assertTrue(hosted.decide(application, Decision.ADMIT))
        guest.lobby()
        assertTrue(hosted.start(RaceId.TERRAN, settings()))
        assertTrue("Unoccupied seats cannot join after start", runCatching {
            hosted.invite(GuestSeat.THREE)
        }.isFailure)
    }

    @Test(timeout = 45_000)
    fun guestSocketDeduplicatesRetriesAndRejectsConflictStaleAndForeignOrders() = runBlocking {
        val host = host()
        val guest = join(host.invite(GuestSeat.TWO), "Mira", RaceId.PSILON)
        val application = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(application, Decision.ADMIT))
        guest.lobby()
        assertTrue(host.start(RaceId.TERRAN, settings()))
        assertTrue(host.playing().move!!.play(Order.EndStrategyTurn).result is MoveResult.Accepted)

        val turn = guest.playing { it.move != null }
        val taxWindow = turn.move!!
        val tax = Order.Empire(EmpireOp.Tax(TaxPercent.from(23)))
        val taxed = taxWindow.play(tax)
        assertTrue(taxed.result is MoveResult.Accepted)
        val duplicate = taxWindow.play(tax)
        assertTrue(duplicate.result is MoveResult.Accepted)
        assertEquals(taxed.seq, duplicate.seq)
        assertEquals(taxed.position.revision, duplicate.position.revision)

        val conflict = taxWindow.play(Order.Empire(EmpireOp.Tax(TaxPercent.from(24))))
        assertEquals(Reason.STALE, (conflict.result as MoveResult.Rejected).reason)
        val bought = conflict.position.move!!.play(Order.Empire(EmpireOp.Market(Resource.ALLOYS, MarketSide.BUY)))
        assertTrue(bought.result is MoveResult.Accepted)
        assertEquals("A local conflict must not consume a sequence", taxed.seq + 1, bought.seq)

        val stale = taxWindow.play(tax)
        assertEquals(Reason.STALE, (stale.result as MoveResult.Rejected).reason)
        assertEquals(taxed.seq, stale.seq)

        val hostFleetId = host.snapshotForLocalSave()!!.fleets.first { it.empireId == "emp_host" }.id
        val foreign = bought.position.move!!.play(
            Order.Fleet(FleetId(hostFleetId), FleetOp.Formation(BattleFormation.WEDGE))
        )
        assertEquals(Reason.UNAVAILABLE, (foreign.result as MoveResult.Rejected).reason)
    }

    @Test(timeout = 30_000)
    fun hostEvictionRemovesRelayMembershipAndReleasesTheChair() = runBlocking {
        if (mode != Mode.RELAY) return@runBlocking
        val host = host()
        val guest = join(host.invite(GuestSeat.TWO), "Mira", RaceId.PSILON)
        val application = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(application, Decision.ADMIT))
        guest.lobby()
        assertEquals(1, relay!!.guestCount)

        assertTrue(host.vacate(GuestSeat.TWO))
        withTimeout(10_000) {
            while (relay!!.guestCount != 0) delay(20)
        }
        guest.screen.await { it is TableScreen.Closed }
        assertFalse(eventuallyInvitation(host, GuestSeat.TWO).forSharing().isBlank())
    }

    @Test(timeout = 30_000)
    fun rejectedHostMoveReturnsAFreshWindowForTheCorrectedOrder() = runBlocking {
        val host = host()
        assertTrue(host.start(RaceId.TERRAN, settings()))
        val rejected = host.playing().move!!.play(
            Order.Fleet(FleetId("missing"), FleetOp.Formation(BattleFormation.WEDGE))
        )
        assertEquals(Reason.UNAVAILABLE, (rejected.result as MoveResult.Rejected).reason)
        val corrected = rejected.position.move!!.play(Order.EndStrategyTurn)
        assertTrue(corrected.result is MoveResult.Accepted)
    }

    @Test(timeout = 30_000)
    fun hostRateLimitDoesNotOverwriteAcceptedReplayOrConsumeSequences() = runBlocking {
        val host = host()
        assertTrue(host.start(RaceId.TERRAN, settings()))
        val window = host.playing().move!!
        val tax = Order.Empire(EmpireOp.Tax(TaxPercent.from(23)))
        val accepted = window.play(tax)
        assertTrue(accepted.result is MoveResult.Accepted)

        var limited = false
        repeat(32) {
            if (!limited) {
                val replay = window.play(tax)
                if ((replay.result as? MoveResult.Rejected)?.reason == Reason.LIMIT) {
                    limited = true
                } else {
                    assertTrue(replay.result is MoveResult.Accepted)
                    assertEquals(accepted.seq, replay.seq)
                }
            }
        }
        assertTrue("The test must exhaust the command bucket", limited)
        delay(250)
        val recovered = window.play(tax)
        assertTrue(recovered.result is MoveResult.Accepted)
        assertEquals(accepted.seq, recovered.seq)
        val next = recovered.position.move!!.play(Order.Empire(EmpireOp.Tax(TaxPercent.from(24))))
        assertTrue(next.result is MoveResult.Accepted)
        assertEquals(accepted.seq + 1, next.seq)
    }

    @Test(timeout = 35_000)
    fun malformedIncomingHostViewIsRejectedBeforePublication() = runBlocking {
        val host = host()
        val guest = join(host.invite(GuestSeat.TWO), "Mira", RaceId.PSILON)
        val application = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(application, Decision.ADMIT))
        guest.lobby()
        assertTrue(host.start(RaceId.TERRAN, settings()))
        val position = guest.playing()
        val malformed = position.view.copy(chart = position.view.chart + position.view.chart.first())
        val packet = TableWire.host(HostFrame.Position(position.revision, malformed))
        assertTrue(runCatching {
            TableWire.decodeHost(packet, HostPhase.ADMITTED, direct = mode == Mode.DIRECT)
        }.isFailure)
        assertEquals(position, guest.screen.value)
    }

    @Test(timeout = 35_000)
    fun wrongPinTicketVersionExpiryAndSecondPresentationFailWithoutOpeningTheBoard() = runBlocking {
        val host = host()
        val invitation = host.invite(GuestSeat.TWO)
        val sharing = invitation.forSharing()

        assertTrue(runCatching { Invitation.fromPrivateText(sharing.replace("ORION-V2.", "ORION-V1.")) }.isFailure)
        assertTrue(runCatching { Invitation.fromPrivateText(mutatePayload(sharing, 0)) }.isFailure)
        assertTrue(runCatching { Invitation.fromPrivateText(sharing.dropLast(2)) }.isFailure)
        assertTrue(runCatching { join(withExpiry(sharing, 1L), "Late", RaceId.TERRAN) }.isFailure)

        val wrongPin = runCatching { join(mutatePin(sharing), "Pin", RaceId.TERRAN) }
        assertTrue("A substituted endpoint pin must fail TLS", wrongPin.isFailure)

        val wrongTicket = join(mutateTicket(sharing), "Ticket", RaceId.TERRAN)
        wrongTicket.screen.await { it is TableScreen.Closed }
        assertNull(wrongTicket.screen.value as? TableScreen.Playing)
        assertTrue(host.applications.value.isEmpty())

        val admitted = join(sharing, "Once", RaceId.TERRAN)
        val application = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(application, Decision.ADMIT))
        admitted.lobby()
        admitted.close()

        val second = join(sharing, "Twice", RaceId.TERRAN)
        second.screen.await { it is TableScreen.Closed }
        assertNull(second.screen.value as? TableScreen.Playing)
        assertTrue(host.applications.value.isEmpty())

        val fresh = eventuallyInvitation(host, GuestSeat.TWO)
        val staleApplication = application
        assertFalse(host.decide(staleApplication, Decision.ADMIT))
        assertFalse(fresh.forSharing().isBlank())
    }

    @Test(timeout = 40_000)
    fun departureInvalidatesMovesAndHostLossClosesEveryGuest() = runBlocking {
        val host = host()
        val invitation = host.invite(GuestSeat.TWO)
        val guest = join(invitation, "First", RaceId.KLACKON)
        val application = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(application, Decision.ADMIT))
        guest.lobby()
        assertTrue(host.start(RaceId.TERRAN, settings()))

        val oldHostWindow = host.playing().move!!
        assertTrue(oldHostWindow.play(Order.EndStrategyTurn).result is MoveResult.Accepted)
        val guestTurn = guest.playing { it.move != null }
        val oldGuestWindow: MoveWindow = guestTurn.move!!

        guest.close()
        val freshInvitation = eventuallyInvitation(host, GuestSeat.TWO)
        assertTrue(runCatching { oldGuestWindow.play(Order.EndStrategyTurn) }.isFailure)

        val replacement = join(freshInvitation, "Replacement", RaceId.SILICOID)
        val replacementApplication = host.applications.await { it.size == 1 }.single()
        assertTrue(host.decide(replacementApplication, Decision.ADMIT))
        val current = replacement.playing { it.view.seat == Seat.TWO && it.move != null }
        assertEquals(RaceId.KLACKON, current.view.me.card.race)
        assertTrue(current.move!!.play(Order.EndStrategyTurn).result is MoveResult.Accepted)

        host.close()
        replacement.screen.await { it is TableScreen.Closed }
        assertTrue(runCatching { oldHostWindow.play(Order.EndStrategyTurn) }.isFailure)

        val rehosted = host()
        assertTrue(rehosted.screen.value is TableScreen.Lobby)
        rehosted.close()
    }

    private suspend fun host(): com.stellarorion.strategy.network.HostedTable {
        val hosted = Tables.host(route(), "Orion", profile("Host", RaceId.TERRAN))
        tables += hosted
        return hosted
    }

    private suspend fun join(text: String, name: String, race: RaceId): com.stellarorion.strategy.network.JoinedTable =
        join(Invitation.fromPrivateText(text), name, race)

    private suspend fun join(invitation: Invitation, name: String, race: RaceId): com.stellarorion.strategy.network.JoinedTable {
        val joined = Tables.join(invitation, profile(name, race))
        tables += joined
        return joined
    }

    private fun route(): HostRoute = when (mode) {
        Mode.DIRECT -> availableEndpoint().let { HostRoute.Direct(it, it) }
        Mode.RELAY -> {
            val server = relay ?: RelayServer(
                relayIdentity,
                InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                creatorCredential = creatorCredential
            ).also { it.start(); relay = it }
            HostRoute.Relayed(server.boundAddress, relayIdentity.pin, creatorCredential)
        }
    }

    private fun settings() = GameSettings(
        galaxySize = GalaxySize.SMALL,
        aiCount = 0,
        randomEventsEnabled = false,
        enableCrisis = false
    )

    private fun profile(name: String, race: RaceId) = PlayerProfile(name, race)

    private suspend fun eventuallyInvitation(
        host: com.stellarorion.strategy.network.HostedTable,
        seat: GuestSeat
    ): Invitation = withTimeout(8_000) {
        while (true) {
            val result = runCatching { host.invite(seat) }
            if (result.isSuccess) return@withTimeout result.getOrThrow()
            delay(20)
        }
        error("unreachable")
    }

    private fun mutatePin(text: String): String = mutatePayload(text, pinOffset(text))
    private fun mutateTicket(text: String): String = mutatePayload(text, pinOffset(text) + 32)

    private fun withExpiry(text: String, expiry: Long): String {
        val payload = decode(text)
        val offset = pinOffset(text) + 32 + 32 + 1
        for (index in 0 until 8) payload[offset + index] = (expiry ushr (56 - index * 8)).toByte()
        return encode(payload)
    }

    private fun pinOffset(text: String): Int {
        val payload = decode(text)
        return 3 + payload[2].toInt().and(255) + 2
    }

    private fun mutatePayload(text: String, offset: Int): String {
        val payload = decode(text)
        payload[offset] = (payload[offset].toInt() xor 1).toByte()
        return encode(payload)
    }

    private fun decode(text: String): ByteArray {
        val hex = text.removePrefix("ORION-V2.")
        return ByteArray(hex.length / 2) { index ->
            ((hex[index * 2].digitToInt(16) shl 4) or hex[index * 2 + 1].digitToInt(16)).toByte()
        }
    }

    private fun encode(payload: ByteArray): String = "ORION-V2." + payload.joinToString("") { "%02x".format(it) }

    private fun availableEndpoint(): InetSocketAddress = ServerSocket(0).use {
        InetSocketAddress(InetAddress.getLoopbackAddress(), it.localPort)
    }

    private suspend fun <T> StateFlow<T>.await(predicate: (T) -> Boolean): T = withTimeout(10_000) {
        first(predicate)
    }

    private suspend fun PlayerTable.lobby(): TableScreen.Lobby =
        screen.await { it is TableScreen.Lobby } as TableScreen.Lobby

    private suspend fun PlayerTable.playing(
        predicate: (TableScreen.Playing) -> Boolean = { true }
    ): TableScreen.Playing = screen.await { it is TableScreen.Playing && predicate(it) } as TableScreen.Playing
}
