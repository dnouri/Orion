package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.BlueprintSpec
import com.stellarorion.strategy.domain.order.ComponentId
import com.stellarorion.strategy.domain.order.DisplayName
import com.stellarorion.strategy.domain.order.Shipyard
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SeatProjectorTest {

    private val strictJson = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    @Test
    fun seatConversionRoundTrips() {
        assertNull(Seat.HOST.toGuestSeatOrNull())
        for (guest in GuestSeat.entries) {
            assertEquals(guest, guest.toSeat().toGuestSeatOrNull())
        }
    }

    @Test
    fun encodedViewExcludesRivalPrivateSentinelsAndGlobalLogs() {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(galaxySize = GalaxySize.SMALL, humanPlayerCount = 2, aiCount = 1, randomEventsEnabled = false)
        )
        val p1 = base.empires.first { it.isPlayer }.id
        val p2 = base.empires.first { it.isPlayer && it.id != p1 }.id
        val secretDesignName = "SENTINEL_RIVAL_DESIGN_XYZ"
        val secretRouteId = "SENTINEL_ROUTE_987"
        val secretSummary = "SENTINEL_GLOBAL_SUMMARY_ABC"
        val secretLeader = "SENTINEL_RIVAL_LEADER_QRS"
        val secretCombatLog = "SENTINEL_COMBAT_LOG_123"

        val rivalSys = base.systems.first { s -> s.planets.any { it.owner == p2 } }
        val rivalPlanet = rivalSys.planets.first()
        val p1Sys = base.systems.first { s -> s.planets.any { it.owner == p1 } }
        val isolatedSystems = base.systems.map { sys ->
            when (sys.id) {
                p1Sys.id -> sys.copy(x = 0.05f, y = 0.05f, exploredBy = listOf(p1))
                rivalSys.id -> sys.copy(x = 0.95f, y = 0.95f, exploredBy = listOf(p2))
                else -> sys.copy(exploredBy = emptyList())
            }
        }
        val rivalFleet = base.fleets.first { it.empireId == p2 }.copy(
            originSystemId = rivalSys.id,
            targetSystemId = p1Sys.id,
            x = 0.95f,
            y = 0.95f
        )

        val spec = BlueprintSpec.from(DisplayName.parse(secretDesignName), HullSize.DESTROYER, listOf(ComponentId("engine_nuclear")))
        val q = Shipyard.quote(spec, emptySet())!!
        val world = base.copy(
            systems = isolatedSystems,
            fleets = base.fleets.map { if (it.empireId == p2) rivalFleet else it },
            lastTurnSummary = listOf(secretSummary),
            empires = base.empires.map { emp ->
                if (emp.id == p2) emp.copy(
                    bc = 777777,
                    alloys = 888888,
                    espionagePoints = 666666,
                    researchPoints = 555555,
                    customDesigns = listOf(
                        ShipDesign("sentinel_d_1", p2, secretDesignName, HullSize.DESTROYER, listOf("engine_nuclear"), q.attack, q.defense, q.hp, q.speed, q.cost)
                    ),
                    tradeRoutes = listOf(TradeRoute(secretRouteId, p2, "emp_ai_1", 99)),
                    availableLeaders = listOf(Leader("ldr_sent", secretLeader, LeaderRole.ADMIRAL, 1, 0, "secret", 0.5, 100))
                ) else emp
            },
            activeCombat = CombatState(
                systemId = rivalSys.id,
                attackerEmpireId = p2,
                defenderEmpireId = "emp_ai_1",
                units = emptyList(),
                log = listOf(secretCombatLog),
                turn = 1
            )
        )
        val seatToEmpire = mapOf(Seat.HOST to p1, Seat.TWO to p2)
        val view = SeatProjector.project(world, Seat.HOST, seatToEmpire, emptyMap())
        val json = strictJson.encodeToString(view)

        for (sentinel in listOf(
            secretDesignName,
            secretRouteId,
            secretSummary,
            secretLeader,
            secretCombatLog,
            "777777",
            "888888",
            "666666",
            "555555",
            rivalSys.name,
            rivalPlanet.id,
            rivalPlanet.name,
            rivalFleet.id
        )) {
            assertFalse("Host view leaked sentinel '$sentinel': $json", json.contains(sentinel))
        }
        assertTrue(view.surveys.none { it.at.value == rivalSys.id })
        assertTrue(view.chart.any { it.id.value == rivalSys.id })
        assertEquals(MyDecision.Waiting, view.decision)
        assertTrue(view.sightings.isEmpty())
    }

    @Test
    fun unseenLiveBiomeChangeIsHiddenUntilCurrentlyObserved() {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(galaxySize = GalaxySize.SMALL, humanPlayerCount = 2, aiCount = 0, randomEventsEnabled = false)
        )
        val p1 = base.empires.first { it.isPlayer }.id
        val p2 = base.empires.first { it.isPlayer && it.id != p1 }.id
        val p1Sys = base.systems.first { s -> s.planets.any { it.owner == p1 } }
        val p2Sys = base.systems.first { s -> s.planets.any { it.owner == p2 } }
        val p2Planet = p2Sys.planets.first { it.owner == p2 }

        val unseenWorld = base.copy(
            systems = base.systems.map { sys ->
                when (sys.id) {
                    p1Sys.id -> sys.copy(x = 0.05f, y = 0.05f)
                    p2Sys.id -> sys.copy(
                        x = 0.95f,
                        y = 0.95f,
                        exploredBy = listOf(p1, p2),
                        hasAsteroidBelt = true,
                        miningStationOwner = p1,
                        planets = sys.planets.map { p ->
                            if (p.id == p2Planet.id) p.copy(type = PlanetType.GAIA) else p
                        }
                    )
                    else -> sys
                }
            },
            fleets = base.fleets.map { f ->
                if (f.empireId == p1) f.copy(originSystemId = p1Sys.id, targetSystemId = null, x = 0.05f, y = 0.05f)
                else f
            }
        )
        val seatToEmpire = mapOf(Seat.HOST to p1, Seat.TWO to p2)
        val previous = mapOf(p1 to mapOf(p2Planet.id to PlanetType.BARREN))
        val history = SeatProjector.captureObservedBiomes(unseenWorld, seatToEmpire, previous)
        assertEquals(PlanetType.BARREN, history.getValue(p1)[p2Planet.id])

        val unseenView = SeatProjector.project(unseenWorld, Seat.HOST, seatToEmpire, history)
        val survey = unseenView.surveys.first { it.at.value == p2Sys.id }
        assertNull(survey.live)
        assertEquals(PlanetType.BARREN, survey.planets.first { it.id.value == p2Planet.id }.type)
        assertNull(survey.planets.first { it.id.value == p2Planet.id }.maxPopulation)

        val noHistoryView = SeatProjector.project(unseenWorld, Seat.HOST, seatToEmpire, emptyMap())
        val noHistSurvey = noHistoryView.surveys.first { it.at.value == p2Sys.id }
        assertNull(noHistSurvey.planets.first { it.id.value == p2Planet.id }.type)

        val observedWorld = unseenWorld.copy(
            fleets = unseenWorld.fleets.map { f ->
                if (f.empireId == p1) f.copy(originSystemId = p2Sys.id, targetSystemId = null, x = 0.95f, y = 0.95f)
                else f
            }
        )
        val observedView = SeatProjector.project(observedWorld, Seat.HOST, seatToEmpire, history)
        val obsSurvey = observedView.surveys.first { it.at.value == p2Sys.id }
        assertNotNull(obsSurvey.live)
        assertEquals(PlanetType.GAIA, obsSurvey.planets.first { it.id.value == p2Planet.id }.type)
    }

    @Test
    fun wormholeRequiresTwoSurveysAndFogOffRevealsLiveGeographyButNotPrivateState() {
        val base = GameEngine.createNewGame(RaceId.TERRAN, GameSettings(humanPlayerCount = 2, aiCount = 0))
        val host = base.playerEmpireId
        val rival = base.empires.single { it.id != host }.id
        val mapping = mapOf(Seat.HOST to host, Seat.TWO to rival)
        val home = base.systems.first { s -> s.planets.any { it.owner == host } }
        val far = base.systems.first { s -> s.planets.any { it.owner == rival } }
        val hidden = base.copy(
            systems = base.systems.map { system ->
                when (system.id) {
                    home.id -> system.copy(x = 0.1f, y = 0.1f, wormholeTargetId = far.id)
                    far.id -> system.copy(x = 0.9f, y = 0.9f, wormholeTargetId = home.id, exploredBy = listOf(rival))
                    else -> system
                }
            },
            empires = base.empires.map { if (it.id == rival) it.copy(bc = 7654321) else it }
        )
        fun view(world: GameState) = SeatProjector.project(world, Seat.HOST, mapping, emptyMap())
        assertNull(view(hidden).surveys.single { it.at.value == home.id }.knownWormholeTo)
        val explored = hidden.copy(systems = hidden.systems.map {
            if (it.id == far.id) it.copy(exploredBy = listOf(host, rival)) else it
        })
        assertEquals(far.id, view(explored).surveys.single { it.at.value == home.id }.knownWormholeTo?.value)
        assertNull(view(explored).surveys.single { it.at.value == far.id }.live)

        val open = view(hidden.copy(settings = hidden.settings.copy(enableFogOfWar = false)))
        assertEquals(open.chart.size, open.surveys.size)
        assertTrue(open.surveys.all { it.live != null })
        assertEquals(rival, open.surveys.single { it.at.value == far.id }.live?.occupations?.single()?.ruler?.value)
        assertTrue(open.sightings.any { it.owner.value == rival && it.at.value == far.id })
        val json = strictJson.encodeToString(open)
        assertFalse(json.contains("7654321"))
        assertFalse(json.contains(base.fleets.single { it.empireId == rival }.id))
    }

    @Test
    fun decisionPriorityIsBattleOverLandingOverEventOverStrategy() {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(galaxySize = GalaxySize.SMALL, humanPlayerCount = 2, aiCount = 0, randomEventsEnabled = false)
        )
        val p1 = base.empires.first { it.isPlayer }.id
        val p2 = base.empires.first { it.isPlayer && it.id != p1 }.id
        val seatToEmpire = mapOf(Seat.HOST to p1, Seat.TWO to p2)
        val sys = base.systems.first()
        val planet = sys.planets.first()
        val ev = RandomEvent("e1", "Event", "Desc", RandomEventEffect.BONUS_BC, 100)
        val inv = InvasionState(sys.id, planet.id, p2, p1, 4, 4, log = emptyList())
        val combat = CombatState(sys.id, p2, p1, emptyList(), emptyList(), turn = 1)

        val stratView = SeatProjector.project(base, Seat.HOST, seatToEmpire, emptyMap())
        assertTrue(stratView.decision is MyDecision.Strategy)

        val eventWorld = base.copy(activeEvent = ev)
        assertTrue(SeatProjector.project(eventWorld, Seat.HOST, seatToEmpire, emptyMap()).decision is MyDecision.Event)

        val landingWorld = eventWorld.copy(activeInvasion = inv)
        assertEquals(MyDecision.Waiting, SeatProjector.project(landingWorld, Seat.HOST, seatToEmpire, emptyMap()).decision)
        assertTrue(SeatProjector.project(landingWorld, Seat.TWO, seatToEmpire, emptyMap()).decision is MyDecision.Landing)

        val battleWorld = landingWorld.copy(activeCombat = combat)
        assertEquals(MyDecision.Waiting, SeatProjector.project(battleWorld, Seat.HOST, seatToEmpire, emptyMap()).decision)
        assertTrue(SeatProjector.project(battleWorld, Seat.TWO, seatToEmpire, emptyMap()).decision is MyDecision.Battle)
    }
}
