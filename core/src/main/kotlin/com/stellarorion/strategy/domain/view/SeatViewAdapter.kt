package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*

enum class BoardSource {
    LOCAL,
    HOSTED_ONLINE,
    JOINED_ONLINE
}

sealed interface Knowledge<out T> {
    data object Unknown : Knowledge<Nothing>
    data class Known<T>(val value: T) : Knowledge<T>
}

data class FleetCapabilities(
    val canFightInOrbit: Boolean,
    val troopTransports: Int,
    val colonyShips: Int
)

/** A vacant planet has Known(null) ownership. A stale survey has Unknown ownership. */
data class BoardObservation(
    val surveyedSystems: Set<BeaconId>,
    val liveSystems: Set<BeaconId>,
    val knownOwnership: Map<PlanetId, Knowledge<EmpireId?>>,
    val currentBiomes: Map<PlanetId, Knowledge<PlanetType>>,
    val fleetCapabilities: Map<FleetId, FleetCapabilities>,
    val sightings: List<FleetSighting>,
    val fleetArrivalEstimates: Map<FleetId, Int?> = emptyMap(),
    val campaignWinner: EmpireId? = null
)

data class UiGameBoard(
    val revision: Long,
    val source: BoardSource,
    val canMove: Boolean,
    /** Render only. Hidden fields contain placeholders, so this is not a saveable world. */
    val gameState: GameState,
    val observation: BoardObservation
) {
    val canSave: Boolean get() = source != BoardSource.JOINED_ONLINE
    val canLoad: Boolean get() = source == BoardSource.LOCAL
    val canExport: Boolean get() = source != BoardSource.JOINED_ONLINE
    val canImport: Boolean get() = source == BoardSource.LOCAL
}

private const val HOSTILE_CONTACT = "hostile_contact"
private val UNKNOWN_PLANET_TYPE = PlanetType.BARREN

fun SeatView.toUiGameBoard(
    revision: Long,
    source: BoardSource,
    canMove: Boolean
): UiGameBoard {
    val myId = me.card.id.value
    val surveysBySystem = surveys.associateBy { it.at }
    val coloniesByPlanet = ownColonies.associateBy { it.id }

    val systems = chart.mapIndexed { index, beacon ->
        val survey = surveysBySystem[beacon.id]
        if (survey == null) {
            unobservedSystem(beacon, index)
        } else {
            survey.toStarSystem(beacon, myId, coloniesByPlanet)
        }
    }

    val ownership = mutableMapOf<PlanetId, Knowledge<EmpireId?>>()
    val biomes = mutableMapOf<PlanetId, Knowledge<PlanetType>>()
    for (survey in surveys) {
        val occupations = survey.live?.occupations?.associateBy { it.planet }.orEmpty()
        for (planet in survey.planets) {
            val ownColony = coloniesByPlanet[planet.id]
            val occupation = occupations[planet.id]
            ownership[planet.id] = when {
                ownColony != null -> Knowledge.Known(me.card.id)
                occupation != null -> Knowledge.Known(occupation.ruler)
                else -> Knowledge.Unknown
            }
            biomes[planet.id] = if (survey.live != null && planet.type != null) {
                Knowledge.Known(planet.type)
            } else {
                Knowledge.Unknown
            }
        }
    }

    val battle = (decision as? MyDecision.Battle)?.toCombatState(myId)
    val landing = (decision as? MyDecision.Landing)?.toInvasionState(myId)
    val event = (decision as? MyDecision.Event)?.toRandomEvent()
    val terminalResult = public.terminalResult
    val status = when {
        terminalResult != null -> when (public.outcome) {
            CampaignOutcome.VICTORY -> GameStateStatus.VICTORY
            CampaignOutcome.DEFEAT -> GameStateStatus.DEFEAT
            null -> if (terminalResult == "Defeat") GameStateStatus.DEFEAT else GameStateStatus.VICTORY
        }
        battle != null -> GameStateStatus.COMBAT
        landing != null -> GameStateStatus.INVASION
        event != null -> GameStateStatus.EVENT
        else -> GameStateStatus.PLAYING
    }

    val state = GameState(
        status = status,
        turn = public.turn,
        playerEmpireId = myId,
        activeHumanIndex = 0,
        awaitingHotseatHandoff = false,
        empires = listOf(me.toEmpire()) + others.map { it.toContactStub() },
        systems = systems,
        fleets = ownFleets.map { it.toFleet(myId) },
        activeCombat = battle,
        activeInvasion = landing,
        activeEvent = event,
        senate = public.senate.toSenateState(),
        crisis = CrisisState(isActive = public.crisisAnnounced),
        lastTurnSummary = myDigest.toList(),
        settings = GameSettings(
            enableFogOfWar = true,
            researchMode = public.researchMode
        ),
        victoryType = terminalResult,
        pendingProposal = public.pendingProposal?.let {
            DiplomaticProposal(it.from.value, it.kind, it.turn, targetEmpireId = myId)
        }
    )

    return UiGameBoard(
        revision = revision,
        source = source,
        canMove = canMove,
        gameState = state,
        observation = BoardObservation(
            surveyedSystems = surveys.mapTo(mutableSetOf()) { it.at },
            liveSystems = surveys.filter { it.live != null }.mapTo(mutableSetOf()) { it.at },
            knownOwnership = ownership,
            currentBiomes = biomes,
            fleetCapabilities = ownFleets.associate { fleet ->
                fleet.id to FleetCapabilities(
                    canFightInOrbit = fleet.canFightInOrbit,
                    troopTransports = fleet.troopTransports,
                    colonyShips = fleet.colonyShips
                )
            },
            sightings = sightings.toList(),
            fleetArrivalEstimates = ownFleets.associate { it.id to it.totalTurns },
            campaignWinner = public.winner
        )
    )
}

