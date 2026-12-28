package com.stellarorion.strategy.network

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import com.stellarorion.strategy.domain.view.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom
import kotlin.math.atan2
import kotlin.math.hypot

class HostLedgerTest {

    @Test
    fun ringOpeningDoesNotEncodeEmpireOrderAndKeepsGeometryConsistent() = runBlocking {
        val seats = mapOf(
            Seat.HOST to RaceId.TERRAN,
            Seat.TWO to RaceId.PSILON,
            Seat.THREE to RaceId.DRACONIS
        )
        for (size in listOf(GalaxySize.SMALL, GalaxySize.MEDIUM)) {
            HostLedger().use { ledger ->
                val opening = ledger.startGame(
                    seats,
                    GameSettings(
                        galaxySize = size, galaxyShape = GalaxyShape.RING, aiCount = 3,
                        randomEventsEnabled = false, enableCrisis = true
                    ),
                    random = SecureRandom.getInstance("SHA1PRNG").apply { setSeed("ring-chart".toByteArray()) }
                ) as LedgerStartResult.Started
                val world = ledger.snapshotForLocalSave()!!
                val empireOrder = world.empires.map { it.id }
                val homes = empireOrder.map { empire ->
                    world.systems.single { system -> system.planets.any { it.owner == empire } }
                }
                for ((seat, view) in opening.views) {
                    val chart = view.chart.associateBy { it.id.value }
                    val angles = homes.map { home ->
                        val beacon = chart.getValue(home.id)
                        (atan2(beacon.y - 0.5f, beacon.x - 0.5f).toDouble() + 2 * Math.PI) % (2 * Math.PI)
                    }
                    val clockwiseOrder = empireOrder.indices.sortedBy { angles[it] }.map { empireOrder[it] }
                    assertNotEquals("$size ring enumerates empires in generation order", empireOrder, clockwiseOrder)
                    assertNotEquals("$size ring enumerates empires in reverse order", empireOrder, clockwiseOrder.reversed())
                    val sectorWidth = 2 * Math.PI / chart.size
                    val unseen = homes.indices.filter { i -> view.surveys.none { it.at.value == homes[i].id } }
                    assertTrue("$size $seat must have a hidden home outside its generation sector", unseen.any { i ->
                        angles[i] !in i * sectorWidth..(i * sectorWidth + 0.25)
                    })
                    assertTrue("$size $seat must not put every home in the first sectors",
                        unseen.any { angles[it] >= homes.size * sectorWidth })
                    if (seat == Seat.HOST) {
                        val guestHome = opening.views.getValue(Seat.TWO).ownColonies.single().at
                        assertTrue("$size guest home must be unsurveyed", view.surveys.none { it.at == guestHome })
                        assertFalse("$size guest home must not occupy the guest generation sector",
                            angles[1] in sectorWidth..(sectorWidth + 0.25))
                    }
                    val mine = view.me.card.id.value
                    val origin = view.ownFleets.single().from
                    assertEquals(view.ownColonies.single().at, origin)
                    assertEquals(homes[empireOrder.indexOf(mine)].id, origin.value)
                    val expected = world.systems.filter { mine in it.exploredBy }.map { it.id }.toSet()
                    assertEquals(expected, view.surveys.map { it.at.value }.toSet())
                    assertTrue(view.surveys.all { it.live != null })
                }
                assertOpeningGeometry(world)
                assertSameOpeningAfterReordering(ledger, opening, world)
            }
        }
    }

    private fun assertOpeningGeometry(world: GameState) {
        for (fleet in world.fleets) {
            val origin = world.systems.single { it.id == fleet.originSystemId }
            assertEquals("Fleet latitude must match its origin", origin.x, fleet.x)
            assertEquals("Fleet longitude must match its origin", origin.y, fleet.y)
        }
        val empireIds = world.empires.map { it.id }
        for (system in world.systems) {
            assertTrue(system.exploredBy.all { it in empireIds })
            for (empireId in empireIds) {
                val sensedByColony = world.systems.any { colony ->
                    val owned = colony.planets.any { it.owner == empireId }
                    if (!owned) false
                    else {
                        val range = if (colony.planets.any {
                                it.owner == empireId && it.buildings.contains(BuildingType.DEEP_SPACE_SCANNER)
                            }) 0.30f else 0.17f
                        hypot(colony.x - system.x, colony.y - system.y) <= range
                    }
                }
                assertEquals("$empireId sensor coverage at ${system.id}", sensedByColony, empireId in system.exploredBy)
            }
        }
    }

    private suspend fun assertSameOpeningAfterReordering(
        ledger: HostLedger,
        opening: LedgerStartResult.Started,
        world: GameState
    ) {
        val reversed = world.copy(systems = world.systems.reversed(), fleets = world.fleets.reversed())
        val changed = ledger.startFromWorld(reversed, opening.seatToEmpire) as LedgerStartResult.Started
        for ((seat, view) in opening.views) {
            val other = changed.views.getValue(seat)
            assertEquals(view.chart, other.chart)
            assertEquals("$seat surveys", view.surveys.map { it.at }, other.surveys.map { it.at })
            assertEquals("$seat colonies", view.ownColonies.map { it.at }, other.ownColonies.map { it.at })
            assertEquals(view.ownFleets, other.ownFleets)
            assertEquals(view.sightings, other.sightings)
            assertEquals(view, other)
            assertArrayEquals(opening.encodedViews.getValue(seat), changed.encodedViews.getValue(seat))
        }
    }

