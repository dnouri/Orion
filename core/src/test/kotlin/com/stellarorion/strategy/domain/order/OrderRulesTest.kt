package com.stellarorion.strategy.domain.order

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class OrderRulesTest {

    private val strictJson = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    private fun twoHumanWorld(): GameState {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(
                galaxySize = GalaxySize.SMALL,
                humanPlayerCount = 2,
                aiCount = 2,
                randomEventsEnabled = false,
                enableCrisis = false
            )
        )
        return base.copy(awaitingHotseatHandoff = false)
    }

    private fun firstOwnedPlanet(world: GameState, empireId: String): Pair<StarSystem, Planet> {
        for (sys in world.systems) {
            val planet = sys.planets.firstOrNull { it.owner == empireId }
            if (planet != null) return sys to planet
        }
        error("No planet owned by $empireId")
    }

    private fun firstUnownedPlanet(world: GameState): Pair<StarSystem, Planet> {
        for (sys in world.systems) {
            val planet = sys.planets.firstOrNull { it.owner == null }
            if (planet != null) return sys to planet
        }
        error("No unowned planet")
    }

    private fun firstFleet(world: GameState, empireId: String): Fleet =
        world.fleets.first { it.empireId == empireId }

    @Test
    fun orderSerializationRoundTripsAllElevenFamiliesAndRejectsBadBounds() {
        val orders: List<Order> = listOf(
            Order.Empire(EmpireOp.Government(GovernmentType.TECHNOCRACY)),
            Order.Empire(EmpireOp.Policy(PolicyEdict.SCIENCE_GRANTS, on = true)),
            Order.Empire(EmpireOp.Tax(TaxPercent.from(35))),
            Order.Empire(EmpireOp.Directive(ResearchDirective.WEAPONS_FOCUS)),
            Order.Empire(EmpireOp.Research(TechId("comp_1"))),
            Order.Empire(EmpireOp.Recruit(LeaderId("ldr_adm_vance"))),
            Order.Empire(EmpireOp.Market(Resource.ALLOYS, MarketSide.BUY)),
            Order.Empire(
                EmpireOp.Blueprint(
                    BlueprintSpec.from(
                        DisplayName.parse("Valkyrie"),
                        HullSize.DESTROYER,
                        listOf(ComponentId("engine_nuclear"), ComponentId("weapon_laser"))
                    )
                )
            ),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Allocate(Weight.from(20), Weight.from(50), Weight.from(30))),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Governor(on = true)),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Enqueue(Project.Building(BuildingType.RESEARCH_LAB))),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Enqueue(Project.Hull(HullSize.SCOUT))),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Enqueue(Project.Blueprint(DesignId("design_1")))),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Enqueue(Project.Terraform)),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Enqueue(Project.Mega(MegastructureType.DYSON_SPHERE))),
            Order.Colony(PlanetId("planet_0_1"), ColonyOp.Rush),
            Order.System(BeaconId("sys_0"), SystemOp.SCAN),
            Order.System(BeaconId("sys_0"), SystemOp.MINE),
            Order.System(BeaconId("sys_0"), SystemOp.STARBASE),
            Order.System(BeaconId("sys_0"), SystemOp.MERGE),
            Order.AtPlanet(PlanetId("planet_1_1"), OrbitOp.SETTLE),
            Order.AtPlanet(PlanetId("planet_1_1"), OrbitOp.ENGAGE),
            Order.AtPlanet(PlanetId("planet_1_1"), OrbitOp.LAND),
            Order.Fleet(FleetId("fleet_1"), FleetOp.Send(BeaconId("sys_2"))),
            Order.Fleet(FleetId("fleet_1"), FleetOp.Formation(BattleFormation.WEDGE)),
            Order.Fleet(FleetId("fleet_1"), FleetOp.Explore(on = true)),
            Order.Contact(EmpireId("emp_ai_1"), ForeignOp.Treaty(TreatyIntent.DECLARE_WAR)),
            Order.Contact(EmpireId("emp_ai_1"), ForeignOp.Spy(EspionageMission.STEAL_TECH)),
            Order.Ballot(ResolutionId("res_free_trade"), aye = true),
            Order.Battle(BattleOp.Move(UnitId("atk_1"), Cell.at(2, 2))),
            Order.Battle(BattleOp.Boost(UnitId("atk_1"))),
            Order.Battle(BattleOp.Rotate(UnitId("atk_1"), clockwise = true)),
            Order.Battle(BattleOp.Fire(UnitId("atk_1"), UnitId("def_1"))),
            Order.Battle(BattleOp.EndRound),
            Order.Battle(BattleOp.Close),
            Order.Landing(LandingOp.Tactic(InvasionTactic.BLITZ)),
            Order.Landing(LandingOp.Bombard),
            Order.Landing(LandingOp.Wave),
            Order.Landing(LandingOp.Close),
            Order.Event(EventId("choice_precursor_ai"), EventOp.Choose(ChoiceId("c_ai_link"))),
            Order.Event(EventId("event_boom"), EventOp.Acknowledge),
            Order.EndStrategyTurn
        )

        for (order in orders) {
            val encoded = strictJson.encodeToString(order)
            assertFalse("Class discriminator must not use FQCN: $encoded", encoded.contains("com.stellarorion"))
            assertEquals(order, strictJson.decodeFromString<Order>(encoded))
        }

        val legacyJson = strictJson.encodeToString(twoHumanWorld())
        assertThrows(SerializationException::class.java) {
            strictJson.decodeFromString<Order>(legacyJson)
        }

        assertThrows(SerializationException::class.java) {
            strictJson.decodeFromString<Order>("""{"kind":"empire","op":{"kind":"tax","rate":99}}""")
        }
        assertThrows(SerializationException::class.java) {
            strictJson.decodeFromString<Order>("""{"kind":"battle","op":{"kind":"move","own":"atk_1","to":{"x":12,"y":0}}}""")
        }
        assertThrows(SerializationException::class.java) {
            strictJson.decodeFromString<Order>("""{"kind":"end_strategy_turn","actor":"emp_two"}""")
        }
    }

    @Test
    fun empireFamilyAcceptsValidAndRejectsInvalidAndPolicyLimit() {
        var world = twoHumanWorld()
        val p1 = world.playerEmpireId

        val gov = OrderRules.apply(world, p1, Order.Empire(EmpireOp.Government(GovernmentType.AUTOCRACY)))
        assertTrue(gov is RuleResult.Accepted)
        world = (gov as RuleResult.Accepted).next
        assertEquals(GovernmentType.AUTOCRACY, world.empires.first { it.id == p1 }.government)

        val p2 = world.empires.first { it.isPlayer && it.id != p1 }.id
        val wrongTurn = OrderRules.apply(world, p2, Order.Empire(EmpireOp.Government(GovernmentType.DEMOCRACY)))
        assertEquals(RuleResult.Rejected(Reason.WRONG_PHASE), wrongTurn)

        for (edict in listOf(PolicyEdict.FREE_MARKET, PolicyEdict.SCIENCE_GRANTS, PolicyEdict.ECO_SUBSIDIES)) {
            world = (OrderRules.apply(world, p1, Order.Empire(EmpireOp.Policy(edict, true))) as RuleResult.Accepted).next
        }
        val fourthPolicy = OrderRules.apply(world, p1, Order.Empire(EmpireOp.Policy(PolicyEdict.WAR_ECONOMY, true)))
        assertEquals(RuleResult.Rejected(Reason.LIMIT), fourthPolicy)

        world = (OrderRules.apply(world, p1, Order.Empire(EmpireOp.Tax(TaxPercent.from(30)))) as RuleResult.Accepted).next
        world = (OrderRules.apply(world, p1, Order.Empire(EmpireOp.Directive(ResearchDirective.PROPULSION_FOCUS))) as RuleResult.Accepted).next
        assertEquals(30, world.empires.first { it.id == p1 }.taxRate)
        assertEquals(ResearchDirective.PROPULSION_FOCUS, world.empires.first { it.id == p1 }.researchDirective)

        val bcBefore = world.empires.first { it.id == p1 }.bc
        world = (OrderRules.apply(world, p1, Order.Empire(EmpireOp.Market(Resource.ALLOYS, MarketSide.BUY))) as RuleResult.Accepted).next
        assertEquals(bcBefore - 80, world.empires.first { it.id == p1 }.bc)

        val brokeWorld = world.copy(empires = world.empires.map { if (it.id == p1) it.copy(bc = 10) else it })
        assertEquals(
            RuleResult.Rejected(Reason.INSUFFICIENT),
            OrderRules.apply(brokeWorld, p1, Order.Empire(EmpireOp.Market(Resource.ALLOYS, MarketSide.BUY)))
        )

        val candidate = world.empires.first { it.id == p1 }.availableLeaders.first()
        val recruited = OrderRules.apply(world, p1, Order.Empire(EmpireOp.Recruit(LeaderId(candidate.id))))
        assertTrue(recruited is RuleResult.Accepted)
        val afterRecruit = (recruited as RuleResult.Accepted).next
        assertTrue(afterRecruit.empires.first { it.id == p1 }.leaders.any { it.id == candidate.id })
        assertEquals(
            RuleResult.Rejected(Reason.UNAVAILABLE),
            OrderRules.apply(afterRecruit, p1, Order.Empire(EmpireOp.Recruit(LeaderId(candidate.id))))
        )
    }

    @Test
    fun selectResearchAndEventChoiceRestorePlayerEmpireCursor() {
        val base = twoHumanWorld()
        val p1 = base.empires.first { it.isPlayer }.id
        val p2 = base.empires.first { it.isPlayer && it.id != p1 }.id

        val p2Ready = base.copy(
            playerEmpireId = p2,
            activeHumanIndex = 1,
            empires = base.empires.map { if (it.id == p2) it.copy(researchPoints = 60, currentTechId = null) else it }
        )
        val res = OrderRules.apply(p2Ready, p2, Order.Empire(EmpireOp.Research(TechId("comp_1"))))
        assertTrue(res is RuleResult.Accepted)
        val afterRes = (res as RuleResult.Accepted).next
        assertEquals(p2, afterRes.playerEmpireId)
        val researcher = afterRes.empires.single { it.id == p2 }
        assertTrue("comp_1" in researcher.researchedTechs)
        assertEquals(0, researcher.researchPoints)
        assertEquals(60, researcher.techProgress["comp_1"])
        assertNull(researcher.currentTechId)
        val exclusive = afterRes.copy(
            settings = afterRes.settings.copy(researchMode = ResearchMode.MOO2_EXCLUSIVE),
            empires = afterRes.empires.map {
                if (it.id != p2) it else it.copy(
                    researchPoints = 103, techProgress = it.techProgress + ("comp_2" to 17),
                    bonuses = it.bonuses.copy(creativeResearch = false)
                )
            }
        )
        fun research(id: String) = Order.Empire(EmpireOp.Research(TechId(id)))
        val funded = (OrderRules.apply(exclusive, p2, research("comp_2")) as RuleResult.Accepted).next
        val guest = funded.empires.single { it.id == p2 }
        assertEquals(120, guest.techProgress["comp_2"])
        assertEquals(0, guest.researchPoints)
        assertNull(guest.currentTechId)
        assertTrue("comp_2" in guest.researchedTechs && "comp_2b" in guest.lockedTechIds)
        for (closed in listOf("comp_2", "comp_2b")) {
            assertEquals(RuleResult.Rejected(Reason.UNAVAILABLE), OrderRules.apply(funded, p2, research(closed)))
        }
        assertEquals(base.empires.filterNot { it.id == p2 }, funded.empires.filterNot { it.id == p2 })
        assertEquals(p2, funded.playerEmpireId)

        val dilemma = GameData.RANDOM_EVENTS.first { it.effectType == RandomEventEffect.CHOICE_DILEMMA }
        val choice = dilemma.choices.first()
        val eventWorld = base.copy(
            playerEmpireId = p1,
            activeHumanIndex = 0,
            activeEvent = dilemma,
            empires = base.empires.map { if (it.id == p1) it.copy(bc = 1000) else it }
        )
        assertEquals(
            RuleResult.Rejected(Reason.WRONG_PHASE),
            OrderRules.apply(eventWorld, p2, Order.Event(EventId(dilemma.id), EventOp.Choose(ChoiceId(choice.id))))
        )
        val evRes = OrderRules.apply(eventWorld, p1, Order.Event(EventId(dilemma.id), EventOp.Choose(ChoiceId(choice.id))))
        assertTrue(evRes is RuleResult.Accepted)
        val afterEv = (evRes as RuleResult.Accepted).next
        assertNull(afterEv.activeEvent)
        assertEquals(p1, afterEv.playerEmpireId)
    }

    @Test
    fun customBlueprintCreateThenQueueUsesHostDerivedStatsAndRejectsForeignDesign() {
        var world = twoHumanWorld()
        val p1 = world.playerEmpireId
        val p2 = world.empires.first { it.isPlayer && it.id != p1 }.id
        val (_, p1Planet) = firstOwnedPlanet(world, p1)
        val (_, p2Planet) = firstOwnedPlanet(world, p2)

        val lockedSpec = BlueprintSpec.from(
            DisplayName.parse("Illegal"),
            HullSize.DESTROYER,
            listOf(ComponentId("weapon_deathray"))
        )
        assertEquals(
            RuleResult.Rejected(Reason.UNAVAILABLE),
            OrderRules.apply(world, p1, Order.Empire(EmpireOp.Blueprint(lockedSpec)))
        )

        val fatSpec = BlueprintSpec.from(
            DisplayName.parse("Overweight"),
            HullSize.SCOUT,
            listOf(ComponentId("weapon_laser"), ComponentId("armor_titanium"))
        )
        assertEquals(
            RuleResult.Rejected(Reason.LIMIT),
            OrderRules.apply(world, p1, Order.Empire(EmpireOp.Blueprint(fatSpec)))
        )

        val validSpec = BlueprintSpec.from(
            DisplayName.parse("Valkyrie"),
            HullSize.DESTROYER,
            listOf(ComponentId("engine_nuclear"), ComponentId("weapon_laser"))
        )
        val expectedQuote = DesignQuote(
            space = 5,
            slots = 2,
            attack = 18,
            defense = 0,
            hp = 80,
            speed = 2,
            cost = 125,
            special = SpecialModule.NONE
        )
        assertEquals(expectedQuote, Shipyard.quote(validSpec, emptySet()))
        val created = OrderRules.apply(world, p1, Order.Empire(EmpireOp.Blueprint(validSpec)))
        assertTrue(created is RuleResult.Accepted)
        world = (created as RuleResult.Accepted).next

        val design = world.empires.first { it.id == p1 }.customDesigns.single()
        assertEquals(p1, design.empireId)
        assertEquals(expectedQuote.attack, design.attack)
        assertEquals(expectedQuote.defense, design.defense)
        assertEquals(expectedQuote.hp, design.hp)
        assertEquals(expectedQuote.speed, design.speed)
        assertEquals(expectedQuote.cost, design.cost)
        assertEquals(SpecialModule.NONE, design.special)
        assertEquals(35, GameData.SHIP_HULLS.getValue(HullSize.DESTROYER).alloyCost)

        val queued = OrderRules.apply(
            world,
            p1,
            Order.Colony(PlanetId(p1Planet.id), ColonyOp.Enqueue(Project.Blueprint(DesignId(design.id))))
        )
        assertTrue(queued is RuleResult.Accepted)
        val afterQueue = (queued as RuleResult.Accepted).next
        val built = afterQueue.systems.flatMap { it.planets }.first { it.id == p1Planet.id }.currentBuild
        assertNotNull(built)
        assertEquals(design.id, built!!.designId)
        assertEquals(expectedQuote.cost, built.cost)

        val p2Turn = world.copy(playerEmpireId = p2, activeHumanIndex = 1)
        assertEquals(
            RuleResult.Rejected(Reason.UNAVAILABLE),
            OrderRules.apply(
                p2Turn,
                p2,
                Order.Colony(PlanetId(p2Planet.id), ColonyOp.Enqueue(Project.Blueprint(DesignId(design.id))))
            )
        )
    }

    @Test
    fun colonySystemFleetAndOrbitRejectForeignTargetsAndAcceptValidOrders() {
        var world = twoHumanWorld()
        val p1 = world.playerEmpireId
        val p2 = world.empires.first { it.isPlayer && it.id != p1 }.id
        val (p1Sys, p1Planet) = firstOwnedPlanet(world, p1)
        val (_, p2Planet) = firstOwnedPlanet(world, p2)
        val p1Fleet = firstFleet(world, p1)
        val p2Fleet = firstFleet(world, p2)

        assertEquals(
            RuleResult.Rejected(Reason.UNAVAILABLE),
            OrderRules.apply(world, p1, Order.Colony(PlanetId(p2Planet.id), ColonyOp.Governor(true)))
        )
        world = (OrderRules.apply(world, p1, Order.Colony(PlanetId(p1Planet.id), ColonyOp.Allocate(Weight.from(10), Weight.from(60), Weight.from(30)))) as RuleResult.Accepted).next
        world = (OrderRules.apply(world, p1, Order.Colony(PlanetId(p1Planet.id), ColonyOp.Governor(true))) as RuleResult.Accepted).next
        world = (OrderRules.apply(world, p1, Order.Colony(PlanetId(p1Planet.id), ColonyOp.Enqueue(Project.Hull(HullSize.SCOUT)))) as RuleResult.Accepted).next
        world = (OrderRules.apply(world, p1, Order.Colony(PlanetId(p1Planet.id), ColonyOp.Rush)) as RuleResult.Accepted).next

        val (p2Sys, _) = firstOwnedPlanet(world, p2)
        assertEquals(RuleResult.Rejected(Reason.UNAVAILABLE), OrderRules.apply(world, p1, Order.System(BeaconId(p2Sys.id), SystemOp.STARBASE)))
        world = (OrderRules.apply(world, p1, Order.System(BeaconId(p1Sys.id), SystemOp.STARBASE)) as RuleResult.Accepted).next

        val destSys = world.systems.first { it.id != p1Sys.id }
        assertEquals(RuleResult.Rejected(Reason.UNAVAILABLE), OrderRules.apply(world, p1, Order.Fleet(FleetId(p2Fleet.id), FleetOp.Formation(BattleFormation.WEDGE))))
        assertEquals(RuleResult.Rejected(Reason.UNAVAILABLE), OrderRules.apply(world, p1, Order.Fleet(FleetId(p2Fleet.id), FleetOp.Send(BeaconId(destSys.id)))))

        world = (OrderRules.apply(world, p1, Order.Fleet(FleetId(p1Fleet.id), FleetOp.Formation(BattleFormation.PHALANX))) as RuleResult.Accepted).next
        world = (OrderRules.apply(world, p1, Order.Fleet(FleetId(p1Fleet.id), FleetOp.Explore(true))) as RuleResult.Accepted).next
        world = (OrderRules.apply(world, p1, Order.Fleet(FleetId(p1Fleet.id), FleetOp.Send(BeaconId(destSys.id)))) as RuleResult.Accepted).next

        val mergeFail = OrderRules.apply(world, p1, Order.System(BeaconId(p1Sys.id), SystemOp.MERGE))
        assertEquals(RuleResult.Rejected(Reason.UNAVAILABLE), mergeFail)

        val (unownedSys, unownedPlanet) = firstUnownedPlanet(world)
        val settleWorld = world.copy(
            systems = world.systems.map { if (it.id == unownedSys.id) it.copy(guardian = null) else it },
            fleets = world.fleets.map {
                if (it.id == p1Fleet.id) it.copy(originSystemId = unownedSys.id, targetSystemId = null, x = unownedSys.x, y = unownedSys.y)
                else it
            }
        )
        val settled = OrderRules.apply(settleWorld, p1, Order.AtPlanet(PlanetId(unownedPlanet.id), OrbitOp.SETTLE))
        assertTrue(settled is RuleResult.Accepted)
        val afterSettle = (settled as RuleResult.Accepted).next
        assertEquals(p1, afterSettle.systems.flatMap { it.planets }.first { it.id == unownedPlanet.id }.owner)
    }

    @Test
    fun diplomacyEspionageBallotBattleLandingAndEndTurn() {
        var world = twoHumanWorld()
        val p1 = world.playerEmpireId
        val p2 = world.empires.first { it.isPlayer && it.id != p1 }.id
        val ai = world.empires.first { !it.isPlayer }.id

        val war = OrderRules.apply(world, p1, Order.Contact(EmpireId(ai), ForeignOp.Treaty(TreatyIntent.DECLARE_WAR)))
        assertTrue(war is RuleResult.Accepted)
        world = (war as RuleResult.Accepted).next
        assertEquals(DiplomaticStatus.WAR, world.empires.first { it.id == p1 }.status[ai])

        val noEp = world.copy(empires = world.empires.map { if (it.id == p1) it.copy(espionagePoints = 0) else it })
        assertEquals(
            RuleResult.Rejected(Reason.INSUFFICIENT),
            OrderRules.apply(noEp, p1, Order.Contact(EmpireId(ai), ForeignOp.Spy(EspionageMission.STEAL_TECH)))
        )
        val withEp = world.copy(empires = world.empires.map { if (it.id == p1) it.copy(espionagePoints = 100) else it })
        val spy = OrderRules.apply(withEp, p1, Order.Contact(EmpireId(ai), ForeignOp.Spy(EspionageMission.STEAL_TECH)))
        assertTrue(spy is RuleResult.Accepted)
        world = (spy as RuleResult.Accepted).next
        assertEquals(100 - EspionageMission.STEAL_TECH.costEp, world.empires.first { it.id == p1 }.espionagePoints)

        val resDef = SenateResolution("res_free_trade", "Free Trade", "Trade boost", "res_free_trade", sessionTurn = 1)
        val ballotWorld = world.copy(senate = world.senate.copy(activeResolution = resDef))
        val voted = OrderRules.apply(ballotWorld, p1, Order.Ballot(ResolutionId("res_free_trade"), aye = true))
        assertTrue(voted is RuleResult.Accepted)
        assertNull((voted as RuleResult.Accepted).next.senate.activeResolution)

        val (p2Sys, p2Planet) = firstOwnedPlanet(world, p2)
        val battleWorld = world.copy(
            fleets = world.fleets.map { f ->
                if (f.empireId == p1) f.copy(originSystemId = p2Sys.id, targetSystemId = null, x = p2Sys.x, y = p2Sys.y)
                else f
            },
            empires = world.empires.map { emp ->
                when (emp.id) {
                    p1 -> emp.copy(status = emp.status + (p2 to DiplomaticStatus.WAR))
                    p2 -> emp.copy(status = emp.status + (p1 to DiplomaticStatus.WAR))
                    else -> emp
                }
            }
        )
        val engaged = OrderRules.apply(battleWorld, p1, Order.AtPlanet(PlanetId(p2Planet.id), OrbitOp.ENGAGE))
        assertTrue(engaged is RuleResult.Accepted)
        var combatWorld = (engaged as RuleResult.Accepted).next
        assertNotNull(combatWorld.activeCombat)
        assertEquals(RuleResult.Rejected(Reason.WRONG_PHASE), OrderRules.apply(combatWorld, p1, Order.EndStrategyTurn))
        val enemyUnit = combatWorld.activeCombat!!.units.first { it.empireId == p2 }
        assertEquals(
            RuleResult.Rejected(Reason.UNAVAILABLE),
            OrderRules.apply(combatWorld, p1, Order.Battle(BattleOp.Move(UnitId(enemyUnit.id), Cell.at(5, 3))))
        )
        val ownUnit = combatWorld.activeCombat!!.units.first { it.empireId == p1 }
        combatWorld = (OrderRules.apply(combatWorld, p1, Order.Battle(BattleOp.Boost(UnitId(ownUnit.id)))) as RuleResult.Accepted).next
        combatWorld = (OrderRules.apply(combatWorld, p1, Order.Battle(BattleOp.Rotate(UnitId(ownUnit.id), true))) as RuleResult.Accepted).next
        combatWorld = (OrderRules.apply(combatWorld, p1, Order.Battle(BattleOp.EndRound)) as RuleResult.Accepted).next
        combatWorld = (OrderRules.apply(combatWorld, p1, Order.Battle(BattleOp.Close)) as RuleResult.Accepted).next
        assertNull(combatWorld.activeCombat)

        val landingWorld = battleWorld.copy(
            fleets = battleWorld.fleets.map { f ->
                if (f.empireId == p1) f.copy(ships = f.ships + FleetShip("transport_ship", 2)) else f
            }
        )
        val landed = OrderRules.apply(landingWorld, p1, Order.AtPlanet(PlanetId(p2Planet.id), OrbitOp.LAND))
        assertTrue(landed is RuleResult.Accepted)
        var invWorld = (landed as RuleResult.Accepted).next
        assertNotNull(invWorld.activeInvasion)
        assertEquals(RuleResult.Rejected(Reason.WRONG_PHASE), OrderRules.apply(invWorld, p2, Order.Landing(LandingOp.Wave)))
        invWorld = (OrderRules.apply(invWorld, p1, Order.Landing(LandingOp.Tactic(InvasionTactic.SIEGE))) as RuleResult.Accepted).next
        invWorld = (OrderRules.apply(invWorld, p1, Order.Landing(LandingOp.Bombard)) as RuleResult.Accepted).next
        invWorld = (OrderRules.apply(invWorld, p1, Order.Landing(LandingOp.Wave)) as RuleResult.Accepted).next
        invWorld = (OrderRules.apply(invWorld, p1, Order.Landing(LandingOp.Close)) as RuleResult.Accepted).next
        assertNull(invWorld.activeInvasion)

        val ended = OrderRules.apply(world, p1, Order.EndStrategyTurn)
        assertTrue(ended is RuleResult.Accepted)
        val nextWorld = (ended as RuleResult.Accepted).next
        assertEquals(p2, nextWorld.playerEmpireId)
        assertFalse(nextWorld.awaitingHotseatHandoff)
    }

    @Test
    fun customCivilianHullsCannotFightButCustomWarshipsCanEngage() {
        val world = twoHumanWorld()
        val p1 = world.playerEmpireId
        val p2 = world.empires.first { it.isPlayer && it.id != p1 }.id
        val (targetSystem, targetPlanet) = firstOwnedPlanet(world, p2)
        val transport = ShipDesign(
            id = "design_transport", empireId = p1, name = "Civilian Tender", hull = HullSize.TRANSPORT_SHIP,
            components = listOf("engine_nuclear"), attack = 100, defense = 100, hp = 100, speed = 3, cost = 100
        )
        val actor = world.empires.first { it.id == p1 }
        val civilianFleet = Fleet(
            id = "civilian_only", empireId = p1, x = targetSystem.x, y = targetSystem.y,
            originSystemId = targetSystem.id, progress = 100, totalTurns = 1, currentTurn = 1,
            ships = listOf(FleetShip(transport.id, 1))
        )
        val civilianWorld = world.copy(
            empires = world.empires.map { if (it.id == p1) it.copy(customDesigns = listOf(transport)) else it },
            fleets = world.fleets.filter { it.empireId != p1 } + civilianFleet
        )
        assertEquals(
            RuleResult.Rejected(Reason.UNAVAILABLE),
            OrderRules.apply(civilianWorld, p1, Order.AtPlanet(PlanetId(targetPlanet.id), OrbitOp.ENGAGE))
        )
        val civilianView = com.stellarorion.strategy.domain.view.SeatProjector.project(
            civilianWorld, com.stellarorion.strategy.domain.view.Seat.HOST,
            mapOf(com.stellarorion.strategy.domain.view.Seat.HOST to p1), emptyMap()
        )
        assertFalse(civilianView.ownFleets.single { it.id.value == civilianFleet.id }.canFightInOrbit)
        val atWar = (OrderRules.apply(civilianWorld, p1, Order.Contact(EmpireId(p2), ForeignOp.Treaty(TreatyIntent.DECLARE_WAR))) as RuleResult.Accepted).next
        val landing = OrderRules.apply(atWar, p1, Order.AtPlanet(PlanetId(targetPlanet.id), OrbitOp.LAND))
        assertTrue(landing is RuleResult.Accepted)
        assertEquals(1, (landing as RuleResult.Accepted).next.activeInvasion?.transportsCommitted)

        val warship = transport.copy(id = "design_warship", name = "Line Destroyer", hull = HullSize.DESTROYER)
        val militaryWorld = civilianWorld.copy(
            empires = civilianWorld.empires.map { if (it.id == p1) it.copy(customDesigns = listOf(warship)) else it },
            fleets = civilianWorld.fleets.map { if (it.id == civilianFleet.id) it.copy(ships = listOf(FleetShip(warship.id, 1))) else it }
        )
        val accepted = OrderRules.apply(militaryWorld, p1, Order.AtPlanet(PlanetId(targetPlanet.id), OrbitOp.ENGAGE))
        assertTrue(accepted is RuleResult.Accepted)
        assertNotNull((accepted as RuleResult.Accepted).next.activeCombat)
    }

    @Test
    fun customColonyHullSettlesAndIsConsumed() {
        val world = twoHumanWorld()
        val p1 = world.playerEmpireId
        val (targetSystem, targetPlanet) = firstUnownedPlanet(world)
        val colony = ShipDesign(
            id = "design_colony", empireId = p1, name = "Colony Ark", hull = HullSize.COLONY_SHIP,
            components = listOf("engine_nuclear"), attack = 100, defense = 100, hp = 100, speed = 3, cost = 100
        )
        val carrier = Fleet(
            id = "colony_carrier", empireId = p1, x = targetSystem.x, y = targetSystem.y,
            originSystemId = targetSystem.id, progress = 100, totalTurns = 1, currentTurn = 1,
            ships = listOf(FleetShip(colony.id, 1))
        )
        val ready = world.copy(
            empires = world.empires.map { if (it.id == p1) it.copy(customDesigns = listOf(colony)) else it },
            systems = world.systems.map { if (it.id == targetSystem.id) it.copy(guardian = null) else it },
            fleets = world.fleets.filter { it.empireId != p1 } + carrier
        )

        val settled = OrderRules.apply(ready, p1, Order.AtPlanet(PlanetId(targetPlanet.id), OrbitOp.SETTLE))

        assertTrue(settled is RuleResult.Accepted)
        val next = (settled as RuleResult.Accepted).next
        assertEquals(p1, next.systems.flatMap { it.planets }.first { it.id == targetPlanet.id }.owner)
        assertTrue(next.fleets.none { it.id == carrier.id })
    }
}