private fun unobservedSystem(beacon: Beacon, index: Int): StarSystem = StarSystem(
    id = beacon.id.value,
    name = "Uncharted Sector ${index + 1}",
    x = beacon.x,
    y = beacon.y,
    planets = emptyList(),
    starbase = null,
    megastructure = null,
    isOrion = false,
    nebula = false,
    anomaly = null,
    anomalyScannedBy = emptyList(),
    exploredBy = emptyList(),
    wormholeTargetId = null,
    hasAsteroidBelt = false,
    miningStationOwner = null,
    culturalInfluence = emptyMap(),
    guardian = null
)

private fun Survey.toStarSystem(
    beacon: Beacon,
    myId: String,
    coloniesByPlanet: Map<PlanetId, MyColony>
): StarSystem {
    val occupations = live?.occupations?.associateBy { it.planet }.orEmpty()
    val surveyedPlanets = planets.map { sighting ->
        val colony = coloniesByPlanet[sighting.id]
        val owner = when {
            colony != null -> myId
            occupations.containsKey(sighting.id) -> occupations.getValue(sighting.id).ruler?.value
            else -> null
        }
        planetFrom(sighting, at.value, owner, colony)
    }

    return StarSystem(
        id = at.value,
        name = name,
        x = beacon.x,
        y = beacon.y,
        planets = surveyedPlanets,
        starbase = live?.base?.let { base ->
            Starbase(
                id = "visible_base_${at.value}",
                systemId = at.value,
                name = base.name,
                level = base.level,
                shieldStrength = base.level * 100,
                weaponPower = 40 + (base.level - 1) * 50
            )
        },
        megastructure = live?.mega?.let { mega ->
            Megastructure(
                id = mega,
                name = mega.displayName,
                systemId = at.value,
                cost = mega.cost,
                progress = mega.cost,
                isComplete = true,
                bonus = mega.bonusDesc
            )
        },
        isOrion = orion,
        nebula = nebula,
        spectralClass = spectral,
        anomaly = anomaly,
        anomalyScannedBy = if (scannedByMe) listOf(myId) else emptyList(),
        exploredBy = listOf(myId),
        wormholeTargetId = knownWormholeTo?.value,
        hasAsteroidBelt = belt,
        miningStationOwner = live?.mineOwner?.value,
        culturalInfluence = emptyMap(),
        guardian = live?.guardian?.let { guardian ->
            PlanetGuardian(
                name = guardian.name,
                power = guardian.power,
                rewardBc = 0,
                defeated = guardian.defeated,
                defeatedBy = null
            )
        }
    )
}

private fun planetFrom(
    sighting: PlanetSighting,
    systemId: String,
    owner: String?,
    colony: MyColony?
): Planet {
    return Planet(
        id = sighting.id.value,
        systemId = systemId,
        name = sighting.name,
        type = sighting.type ?: UNKNOWN_PLANET_TYPE,
        maxPopulation = colony?.maxPopulation ?: sighting.maxPopulation ?: 0,
        mineralRichness = sighting.minerals,
        pops = colony?.pops?.map { PopUnit(it.id, it.species, it.job, it.happiness) }.orEmpty(),
        foodAlloc = colony?.food ?: 30,
        prodAlloc = colony?.industry ?: 50,
        researchAlloc = colony?.research ?: 20,
        owner = owner,
        cultureScore = colony?.cultureScore ?: 10,
        buildings = colony?.buildings?.toList().orEmpty(),
        currentBuild = colony?.building?.toBuildQueueItem(),
        buildQueue = colony?.queue?.map { it.toBuildQueueItem() }.orEmpty(),
        pollution = colony?.pollution ?: 0,
        morale = colony?.morale ?: 85,
        autoGovernor = colony?.governor ?: false,
        rarityYield = sighting.surfaceResource,
        landmark = sighting.landmark,
        blockadedBy = if (colony?.blockaded == true) HOSTILE_CONTACT else null
    )
}