    @Test
    fun publicSystemListsShareTheChartOrderEvenWithMultipleHoldingsAndContacts() = runBlocking {
        val seats = mapOf(Seat.HOST to RaceId.TERRAN, Seat.TWO to RaceId.PSILON)
        val base = HostLedger.createNetworkGame(seats, GameSettings(aiCount = 2, enableFogOfWar = false))
        val host = base.playerEmpireId
        val outpost = base.systems.first { it.planets.all { p -> p.owner == null } }
        val world = base.copy(
            systems = base.systems.map { system ->
                if (system != outpost) system else system.copy(planets = system.planets.map { it.copy(owner = host) })
            },
            fleets = base.fleets + base.fleets.single { it.empireId == host }.copy(
                id = "second_fleet", originSystemId = outpost.id, x = outpost.x, y = outpost.y
            )
        )
        HostLedger().use { ledger ->
            val opening = ledger.startFromWorld(world, HostLedger.defaultEmpireIds(seats.keys)) as LedgerStartResult.Started
            val view = opening.views.getValue(Seat.HOST)
            assertTrue(view.ownColonies.map { it.at }.distinct().size > 1)
            assertTrue(view.ownFleets.size > 1 && view.sightings.size > 1)
            assertSameOpeningAfterReordering(ledger, opening, world)
            val order = view.chart.map { it.id }
            assertEquals(order, view.surveys.map { it.at })
            for (locations in listOf(view.ownColonies.map { it.at }, view.ownFleets.map { it.from }, view.sightings.map { it.at })) {
                assertEquals(locations.sortedBy { order.indexOf(it) }, locations)
            }
        }
    }

    @Test
    fun crisisOpeningDoesNotMakePrivateSystemOrderThePublicChartOrder() = runBlocking {
        for (size in listOf(GalaxySize.SMALL, GalaxySize.MEDIUM)) assertPrivateCrisisEntry(size)
    }

    private suspend fun assertPrivateCrisisEntry(size: GalaxySize) {
        val seats = mapOf(Seat.HOST to RaceId.TERRAN)
        val mapping = HostLedger.defaultEmpireIds(seats.keys)
        val opening = HostLedger.createNetworkGame(
            seats,
            GameSettings(
                galaxySize = size,
                galaxyShape = GalaxyShape.RING,
                aiCount = 0,
                randomEventsEnabled = false,
                enableCrisis = true
            ),
            random = SecureRandom.getInstance("SHA1PRNG").apply { setSeed("crisis-chart".toByteArray()) }
        )
        HostLedger().use { ledger ->
            val started = ledger.startFromWorld(opening, mapping) as LedgerStartResult.Started
            assertFalse(started.views.getValue(Seat.HOST).public.crisisAnnounced)
            assertSameOpeningAfterReordering(ledger, started, opening)
        }
        // A full colony cannot randomly grow a new citizen between the two simulations.
        val beforeCrisis = opening.copy(turn = 23, systems = opening.systems.map { system ->
            system.copy(planets = system.planets.map { if (it.owner == null) it else it.copy(maxPopulation = it.pops.size) })
        })
        val opened = GameEngine.processNextTurn(beforeCrisis).nextState
        val otherEntry = GameEngine.processNextTurn(beforeCrisis.copy(systems = beforeCrisis.systems.reversed())).nextState
        assertEquals(opening.systems.first().id, otherEntry.crisis.targetSystemId)
        assertNotEquals(opened.crisis.targetSystemId, otherEntry.crisis.targetSystemId)
        val entry = opened.crisis.targetSystemId
        assertNotNull(entry)
        assertEquals(opened.systems.last().id, entry)

        val view = SeatProjector.project(opened, Seat.HOST, mapping, emptyMap())
        val reordered = opened.copy(systems = opened.systems.reversed())
        val reorderedView = SeatProjector.project(reordered, Seat.HOST, mapping, emptyMap())
        assertEquals("Private world order must not change the public chart", view.chart, reorderedView.chart)
        assertEquals(view, reorderedView)
        assertEquals(view, SeatProjector.project(otherEntry, Seat.HOST, mapping, emptyMap()))
        assertTrue(view.public.crisisAnnounced)
        assertTrue(view.sightings.none { it.owner.value == "emp_crisis" })
        assertTrue(view.ownFleets.none { it.id.value.startsWith("fleet_crisis") })
    }

