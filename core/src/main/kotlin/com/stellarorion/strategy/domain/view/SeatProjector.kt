package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import kotlin.math.hypot

object SeatProjector {

    fun currentlyObserved(world: GameState, actorEmpireId: String, sys: StarSystem): Boolean {
        if (!world.settings.enableFogOfWar || sys.planets.any { it.owner == actorEmpireId }) return true
        if (world.fleets.any { it.empireId == actorEmpireId && it.originSystemId == sys.id && it.targetSystemId == null }) {
            return true
        }
        return world.systems.any { home ->
            val ownsHere = home.planets.any { it.owner == actorEmpireId }
            if (!ownsHere) false
            else {
                val range = if (home.planets.any { it.owner == actorEmpireId && it.buildings.contains(BuildingType.DEEP_SPACE_SCANNER) }) {
                    GameData.SENSOR_RANGE_SCANNER
                } else {
                    GameData.SENSOR_RANGE_COLONY
                }
                hypot(home.x - sys.x, home.y - sys.y) <= range
            }
        }
    }

    fun captureObservedBiomes(
        world: GameState,
        seatToEmpire: Map<Seat, String>,
        previous: Map<String, Map<String, PlanetType>>
    ): Map<String, Map<String, PlanetType>> {
        val next = previous.mapValues { it.value.toMutableMap() }.toMutableMap()
        for (empireId in seatToEmpire.values) {
            val known = next.getOrPut(empireId) { mutableMapOf() }
            for (sys in world.systems) {
                if (currentlyObserved(world, empireId, sys)) {
                    for (planet in sys.planets) {
                        known[planet.id] = planet.type
                    }
                }
            }
        }
        return next.mapValues { it.value.toMap() }
    }