private fun BuildLine.toBuildQueueItem(): BuildQueueItem = when (val value = project) {
    is Project.Building -> BuildQueueItem(
        type = BuildItemType.BUILDING,
        itemId = value.type.name,
        progress = progress,
        cost = cost
    )
    is Project.Hull -> BuildQueueItem(
        type = BuildItemType.SHIP,
        itemId = value.hull.name.lowercase(),
        progress = progress,
        cost = cost
    )
    is Project.Blueprint -> BuildQueueItem(
        type = BuildItemType.SHIP,
        itemId = label,
        progress = progress,
        cost = cost,
        designId = value.myDesign.value
    )
    Project.Terraform -> BuildQueueItem(
        type = BuildItemType.TERRAFORM,
        itemId = label,
        progress = progress,
        cost = cost
    )
    is Project.Mega -> BuildQueueItem(
        type = BuildItemType.MEGASTRUCTURE,
        itemId = value.type.name,
        progress = progress,
        cost = cost
    )
}

private fun MyEmpire.toEmpire(): Empire {
    val tradingIds = tradePartnerIds + diplomacy.filter { it.trading }.map { it.other }
    return Empire(
        id = card.id.value,
        name = card.name,
        race = card.race,
        category = card.category,
        subspeciesId = subspeciesId,
        leader = card.leader,
        colorHex = card.color,
        isPlayer = true,
        bc = wallet.bc,
        alloys = wallet.alloys,
        neutronium = wallet.neutronium,
        xenon = wallet.xenon,
        antimatter = wallet.antimatter,
        taxRate = tax.value,
        government = government,
        activePolicies = policies.toList(),
        leaders = council.map { it.toLeader(hireCostBc = 0) },
        availableLeaders = recruits.map { it.member.toLeader(it.price) },
        researchPoints = research.bank,
        researchDirective = research.directive,
        currentTechId = research.current?.value,
        researchedTechs = research.learned.map { it.value },
        lockedTechIds = research.locked.map { it.value },
        techProgress = research.progress.mapKeys { it.key.value },
        customDesigns = designs.map { it.toShipDesign(card.id.value) },
        relations = diplomacy.associate { it.other.value to it.score },
        status = diplomacy.associate { it.other.value to it.status },
        tradeRoutes = tradingIds.map { partner ->
            TradeRoute(
                id = "trade_${card.id.value}_${partner.value}",
                empireId = card.id.value,
                partnerEmpireId = partner.value,
                value = 0
            )
        },
        researchPactPartners = diplomacy.filter { it.researchPact }.map { it.other.value },
        embargoedEmpires = emptyList(),
        spyAgents = spyAgents,
        espionagePoints = wallet.espionage,
        empireScore = score,
        bonuses = bonuses.copy(creativeResearch = bonuses.creativeResearch || research.creative)
    )
}

private fun CouncilMember.toLeader(hireCostBc: Int): Leader = Leader(
    id = id.value,
    name = name,
    role = role,
    level = level,
    xp = xp,
    bonusDesc = description,
    bonusVal = bonusVal,
    hireCostBc = hireCostBc,
    assignedTargetId = assignedTargetId
)

private fun MyDesign.toShipDesign(ownerId: String): ShipDesign = ShipDesign(
    id = id.value,
    empireId = ownerId,
    name = spec.name.text,
    hull = spec.hull,
    components = spec.components.map { it.value },
    attack = quote.attack,
    defense = quote.defense,
    hp = quote.hp,
    speed = quote.speed,
    cost = quote.cost,
    special = quote.special
)