    @Test
    fun createNetworkGameAssignsSeatIdsAnonymizesGraphAndPreservesReferences() = runBlocking {
        HostLedger().use { ledger ->
            val seatRaces = mapOf(
                Seat.HOST to RaceId.TERRAN,
                Seat.TWO to RaceId.PSILON,
                Seat.THREE to RaceId.DRACONIS
            )
            val seatToEmpire = mapOf(
                Seat.HOST to "seat_emp_host",
                Seat.TWO to "seat_emp_two",
                Seat.THREE to "seat_emp_three"
            )
            val started = ledger.startGame(
                seatRaces = seatRaces,
                settings = GameSettings(galaxySize = GalaxySize.MEDIUM, humanPlayerCount = 1, aiCount = 2, randomEventsEnabled = false),
                seatToEmpire = seatToEmpire
            )
            assertTrue(started is LedgerStartResult.Started)
            val ok = started as LedgerStartResult.Started
            assertEquals(seatToEmpire, ok.seatToEmpire)

            val world = ledger.snapshotForLocalSave()!!
            assertEquals(3, world.settings.humanPlayerCount)
            assertEquals(3, world.empires.count { it.isPlayer })
            assertEquals(setOf("seat_emp_host", "seat_emp_two", "seat_emp_three"), world.empires.filter { it.isPlayer }.map { it.id }.toSet())
            assertEquals(RaceId.PSILON, world.empires.first { it.id == "seat_emp_two" }.race)
            assertEquals(RaceId.DRACONIS, world.empires.first { it.id == "seat_emp_three" }.race)

            assertTrue(world.systems.none { it.id.startsWith("sys_") })
            assertTrue(world.systems.flatMap { it.planets }.none { it.id.startsWith("planet_") })
            assertTrue(world.fleets.none { it.id.contains("emp_player_") })

            val sysIds = world.systems.map { it.id }.toSet()
            val empIds = world.empires.map { it.id }.toSet()
            val planetIds = world.systems.flatMap { it.planets }.map { it.id }.toSet()
            assertTrue(empIds.contains(world.playerEmpireId))
            for (sys in world.systems) {
                sys.wormholeTargetId?.let { assertTrue(sysIds.contains(it)) }
                sys.starbase?.let { assertEquals(sys.id, it.systemId) }
                for (p in sys.planets) {
                    assertEquals(sys.id, p.systemId)
                    p.owner?.let { assertTrue(empIds.contains(it)) }
                }
                assertTrue(sys.exploredBy.all { it in empIds })
                assertTrue(sys.culturalInfluence.keys.all { it in empIds })
            }
            for (f in world.fleets) {
                assertTrue(f.empireId in empIds)
                assertTrue(f.originSystemId in sysIds)
                f.targetSystemId?.let { assertTrue(it in sysIds) }
            }
            for (emp in world.empires) {
                assertTrue(emp.relations.keys.all { it in empIds })
                assertTrue(emp.status.keys.all { it in empIds })
                for (ldr in emp.leaders) {
                    if (ldr.role == LeaderRole.GOVERNOR && ldr.assignedTargetId != null) {
                        assertTrue(ldr.assignedTargetId in planetIds)
                    }
                }
            }
        }
    }

    @Test
    fun ledgerRejectsStaleDuplicateWrongTurnAndWrongBindingSubmissions() = runBlocking {
        HostLedger().use { ledger ->
            val started = ledger.startGame(
                seatRaces = mapOf(Seat.HOST to RaceId.TERRAN, Seat.TWO to RaceId.KLACKON),
                settings = GameSettings(galaxySize = GalaxySize.SMALL, aiCount = 1, randomEventsEnabled = false)
            ) as LedgerStartResult.Started
            val session = started.sessionGeneration
            val hostBinding = started.bindings.getValue(Seat.HOST)
            val twoBinding = started.bindings.getValue(Seat.TWO)

            val accepted = ledger.submit(
                Seat.HOST, session, hostBinding, seq = 1, basedOnRevision = started.revision,
                order = Order.Empire(EmpireOp.Tax(TaxPercent.from(25)))
            )
            assertTrue(accepted is LedgerSubmitResult.Accepted)
            val rev1 = (accepted as LedgerSubmitResult.Accepted).revision
            assertEquals(started.revision + 1, rev1)

            val dup = ledger.submit(
                Seat.HOST, session, hostBinding, seq = 1, basedOnRevision = rev1,
                order = Order.Empire(EmpireOp.Tax(TaxPercent.from(30)))
            )
            assertEquals(Reason.STALE, (dup as LedgerSubmitResult.Rejected).reason)
            assertEquals(rev1, ledger.currentRevision())

            val staleRev = ledger.submit(
                Seat.HOST, session, hostBinding, seq = 2, basedOnRevision = started.revision,
                order = Order.Empire(EmpireOp.Tax(TaxPercent.from(30)))
            )
            assertEquals(Reason.STALE, (staleRev as LedgerSubmitResult.Rejected).reason)

            val wrongSession = ledger.submit(
                Seat.HOST, session + 99, hostBinding, seq = 2, basedOnRevision = rev1,
                order = Order.Empire(EmpireOp.Tax(TaxPercent.from(30)))
            )
            assertEquals(Reason.STALE, (wrongSession as LedgerSubmitResult.Rejected).reason)

            val wrongTurn = ledger.submit(
                Seat.TWO, session, twoBinding, seq = 1, basedOnRevision = rev1,
                order = Order.Empire(EmpireOp.Tax(TaxPercent.from(30)))
            )
            assertEquals(Reason.WRONG_PHASE, (wrongTurn as LedgerSubmitResult.Rejected).reason)
            assertEquals(rev1, ledger.currentRevision())

            val newHostBinding = ledger.bindSeat(Seat.HOST)
            assertNotEquals(hostBinding, newHostBinding)
            val oldBindingSubmit = ledger.submit(
                Seat.HOST, session, hostBinding, seq = 2, basedOnRevision = rev1,
                order = Order.Empire(EmpireOp.Tax(TaxPercent.from(30)))
            )
            assertEquals(Reason.STALE, (oldBindingSubmit as LedgerSubmitResult.Rejected).reason)
        }
    }

