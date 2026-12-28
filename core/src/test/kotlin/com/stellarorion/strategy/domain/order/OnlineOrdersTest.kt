package com.stellarorion.strategy.domain.order

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.domain.view.SeatProjector
import org.junit.Assert.*
import org.junit.Test

class OnlineOrdersTest {
    private val world = GameEngine.createNewGame(
        RaceId.TERRAN,
        GameSettings(humanPlayerCount = 2, aiCount = 0, randomEventsEnabled = false)
    )
    private val me = world.playerEmpireId
    private val other = world.empires.single { it.id != me }.id
    private val home = world.systems.first { s -> s.planets.any { it.owner == me } }
    private val colony = home.planets.single()
    private val second = colony.copy(id = "second", owner = null, pops = emptyList())
    private val mega = Project.Mega(MegastructureType.SCIENCE_NEXUS)
    private val unavailable = RuleResult.Rejected(Reason.UNAVAILABLE)

    private fun withTech(vararg techs: String) = world.copy(
        empires = world.empires.map { if (it.id == me) it.copy(researchedTechs = techs.toList()) else it }
    )

    private fun GameState.withHome(vararg planets: Planet) = copy(
        systems = systems.map { if (it.id == home.id) it.copy(planets = planets.toList()) else it }
    )

    private fun enqueue(project: Project, planet: Planet = colony) = Order.Colony(PlanetId(planet.id), ColonyOp.Enqueue(project))

    private fun GameState.accept(order: Order): GameState {
        val result = OrderRules.apply(this, playerEmpireId, order)
        return (result as? RuleResult.Accepted)?.next ?: error("Expected $order to be accepted, got $result")
    }

    @Test
    fun terraformAndAllMegastructuresUseTheColonyScreenResearchGates() {
        val terraform = enqueue(Project.Terraform)
        assertEquals(unavailable, OrderRules.apply(world, me, terraform))
        val terraforming = withTech("planet_3").accept(terraform)
        assertEquals(BuildItemType.TERRAFORM, terraforming.systems.first { it.id == home.id }.planets.single().currentBuild?.type)
        for (type in MegastructureType.entries) {
            val order = enqueue(Project.Mega(type))
            assertEquals(unavailable, OrderRules.apply(world, me, order))
            val building = withTech("mega_1").accept(order)
            assertEquals(type.name, building.systems.first { it.id == home.id }.planets.single().currentBuild?.itemId)
        }
    }

    @Test
    fun staleQueuedTerraformDoesNotIncreaseGaiaCapacityAgain() {
        val ready = withTech("planet_3").withHome(
            colony.copy(type = PlanetType.TERRAN, maxPopulation = 12)
        )
        val queued = ready.accept(enqueue(Project.Terraform)).accept(enqueue(Project.Terraform))
        val first = queued
            .accept(Order.Colony(PlanetId(colony.id), ColonyOp.Rush))
            .accept(Order.EndStrategyTurn)
            .accept(Order.EndStrategyTurn)
        val gaia = first.systems.flatMap { it.planets }.first { it.id == colony.id }
        assertEquals(PlanetType.GAIA, gaia.type)
        assertEquals(15, gaia.maxPopulation)
        assertEquals(BuildItemType.TERRAFORM, gaia.currentBuild?.type)

        val second = first
            .accept(Order.Colony(PlanetId(colony.id), ColonyOp.Rush))
            .accept(Order.EndStrategyTurn)
            .accept(Order.EndStrategyTurn)
        val completed = second.systems.flatMap { it.planets }.first { it.id == colony.id }
        assertEquals(PlanetType.GAIA, completed.type)
        assertEquals(15, completed.maxPopulation)
        assertNull(completed.currentBuild)
        assertTrue(completed.buildQueue.isEmpty())
    }

    @Test
    fun onlyTheSoleColonizerMayChangeAnInstallationAndEachSystemReservesOneMega() {
        val starbase = Order.System(BeaconId(home.id), SystemOp.STARBASE)
        val vacant = withTech("mega_1").withHome(colony, second)
        val mixed = vacant.withHome(colony, second.copy(owner = other))
        assertEquals(unavailable, OrderRules.apply(mixed, me, starbase))
        assertEquals(unavailable, OrderRules.apply(mixed, me, enqueue(mega)))
        val upgraded = vacant.accept(starbase).withHome(colony, second.copy(owner = other))
        assertEquals(unavailable, OrderRules.apply(upgraded, me, starbase))

        val both = vacant.withHome(colony, second.copy(owner = me))
        val active = both.accept(enqueue(mega, second))
        val queued = both.accept(enqueue(Project.Hull(HullSize.SCOUT), second)).accept(enqueue(mega, second))
        for (reserved in listOf(active, queued)) {
            assertEquals(unavailable, OrderRules.apply(reserved, me, enqueue(Project.Mega(MegastructureType.RING_WORLD))))
        }
    }

