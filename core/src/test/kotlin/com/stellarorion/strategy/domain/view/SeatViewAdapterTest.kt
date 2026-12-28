package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SeatViewAdapterTest {

    private val json = Json { encodeDefaults = true }
    private val myCard = ContactCard(
        id = EmpireId("emp_me"),
        name = "My Public Empire",
        race = RaceId.TERRAN,
        category = RaceCategory.BIOLOGICAL,
        leader = "Commander Mine",
        color = 0xFF06B6D4
    )
    private val rivalCard = ContactCard(
        id = EmpireId("emp_rival"),
        name = "Rival Public Empire",
        race = RaceId.KLACKON,
        category = RaceCategory.BIOLOGICAL,
        leader = "Rival Public Leader",
        color = 0xFFEF4444
    )

    @Test
    fun unsurveyedStaleAndLiveVacantSystemsRemainDistinct() {
        val stalePlanet = PlanetId("stale_planet")
        val livePlanet = PlanetId("live_planet")
        val view = view(
            chart = listOf(
                Beacon(BeaconId("unknown"), 0.1f, 0.11f),
                Beacon(BeaconId("stale"), 0.2f, 0.21f),
                Beacon(BeaconId("live"), 0.3f, 0.31f)
            ),
            surveys = listOf(
                survey(
                    id = "stale",
                    name = "Previously Surveyed",
                    planets = listOf(sighting(stalePlanet, PlanetType.OCEAN, maxPopulation = null)),
                    live = null
                ),
                survey(
                    id = "live",
                    name = "Currently Observed",
                    planets = listOf(sighting(livePlanet, PlanetType.GAIA, maxPopulation = 14)),
                    live = LiveSurvey(
                        occupations = listOf(Occupation(livePlanet, ruler = null)),
                        mineOwner = null,
                        base = null,
                        mega = null
                    )
                )
            )
        )

        val board = view.toUiGameBoard(41, BoardSource.HOSTED_ONLINE, canMove = true)
        val systems = board.gameState.systems.associateBy { it.id }
        val unknown = systems.getValue("unknown")
        val stale = systems.getValue("stale")
        val live = systems.getValue("live")

        assertEquals("Uncharted Sector 1", unknown.name)
        assertTrue(unknown.planets.isEmpty())
        assertNull(unknown.starbase)
        assertNull(unknown.megastructure)
        assertNull(unknown.anomaly)
        assertNull(unknown.guardian)
        assertNull(unknown.wormholeTargetId)

        assertEquals("Previously Surveyed", stale.name)
        assertEquals(0.2f, stale.x)
        assertEquals(1, stale.planets.size)
        assertEquals("Currently Observed", live.name)
        assertEquals(0.3f, live.x)
        assertEquals(setOf(BeaconId("stale"), BeaconId("live")), board.observation.surveyedSystems)
        assertEquals(setOf(BeaconId("live")), board.observation.liveSystems)

        assertTrue(board.observation.knownOwnership.containsKey(stalePlanet))
        assertTrue(board.observation.currentBiomes.containsKey(stalePlanet))
        assertEquals(Knowledge.Unknown, board.observation.knownOwnership.getValue(stalePlanet))
        assertEquals(Knowledge.Unknown, board.observation.currentBiomes.getValue(stalePlanet))

        assertNull(live.planets.single().owner)
        assertEquals(
            Knowledge.Known<EmpireId?>(null),
            board.observation.knownOwnership.getValue(livePlanet)
        )
        assertEquals(
            Knowledge.Known(PlanetType.GAIA),
            board.observation.currentBiomes.getValue(livePlanet)
        )
        assertFalse(board.observation.knownOwnership.containsKey(PlanetId("not_on_chart")))
    }

    @Test
    fun ownDesignsStacksColoniesResearchAndDiplomacySurviveMapping() {
        val spec = BlueprintSpec.from(
            DisplayName.parse("Void Lance"),
            HullSize.DESTROYER,
            listOf(ComponentId("engine_nuclear"), ComponentId("armor_titanium"))
        )
        val quote = Shipyard.quote(spec, emptySet())!!
        val design = MyDesign(DesignId("design_void"), spec, quote)
        val colonyId = PlanetId("home_planet")
        val fleetId = FleetId("fleet_home")
        val me = empire(
            designs = listOf(design),
            research = ResearchPanel(
                directive = ResearchDirective.WEAPONS_FOCUS,
                current = TechId("prop_1"),
                bank = 88,
                learned = setOf(TechId("prop_1")),
                locked = setOf(TechId("prop_2")),
                progress = mapOf(TechId("prop_1") to 44),
                creative = true
            ),
            diplomacy = listOf(
                Relationship(
                    other = rivalCard.id,
                    status = DiplomaticStatus.WAR,
                    score = -12,
                    trading = true,
                    researchPact = true
                )
            )
        )
        val colony = MyColony(
            id = colonyId,
            at = BeaconId("home"),
            population = 2,
            maxPopulation = 16,
            food = 11,
            industry = 22,
            research = 33,
            morale = 77,
            pollution = 9,
            governor = true,
            blockaded = true,
            buildings = setOf(BuildingType.FACTORY, BuildingType.RESEARCH_LAB),
            building = BuildLine(Project.Blueprint(design.id), "Void Lance", 7, quote.cost),
            queue = listOf(BuildLine(Project.Hull(HullSize.SCOUT), "Scout", 3, 30)),
            cultureScore = 61,
            pops = listOf(
                MyPop("pop_1", RaceId.TERRAN, PopJob.WORKER, 90),
                MyPop("pop_2", RaceId.TERRAN, PopJob.SCIENTIST, 80)
            )
        )
        val fleet = MyFleet(
            id = fleetId,
            from = BeaconId("home"),
            journey = FleetJourney.Transit(BeaconId("target"), 0.4f, 0.45f, progress = 35, totalTurns = 4, currentTurn = 2),
            formation = BattleFormation.WEDGE,
            exploring = true,
            admiral = LeaderId("leader_council"),
            ships = listOf(
                ShipStack(design.id.value, spec.name.text, spec.hull, 3, 2, 17),
                ShipStack("colony_ship", "Colony Ship", HullSize.COLONY_SHIP, 1, 0),
                ShipStack("transport_ship", "Transport Ship", HullSize.TRANSPORT_SHIP, 2, 0)
            ),
            canFightInOrbit = false,
            troopTransports = 2,
            colonyShips = 1
        )
        val guard = fleet.copy(id = FleetId("guard"), journey = FleetJourney.Stationed, admiral = null, canFightInOrbit = true)
        val view = view(
            me = me,
            chart = listOf(Beacon(BeaconId("home"), 0.3f, 0.4f), Beacon(BeaconId("target"), 0.8f, 0.65f)),
            surveys = listOf(
                survey(
                    id = "home",
                    name = "Home",
                    planets = listOf(sighting(colonyId, PlanetType.TERRAN, 16)),
                    live = LiveSurvey(
                        occupations = listOf(Occupation(colonyId, myCard.id)),
                        mineOwner = myCard.id,
                        base = null,
                        mega = null
                    )
                ),
                survey("target", "Target", listOf(sighting(PlanetId("far"), PlanetType.BARREN, null)), live = null)
            ),
            ownColonies = listOf(colony),
            ownFleets = listOf(fleet, guard),
            myDigest = listOf("Only my digest")
        )

        val board = view.toUiGameBoard(99, BoardSource.JOINED_ONLINE, canMove = false)
        val state = board.gameState
        val adaptedEmpire = state.empires.single { it.id == myCard.id.value }
        val adaptedDesign = adaptedEmpire.customDesigns.single()
        val adaptedFleet = state.fleets.single { it.id == fleetId.value }
        val adaptedColony = state.systems.single { it.id == "home" }.planets.single()

        assertEquals(99, board.revision)
        assertEquals(BoardSource.JOINED_ONLINE, board.source)
        assertFalse(board.canMove)
        assertEquals(myCard.id.value, state.playerEmpireId)
        assertFalse(state.awaitingHotseatHandoff)
        assertEquals(listOf("Only my digest"), state.lastTurnSummary)

        assertEquals(design.id.value, adaptedDesign.id)
        assertEquals(myCard.id.value, adaptedDesign.empireId)
        assertEquals(spec.name.text, adaptedDesign.name)
        assertEquals(spec.hull, adaptedDesign.hull)
        assertEquals(spec.components.map { it.value }, adaptedDesign.components)
        assertEquals(quote.attack, adaptedDesign.attack)
        assertEquals(quote.defense, adaptedDesign.defense)
        assertEquals(quote.hp, adaptedDesign.hp)
        assertEquals(quote.speed, adaptedDesign.speed)
        assertEquals(quote.cost, adaptedDesign.cost)
        assertEquals(quote.special, adaptedDesign.special)

        assertEquals(fleetId.value, adaptedFleet.id)
        assertEquals(myCard.id.value, adaptedFleet.empireId)
        assertEquals("target", adaptedFleet.targetSystemId)
        assertEquals(35, adaptedFleet.progress)
        assertEquals(4, adaptedFleet.totalTurns)
        assertEquals(2, adaptedFleet.currentTurn)
        assertEquals(BattleFormation.WEDGE, adaptedFleet.formation)
        assertTrue(adaptedFleet.autoExplore)
        assertEquals("leader_council", adaptedFleet.admiralId)
        assertEquals(
            listOf(
                FleetShip(design.id.value, 3, 17, 2),
                FleetShip("colony_ship", 1, 0, 0),
                FleetShip("transport_ship", 2, 0, 0)
            ),
            adaptedFleet.ships
        )
        val displayed = board.observation.ownFleets.single { it.id == fleetId }
        assertFalse(displayed.canFightInOrbit)
        val stationed = board.observation.ownFleets.single { it.id == guard.id }
        assertTrue(stationed.canFightInOrbit)
        assertEquals(2, stationed.troopTransports)
        assertEquals(1, stationed.colonyShips)
        assertEquals(2, displayed.troopTransports)
        assertEquals(1, displayed.colonyShips)
        assertEquals(fleet.journey, displayed.journey)

        assertEquals(myCard.id.value, adaptedColony.owner)
        assertEquals(16, adaptedColony.maxPopulation)
        assertEquals(11, adaptedColony.foodAlloc)
        assertEquals(22, adaptedColony.prodAlloc)
        assertEquals(33, adaptedColony.researchAlloc)
        assertEquals(77, adaptedColony.morale)
        assertEquals(9, adaptedColony.pollution)
        assertTrue(adaptedColony.autoGovernor)
        assertNotNull(adaptedColony.blockadedBy)
        assertEquals(setOf(BuildingType.FACTORY, BuildingType.RESEARCH_LAB), adaptedColony.buildings.toSet())
        assertEquals(2, adaptedColony.pops.size)
        assertEquals(PopJob.SCIENTIST, adaptedColony.pops[1].job)
        assertEquals(design.id.value, adaptedColony.currentBuild?.designId)
        assertEquals(7, adaptedColony.currentBuild?.progress)
        assertEquals(BuildItemType.SHIP, adaptedColony.buildQueue.single().type)
        assertEquals("scout", adaptedColony.buildQueue.single().itemId)

        assertEquals(500, adaptedEmpire.bc)
        assertEquals(121, adaptedEmpire.alloys)
        assertEquals(23, adaptedEmpire.taxRate)
        assertEquals(88, adaptedEmpire.researchPoints)
        assertEquals("prop_1", adaptedEmpire.currentTechId)
        assertEquals(setOf("prop_1"), adaptedEmpire.researchedTechs.toSet())
        assertEquals(setOf("prop_2"), adaptedEmpire.lockedTechIds.toSet())
        assertEquals(44, adaptedEmpire.techProgress.getValue("prop_1"))
        assertEquals(ResearchDirective.WEAPONS_FOCUS, adaptedEmpire.researchDirective)
        assertTrue(adaptedEmpire.bonuses.creativeResearch)
        assertEquals(DiplomaticStatus.WAR, adaptedEmpire.status.getValue(rivalCard.id.value))
        assertEquals(-12, adaptedEmpire.relations.getValue(rivalCard.id.value))
        assertEquals(rivalCard.id.value, adaptedEmpire.tradeRoutes.single().partnerEmpireId)
        assertEquals(listOf(rivalCard.id.value), adaptedEmpire.researchPactPartners)
    }

    @Test
    fun rivalPrivateStateAndFleetRoutesDoNotEnterAdaptedState() {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(galaxySize = GalaxySize.SMALL, humanPlayerCount = 2, aiCount = 0, randomEventsEnabled = false)
        )
        val ownId = base.empires.first { it.isPlayer }.id
        val rivalId = base.empires.first { it.isPlayer && it.id != ownId }.id
        val ownSystem = base.systems.first { system -> system.planets.any { it.owner == ownId } }
        val rivalSystem = base.systems.first { system -> system.planets.any { it.owner == rivalId } }
        val rivalFleet = base.fleets.first { it.empireId == rivalId }
        val privateDesign = "SENTINEL_RIVAL_DESIGN"
        val privateRoute = "SENTINEL_RIVAL_TRADE_ROUTE"
        val privateFleet = "SENTINEL_RIVAL_FLEET"
        val privateLeader = "SENTINEL_RIVAL_LEADER"
        val privateSummary = "SENTINEL_GLOBAL_SUMMARY"
        val privateSystem = "SENTINEL_RIVAL_SYSTEM"

        val systems = base.systems.map { system ->
            when (system.id) {
                ownSystem.id -> system.copy(x = 0.05f, y = 0.05f, exploredBy = listOf(ownId))
                rivalSystem.id -> system.copy(
                    name = privateSystem,
                    x = 0.95f,
                    y = 0.95f,
                    exploredBy = listOf(rivalId)
                )
                else -> system.copy(x = 0.5f, y = 0.5f, exploredBy = emptyList())
            }
        }
        val movingRivalFleet = rivalFleet.copy(
            id = privateFleet,
            originSystemId = rivalSystem.id,
            targetSystemId = ownSystem.id,
            x = 0.95f,
            y = 0.95f
        )
        val stationaryRivalContact = rivalFleet.copy(
            id = "public_contact_internal_id",
            originSystemId = ownSystem.id,
            targetSystemId = null,
            x = 0.05f,
            y = 0.05f
        )
        val world = base.copy(
            systems = systems,
            fleets = base.fleets.mapNotNull { fleet ->
                when (fleet.empireId) {
                    ownId -> fleet.copy(originSystemId = ownSystem.id, targetSystemId = null, x = 0.05f, y = 0.05f)
                    rivalId -> movingRivalFleet
                    else -> null
                }
            } + stationaryRivalContact,
            lastTurnSummary = listOf(privateSummary),
            empires = base.empires.map { empire ->
                if (empire.id != rivalId) empire else empire.copy(
                    bc = 777777,
                    alloys = 888888,
                    researchPoints = 666666,
                    espionagePoints = 555555,
                    currentTechId = "SENTINEL_RIVAL_TECH",
                    customDesigns = listOf(
                        ShipDesign(
                            id = "SENTINEL_RIVAL_DESIGN_ID",
                            empireId = rivalId,
                            name = privateDesign,
                            hull = HullSize.DESTROYER,
                            components = listOf("engine_nuclear"),
                            attack = 70,
                            defense = 60,
                            hp = 50,
                            speed = 4,
                            cost = 30
                        )
                    ),
                    tradeRoutes = listOf(TradeRoute(privateRoute, rivalId, ownId, 900)),
                    availableLeaders = listOf(
                        Leader("SENTINEL_LEADER_ID", privateLeader, LeaderRole.ADMIRAL, 1, 0, "secret", 0.5, 100)
                    )
                )
            }
        )

        val view = SeatProjector.project(
            world,
            Seat.HOST,
            mapOf(Seat.HOST to ownId, Seat.TWO to rivalId),
            emptyMap()
        )
        val board = view.toUiGameBoard(7, BoardSource.HOSTED_ONLINE, canMove = false)
        val encoded = json.encodeToString(board.gameState)
        val rival = board.gameState.empires.single { it.id == rivalId }

        for (sentinel in listOf(
            privateDesign,
            "SENTINEL_RIVAL_DESIGN_ID",
            privateRoute,
            privateFleet,
            privateLeader,
            "SENTINEL_LEADER_ID",
            privateSummary,
            privateSystem,
            "SENTINEL_RIVAL_TECH",
            "777777",
            "888888",
            "666666",
            "555555",
            "public_contact_internal_id"
        )) {
            assertFalse("Adapted state leaked '$sentinel': $encoded", encoded.contains(sentinel))
        }
        assertEquals(0, rival.bc)
        assertEquals(0, rival.alloys)
        assertEquals(0, rival.researchPoints)
        assertEquals(0, rival.espionagePoints)
        assertTrue(rival.customDesigns.isEmpty())
        assertTrue(rival.tradeRoutes.isEmpty())
        assertTrue(rival.leaders.isEmpty())
        assertTrue(rival.availableLeaders.isEmpty())
        assertTrue(rival.researchedTechs.isEmpty())
        assertTrue(board.gameState.fleets.all { it.empireId == ownId })
        assertEquals(
            listOf(FleetSighting(EmpireId(rivalId), BeaconId(ownSystem.id))),
            board.observation.sightings
        )
        assertTrue(board.gameState.lastTurnSummary.none { it.contains("SENTINEL") })
    }

    @Test
    fun ownedBattleLandingAndEventDecisionsMapToTheirModals() {
        val ownVisible = visibleUnit("unit_mine", 1, 2)
        val hostileVisible = visibleUnit("unit_hostile", 4, 5)
        val battle = MyDecision.Battle(
            turn = 3,
            nebula = true,
            mine = listOf(
                MyUnit(
                    visible = ownVisible,
                    label = "My Tactical Ship",
                    range = 4,
                    speed = 3,
                    acted = true,
                    moved = false,
                    boosted = true,
                    veteran = 2,
                    rotated = true
                )
            ),
            hostile = listOf(hostileVisible),
            lastShot = Shot(Cell.at(1, 2), Cell.at(4, 5), emp = true),
            winner = null
        )

        val battleState = view(decision = battle).toUiGameBoard(1, BoardSource.LOCAL, true).gameState
        assertEquals(GameStateStatus.COMBAT, battleState.status)
        assertNull(battleState.activeInvasion)
        assertNull(battleState.activeEvent)
        val combat = battleState.activeCombat!!
        assertEquals(3, combat.turn)
        assertTrue(combat.isNebula)
        assertFalse(combat.isFinished)
        assertEquals(2, combat.units.size)
        val ownUnit = combat.units.single { it.empireId == myCard.id.value }
        assertEquals("My Tactical Ship", ownUnit.name)
        assertEquals(4, ownUnit.range)
        assertEquals(3, ownUnit.speed)
        assertTrue(ownUnit.hasActed)
        assertFalse(ownUnit.hasMoved)
        assertTrue(ownUnit.overdriveUsed)
        assertTrue(ownUnit.hasRotated)
        assertEquals(2, ownUnit.vetLevel)
        assertEquals(1, combat.lastBeamFromX)
        assertEquals(5, combat.lastBeamToY)
        assertEquals("EMP", combat.lastActionType)
        assertTrue(combat.log.isEmpty())

        val landingState = view(
            decision = MyDecision.Landing(
                tactic = InvasionTactic.BLITZ,
                troops = 12,
                garrison = 8,
                shields = 3,
                canBombard = true,
                finished = false,
                won = false
            )
        ).toUiGameBoard(2, BoardSource.LOCAL, true).gameState
        assertEquals(GameStateStatus.INVASION, landingState.status)
        assertNull(landingState.activeCombat)
        assertNull(landingState.activeEvent)
        val invasion = landingState.activeInvasion!!
        assertEquals(InvasionTactic.BLITZ, invasion.tactic)
        assertEquals(12, invasion.attackerTroops)
        assertEquals(8, invasion.defenderTroops)
        assertEquals(3, invasion.shieldRemaining)
        assertTrue(invasion.bombardmentAvailable)
        assertFalse(invasion.isFinished)
        assertTrue(invasion.log.isEmpty())

        val eventState = view(
            decision = MyDecision.Event(
                id = EventId("event_owned"),
                title = "Owned Event",
                description = "Only the viewing seat receives this decision.",
                choices = listOf(ChoiceCard(ChoiceId("choice_a"), "Choose A", "+10 BC"))
            )
        ).toUiGameBoard(3, BoardSource.LOCAL, true).gameState
        assertEquals(GameStateStatus.EVENT, eventState.status)
        assertNull(eventState.activeCombat)
        assertNull(eventState.activeInvasion)
        val event = eventState.activeEvent!!
        assertEquals("event_owned", event.id)
        assertEquals("Owned Event", event.title)
        assertEquals("Choose A", event.choices.single().label)
        assertEquals("+10 BC", event.choices.single().effectSummary)
    }

    @Test
    fun waitingDecisionProducesNoDecisionModals() {
        val state = view(decision = MyDecision.Waiting)
            .toUiGameBoard(5, BoardSource.JOINED_ONLINE, canMove = false)
            .gameState

        assertEquals(GameStateStatus.PLAYING, state.status)
        assertNull(state.activeCombat)
        assertNull(state.activeInvasion)
        assertNull(state.activeEvent)
        assertNull(state.pendingProposal)
        assertFalse(state.awaitingHotseatHandoff)
        assertNull(state.victoryType)
    }

    @Test
    fun archiveCapabilitiesFollowTableSource() {
        val guest = view().toUiGameBoard(1, BoardSource.JOINED_ONLINE, canMove = false)
        assertFalse(guest.canSave)
        assertFalse(guest.canLoad)
        assertFalse(guest.canExport)
        assertFalse(guest.canImport)

        val host = view().toUiGameBoard(1, BoardSource.HOSTED_ONLINE, canMove = true)
        assertTrue(host.canSave)
        assertFalse(host.canLoad)
        assertTrue(host.canExport)
        assertFalse(host.canImport)

        val local = view().toUiGameBoard(1, BoardSource.LOCAL, canMove = true)
        assertTrue(local.canSave)
        assertTrue(local.canLoad)
        assertTrue(local.canExport)
        assertTrue(local.canImport)
    }

    private fun view(
        me: MyEmpire = empire(),
        others: List<ContactCard> = listOf(rivalCard),
        public: PublicBoard = publicBoard(),
        chart: List<Beacon> = listOf(Beacon(BeaconId("home"), 0.4f, 0.45f)),
        surveys: List<Survey> = emptyList(),
        ownColonies: List<MyColony> = emptyList(),
        ownFleets: List<MyFleet> = emptyList(),
        sightings: List<FleetSighting> = emptyList(),
        decision: MyDecision = MyDecision.Strategy,
        myDigest: List<String> = listOf("My digest")
    ): SeatView = SeatView(
        seat = Seat.HOST,
        public = public,
        me = me,
        others = others,
        chart = chart,
        surveys = surveys,
        ownColonies = ownColonies,
        ownFleets = ownFleets,
        sightings = sightings,
        decision = decision,
        myDigest = myDigest
    )

    private fun empire(
        designs: List<MyDesign> = emptyList(),
        research: ResearchPanel = ResearchPanel(
            directive = ResearchDirective.BALANCED,
            current = TechId("prop_1"),
            bank = 10,
            learned = emptySet(),
            locked = emptySet(),
            progress = emptyMap(),
            creative = false
        ),
        diplomacy: List<Relationship> = listOf(
            Relationship(rivalCard.id, DiplomaticStatus.PEACE, 50, trading = false)
        )
    ): MyEmpire = MyEmpire(
        card = myCard,
        wallet = Wallet(
            bc = 500,
            alloys = 121,
            neutronium = 12,
            xenon = 13,
            antimatter = 14,
            espionage = 15
        ),
        government = GovernmentType.TECHNOCRACY,
        policies = setOf(PolicyEdict.SCIENCE_GRANTS),
        tax = TaxPercent.from(23),
        score = 321,
        council = listOf(
            CouncilMember(
                id = LeaderId("leader_council"),
                name = "Council Leader",
                role = LeaderRole.ADMIRAL,
                level = 2,
                description = "+10% attack",
                xp = 20,
                bonusVal = 0.1,
                assignedTargetId = "fleet_home"
            )
        ),
        recruits = listOf(
            RecruitCard(
                member = CouncilMember(
                    id = LeaderId("leader_recruit"),
                    name = "Recruit Leader",
                    role = LeaderRole.SCIENTIST,
                    level = 1,
                    description = "+5% research"
                ),
                price = 120
            )
        ),
        research = research,
        designs = designs,
        diplomacy = diplomacy,
        spyAgents = 2,
        tradePartnerIds = diplomacy.filter { it.trading }.map { it.other }.toSet(),
        subspeciesId = "subspecies_mine",
        bonuses = RaceBonuses(research = 0.2)
    )

    private fun publicBoard(): PublicBoard = PublicBoard(
        turn = 12,
        actingSeat = Seat.HOST,
        terminalResult = null,
        researchMode = ResearchMode.MOO2_EXCLUSIVE,
        crisisAnnounced = true,
        senate = SenatePanel(
            nextTurn = 18,
            resolution = PublicResolution(
                id = ResolutionId("resolution_public"),
                title = "Public Resolution",
                description = "Public description",
                votesFor = 2,
                votesAgainst = 1,
                sessionTurn = 12
            ),
            laws = listOf("Public Law"),
            president = rivalCard.id
        ),
        pendingProposal = null
    )

    private fun survey(
        id: String,
        name: String,
        planets: List<PlanetSighting>,
        live: LiveSurvey?
    ): Survey = Survey(
        at = BeaconId(id),
        name = name,
        spectral = StarSpectralClass.YELLOW_G,
        nebula = false,
        orion = false,
        planets = planets,
        anomaly = null,
        scannedByMe = false,
        belt = false,
        live = live,
        knownWormholeTo = null
    )

    private fun sighting(
        id: PlanetId,
        type: PlanetType?,
        maxPopulation: Int?
    ): PlanetSighting = PlanetSighting(
        id = id,
        name = "Planet ${id.value}",
        type = type,
        minerals = MineralRichness.RICH,
        maxPopulation = maxPopulation,
        landmark = null,
        surfaceResource = null
    )

    private fun visibleUnit(id: String, x: Int, y: Int): VisibleUnit = VisibleUnit(
        id = UnitId(id),
        cell = Cell.at(x, y),
        hull = HullSize.CRUISER,
        structure = false,
        hp = 20,
        maxHp = 30,
        shield = 8,
        stunned = false,
        facing = 1,
        maxShield = 12,
        shieldFacings = listOf(2, 3, 4, 5)
    )
}