    @Test
    fun viewBudgetFailurePreventsCommitAndMutation() = runBlocking {
        HostLedger(maxViewBytes = 128).use { tinyLedger ->
            val failed = tinyLedger.startGame(
                seatRaces = mapOf(Seat.HOST to RaceId.TERRAN, Seat.TWO to RaceId.PSILON),
                settings = GameSettings(galaxySize = GalaxySize.SMALL, aiCount = 1)
            )
            assertTrue(failed is LedgerStartResult.Failed)
            assertEquals(Reason.LIMIT, (failed as LedgerStartResult.Failed).reason)
            assertNull(tinyLedger.snapshotForLocalSave())
        }

        HostLedger(maxViewBytes = 64 * 1024).use { ledger ->
            val started = ledger.startGame(
                seatRaces = mapOf(Seat.HOST to RaceId.TERRAN),
                settings = GameSettings(galaxySize = GalaxySize.SMALL, aiCount = 1, randomEventsEnabled = false)
            ) as LedgerStartResult.Started
            val baselineSize = rejectionSize(started.views.getValue(Seat.HOST))
            HostLedger(maxViewBytes = baselineSize + 20).use { tightLedger ->
                val w = ledger.snapshotForLocalSave()!!
                val s2 = tightLedger.startFromWorld(w, started.seatToEmpire) as LedgerStartResult.Started
                val beforeWorld = tightLedger.snapshotForLocalSave()!!
                val spec = BlueprintSpec.from(
                    DisplayName.parse("VeryLongBlueprintNameThatPushesBudget"),
                    HullSize.CRUISER,
                    listOf(ComponentId("engine_nuclear"), ComponentId("armor_titanium"), ComponentId("weapon_laser"))
                )
                assertNotNull(Shipyard.quote(spec, emptySet()))
                val res = tightLedger.submit(
                    Seat.HOST, s2.sessionGeneration, s2.bindings.getValue(Seat.HOST),
                    seq = 1, basedOnRevision = s2.revision,
                    order = Order.Empire(EmpireOp.Blueprint(spec))
                )
                assertTrue(res is LedgerSubmitResult.Rejected)
                assertEquals(Reason.LIMIT, (res as LedgerSubmitResult.Rejected).reason)
                assertEquals(s2.revision, tightLedger.currentRevision())
                assertEquals(beforeWorld, tightLedger.snapshotForLocalSave())
            }
        }
    }

    private fun rejectionSize(view: SeatView) = TableWire.host(
        HostFrame.Reply(Long.MAX_VALUE, WireResult.Rejected(1, Reason.INSUFFICIENT), 1, view)
    ).body.size

    @Test
    fun onlineSetupBoundsSettingsAndHostCustomFactionBeforeCreatingAWorld() = runBlocking {
        HostLedger().use { ledger ->
            val seats = mapOf(Seat.HOST to RaceId.CUSTOM, Seat.TWO to RaceId.TERRAN)
            val faction = CustomRaceConfig()
            val settings = GameSettings(aiCount = 4, maxTurnsScoreLimit = 80, customRace = faction)
            val started = ledger.startGame(seats, settings) as LedgerStartResult.Started
            val before = ledger.snapshotForLocalSave()
            for (bad in listOf(
                settings.copy(aiCount = 5), settings.copy(maxTurnsScoreLimit = 81),
                settings.copy(subspeciesId = "x".repeat(65)),
                settings.copy(customRace = faction.copy(name = "星".repeat(48))),
                settings.copy(customRace = faction.copy(id = "a".repeat(65))),
                settings.copy(customRace = faction.copy(leader = "x".repeat(1024))),
                settings.copy(customRace = faction.copy(adjective = "x".repeat(1024))),
                settings.copy(customRace = faction.copy(selectedTraitIds = List(1024) { "trait_genius" })),
                settings.copy(customRace = faction.copy(selectedTraitIds = listOf("x".repeat(1024))))
            )) {
                assertTrue(ledger.startGame(seats, bad) is LedgerStartResult.Failed)
            }
            val oversize = faction.copy(name = "x".repeat(1024))
            assertTrue(ledger.startGame(seats, settings, customRace = oversize) is LedgerStartResult.Failed)
            assertEquals(before, ledger.snapshotForLocalSave())
            assertEquals(started.sessionGeneration, ledger.currentSessionGeneration())
        }
    }

    private class Dispatch {
        private val seats = mapOf(Seat.HOST to RaceId.TERRAN, Seat.TWO to RaceId.PSILON)
        val mapping = HostLedger.defaultEmpireIds(seats.keys)
        private val base = HostLedger.createNetworkGame(seats, GameSettings(aiCount = 0, randomEventsEnabled = false))
        val guest = mapping.getValue(Seat.TWO)
        val fleet = base.fleets.single { it.empireId == guest }.copy(x = 0.1f, y = 0.1f)
        val target = base.systems.first { it.planets.all { p -> p.owner == null } }
        val secret = "SECRET_UNCHARTED_NAME"
        val order = Order.Fleet(FleetId(fleet.id), FleetOp.Send(BeaconId(target.id)))

        fun world(withWormhole: Boolean) = base.copy(
            playerEmpireId = guest,
            activeHumanIndex = 1,
            fleets = base.fleets.map { if (it.id == fleet.id) fleet else it },
            systems = base.systems.map { original ->
                val system = original.copy(wormholeTargetId = null)
                when (system.id) {
                    target.id -> system.copy(
                        name = secret, exploredBy = emptyList(), x = 0.9f, y = 0.9f, guardian = null,
                        wormholeTargetId = fleet.originSystemId.takeIf { withWormhole }
                    )
                    fleet.originSystemId -> system.copy(
                        x = fleet.x, y = fleet.y, exploredBy = listOf(guest),
                        wormholeTargetId = target.id.takeIf { withWormhole }
                    )
                    else -> system
                }
            }
        )

        fun assertPrivateFleet(frame: ByteArray) {
            val message = TableWire.json.parseToJsonElement(frame.decodeToString()).jsonObject
            val view = message.getValue("view").jsonObject
            assertTrue(view.getValue("chart").toString().contains(target.id))
            assertFalse("The destination must only be a public beacon", (view - "chart").toString().contains(target.id))
            assertFalse((message - "view").toString().contains(target.id))
            val own = view.getValue("ownFleets").jsonArray.single().jsonObject
            val measurements = setOf("to", "x", "y", "progress", "totalTurns", "currentTurn")
            assertEquals(emptySet<String>(), own.keys.intersect(measurements))
            assertEquals(setOf("kind"), own.getValue("journey").jsonObject.keys)
        }
    }

