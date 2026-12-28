package com.stellarorion.strategy.domain.engine

import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import org.junit.Assert.*
import org.junit.Test

class GameEngineHullResolutionTest {

    private fun newWorld(humanCount: Int = 1): GameState {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(
                galaxySize = GalaxySize.SMALL,
                humanPlayerCount = humanCount,
                aiCount = 0,
                randomEventsEnabled = false,
                enableCrisis = false
            )
        )
        val humanIds = base.empires.filter { it.isPlayer }.map { it.id }.toSet()
        val normalized = base.copy(
            awaitingHotseatHandoff = false,
            empires = base.empires.map { empire ->
                empire.copy(
                    bc = 5_000,
                    alloys = 150,
                    government = GovernmentType.TECHNOCRACY,
                    bonuses = RaceBonuses(),
                    activePolicies = emptyList(),
                    taxRate = 0,
                    tradeRoutes = emptyList(),
                    currentTechId = null,
                    researchPoints = 0,
                    researchedTechs = emptyList(),
                    customDesigns = emptyList()
                )
            },
            fleets = emptyList(),
            systems = base.systems.map { system ->
                system.copy(
                    starbase = null,
                    megastructure = null,
                    guardian = null,
                    miningStationOwner = null,
                    planets = system.planets.map { planet ->
                        if (planet.owner in humanIds) {
                            planet.copy(
                                pops = emptyList(),
                                buildings = emptyList(),
                                currentBuild = null,
                                buildQueue = emptyList(),
                                autoGovernor = false
                            )
                        } else planet
                    }
                )
            }
        )
        return normalized.copy(
            playerEmpireId = normalized.empires.last().id,
            activeHumanIndex = normalized.empires.lastIndex
        )
    }

    private fun design(id: String, empireId: String, hull: HullSize) = ShipDesign(
        id = id,
        empireId = empireId,
        name = id,
        hull = hull,
        components = listOf("engine_nuclear"),
        attack = 100,
        defense = 100,
        hp = 100,
        speed = 3,
        cost = 100
    )

    private fun GameState.withDesign(design: ShipDesign): GameState = copy(
        empires = empires.map { empire ->
            if (empire.id == design.empireId) empire.copy(customDesigns = empire.customDesigns + design) else empire
        }
    )

    private fun home(world: GameState, empireId: String): StarSystem =
        world.systems.first { system -> system.planets.any { it.owner == empireId } }

    private fun stationedFleet(id: String, empireId: String, system: StarSystem, designId: String) = Fleet(
        id = id,
        empireId = empireId,
        x = system.x,
        y = system.y,
        originSystemId = system.id,
        progress = 100,
        totalTurns = 1,
        currentTurn = 0,
        ships = listOf(FleetShip(designId, 1))
    )

    private fun arrivingFleet(id: String, empireId: String, origin: StarSystem, target: StarSystem, designId: String) = Fleet(
        id = id,
        empireId = empireId,
        x = origin.x,
        y = origin.y,
        targetSystemId = target.id,
        originSystemId = origin.id,
        progress = 0,
        totalTurns = 1,
        currentTurn = 0,
        ships = listOf(FleetShip(designId, 1))
    )

    private fun atWar(world: GameState, first: String, second: String): GameState = world.copy(
        empires = world.empires.map { empire ->
            when (empire.id) {
                first -> empire.copy(status = empire.status + (second to DiplomaticStatus.WAR))
                second -> empire.copy(status = empire.status + (first to DiplomaticStatus.WAR))
                else -> empire
            }
        }
    )

    private fun accept(world: GameState, order: Order): GameState {
        val result = OrderRules.apply(world, world.playerEmpireId, order)
        return (result as? RuleResult.Accepted)?.next ?: error("Expected $order to be accepted, got $result")
    }

    private fun createAndQueue(world: GameState, spec: BlueprintSpec): Pair<GameState, String> {
        val created = accept(world, Order.Empire(EmpireOp.Blueprint(spec)))
        val empire = created.empires.first { it.id == created.playerEmpireId }
        val designId = empire.customDesigns.last().id
        val planet = created.systems.flatMap { it.planets }.first { it.owner == empire.id }
        val queued = accept(created, Order.Colony(PlanetId(planet.id), ColonyOp.Enqueue(Project.Blueprint(DesignId(designId)))))
        return queued to designId
    }

    @Test
    fun commissionedCustomHullsPayTheirOwnAlloysAndUpkeep() {
        var world = newWorld()
        val playerId = world.playerEmpireId
        val planet = world.systems.flatMap { it.planets }.first { it.owner == playerId }

        val civilianSpec = BlueprintSpec.from(
            DisplayName.parse("Civilian Tender"),
            HullSize.TRANSPORT_SHIP,
            listOf(ComponentId("engine_nuclear"))
        )
        val (civilianQueued, civilianId) = createAndQueue(world, civilianSpec)
        world = accept(civilianQueued, Order.Colony(PlanetId(planet.id), ColonyOp.Rush))
        world = accept(world, Order.EndStrategyTurn)

        assertEquals(108, world.empires.first { it.id == playerId }.alloys)
        assertEquals(4_718, world.empires.first { it.id == playerId }.bc)
        assertEquals(1, world.fleets.single { it.empireId == playerId }.ships.single { it.designId == civilianId }.count)

        val militarySpec = BlueprintSpec.from(
            DisplayName.parse("Line Cruiser"),
            HullSize.CRUISER,
            listOf(ComponentId("engine_nuclear"))
        )
        val (militaryQueued, militaryId) = createAndQueue(world, militarySpec)
        world = accept(militaryQueued, Order.Colony(PlanetId(planet.id), ColonyOp.Rush))
        world = accept(world, Order.EndStrategyTurn)

        val empire = world.empires.first { it.id == playerId }
        val ships = world.fleets.single { it.empireId == playerId }.ships.associate { it.designId to it.count }
        assertEquals(36, empire.alloys)
        assertEquals(4_352, empire.bc)
        assertEquals(mapOf(civilianId to 1, militaryId to 1), ships)
    }

    @Test
    fun customCivilianArrivalsCannotDefeatGuardians() {
        var world = newWorld()
        val playerId = world.playerEmpireId
        val civilian = design("design_civilian", playerId, HullSize.TRANSPORT_SHIP)
        val target = world.systems.first { system -> system.planets.none { it.owner == playerId } }
        world = world.withDesign(civilian).copy(
            systems = world.systems.map { system ->
                if (system.id == target.id) system.copy(guardian = PlanetGuardian("Ancient Sentinel", 1, 300)) else system
            },
            fleets = listOf(arrivingFleet("civilian_arrival", playerId, home(world, playerId), target, civilian.id))
        )

        val next = GameEngine.processNextTurn(world).nextState

        assertTrue(next.fleets.none { it.empireId == playerId })
        assertEquals(false, next.systems.first { it.id == target.id }.guardian?.defeated)
        assertEquals(4_998, next.empires.first { it.id == playerId }.bc)
    }

    @Test
    fun customMilitaryArrivalUsesActualHullStrengthAndOpensCombat() {
        var world = newWorld(humanCount = 2)
        val playerId = world.empires.first().id
        val defenderId = world.empires.last().id
        val military = design("design_cruiser", playerId, HullSize.CRUISER)
        val target = home(world, defenderId)
        world = atWar(world.withDesign(military), playerId, defenderId).copy(
            systems = world.systems.map { system ->
                if (system.id == target.id) system.copy(guardian = PlanetGuardian("Ancient Sentinel", 42, 300)) else system
            },
            fleets = listOf(arrivingFleet("military_arrival", playerId, home(world, playerId), target, military.id))
        )

        val next = GameEngine.processNextTurn(world).nextState

        assertEquals(playerId, next.systems.first { it.id == target.id }.guardian?.defeatedBy)
        assertEquals(5_296, next.empires.first { it.id == playerId }.bc)
        assertEquals(playerId, next.fleets.single { it.empireId == playerId }.empireId)
        val combat = next.activeCombat
        assertNotNull(combat)
        assertEquals(listOf(military.id), combat!!.units.map { it.designId })
        assertEquals(HullSize.CRUISER, combat.units.single().hull)
    }

    @Test
    fun unescortedCustomCivilianIsLostToCustomMilitaryFleet() {
        var world = newWorld(humanCount = 2)
        val playerId = world.empires.first().id
        val defenderId = world.empires.last().id
        val civilian = design("design_civilian", playerId, HullSize.TRANSPORT_SHIP)
        val military = design("design_defender", defenderId, HullSize.CRUISER)
        val target = home(world, defenderId)
        world = atWar(world.withDesign(civilian).withDesign(military), playerId, defenderId).copy(
            fleets = listOf(
                arrivingFleet("civilian_arrival", playerId, home(world, playerId), target, civilian.id),
                stationedFleet("military_defender", defenderId, target, military.id)
            )
        )

        val next = GameEngine.processNextTurn(world).nextState

        assertNull(next.activeCombat)
        assertTrue(next.fleets.none { it.empireId == playerId })
        assertEquals(listOf(military.id), next.fleets.single { it.empireId == defenderId }.ships.map { it.designId })
    }

    @Test
    fun civilianFleetsAlreadyInOrbitDoNotHideTheWarshipsAtAnArrival() {
        val base = newWorld(humanCount = 2)
        val attacker = base.empires.first().id
        val defender = base.empires.last().id
        val origin = home(base, attacker)
        val target = home(base, defender)
        val attackerEscort = design("design_escort_a", attacker, HullSize.CRUISER)
        val defenderEscort = design("design_escort_d", defender, HullSize.CRUISER)
        val attackerTender = design("design_tender_a", attacker, HullSize.TRANSPORT_SHIP)
        val defenderTender = design("design_tender_d", defender, HullSize.TRANSPORT_SHIP)
        val ready = atWar(base, attacker, defender)
            .withDesign(attackerEscort).withDesign(defenderEscort).withDesign(attackerTender).withDesign(defenderTender)
        val stationed = listOf(
            stationedFleet("defender_tender", defender, target, defenderTender.id),
            stationedFleet("defender_escort", defender, target, defenderEscort.id),
            stationedFleet("attacker_tender", attacker, target, attackerTender.id)
        )
        fun arrive(designId: String): GameState = GameEngine.processNextTurn(ready.copy(
            fleets = stationed + arrivingFleet("arrival", attacker, origin, target, designId)
        )).nextState

        val battle = arrive(attackerEscort.id).activeCombat
        assertNotNull(battle)
        assertEquals(listOf(attackerEscort.id, defenderEscort.id), battle!!.units.map { it.designId })
        val unescorted = arrive(attackerTender.id)
        assertNull(unescorted.activeCombat)
        assertFalse(unescorted.fleets.any { it.id == "arrival" })
    }

    @Test
    fun combatConstructionExcludesCustomCiviliansAndUnknownDesigns() {
        var world = newWorld(humanCount = 2)
        val playerId = world.empires.first().id
        val defenderId = world.empires.last().id
        val civilian = design("design_civilian", playerId, HullSize.TRANSPORT_SHIP)
        val military = design("design_cruiser", playerId, HullSize.CRUISER)
        val defenderCivilian = design("design_colony", defenderId, HullSize.COLONY_SHIP)
        val target = home(world, defenderId)
        world = world.withDesign(civilian).withDesign(military).withDesign(defenderCivilian).copy(
            fleets = listOf(
                stationedFleet("attacker", playerId, target, civilian.id).copy(
                    ships = listOf(
                        FleetShip(civilian.id, 1),
                        FleetShip(military.id, 1),
                        FleetShip("design_unknown", 1)
                    )
                ),
                stationedFleet("defender", defenderId, target, defenderCivilian.id)
            )
        )

        val combat = GameEngine.createCombatState(target.id, playerId, defenderId, world)

        assertNotNull(combat)
        assertEquals(listOf(military.id), combat!!.units.map { it.designId })
        assertTrue(combat.isFinished)

        val civilianOnly = world.copy(
            fleets = world.fleets.map { fleet ->
                if (fleet.empireId == playerId) fleet.copy(ships = listOf(FleetShip(civilian.id, 1))) else fleet
            }
        )
        assertNull(GameEngine.createCombatState(target.id, playerId, defenderId, civilianOnly))
    }
}