    fun project(
        world: GameState,
        seat: Seat,
        seatToEmpire: Map<Seat, String>,
        historicalBiomes: Map<String, Map<String, PlanetType>>
    ): SeatView {
        val empireId = seatToEmpire[seat]
            ?: throw IllegalArgumentException("Seat $seat is not assigned to an empire")
        val meEmp = world.empires.firstOrNull { it.id == empireId }
            ?: throw IllegalStateException("Empire $empireId for seat $seat not found")

        val empireToSeat = seatToEmpire.entries.associate { (s, e) -> e to s }
        val (phase, ownerId) = OrderRules.activeDecision(world)
        val actingSeat = ownerId?.let { empireToSeat[it] }
        val isMyDecision = ownerId == empireId && phase != ActivePhase.FINISHED

        val myKnownBiomes = historicalBiomes[empireId].orEmpty()
        val observedSystemIds = world.systems
            .filter { currentlyObserved(world, empireId, it) }
            .map { it.id }
            .toSet()

        val publicSystems = world.systems.sortedBy { it.id }
        val chart = publicSystems.map { Beacon(BeaconId(it.id), it.x, it.y) }
        val surveyed = publicSystems.filter { sys ->
            sys.id in observedSystemIds || empireId in sys.exploredBy || sys.planets.any { it.id in myKnownBiomes }
        }
        val surveyedIds = surveyed.mapTo(mutableSetOf()) { it.id }
        val surveys = surveyed.map { sys ->
            val isObserved = sys.id in observedSystemIds
            val planetSightings = sys.planets.map { planet ->
                val visibleType = if (isObserved) planet.type else myKnownBiomes[planet.id]
                val visibleMaxPop = if (isObserved) planet.maxPopulation else null
                PlanetSighting(
                    id = PlanetId(planet.id),
                    name = planet.name,
                    type = visibleType,
                    minerals = planet.mineralRichness,
                    maxPopulation = visibleMaxPop,
                    landmark = planet.landmark,
                    surfaceResource = planet.rarityYield
                )
            }

            val liveSurvey = if (isObserved) {
                LiveSurvey(
                    occupations = sys.planets.map { p ->
                        Occupation(PlanetId(p.id), p.owner?.let(::EmpireId))
                    },
                    mineOwner = sys.miningStationOwner?.let(::EmpireId),
                    base = sys.starbase?.let { sb -> VisibleBase(sb.level, sb.name) },
                    mega = sys.megastructure?.takeIf { it.isComplete }?.id,
                    guardian = sys.guardian?.let { g -> VisibleGuardian(g.name, g.power, g.defeated) }
                )
            } else null

            Survey(
                at = BeaconId(sys.id),
                name = sys.name,
                spectral = sys.spectralClass,
                nebula = sys.nebula,
                orion = sys.isOrion,
                planets = planetSightings,
                anomaly = sys.anomaly,
                scannedByMe = sys.anomalyScannedBy.contains(empireId),
                belt = sys.hasAsteroidBelt,
                live = liveSurvey,
                knownWormholeTo = sys.wormholeTargetId?.takeIf { it in surveyedIds }?.let(::BeaconId)
            )
        }

        val ownColonies = publicSystems.flatMap { sys ->
            sys.planets.filter { it.owner == empireId }.map { p ->
                MyColony(
                    id = PlanetId(p.id),
                    at = BeaconId(sys.id),
                    population = p.pops.size,
                    maxPopulation = p.maxPopulation,
                    food = p.foodAlloc,
                    industry = p.prodAlloc,
                    research = p.researchAlloc,
                    morale = p.morale,
                    pollution = p.pollution,
                    governor = p.autoGovernor,
                    blockaded = p.blockadedBy != null,
                    buildings = p.buildings.toSet(),
                    building = p.currentBuild?.let { toBuildLine(it, meEmp) },
                    queue = p.buildQueue.map { toBuildLine(it, meEmp) },
                    cultureScore = p.cultureScore,
                    pops = p.pops.map { MyPop(it.id, it.species, it.job, it.happiness) }
                )
            }
        }

        val chartOrder = publicSystems.mapIndexed { index, system -> system.id to index }.toMap()
        val fleets = world.fleets.sortedWith(compareBy({ chartOrder[it.originSystemId] }, { it.empireId }, { it.id }))
        val ownFleets = fleets.filter { it.empireId == empireId }.map { f ->
            val stacks = f.ships.map { s ->
                val hull = GameEngine.hullOf(s.designId, meEmp)
                ShipStack(
                    designId = s.designId,
                    label = GameData.shipDisplayName(s.designId, meEmp.customDesigns),
                    hull = hull,
                    count = s.count,
                    veteran = s.vetLevel,
                    xp = s.xp
                )
            }
            MyFleet(
                id = FleetId(f.id),
                from = BeaconId(f.originSystemId),
                to = f.targetSystemId?.let(::BeaconId),
                x = f.x,
                y = f.y,
                progress = f.progress,
                totalTurns = f.totalTurns.takeIf {
                    f.targetSystemId == null || (f.originSystemId in surveyedIds && f.targetSystemId in surveyedIds)
                },
                currentTurn = f.currentTurn,
                formation = f.formation,
                exploring = f.autoExplore,
                admiral = f.admiralId?.let(::LeaderId),
                ships = stacks,
                canFightInOrbit = f.targetSystemId == null && GameEngine.warshipStrength(f, meEmp) > 0,
                troopTransports = GameEngine.transportCount(f, meEmp),
                colonyShips = f.ships.filter {
                    GameEngine.hullOf(it.designId, meEmp) == HullSize.COLONY_SHIP
                }.sumOf { it.count }
            )
        }

        val sightings = fleets.filter { f ->
            f.empireId != empireId &&
                f.targetSystemId == null &&
                f.originSystemId in observedSystemIds
        }.map { f ->
            FleetSighting(EmpireId(f.empireId), BeaconId(f.originSystemId))
        }.distinct()

        val others = world.empires.filter { it.id != empireId }.map(::toContactCard)

        val senatePanel = SenatePanel(
            nextTurn = world.senate.nextSessionTurn,
            resolution = world.senate.activeResolution?.let { r ->
                PublicResolution(
                    id = ResolutionId(r.id),
                    title = r.title,
                    description = r.description,
                    votesFor = r.votesFor,
                    votesAgainst = r.votesAgainst,
                    sessionTurn = r.sessionTurn
                )
            },
            laws = world.senate.enactedLaws,
            president = world.senate.presidentEmpireId.takeIf { it.isNotBlank() }?.let(::EmpireId)
        )

        val pendingProposal = if (isMyDecision && phase == ActivePhase.STRATEGY) {
            world.pendingProposal?.takeIf { it.targetEmpireId == empireId }?.let {
                PublicProposal(EmpireId(it.fromEmpireId), it.kind, it.createdTurn)
            }
        } else null

        val winningEmpire = if (world.status == GameStateStatus.VICTORY) {
            if (world.victoryType?.startsWith("Score Supremacy") == true) {
                world.empires.maxByOrNull { it.empireScore }
            } else {
                world.empires.firstOrNull { it.id == world.playerEmpireId }
            }
        } else null
        val outcome = when (world.status) {
            GameStateStatus.VICTORY -> if (winningEmpire?.id == empireId) CampaignOutcome.VICTORY else CampaignOutcome.DEFEAT
            GameStateStatus.DEFEAT -> CampaignOutcome.DEFEAT
            else -> null
        }
        val terminalResult = when (world.status) {
            GameStateStatus.VICTORY -> world.victoryType ?: "Victory"
            GameStateStatus.DEFEAT -> "Defeat"
            else -> null
        }

        val publicBoard = PublicBoard(
            turn = world.turn,
            actingSeat = actingSeat,
            terminalResult = terminalResult,
            outcome = outcome,
            winner = winningEmpire?.id?.let(::EmpireId),
            researchMode = world.settings.researchMode,
            crisisAnnounced = world.crisis.isActive,
            senate = senatePanel,
            pendingProposal = pendingProposal
        )

        val decision = if (!isMyDecision) {
            MyDecision.Waiting
        } else when (phase) {
            ActivePhase.BATTLE -> projectBattle(world.activeCombat!!, empireId)
            ActivePhase.LANDING -> projectLanding(world.activeInvasion!!)
            ActivePhase.EVENT -> projectEvent(world.activeEvent!!)
            ActivePhase.STRATEGY -> MyDecision.Strategy
            ActivePhase.FINISHED -> MyDecision.Waiting
        }

        val myDigest = buildList {
            add("Turn ${world.turn} — ${ownColonies.size} colonies, ${ownFleets.size} fleets.")
            if (isMyDecision && phase == ActivePhase.STRATEGY) add("Awaiting your strategic orders.")
            else if (actingSeat != null && phase != ActivePhase.FINISHED) add("Waiting for ${actingSeat.name}.")
        }

        return SeatView(
            seat = seat,
            public = publicBoard,
            me = projectMyEmpire(meEmp, world),
            others = others,
            chart = chart,
            surveys = surveys,
            ownColonies = ownColonies,
            ownFleets = ownFleets,
            sightings = sightings,
            decision = decision,
            myDigest = myDigest
        )
    }