    @Test
    fun hiddenWormholeDispatchMatchesANormalRouteWithoutRevealingEta() = runBlocking {
        val route = Dispatch()
        val fleet = route.fleet
        val target = route.target
        HostLedger().use { hiddenLedger ->
            HostLedger().use { normalLedger ->
                val hiddenStart = hiddenLedger.startFromWorld(route.world(true), route.mapping) as LedgerStartResult.Started
                val normalStart = normalLedger.startFromWorld(route.world(false), route.mapping) as LedgerStartResult.Started
                assertEquals(hiddenStart.views, normalStart.views)
                val hidden = hiddenLedger.submit(
                    Seat.TWO, hiddenStart.sessionGeneration, hiddenStart.bindings.getValue(Seat.TWO), 1, 1, route.order
                ) as LedgerSubmitResult.Accepted
                val normal = normalLedger.submit(
                    Seat.TWO, normalStart.sessionGeneration, normalStart.bindings.getValue(Seat.TWO), 1, 1, route.order
                ) as LedgerSubmitResult.Accepted
                val hiddenView = hidden.views.getValue(Seat.TWO)
                val normalView = normal.views.getValue(Seat.TWO)

                assertEquals("An unknown shortcut must not change the immediate view", normalView, hiddenView)
                assertEquals("An unknown shortcut must not change the receipt", normal.notice, hidden.notice)
                val hiddenFleet = hiddenLedger.snapshotForLocalSave()!!.fleets.single { it.id == fleet.id }
                val normalFleet = normalLedger.snapshotForLocalSave()!!.fleets.single { it.id == fleet.id }
                assertEquals(target.id, hiddenFleet.targetSystemId)
                assertEquals(target.id, normalFleet.targetSystemId)
                assertEquals(1, hiddenFleet.totalTurns)
                assertEquals(9, normalFleet.totalTurns)
                assertEquals("Fleet dispatched. Destination and arrival time unknown.", hidden.notice?.text)
                assertEquals(FleetJourney.UnknownTransit, hiddenView.ownFleets.single().journey)
                route.assertPrivateFleet(hidden.encodedViews.getValue(Seat.TWO))
                assertTrue(hiddenView.surveys.none { it.at.value == target.id })
                assertNull(hiddenView.surveys.single { it.at.value == fleet.originSystemId }.knownWormholeTo)
                val normalBoard = normalView.toUiGameBoard(normal.revision, BoardSource.JOINED_ONLINE, true)
                val hiddenBoard = hiddenView.toUiGameBoard(hidden.revision, BoardSource.JOINED_ONLINE, true)
                assertEquals(normalBoard, hiddenBoard)
                val displayed = hiddenBoard.observation.ownFleets.single()
                assertEquals(FleetId(fleet.id), displayed.id)
                assertEquals(FleetJourney.UnknownTransit, displayed.journey)
                assertNull(displayed.mapSystemId)
                assertNull(displayed.stationedAt)
                assertFalse(displayed.canFightInOrbit)
                assertTrue(hiddenBoard.gameState.fleets.isEmpty())
                assertEquals("In transit. Destination and arrival time unknown.", displayed.statusText(hiddenBoard.gameState.systems))
                val hiddenReply = HostFrame.Reply(hidden.seq, WireResult.Accepted(hidden.revision, hidden.notice), hidden.revision, hiddenView)
                val normalReply = HostFrame.Reply(normal.seq, WireResult.Accepted(normal.revision, normal.notice), normal.revision, normalView)
                assertArrayEquals(TableWire.host(normalReply).body, TableWire.host(hiddenReply).body)
                assertFalse(TableWire.host(hiddenReply).body.decodeToString().contains(route.secret))
                route.assertPrivateFleet(TableWire.host(hiddenReply).body)
                assertEquals(hiddenReply, TableWire.decodeHost(TableWire.host(hiddenReply), HostPhase.PLAYING, direct = true))
                assertArrayEquals(TableWire.host(HostFrame.Position(hidden.revision, hiddenView)).body, hidden.encodedViews.getValue(Seat.TWO))
            }
        }
    }

    @Test
    fun preArrivalMotionDoesNotDistinguishUnknownRoutesButSurveyRevealsIt() = runBlocking {
        with(Dispatch()) {
            fun sent(linked: Boolean) = (OrderRules.apply(world(linked), guest, order) as RuleResult.Accepted).next
            val midFlight = GameEngine.processNextTurn(sent(false)).nextState
            val moving = midFlight.fleets.single { it.id == fleet.id }
            assertEquals(target.id, moving.targetSystemId)
            assertEquals(1, moving.currentTurn)
            assertEquals(11, moving.progress)
            assertTrue(moving.x > fleet.x && moving.y > fleet.y)
            val shortcut = sent(true)
            val arrived = GameEngine.processNextTurn(shortcut).nextState
            assertEquals(target.id, arrived.fleets.single { it.id == fleet.id }.originSystemId)
            val links = shortcut.systems.associate { it.id to it.wormholeTargetId }
            val beforeJump = midFlight.copy(
                systems = midFlight.systems.map { it.copy(wormholeTargetId = links[it.id]) },
                fleets = shortcut.fleets
            )
            HostLedger().use { ledger ->
                val one = ledger.startFromWorld(beforeJump, mapping) as LedgerStartResult.Started
                val nine = ledger.startFromWorld(midFlight, mapping) as LedgerStartResult.Started
                assertEquals(one.views.getValue(Seat.TWO), nine.views.getValue(Seat.TWO))
                assertArrayEquals(one.encodedViews.getValue(Seat.TWO), nine.encodedViews.getValue(Seat.TWO))
                assertPrivateFleet(nine.encodedViews.getValue(Seat.TWO))
                val unknown = nine.views.getValue(Seat.TWO).toUiGameBoard(1, BoardSource.JOINED_ONLINE, true)
                assertEquals(FleetJourney.UnknownTransit, unknown.observation.ownFleets.single().journey)
                assertTrue(unknown.gameState.fleets.isEmpty())
                val surveyed = midFlight.copy(systems = midFlight.systems.map {
                    if (it.id == target.id) it.copy(exploredBy = listOf(guest)) else it
                })
                val known = ledger.startFromWorld(surveyed, mapping) as LedgerStartResult.Started
                val adapted = known.views.getValue(Seat.TWO).toUiGameBoard(1, BoardSource.JOINED_ONLINE, true)
                assertEquals(moving, adapted.gameState.fleets.single())
                val displayed = adapted.observation.ownFleets.single()
                assertEquals(target.id, displayed.mapSystemId)
                assertTrue(displayed.statusText(adapted.gameState.systems).endsWith("$secret (11%)"))
                val arrival = ledger.startFromWorld(arrived, mapping) as LedgerStartResult.Started
                val revealed = arrival.views.getValue(Seat.TWO)
                assertEquals(FleetJourney.Stationed, revealed.ownFleets.single().journey)
                assertEquals(target.id, revealed.ownFleets.single().stationedAt)
                assertEquals(target.id, revealed.surveys.single { it.at.value == fleet.originSystemId }.knownWormholeTo?.value)
            }
        }
    }