private fun ContactCard.toContactStub(): Empire = Empire(
    id = id.value,
    name = name,
    race = race,
    category = category,
    subspeciesId = null,
    leader = leader,
    colorHex = color,
    isPlayer = false,
    bc = 0,
    alloys = 0,
    neutronium = 0,
    xenon = 0,
    antimatter = 0,
    taxRate = 0,
    government = GovernmentType.OLIGARCHY,
    activePolicies = emptyList(),
    leaders = emptyList(),
    availableLeaders = emptyList(),
    researchPoints = 0,
    currentTechId = null,
    researchedTechs = emptyList(),
    lockedTechIds = emptyList(),
    techProgress = emptyMap(),
    customDesigns = emptyList(),
    relations = emptyMap(),
    status = emptyMap(),
    tradeRoutes = emptyList(),
    researchPactPartners = emptyList(),
    embargoedEmpires = emptyList(),
    spyAgents = 0,
    espionagePoints = 0,
    empireScore = 0,
    bonuses = RaceBonuses()
)

private fun MyFleet.toFleet(myId: String): Fleet = Fleet(
    id = id.value,
    empireId = myId,
    x = x,
    y = y,
    targetSystemId = to?.value,
    originSystemId = from.value,
    progress = progress,
    totalTurns = totalTurns ?: maxOf(1, currentTurn),
    currentTurn = currentTurn,
    ships = ships.map { FleetShip(it.designId, it.count, it.xp, it.veteran) },
    formation = formation,
    admiralId = admiral?.value,
    autoExplore = exploring
)

private fun SenatePanel.toSenateState(): SenateState = SenateState(
    nextSessionTurn = nextTurn,
    activeResolution = resolution?.let {
        SenateResolution(
            id = it.id.value,
            title = it.title,
            description = it.description,
            effectCode = "",
            votesFor = it.votesFor,
            votesAgainst = it.votesAgainst,
            playerVoted = false,
            sessionTurn = it.sessionTurn
        )
    },
    enactedLaws = laws.toList(),
    presidentEmpireId = president?.value.orEmpty()
)

private fun MyDecision.Battle.toCombatState(myId: String): CombatState = CombatState(
    systemId = "",
    attackerEmpireId = myId,
    defenderEmpireId = HOSTILE_CONTACT,
    units = mine.map { it.toTacticalUnit(myId) } + hostile.map {
        it.toTacticalUnit(HOSTILE_CONTACT, "Hostile ${it.hull.name.lowercase().replace('_', ' ')}")
    },
    log = emptyList(),
    turn = turn,
    isNebula = nebula,
    isFinished = winner != null,
    winner = winner?.value,
    lastBeamFromX = lastShot?.from?.x,
    lastBeamFromY = lastShot?.from?.y,
    lastBeamToX = lastShot?.to?.x,
    lastBeamToY = lastShot?.to?.y,
    lastActionType = if (lastShot?.emp == true) "EMP" else "BEAM"
)

private fun MyUnit.toTacticalUnit(myId: String): TacticalUnit = visible.toTacticalUnit(myId, label).copy(
    range = range,
    speed = speed,
    vetLevel = veteran,
    hasMoved = moved,
    hasActed = acted,
    hasRotated = rotated,
    overdriveUsed = boosted
)

private fun VisibleUnit.toTacticalUnit(ownerId: String, label: String): TacticalUnit = TacticalUnit(
    id = id.value,
    designId = "",
    name = label,
    empireId = ownerId,
    hull = hull,
    x = cell.x,
    y = cell.y,
    hp = hp,
    maxHp = maxHp,
    shield = shield,
    maxShield = maxShield,
    shieldRegen = 0,
    attack = 0,
    defense = 0,
    range = 0,
    speed = 0,
    special = SpecialModule.NONE,
    pointDefense = 0,
    vetLevel = 0,
    isStarbase = structure,
    facing = facing,
    shieldFacings = shieldFacings.toList(),
    hasMoved = false,
    hasActed = false,
    hasRotated = false,
    empStunned = stunned,
    overdriveUsed = false
)

private fun MyDecision.Landing.toInvasionState(myId: String): InvasionState = InvasionState(
    systemId = "",
    planetId = "",
    attackerEmpireId = myId,
    defenderEmpireId = HOSTILE_CONTACT,
    attackerTroops = troops,
    defenderTroops = garrison,
    shieldRemaining = shields,
    tactic = tactic,
    bombardmentAvailable = canBombard,
    transportsCommitted = 0,
    log = emptyList(),
    isFinished = finished,
    success = won
)

private fun MyDecision.Event.toRandomEvent(): RandomEvent = RandomEvent(
    id = id.value,
    title = title,
    description = description,
    effectType = if (choices.isEmpty()) RandomEventEffect.BONUS_BC else RandomEventEffect.CHOICE_DILEMMA,
    effectValue = 0,
    choices = choices.map { EventChoice(it.id.value, it.title, it.effect) }
)