    private fun projectMyEmpire(emp: Empire, world: GameState): MyEmpire {
        val research = ResearchPanel(
            directive = emp.researchDirective,
            current = emp.currentTechId?.let(::TechId),
            bank = emp.researchPoints,
            learned = emp.researchedTechs.map(::TechId).toSet(),
            locked = emp.lockedTechIds.map(::TechId).toSet(),
            progress = emp.techProgress.mapKeys { TechId(it.key) },
            creative = emp.bonuses.creativeResearch
        )
        val council = emp.leaders.map { leader ->
            val assignment = leader.assignedTargetId?.takeIf { target ->
                when (leader.role) {
                    LeaderRole.ADMIRAL -> world.fleets.any { it.empireId == emp.id && it.id == target }
                    LeaderRole.GOVERNOR -> world.systems.any { s -> s.planets.any { it.owner == emp.id && it.id == target } }
                    LeaderRole.SCIENTIST -> target == "empire_science"
                }
            }
            toCouncilMember(leader).copy(assignedTargetId = assignment)
        }
        val recruits = emp.availableLeaders.map { RecruitCard(toCouncilMember(it), it.hireCostBc) }
        val designs = emp.customDesigns.map { d ->
            val spec = BlueprintSpec.from(DisplayName.parse(d.name), d.hull, d.components.map(::ComponentId))
            MyDesign(DesignId(d.id), spec, requireNotNull(Shipyard.quote(spec, research.learned)))
        }
        val tradePartners = emp.tradeRoutes.map { EmpireId(it.partnerEmpireId) }.toSet()
        val diplomacy = world.empires.filter { it.id != emp.id }.map { other ->
            Relationship(
                other = EmpireId(other.id),
                status = emp.status[other.id] ?: DiplomaticStatus.PEACE,
                score = emp.relations[other.id] ?: 50,
                trading = emp.tradeRoutes.any { it.partnerEmpireId == other.id },
                researchPact = emp.researchPactPartners.contains(other.id)
            )
        }
        return MyEmpire(
            card = toContactCard(emp),
            wallet = Wallet(
                bc = emp.bc,
                alloys = emp.alloys,
                neutronium = emp.neutronium,
                xenon = emp.xenon,
                antimatter = emp.antimatter,
                espionage = emp.espionagePoints
            ),
            government = emp.government,
            policies = emp.activePolicies.toSet(),
            tax = TaxPercent.from(emp.taxRate),
            score = emp.empireScore,
            council = council,
            recruits = recruits,
            research = research,
            designs = designs,
            diplomacy = diplomacy,
            spyAgents = emp.spyAgents,
            tradePartnerIds = tradePartners,
            subspeciesId = emp.subspeciesId,
            bonuses = emp.bonuses
        )
    }