    @Test
    fun dispatchNoticeUsesTheSameLiveSurveyAsTheProjectedRoute() = runBlocking {
        with(Dispatch()) {
            val initial = world(true)
            val live = initial.copy(settings = initial.settings.copy(enableFogOfWar = false))
            HostLedger().use { ledger ->
                val start = ledger.startFromWorld(live, mapping) as LedgerStartResult.Started
                val result = ledger.submit(Seat.TWO, start.sessionGeneration, start.bindings.getValue(Seat.TWO), 1, 1, order)
                    as LedgerSubmitResult.Accepted
                val view = result.views.getValue(Seat.TWO)
                assertEquals(target.id, view.surveys.single { it.at.value == fleet.originSystemId }.knownWormholeTo?.value)
                assertEquals("Fleet dispatched. Turns to arrival: 1.", result.notice?.text)
                assertEquals(1, (view.ownFleets.single().journey as FleetJourney.Transit).totalTurns)
            }
        }
    }

    @Test
    fun dispatchNoticeAlsoHonorsASurveyRememberedAfterTheScoutLeaves() = runBlocking {
        with(Dispatch()) {
            val initial = world(true)
            val scout = fleet.copy(id = "scout", originSystemId = target.id, x = 0.9f, y = 0.9f)
            HostLedger().use { ledger ->
                val start = ledger.startFromWorld(initial.copy(fleets = initial.fleets + scout), mapping) as LedgerStartResult.Started
                val binding = start.bindings.getValue(Seat.TWO)
                val departed = ledger.submit(
                    Seat.TWO, start.sessionGeneration, binding, 1, 1,
                    Order.Fleet(FleetId(scout.id), FleetOp.Send(BeaconId(fleet.originSystemId)))
                ) as LedgerSubmitResult.Accepted
                val previous = departed.views.getValue(Seat.TWO).surveys.single { it.at.value == target.id }
                assertNull(previous.live)
                val result = ledger.submit(Seat.TWO, start.sessionGeneration, binding, 2, departed.revision, order)
                    as LedgerSubmitResult.Accepted
                val sent = result.views.getValue(Seat.TWO).ownFleets.single { it.id.value == fleet.id }
                assertEquals(target.id, sent.mapSystemId)
                assertEquals(1, (sent.journey as FleetJourney.Transit).totalTurns)
                assertEquals("Fleet dispatched. Turns to arrival: 1.", result.notice?.text)
            }
        }
    }

    @Test
    fun surveyedWormholeStillProvidesItsOneTurnShortcut() = runBlocking {
        val seats = mapOf(Seat.HOST to RaceId.TERRAN)
        val mapping = HostLedger.defaultEmpireIds(seats.keys)
        val base = HostLedger.createNetworkGame(seats, GameSettings(aiCount = 0))
        val host = mapping.getValue(Seat.HOST)
        val fleet = base.fleets.single { it.empireId == host }
        val target = base.systems.first { it.planets.all { p -> p.owner == null } }
        val world = base.copy(
            fleets = listOf(fleet.copy(x = 0.1f, y = 0.1f)),
            systems = base.systems.map { system ->
                when (system.id) {
                    target.id -> system.copy(exploredBy = listOf(host), x = 0.9f, y = 0.9f, wormholeTargetId = fleet.originSystemId)
                    fleet.originSystemId -> system.copy(x = 0.1f, y = 0.1f, wormholeTargetId = target.id)
                    else -> system.copy(wormholeTargetId = null)
                }
            }
        )
        HostLedger().use { ledger ->
            val start = ledger.startFromWorld(world, mapping) as LedgerStartResult.Started
            val home = start.views.getValue(Seat.HOST).surveys.single { it.at.value == fleet.originSystemId }
            assertEquals(target.id, home.knownWormholeTo?.value)
            val result = ledger.submit(
                Seat.HOST,
                start.sessionGeneration,
                start.bindings.getValue(Seat.HOST),
                1,
                1,
                Order.Fleet(FleetId(fleet.id), FleetOp.Send(BeaconId(target.id)))
            ) as LedgerSubmitResult.Accepted
            val journey = result.views.getValue(Seat.HOST).ownFleets.single().journey as FleetJourney.Transit
            assertEquals(BeaconId(target.id), journey.to)
            assertEquals(1, journey.totalTurns)
            assertEquals(1, ledger.snapshotForLocalSave()!!.fleets.single { it.id == fleet.id }.totalTurns)
            assertEquals("Fleet dispatched. Turns to arrival: 1.", result.notice?.text)
            val board = result.views.getValue(Seat.HOST).toUiGameBoard(
                result.revision,
                BoardSource.HOSTED_ONLINE,
                true
            )
            assertEquals(journey, board.observation.ownFleets.single().journey)
            assertEquals(1, board.gameState.fleets.single().totalTurns)
            assertEquals(target.id, board.gameState.fleets.single().targetSystemId)
        }
    }