    @Test
    fun aContestedInstallationCannotBeRushedOrCompletedUntilControlReturns() {
        val project = BuildQueueItem(BuildItemType.MEGASTRUCTURE, mega.type.name, mega.type.cost - 1, mega.type.cost)
        val mixed = withTech("mega_1").withHome(colony.copy(currentBuild = project, autoGovernor = true), second.copy(owner = other))
        assertEquals(unavailable, OrderRules.apply(mixed, me, Order.Colony(PlanetId(colony.id), ColonyOp.Rush)))
        val next = mixed.accept(Order.EndStrategyTurn).accept(Order.EndStrategyTurn)
        val system = next.systems.first { it.id == home.id }
        assertNull(system.megastructure)
        val paused = system.planets.first { it.id == colony.id }
        assertEquals(project, paused.currentBuild)
        assertTrue(paused.autoGovernor)
        val restored = next.withHome(paused, second).accept(Order.EndStrategyTurn).accept(Order.EndStrategyTurn)
        assertEquals(mega.type, restored.systems.first { it.id == home.id }.megastructure?.id)
    }

    @Test
    fun theThirtySecondCustomDesignFitsAndTheThirtyThirdDoesNot() {
        val spec = BlueprintSpec.from(DisplayName.parse("Scout"), HullSize.SCOUT, listOf(ComponentId("engine_nuclear")))
        val order = Order.Empire(EmpireOp.Blueprint(spec))
        var next = world
        repeat(32) { next = next.accept(order) }
        assertEquals(32, next.empires.first { it.id == me }.customDesigns.size)
        assertEquals(RuleResult.Rejected(Reason.LIMIT), OrderRules.apply(next, me, order))
    }

    @Test
    fun queuedShipsReserveTheLastHullBeforeTheyAreBuilt() {
        val almostFull = world.copy(fleets = world.fleets.map {
            if (it.empireId == me) it.copy(ships = listOf(FleetShip("destroyer", 255))) else it
        })
        val ship = enqueue(Project.Hull(HullSize.DESTROYER))
        val full = almostFull.accept(ship)
        assertEquals(RuleResult.Rejected(Reason.LIMIT), OrderRules.apply(full, me, ship))
        full.accept(enqueue(Project.Building(BuildingType.MISSILE_BASE)))
    }

    @Test
    fun signingBreakingAndResigningTradeDoesNotMintCredits() {
        val treaty = { intent: TreatyIntent -> Order.Contact(EmpireId(other), ForeignOp.Treaty(intent)) }
        val before = world.empires.map { it.bc }
        var next = world
        repeat(3) {
            next = next.accept(treaty(TreatyIntent.TRADE))
            assertEquals(before, next.empires.map { it.bc })
            assertTrue(next.empires.all { it.tradeRoutes.single().value == 35 })
            next = next.accept(treaty(TreatyIntent.BREAK_TREATY))
        }
        assertEquals(before, next.empires.map { it.bc })
    }

    @Test
    fun landingRequiresBothWarAndTransportsInOrbit() {
        val target = world.systems.first { s -> s.planets.any { it.owner == other } }
        val landing = Order.AtPlanet(PlanetId(target.planets.single().id), OrbitOp.LAND)
        assertEquals(unavailable, OrderRules.apply(world, me, landing))
        val orbit = world.copy(fleets = world.fleets.map {
            if (it.empireId == me) it.copy(originSystemId = target.id, ships = listOf(FleetShip("transport_ship", 2))) else it
        })
        val declareWar = Order.Contact(EmpireId(other), ForeignOp.Treaty(TreatyIntent.DECLARE_WAR))
        assertEquals(unavailable, OrderRules.apply(orbit, me, landing))
        assertNull(orbit.activeInvasion)
        assertEquals(unavailable, OrderRules.apply(world.accept(declareWar), me, landing))
        val unilateral = orbit.copy(empires = orbit.empires.map {
            if (it.id == other) it.copy(status = it.status + (me to DiplomaticStatus.WAR)) else it
        })
        val view = SeatProjector.project(unilateral, Seat.HOST, mapOf(Seat.HOST to me, Seat.TWO to other), emptyMap())
        assertEquals(DiplomaticStatus.WAR, view.me.diplomacy.single { it.other.value == other }.status)
        assertEquals(other, unilateral.accept(landing).activeInvasion?.defenderEmpireId)
        val launched = orbit.accept(declareWar).accept(landing)
        assertTrue(GameEngine.isAtWar(launched.empires.single { it.id == me }, launched.empires.single { it.id == other }))
        assertEquals(other, launched.activeInvasion?.defenderEmpireId)
        assertEquals(2, launched.activeInvasion?.transportsCommitted)
    }

    @Test
    fun onlyAnEventWithoutChoicesCanBeAcknowledged() {
        val choice = EventChoice("spend", "Spend", "-10 BC", bcDelta = -10)
        val event = RandomEvent("decision", "Event", "Description", RandomEventEffect.BONUS_BC, 0, listOf(choice))
        val acknowledge = Order.Event(EventId(event.id), EventOp.Acknowledge)
        val pending = world.copy(activeEvent = event)
        assertEquals(unavailable, OrderRules.apply(pending, me, acknowledge))
        assertNull(pending.accept(Order.Event(EventId(event.id), EventOp.Choose(ChoiceId(choice.id)))).activeEvent)
        val empty = world.copy(activeEvent = event.copy(effectType = RandomEventEffect.CHOICE_DILEMMA, choices = emptyList()))
        assertNull(empty.accept(acknowledge).activeEvent)
    }
}