    private fun toContactCard(emp: Empire): ContactCard = ContactCard(
        id = EmpireId(emp.id),
        name = emp.name,
        race = emp.race,
        category = emp.category,
        leader = emp.leader,
        color = emp.colorHex
    )

    private fun toCouncilMember(ldr: Leader): CouncilMember = CouncilMember(
        id = LeaderId(ldr.id),
        name = ldr.name,
        role = ldr.role,
        level = ldr.level,
        description = ldr.bonusDesc,
        xp = ldr.xp,
        bonusVal = ldr.bonusVal,
        assignedTargetId = ldr.assignedTargetId
    )

    private fun toBuildLine(item: BuildQueueItem, owner: Empire): BuildLine {
        val project: Project = when (item.type) {
            BuildItemType.BUILDING -> {
                Project.Building(BuildingType.valueOf(item.itemId))
            }
            BuildItemType.SHIP -> {
                val dId = item.designId
                if (dId != null) Project.Blueprint(DesignId(dId))
                else {
                    val hull = HullSize.entries.firstOrNull { it.name.equals(item.itemId, ignoreCase = true) }
                        ?: throw IllegalArgumentException("Unknown ship hull in build queue")
                    Project.Hull(hull)
                }
            }
            BuildItemType.TERRAFORM -> Project.Terraform
            BuildItemType.MEGASTRUCTURE -> {
                Project.Mega(MegastructureType.valueOf(item.itemId))
            }
            BuildItemType.STARBASE -> throw IllegalArgumentException("Unsupported starbase build queue item")
        }
        val label = item.designId?.let { id -> owner.customDesigns.firstOrNull { it.id == id }?.name }
            ?: when (item.type) {
                BuildItemType.BUILDING -> GameData.BUILDINGS[BuildingType.valueOf(item.itemId)]?.name ?: item.itemId
                BuildItemType.SHIP -> GameData.shipDisplayName(item.itemId, owner.customDesigns)
                BuildItemType.MEGASTRUCTURE -> MegastructureType.valueOf(item.itemId).displayName
                else -> item.itemId
            }
        return BuildLine(project, label, item.progress, item.cost)
    }

    private fun projectBattle(combat: CombatState, empireId: String): MyDecision.Battle {
        val mine = combat.units.filter { it.empireId == empireId }.map { u ->
            MyUnit(
                visible = toVisibleUnit(u),
                label = u.name,
                range = u.range,
                speed = u.speed,
                acted = u.hasActed,
                moved = u.hasMoved,
                boosted = u.overdriveUsed,
                veteran = u.vetLevel,
                rotated = u.hasRotated
            )
        }
        val hostile = combat.units.filter { it.empireId != empireId }.map(::toVisibleUnit)
        val shot = if (combat.lastBeamFromX != null && combat.lastBeamFromY != null &&
            combat.lastBeamToX != null && combat.lastBeamToY != null
        ) {
            Shot(
                from = Cell.at(combat.lastBeamFromX, combat.lastBeamFromY),
                to = Cell.at(combat.lastBeamToX, combat.lastBeamToY),
                emp = combat.lastActionType == "EMP"
            )
        } else null
        return MyDecision.Battle(
            turn = combat.turn,
            nebula = combat.isNebula,
            mine = mine,
            hostile = hostile,
            lastShot = shot,
            winner = combat.winner?.let(::EmpireId)
        )
    }

    private fun toVisibleUnit(u: TacticalUnit): VisibleUnit = VisibleUnit(
        id = UnitId(u.id),
        cell = Cell.at(u.x, u.y),
        hull = u.hull,
        structure = u.isStarbase,
        hp = u.hp,
        maxHp = u.maxHp,
        shield = u.shield,
        stunned = u.empStunned,
        facing = u.facing,
        maxShield = u.maxShield,
        shieldFacings = u.shieldFacings
    )

    private fun projectLanding(inv: InvasionState): MyDecision.Landing = MyDecision.Landing(
        tactic = inv.tactic,
        troops = inv.attackerTroops,
        garrison = inv.defenderTroops,
        shields = inv.shieldRemaining,
        canBombard = inv.bombardmentAvailable,
        finished = inv.isFinished,
        won = inv.success
    )

    private fun projectEvent(ev: RandomEvent): MyDecision.Event = MyDecision.Event(
        id = EventId(ev.id),
        title = ev.title,
        description = ev.description,
        choices = ev.choices.map { ChoiceCard(ChoiceId(it.id), it.label, it.effectSummary) }
    )
}