    @Test
    fun unchangedDispatchDoesNotAdvanceRevisionButRerouteDoes() = runBlocking {
        val seats = mapOf(Seat.HOST to RaceId.TERRAN)
        val mapping = HostLedger.defaultEmpireIds(seats.keys)
        val base = HostLedger.createNetworkGame(seats, GameSettings(aiCount = 0))
        val host = mapping.getValue(Seat.HOST)
        val fleet = base.fleets.single { it.empireId == host }
        val destinations = base.systems.filter { hypot(it.x - fleet.x, it.y - fleet.y) > 0.17f }.take(2)
        val world = base.copy(systems = base.systems.map {
            when (it.id) {
                destinations[0].id -> it.copy(exploredBy = emptyList())
                destinations[1].id -> it.copy(exploredBy = listOf(host))
                else -> it
            }
        })
        HostLedger().use { ledger ->
            val start = ledger.startFromWorld(world, mapping) as LedgerStartResult.Started
            suspend fun dispatch(seq: Long, revision: Long, destination: String) = ledger.submit(
                Seat.HOST,
                start.sessionGeneration,
                start.bindings.getValue(Seat.HOST),
                seq,
                revision,
                Order.Fleet(FleetId(fleet.id), FleetOp.Send(BeaconId(destination)))
            )
            val first = dispatch(1, start.revision, destinations[0].id) as LedgerSubmitResult.Accepted
            val enRoute = first.views.getValue(Seat.HOST).ownFleets.single()
            assertEquals(FleetJourney.UnknownTransit, enRoute.journey)
            assertTrue(enRoute.canDispatchTo(destinations[1].id))
            val unchanged = dispatch(2, first.revision, destinations[0].id)
            assertEquals(LedgerSubmitResult.Rejected(Reason.UNAVAILABLE, first.revision, 2), unchanged)
            assertEquals(first.revision, ledger.currentRevision())
            val reroute = dispatch(3, first.revision, destinations[1].id) as LedgerSubmitResult.Accepted
            assertEquals(first.revision + 1, reroute.revision)
            val redirected = reroute.views.getValue(Seat.HOST).ownFleets.single()
            assertEquals(destinations[1].id, (redirected.journey as FleetJourney.Transit).to.value)
            assertEquals(destinations[1].id, ledger.snapshotForLocalSave()!!.fleets.single().targetSystemId)
            assertFalse(redirected.canDispatchTo(destinations[1].id))
        }
    }

    @Test
    fun aReplyLargerThanThePositionCannotCommitOrSpendItsSequence() = runBlocking {
        val seats = mapOf(Seat.HOST to RaceId.TERRAN)
        val mapping = HostLedger.defaultEmpireIds(seats.keys)
        val world = HostLedger.createNetworkGame(seats, GameSettings(aiCount = 0))
        val order = Order.Empire(EmpireOp.Government(GovernmentType.TECHNOCRACY))
        val seq = Long.MAX_VALUE
        val limit = HostLedger().use { reference ->
            val start = reference.startFromWorld(world, mapping) as LedgerStartResult.Started
            val next = reference.submit(Seat.HOST, start.sessionGeneration, 1, seq, 1, order) as LedgerSubmitResult.Accepted
            val view = next.views.getValue(Seat.HOST)
            val reply = HostFrame.Reply(seq, WireResult.Accepted(2, next.notice), 2, view)
            val budget = TableWire.host(reply).body.size - 1
            assertTrue(rejectionSize(start.views.getValue(Seat.HOST)) <= budget)
            assertTrue(rejectionSize(view) <= budget)
            assertTrue(TableWire.host(HostFrame.Position(2, view)).body.size <= budget)
            budget
        }
        HostLedger(maxViewBytes = limit).use { ledger ->
            val start = ledger.startFromWorld(world, mapping) as LedgerStartResult.Started
            val result = ledger.submit(Seat.HOST, start.sessionGeneration, 1, seq, 1, order)
            assertEquals(LedgerSubmitResult.Rejected(Reason.LIMIT, 1, seq), result)
            assertEquals(1L, ledger.currentRevision())
            assertEquals(world, ledger.snapshotForLocalSave())
            assertEquals(start.views, ledger.currentViews())
            val retry = ledger.submit(Seat.HOST, start.sessionGeneration, 1, seq, 1, Order.Empire(EmpireOp.Tax(TaxPercent.from(0))))
            assertTrue(retry is LedgerSubmitResult.Accepted)
        }
    }

    @Test
    fun aRetryMustStillFitAfterAnotherSeatsMoveGrowsTheOriginalPlayersView() = runBlocking {
        val seats = mapOf(Seat.HOST to RaceId.TERRAN, Seat.TWO to RaceId.PSILON, Seat.THREE to RaceId.KLACKON)
        val mapping = HostLedger.defaultEmpireIds(seats.keys)
        val guest = mapping.getValue(Seat.TWO)
        val game = HostLedger.createNetworkGame(seats, GameSettings(aiCount = 0, enableFogOfWar = false))
        val world = game.copy(
            playerEmpireId = guest,
            activeHumanIndex = 1,
            empires = game.empires.map { empire ->
                if (empire.id != guest) empire else empire.copy(customDesigns = List(8) {
                    ShipDesign("design_$it", guest, "Scout $it", HullSize.SCOUT, listOf("engine_nuclear"), 0, 0, 35, 2, 50)
                })
            }
        )
        val trade = Order.Contact(EmpireId(guest), ForeignOp.Treaty(TreatyIntent.TRADE))
        suspend fun handoff(ledger: HostLedger): LedgerSubmitResult.Accepted {
            val start = ledger.startFromWorld(world, mapping) as LedgerStartResult.Started
            return ledger.submit(Seat.TWO, start.sessionGeneration, 1, Long.MAX_VALUE, 1, Order.EndStrategyTurn)
                as LedgerSubmitResult.Accepted
        }
        val limit = HostLedger().use { ledger ->
            val first = handoff(ledger)
            val next = ledger.submit(Seat.THREE, 1, 1, 1, 2, trade) as LedgerSubmitResult.Accepted
            val latest = next.views.getValue(Seat.TWO)
            val replay = HostFrame.Reply(first.seq, WireResult.Accepted(first.revision, first.notice), next.revision, latest)
            val budget = TableWire.host(replay).body.size - 1
            assertTrue(rejectionSize(latest) <= budget)
            assertTrue(next.encodedViews.values.all { it.size <= budget })
            budget
        }
        HostLedger(limit).use { ledger ->
            val first = handoff(ledger)
            val result = ledger.submit(Seat.THREE, 1, 1, 1, 2, trade)
            assertEquals(LedgerSubmitResult.Rejected(Reason.LIMIT, 2, 1), result)
            assertEquals(first.views, ledger.currentViews())
        }
    }

    @Test
    fun invalidGuestProjectionDoesNotReplaceAnySeatOrItsWorld() = runBlocking {
        HostLedger().use { ledger ->
            val seats = mapOf(Seat.HOST to RaceId.TERRAN, Seat.TWO to RaceId.PSILON)
            val start = ledger.startGame(seats, GameSettings()) as LedgerStartResult.Started
            val before = ledger.snapshotForLocalSave()!!
            val guest = start.seatToEmpire.getValue(Seat.TWO)
            val malformed = before.copy(fleets = before.fleets + before.fleets.single { it.empireId == guest })
            assertTrue(ledger.startFromWorld(malformed, start.seatToEmpire) is LedgerStartResult.Failed)
            assertEquals(start.sessionGeneration, ledger.currentSessionGeneration())
            assertEquals(before, ledger.snapshotForLocalSave())
            assertEquals(start.views, ledger.currentViews())
        }
    }

    @Test
    fun maximumRealisticViewFitsUnderDefaultUncompressedBudget() = runBlocking {
        HostLedger().use { ledger ->
            val started = ledger.startGame(
                seatRaces = mapOf(
                    Seat.HOST to RaceId.TERRAN,
                    Seat.TWO to RaceId.MECHANOID,
                    Seat.THREE to RaceId.PSILON,
                    Seat.FOUR to RaceId.DRACONIS
                ),
                settings = GameSettings(
                    galaxySize = GalaxySize.MASSIVE,
                    aiCount = 4,
                    randomEventsEnabled = false,
                    enableCrisis = false
                )
            ) as LedgerStartResult.Started

            val base = ledger.snapshotForLocalSave()!!
            val hostId = started.seatToEmpire.getValue(Seat.HOST)
            val richWorld = base.copy(
                systems = base.systems.mapIndexed { idx, sys ->
                    sys.copy(
                        exploredBy = base.empires.map { it.id },
                        planets = sys.planets.mapIndexed { pIdx, p ->
                            if (idx < 8 && pIdx == 0) {
                                p.copy(
                                    owner = hostId,
                                    pops = List(10) { i -> PopUnit("pop_l_${idx}_$i", RaceId.TERRAN, PopJob.entries[i % 4], 85) },
                                    buildings = listOf(BuildingType.FACTORY, BuildingType.RESEARCH_LAB, BuildingType.ORBITAL_SHIPYARD, BuildingType.TRADE_EXCHANGE),
                                    currentBuild = BuildQueueItem(BuildItemType.BUILDING, BuildingType.PLANETARY_SHIELD.name, 10, 230),
                                    buildQueue = List(3) { BuildQueueItem(BuildItemType.SHIP, "destroyer", 0, 90) }
                                )
                            } else p
                        }
                    )
                },
                empires = base.empires.map { emp ->
                    if (emp.id != hostId) emp else emp.copy(
                        researchedTechs = listOf("comp_1", "comp_2", "const_1", "const_2", "field_1", "planet_1", "prop_1", "prop_2", "weap_1", "weap_2"),
                        customDesigns = (1..6).map { i ->
                            ShipDesign("des_$i", hostId, "Cruiser Mk-$i", HullSize.CRUISER, listOf("engine_nuclear", "armor_titanium", "weapon_laser"), 18, 30, 190, 2, 220)
                        }
                    )
                }
            )
            val loaded = ledger.startFromWorld(richWorld, started.seatToEmpire)
            assertTrue("Realistic late-game view must fit within default uncompressed budget", loaded is LedgerStartResult.Started)
            val maxBytes = (loaded as LedgerStartResult.Started).encodedViews.values.maxOf { it.size }
            println("MAX_REALISTIC_VIEW_BYTES=$maxBytes / ${HostLedger.DEFAULT_MAX_VIEW_BYTES}")
            assertTrue("Expected max view <= ${HostLedger.DEFAULT_MAX_VIEW_BYTES}, got $maxBytes", maxBytes <= HostLedger.DEFAULT_MAX_VIEW_BYTES)
        }
    }
}
