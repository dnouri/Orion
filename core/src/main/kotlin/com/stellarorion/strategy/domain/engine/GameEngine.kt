package com.stellarorion.strategy.domain.engine

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.model.*
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

data class TurnResult(
    val nextState: GameState,
    val generatedLogs: List<String>
)

object GameEngine {

    private val systemNames = listOf(
        "Sol", "Vega", "Altair", "Sirius", "Rigel", "Orion", "Centauri", "Deneb", "Antares", "Capella",
        "Polaris", "Canopus", "Arcturus", "Spica", "Betelgeuse", "Aldebaran", "Procyon", "Fomalhaut",
        "Regulus", "Castor", "Pollux", "Bellatrix", "Alnitak", "Saiph", "Mirfak", "Achernar",
        "Diphda", "Hamal", "Rastaban", "Eltanin", "Sadr", "Alpheratz", "Nunki", "Shaula", "Girtab", "Enif"
    )

    private val senatePool = listOf(
        Triple("res_free_trade", "Galactic Free Trade Charter", "All empires gain +15% Trade BC & lower tariffs."),
        Triple("res_eco_accord", "Biosphere Preservation Accord", "Reduces colony pollution generation by 35%."),
        Triple("res_open_science", "Interstellar Science Exchange", "All active research gains +15% RP speed."),
        Triple("res_fleet_limit", "Orbital Arms Limitation", "Increases warship upkeep by 15% to curb warmongers."),
        Triple("res_peace_summit", "Galactic Peace Summit", "All ongoing wars between council members end at once."),
        Triple("res_colonial_fund", "Colonial Development Fund", "Every empire gains +3 BC per colony each turn."),
        Triple("res_mutual_defense", "Mutual Defense Doctrine", "Alliance partners grant +10% bonus trade income.")
    )

    /** Hull behind a fleet slot, resolved from the standard catalog or the owning empire's designs. */
    fun hullOf(designId: String, empire: Empire): HullSize? =
        GameData.hullForShip(designId)?.id
            ?: empire.customDesigns.firstOrNull { it.id == designId && it.empireId == empire.id }?.hull

    private fun combatHull(designId: String, empire: Empire): ShipHull? =
        hullOf(designId, empire)
            ?.let(GameData.SHIP_HULLS::get)
            ?.takeUnless { it.isCivilian }

    fun isWarship(designId: String, empire: Empire): Boolean = combatHull(designId, empire) != null

    /** Combat value of the warships in a fleet; civilians and unknown designs count as zero. */
    fun warshipStrength(fleet: Fleet, empire: Empire): Int = fleet.ships.sumOf { ship ->
        (combatHull(ship.designId, empire)?.defaultSlots ?: 0) * 6 * ship.count
    }

    fun empireWarshipStrength(fleets: List<Fleet>, empire: Empire): Int =
        fleets.filter { it.empireId == empire.id }.sumOf { warshipStrength(it, empire) }

    /** Troop transports in a fleet: the standard hull or one of the owning empire's custom designs. */
    fun transportCount(fleet: Fleet, empire: Empire): Int =
        fleet.ships.filter { hullOf(it.designId, empire) == HullSize.TRANSPORT_SHIP }.sumOf { it.count }

    // Relations at or below this value let an AI declare war once it is strong enough.
    private fun warRelationThreshold(difficulty: Difficulty): Int = when (difficulty) {
        Difficulty.EASY -> 10
        Difficulty.NORMAL -> 20
        Difficulty.HARD -> 30
    }

    // Required fleet strength ratio (AI over target) before an AI starts a war.
    private fun warStrengthRatio(difficulty: Difficulty): Double = when (difficulty) {
        Difficulty.EASY -> 1.5
        Difficulty.NORMAL -> 1.2
        Difficulty.HARD -> 1.0
    }

    /** Turns a fleet needs for a map distance; better drives shorten every jump. */
    fun travelTurns(distance: Float, empire: Empire): Int {
        val driveMult = when {
            empire.researchedTechs.contains("prop_3") -> 0.55
            empire.researchedTechs.contains("prop_2") -> 0.75
            else -> 1.0
        }
        return max(1, ceil(distance * 7.5f * driveMult).toInt())
    }

    /** Wormhole-linked systems are always a 1-turn hop, regardless of distance. */
    fun travelTurnsBetween(from: StarSystem?, to: StarSystem?, empire: Empire): Int {
        if (from != null && to != null && (from.wormholeTargetId == to.id || to.wormholeTargetId == from.id)) return 1
        if (from == null || to == null) return 1
        return travelTurns(hypot(to.x - from.x, to.y - from.y), empire)
    }

    /** Garrison a colony fields against a landing: its people, plus twice as much for every soldier. */
    fun garrisonTroops(planet: Planet): Int =
        6 + planet.pops.size + planet.pops.count { it.job == PopJob.SOLDIER } * 2

    fun isAtWar(a: Empire, b: Empire): Boolean =
        a.status[b.id] == DiplomaticStatus.WAR || b.status[a.id] == DiplomaticStatus.WAR

    // ==================== DIRECTIONAL SHIELDS ====================
    // Facings: 0 = North, 1 = East, 2 = South, 3 = West. Rear facing carries
    // only half the shield value, MoO2-style: positioning matters.

    fun facingIndexToward(fromX: Int, fromY: Int, toX: Int, toY: Int): Int {
        val dx = toX - fromX
        val dy = toY - fromY
        return if (abs(dx) >= abs(dy)) (if (dx >= 0) 1 else 3) else (if (dy >= 0) 2 else 0)
    }

    fun facingName(dir: Int): String = when (dir) {
        0 -> "NORTH"; 1 -> "EAST"; 2 -> "SOUTH"; else -> "WEST"
    }

    fun shieldCapFor(unit: TacticalUnit, dir: Int): Int =
        if (dir == (unit.facing + 2) % 4) (unit.maxShield + 1) / 2 else unit.maxShield

    fun spawnShieldFacings(maxShield: Int, facing: Int): List<Int> =
        List(4) { d -> if (d == (facing + 2) % 4) (maxShield + 1) / 2 else maxShield }

    fun facingsOf(unit: TacticalUnit): List<Int> =
        unit.shieldFacings.ifEmpty { List(4) { unit.shield } }

    /** Applies raw damage to the shield facing that points toward the attacker. */
    private fun absorbFacingDamage(unit: TacticalUnit, attackerX: Int, attackerY: Int, rawDmg: Int): TacticalUnit {
        val dir = facingIndexToward(unit.x, unit.y, attackerX, attackerY)
        val facings = facingsOf(unit).toMutableList()
        val before = facings[dir]
        facings[dir] = (before - rawDmg).coerceAtLeast(0)
        return unit.copy(shieldFacings = facings, shield = facings.sum())
    }

    /** Shield regeneration refills every facing toward its cap (rear caps at half). */
    private fun regenFacings(unit: TacticalUnit): TacticalUnit {
        val facings = facingsOf(unit).toMutableList()
        for (d in 0 until 4) facings[d] = min(shieldCapFor(unit, d), facings[d] + unit.shieldRegen)
        return unit.copy(shieldFacings = facings, shield = facings.sum())
    }

    // ==================== GALACTIC SENATE ====================

    /** Colonies owned by an empire (vote weight basis). */
    fun colonyCountOf(systems: List<StarSystem>, empireId: String): Int =
        systems.sumOf { s -> s.planets.count { it.owner == empireId } }

    /**
     * AI stance on a resolution: warmongers resist arms limits and peace summits,
     * everyone likes development funds. Deterministic-ish via bias + randomness.
     */
    fun aiSenateVote(effectCode: String, atWar: Boolean, isTopMilitary: Boolean): Boolean {
        val supportChance = when (effectCode) {
            "res_free_trade" -> 0.60
            "res_eco_accord" -> 0.55
            "res_open_science" -> 0.65
            "res_fleet_limit" -> when {
                isTopMilitary -> 0.10
                atWar -> 0.15
                else -> 0.50
            }
            "res_peace_summit" -> if (atWar) 0.25 else 0.70
            "res_colonial_fund" -> 0.70
            "res_mutual_defense" -> 0.50
            else -> 0.50
        }
        return Random.nextFloat() < supportChance
    }

    /** Weighted vote weight: colonies, council president counts double. */
    fun senateVoteWeight(empire: Empire, systems: List<StarSystem>, presidentEmpireId: String): Int {
        val base = colonyCountOf(systems, empire.id).coerceAtLeast(1)
        return if (empire.id == presidentEmpireId) base * 2 else base
    }

    /**
     * Resolves a session the player never voted on: the AI votes decide alone.
     * Called from processNextTurn for sessions left open across the turn flip.
     */
    private fun resolveStaleSenateSession(
        senateIn: SenateState,
        empires: MutableList<Empire>,
        systems: List<StarSystem>,
        fleets: List<Fleet>,
        nextTurn: Int,
        logs: MutableList<String>,
        summary: MutableList<String>
    ): SenateState {
        val res = senateIn.activeResolution ?: return senateIn
        if (res.sessionTurn <= 0 || nextTurn <= res.sessionTurn) return senateIn

        val president = senateIn.presidentEmpireId
        val topMilitaryId = empires.maxByOrNull { empireWarshipStrength(fleets, it) }?.id
        var votesFor = res.votesFor
        var votesAgainst = res.votesAgainst
        empires.filter { !it.isPlayer }.forEach { ai ->
            val weight = senateVoteWeight(ai, systems, president)
            val atWar = empires.any { other -> other.id != ai.id && isAtWar(ai, other) }
            val inFavor = aiSenateVote(res.effectCode, atWar, ai.id == topMilitaryId)
            if (inFavor) votesFor += weight else votesAgainst += weight
        }
        val passed = votesFor > votesAgainst
        val nextLaws = if (passed) (senateIn.enactedLaws + res.effectCode).distinct() else senateIn.enactedLaws
        logs.add("Turn $nextTurn [SENATE]: ${res.title} ${if (passed) "passed" else "defeated"} $votesFor–$votesAgainst (uncontested session).")
        summary.add("Senate: ${res.title} ${if (passed) "PASSED" else "REJECTED"} ($votesFor–$votesAgainst).")
        return senateIn.copy(
            activeResolution = null,
            enactedLaws = nextLaws
        )
    }

    /** Instant effect of the Peace Summit: every war ends,relations warm up. */
    fun enactPeaceSummit(state: GameState): GameState {
        val updatedEmpires = state.empires.map { emp ->
            val newStatus = emp.status.mapValues { if (it.value == DiplomaticStatus.WAR) DiplomaticStatus.PEACE else it.value }
            val newRelations = emp.relations.mapValues { (it.value + 15).coerceIn(0, 100) }
            emp.copy(status = newStatus, relations = newRelations)
        }
        return state.copy(empires = updatedEmpires)
    }

    /**
     * Fog of War: every colony reveals the systems around it. A Deep Space Scanner Array
     * on any planet of the colony extends that colony's sensor range.
     */
    fun revealAroundColonies(systems: List<StarSystem>): List<StarSystem> {
        val owners = systems.flatMap { sys -> sys.planets.mapNotNull { it.owner }.map { it to sys } }
        return systems.map { sys ->
            val revealedBy = owners.filter { (owner, home) ->
                home.id != sys.id && !sys.exploredBy.contains(owner) &&
                    hypot(home.x - sys.x, home.y - sys.y) <= (if (home.planets.any { it.owner == owner && it.buildings.contains(BuildingType.DEEP_SPACE_SCANNER) }) GameData.SENSOR_RANGE_SCANNER else GameData.SENSOR_RANGE_COLONY)
            }.map { it.first }.distinct()
            if (revealedBy.isEmpty()) sys else sys.copy(exploredBy = sys.exploredBy + revealedBy)
        }
    }

    /** Queued terraforming is checked again at completion because the biome may have changed. */
    fun canTerraform(planet: Planet, empire: Empire): Boolean =
        planet.type != PlanetType.GAIA && "planet_3" in empire.researchedTechs

    /** Alloys a queued hull costs when it leaves the yard; custom designs pay their hull's price. */
    private fun alloyCostOf(item: BuildQueueItem, empire: Empire): Int {
        val hull = hullOf(item.designId ?: item.itemId, empire)
        return hull?.let { GameData.SHIP_HULLS[it]?.alloyCost } ?: 0
    }

    /**
     * A finished tech joins the researched list; in MoO2 mode its exclusive siblings are locked away
     * unless the empire's biologies are creative. Returns the new researched and locked lists.
     */
    private fun withCompletedTech(
        researched: List<String>,
        locked: List<String>,
        tech: TechItem,
        creative: Boolean,
        exclusiveMode: Boolean
    ): Pair<List<String>, List<String>> {
        var nextLocked = locked
        if (exclusiveMode && !creative && tech.exclusiveGroup != null) {
            nextLocked = locked + GameData.TECHNOLOGIES
                .filter { it.exclusiveGroup == tech.exclusiveGroup && it.id != tech.id }
                .map { it.id }
                .filter { !locked.contains(it) }
        }
        return (researched + tech.id) to nextLocked
    }

    /**
     * Sets the empire's research project. Locked techs and techs with missing prerequisites are refused
     * (state unchanged). Points banked while nothing was selected flow into the new project at once,
     * completing it outright if they cover its cost.
     */
    fun selectResearch(state: GameState, techId: String): GameState {
        val emp = state.empires.firstOrNull { it.id == state.playerEmpireId } ?: return state
        val tech = GameData.TECHNOLOGIES.firstOrNull { it.id == techId } ?: return state
        if (emp.lockedTechIds.contains(tech.id) || !tech.prereqs.all { emp.researchedTechs.contains(it) }) return state

        val bank = emp.researchPoints
        var researched = emp.researchedTechs
        var locked = emp.lockedTechIds
        var currentTechId: String? = tech.id
        val progress = emp.techProgress.toMutableMap()
        val withBank = (progress[tech.id] ?: 0) + bank
        progress[tech.id] = withBank
        if (withBank >= tech.cost) {
            val done = withCompletedTech(researched, locked, tech, emp.bonuses.creativeResearch, state.settings.researchMode == ResearchMode.MOO2_EXCLUSIVE)
            researched = done.first
            locked = done.second
            currentTechId = null
        }
        val updated = emp.copy(
            currentTechId = currentTechId,
            researchedTechs = researched,
            lockedTechIds = locked,
            techProgress = progress,
            researchPoints = 0
        )
        return state.copy(empires = state.empires.map { if (it.id == emp.id) updated else it })
    }

    fun createNewGame(raceId: RaceId, settings: GameSettings): GameState {
        val humanCount = settings.humanPlayerCount.coerceIn(1, 4)
        val availableBuiltIn = GameData.RACES.keys.filter { it != RaceId.CUSTOM }

        val usedRaces = mutableSetOf<RaceId>()
        val humanEmpires = (0 until humanCount).map { hIdx ->
            val rId = if (hIdx == 0) raceId else {
                availableBuiltIn.firstOrNull { !usedRaces.contains(it) } ?: RaceId.TERRAN
            }
            if (rId != RaceId.CUSTOM) usedRaces.add(rId)

            val trait = GameData.resolveEffectiveRaceTrait(rId, if (hIdx == 0) settings.customRace else null)
            val sub = if (hIdx == 0 && rId != RaceId.CUSTOM) {
                trait.subspecies.firstOrNull { it.id == settings.subspeciesId } ?: trait.subspecies.firstOrNull()
            } else {
                trait.subspecies.firstOrNull()
            }
            val effectiveBonuses = GameData.combineBonuses(trait.bonuses, sub)
            val startBc = when (settings.difficulty) {
                Difficulty.EASY -> 1400
                Difficulty.HARD -> 750
                Difficulty.NORMAL -> 1050
            }
            val defaultGov = when (trait.category) {
                RaceCategory.MECHANICAL -> GovernmentType.TECHNOCRACY
                RaceCategory.SEMI_MECHANICAL -> GovernmentType.OLIGARCHY
                RaceCategory.BIOLOGICAL -> GovernmentType.DEMOCRACY
            }

            Empire(
                id = if (hIdx == 0) "emp_player_1" else "emp_player_${hIdx + 1}",
                name = if (humanCount > 1 && rId != RaceId.CUSTOM) "P${hIdx + 1} ${trait.name}" else trait.name,
                race = rId,
                category = trait.category,
                subspeciesId = sub?.id,
                leader = trait.leader,
                colorHex = trait.colorHex,
                isPlayer = true,
                bc = startBc,
                alloys = 150,
                neutronium = 15,
                xenon = 15,
                antimatter = 5,
                government = defaultGov,
                availableLeaders = GameData.LEADERS_CATALOG.shuffled().take(4),
                currentTechId = "comp_1",
                bonuses = effectiveBonuses
            )
        }

        val aiCandidateRaces = availableBuiltIn.filter { !usedRaces.contains(it) }.shuffled()
        val aiEmpires = (0 until min(settings.aiCount, aiCandidateRaces.size)).map { idx ->
            val rId = aiCandidateRaces[idx]
            val trait = GameData.RACES.getValue(rId)
            val sub = trait.subspecies.firstOrNull()
            Empire(
                id = "emp_ai_${idx + 1}",
                name = trait.name,
                race = rId,
                category = trait.category,
                subspeciesId = sub?.id,
                leader = trait.leader,
                colorHex = trait.colorHex,
                isPlayer = false,
                bc = if (settings.difficulty == Difficulty.HARD) 1300 else 950,
                alloys = 140,
                bonuses = GameData.combineBonuses(trait.bonuses, sub)
            )
        }

        val allEmpiresRaw = humanEmpires + aiEmpires
        val allEmpires = allEmpiresRaw.mapIndexed { idx, emp ->
            val others = allEmpiresRaw.filter { it.id != emp.id }
            emp.copy(
                relations = others.associate { it.id to (50 - (idx * 8) + Random.nextInt(-10, 11)) },
                status = others.associate { it.id to DiplomaticStatus.PEACE }
            )
        }

        val systemCount = when (settings.galaxySize) {
            GalaxySize.SMALL -> 14
            GalaxySize.MEDIUM -> 24
            GalaxySize.MASSIVE -> 34
        }

        val coords = generateGalaxyCoordinates(systemCount, settings.galaxyShape)
        val wormholePairA = if (systemCount >= 18) 3 else -1
        val wormholePairB = if (systemCount >= 18) systemCount - 3 else -1

        val spectralPool = StarSpectralClass.entries
        val rarities = listOf("Neutronium", "Xenon", "Antimatter", null, null, null)

        val systems = (0 until systemCount).map { i ->
            val sysName = systemNames.getOrNull(i) ?: "Sector ${i + 1}"
            val ownerEmpire = allEmpires.getOrNull(i)
            val isHomeworld = ownerEmpire != null

            val homeBiome = if (isHomeworld) {
                val trait = GameData.resolveEffectiveRaceTrait(ownerEmpire!!.race, if (i == 0) settings.customRace else null)
                val sub = trait.subspecies.firstOrNull { it.id == ownerEmpire.subspeciesId }
                sub?.preferredBiome ?: settings.customRace?.preferredBiome ?: PlanetType.TERRAN
            } else null

            val planetsInSystem = if (isHomeworld) 1 else if (i % 3 == 0) 2 else 1
            val planets = (0 until planetsInSystem).map { pIdx ->
                val pTypes = PlanetType.entries
                val pType = if (isHomeworld && homeBiome != null) homeBiome else pTypes[(i * 3 + pIdx) % pTypes.size]
                val pops = if (isHomeworld && pIdx == 0) {
                    listOf(
                        PopUnit("pop_${i}_1", ownerEmpire!!.race, PopJob.WORKER, 88),
                        PopUnit("pop_${i}_2", ownerEmpire.race, PopJob.SCIENTIST, 90),
                        PopUnit("pop_${i}_3", ownerEmpire.race, PopJob.ADMINISTRATOR, 86)
                    )
                } else emptyList()

                val landmark = if (!isHomeworld && (i + pIdx) % 3 == 0) {
                    GameData.PLANETARY_LANDMARKS[(i + pIdx) % GameData.PLANETARY_LANDMARKS.size]
                } else null

                Planet(
                    id = "planet_${i}_${pIdx + 1}",
                    systemId = "sys_$i",
                    name = if (planetsInSystem == 1) "$sysName Prime" else "$sysName ${roman(pIdx + 1)}",
                    type = pType,
                    maxPopulation = if (isHomeworld) 16 else Random.nextInt(10, 18),
                    mineralRichness = when {
                        isHomeworld || sysName == "Orion" -> MineralRichness.RICH
                        (i + pIdx) % 5 == 0 -> MineralRichness.ULTRA_RICH
                        (i + pIdx) % 4 == 0 -> MineralRichness.POOR
                        else -> MineralRichness.MODERATE
                    },
                    pops = pops,
                    owner = if (pIdx == 0) ownerEmpire?.id else null,
                    cultureScore = if (isHomeworld) 60 else 10,
                    buildings = if (isHomeworld) listOf(BuildingType.FACTORY, BuildingType.RESEARCH_LAB) else emptyList(),
                    rarityYield = if (!isHomeworld) rarities[(i + pIdx) % rarities.size] else null,
                    landmark = landmark
                )
            }

            val wormholeTarget = when (i) {
                wormholePairA -> "sys_$wormholePairB"
                wormholePairB -> "sys_$wormholePairA"
                else -> null
            }

            val anomaly = if (!isHomeworld && i % 3 == 1) {
                AnomalyType.entries[i % AnomalyType.entries.size]
            } else null

            StarSystem(
                id = "sys_$i",
                name = sysName,
                x = coords[i].first,
                y = coords[i].second,
                planets = planets,
                isOrion = sysName == "Orion",
                nebula = i % 5 == 0,
                spectralClass = if (wormholeTarget != null) StarSpectralClass.PULSAR else spectralPool[i % spectralPool.size],
                anomaly = anomaly,
                exploredBy = if (isHomeworld) listOf(ownerEmpire!!.id) else emptyList(),
                wormholeTargetId = wormholeTarget,
                hasAsteroidBelt = !isHomeworld && i % 4 == 2,
                culturalInfluence = if (isHomeworld) mapOf(ownerEmpire!!.id to 100) else emptyMap(),
                guardian = when {
                    sysName == "Orion" -> PlanetGuardian("Guardian of Orion", power = 180, rewardBc = 2500)
                    wormholeTarget == null && !isHomeworld && i >= systemCount / 2 && i % 7 == 3 ->
                        PlanetGuardian("Ancient War Drone", power = 90, rewardBc = 900)
                    wormholeTarget == null && !isHomeworld && i >= systemCount / 2 && i % 7 == 5 ->
                        PlanetGuardian("Derelict Battlestation", power = 120, rewardBc = 1400)
                    else -> null
                }
            )
        }

        val initialFleets = allEmpires.mapIndexed { idx, emp ->
            val homeSys = systems[idx]
            Fleet(
                id = "fleet_${emp.id}_1",
                empireId = emp.id,
                x = homeSys.x,
                y = homeSys.y,
                originSystemId = homeSys.id,
                targetSystemId = null,
                progress = 100,
                totalTurns = 1,
                currentTurn = 1,
                ships = listOf(
                    FleetShip("destroyer", 3),
                    FleetShip("science_vessel", 1),
                    FleetShip("colony_ship", 1)
                )
            )
        }

        val firstHuman = allEmpires.first { it.isPlayer }
        return GameState(
            status = GameStateStatus.PLAYING,
            turn = 1,
            playerEmpireId = firstHuman.id,
            activeHumanIndex = 0,
            awaitingHotseatHandoff = false,
            empires = allEmpires,
            systems = revealAroundColonies(systems),
            fleets = initialFleets,
            settings = settings,
            lastTurnSummary = listOf("Campaign initialized across ${systems.size} charted star systems (${settings.researchMode.displayName}).")
        )
    }

    private fun generateGalaxyCoordinates(count: Int, shape: GalaxyShape): List<Pair<Float, Float>> {
        val placed = mutableListOf<Pair<Float, Float>>()
        for (i in 0 until count) {
            var bestX = 0.5f
            var bestY = 0.5f
            for (attempt in 0 until 70) {
                val (cx, cy) = when (shape) {
                    GalaxyShape.SPIRAL -> {
                        val arm = i % 3
                        val t = (i.toFloat() / count.coerceAtLeast(1)) * 2.5f + Random.nextFloat() * 0.4f
                        val angle = arm * (2f * PI.toFloat() / 3f) + t * 1.4f
                        val radius = 0.08f + (t / 3.1f) * 0.36f
                        val x = (0.5f + cos(angle) * radius + (Random.nextFloat() - 0.5f) * 0.06f).coerceIn(0.08f, 0.92f)
                        val y = (0.5f + sin(angle) * radius + (Random.nextFloat() - 0.5f) * 0.06f).coerceIn(0.08f, 0.92f)
                        x to y
                    }
                    GalaxyShape.RING -> {
                        val angle = (i.toFloat() / count.coerceAtLeast(1)) * 2f * PI.toFloat() + Random.nextFloat() * 0.25f
                        val radius = 0.27f + Random.nextFloat() * 0.14f
                        val x = (0.5f + cos(angle) * radius).coerceIn(0.08f, 0.92f)
                        val y = (0.5f + sin(angle) * radius).coerceIn(0.08f, 0.92f)
                        x to y
                    }
                    GalaxyShape.CLUSTER -> {
                        val clusters = listOf(0.24f to 0.28f, 0.76f to 0.26f, 0.25f to 0.74f, 0.75f to 0.74f, 0.5f to 0.5f)
                        val center = clusters[i % clusters.size]
                        val x = (center.first + (Random.nextFloat() - 0.5f) * 0.24f).coerceIn(0.08f, 0.92f)
                        val y = (center.second + (Random.nextFloat() - 0.5f) * 0.24f).coerceIn(0.08f, 0.92f)
                        x to y
                    }
                    GalaxyShape.ELLIPTICAL -> {
                        val angle = Random.nextFloat() * 2f * PI.toFloat()
                        val rx = 0.08f + Random.nextFloat() * 0.34f
                        val ry = 0.06f + Random.nextFloat() * 0.26f
                        val x = (0.5f + cos(angle) * rx).coerceIn(0.08f, 0.92f)
                        val y = (0.5f + sin(angle) * ry).coerceIn(0.08f, 0.92f)
                        x to y
                    }
                }
                if (placed.all { (px, py) -> hypot(cx - px, cy - py) >= 0.095f }) {
                    bestX = cx
                    bestY = cy
                    break
                }
                if (attempt == 69) {
                    bestX = cx
                    bestY = cy
                }
            }
            placed.add(bestX to bestY)
        }
        return placed
    }

    private fun roman(n: Int): String = when (n) {
        1 -> "I"
        2 -> "II"
        3 -> "III"
        else -> "$n"
    }

    fun processNextTurn(state: GameState): TurnResult {
        val humanEmpires = state.empires.filter { it.isPlayer }
        val nextHumanIdx = state.activeHumanIndex + 1

        if (humanEmpires.size > 1 && nextHumanIdx < humanEmpires.size) {
            val nextHuman = humanEmpires[nextHumanIdx]
            val handoffState = state.copy(
                activeHumanIndex = nextHumanIdx,
                playerEmpireId = nextHuman.id,
                awaitingHotseatHandoff = true
            )
            return TurnResult(handoffState, listOf("Hotseat handoff to ${nextHuman.name}."))
        }

        val summary = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val nextTurn = state.turn + 1

        val empires = state.empires.toMutableList()
        var systems = state.systems.toMutableList()
        var fleets = state.fleets.toMutableList()
        var senate = state.senate
        var crisis = state.crisis

        val freeTradeActive = senate.enactedLaws.contains("res_free_trade")
        val ecoAccordActive = senate.enactedLaws.contains("res_eco_accord")
        val openScienceActive = senate.enactedLaws.contains("res_open_science")
        val armsLimitActive = senate.enactedLaws.contains("res_fleet_limit")

        for (hEmp in humanEmpires) {
            var emp = empires.first { it.id == hEmp.id }
            var totalBcDelta = 0
            var totalAlloysGain = 0
            var totalNeutroniumGain = 0
            var totalXenonGain = 0
            var totalAntimatterGain = 0
            var totalEpGain = 4
            var totalRpGain = 20
            var alloysSpent = 0
            // Research points earned while no project was selected wait here until one is.
            var bankedRp = emp.researchPoints
            val stalledShips = mutableListOf<String>()

            // Government & Policy modifiers
            val govRes = when (emp.government) {
                GovernmentType.DEMOCRACY -> 0.20
                GovernmentType.TECHNOCRACY -> 0.25
                else -> 0.0
            }
            val govProd = if (emp.government == GovernmentType.OLIGARCHY) 0.10 else 0.0
            val govTrade = when (emp.government) {
                GovernmentType.DEMOCRACY -> 0.15
                GovernmentType.OLIGARCHY -> 0.20
                else -> 0.0
            }
            val govUpkeep = if (emp.government == GovernmentType.AUTOCRACY) -0.15 else 0.0
            val govMorale = if (emp.government == GovernmentType.DEMOCRACY || emp.government == GovernmentType.HIVE_MIND) 10 else 0

            val polTrade = if (emp.activePolicies.contains(PolicyEdict.FREE_MARKET)) 0.25 else 0.0
            val polProd = if (emp.activePolicies.contains(PolicyEdict.WAR_ECONOMY)) 0.25 else 0.0
            val polRes = if (emp.activePolicies.contains(PolicyEdict.SCIENCE_GRANTS)) 0.25 else 0.0
            val polEco = if (emp.activePolicies.contains(PolicyEdict.ECO_SUBSIDIES)) 0.40 else 0.0
            val polShadow = if (emp.activePolicies.contains(PolicyEdict.SHADOW_DECREE)) 0.35 else 0.0
            val polMorale = if (emp.activePolicies.contains(PolicyEdict.WAR_ECONOMY)) -10 else 0
            val policyUpkeep = emp.activePolicies.sumOf { it.upkeepBc }
            totalBcDelta -= policyUpkeep

            // Lead Scientists bonus
            val leadSciBonus = emp.leaders.filter { it.role == LeaderRole.SCIENTIST }.sumOf { it.bonusVal * (1.0 + (it.level - 1) * 0.25) }

            // Mining Stations & Completed Megastructures bonus
            systems.forEach { sys ->
                if (sys.miningStationOwner == emp.id) {
                    totalAlloysGain += 10
                    totalBcDelta += 12
                }
                val ms = sys.megastructure
                if (ms != null && ms.isComplete && sys.planets.any { it.owner == emp.id }) {
                    when (ms.id) {
                        MegastructureType.DYSON_SPHERE -> {
                            totalBcDelta += 150
                            totalAlloysGain += 30
                        }
                        MegastructureType.SCIENCE_NEXUS -> totalRpGain += 90
                        MegastructureType.TITAN_SHIPYARD -> totalAlloysGain += 45
                        MegastructureType.RING_WORLD -> totalBcDelta += 40
                    }
                }
            }

            // Colonies
            var colonyCount = 0
            systems = systems.map { sys ->
                var changed = false
                var nextMega = sys.megastructure
                val hostileBlockader = fleets.firstOrNull { f ->
                    f.originSystemId == sys.id && f.targetSystemId == null && f.empireId != emp.id &&
                        emp.status[f.empireId] == DiplomaticStatus.WAR
                }?.empireId

                val updatedPlanets = sys.planets.map { planet ->
                    if (planet.owner != emp.id) return@map planet
                    changed = true
                    colonyCount++

                    val governor = emp.leaders.firstOrNull { it.role == LeaderRole.GOVERNOR && it.assignedTargetId == planet.id }
                    val govBonus = (governor?.bonusVal ?: 0.0) * (1.0 + ((governor?.level ?: 1) - 1) * 0.2)
                    val landmarkBonus = if (planet.landmark != null) 0.15 else 0.0
                    val blockadeMult = if (hostileBlockader != null) 0.55 else 1.0

                    val popCount = planet.pops.size
                    val buildingProd = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.production ?: 0 }
                    val buildingRes = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.research ?: 0 }
                    val buildingFood = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.food ?: 0 }
                    val buildingTrade = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.trade ?: 0 }
                    val buildingAlloys = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.alloys ?: 0 }
                    val buildingCleanup = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.cleanup ?: 0 }
                    val buildingEp = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.espionage ?: 0 }
                    val buildingCulture = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.culture ?: 0 }
                    val buildingUpkeep = planet.buildings.sumOf { GameData.BUILDINGS[it]?.maintenance ?: 0 }

                    val richnessMult = when (planet.mineralRichness) {
                        MineralRichness.POOR -> 0.75
                        MineralRichness.MODERATE -> 1.0
                        MineralRichness.RICH -> 1.3
                        MineralRichness.ULTRA_RICH -> 1.65
                    }

                    val tradeMult = (1.0 + emp.bonuses.trade + govTrade + polTrade + (if (freeTradeActive) 0.15 else 0.0)) * blockadeMult
                    // Unrest shrinks output: morale 100 keeps it whole, morale 25 costs about a third.
                    val moraleFactor = 0.7 + 0.3 * (planet.morale / 100.0)
                    val taxGain = (((popCount * (emp.taxRate / 4.0)) + buildingTrade * tradeMult) * moraleFactor).roundToInt()
                    val upkeepCost = (buildingUpkeep * (1.0 + emp.bonuses.upkeepMod + govUpkeep)).roundToInt().coerceAtLeast(0)
                    totalBcDelta += (taxGain - upkeepCost)

                    totalAlloysGain += buildingAlloys + (if (planet.mineralRichness == MineralRichness.ULTRA_RICH) 6 else 3)
                    when (planet.rarityYield) {
                        "Neutronium" -> totalNeutroniumGain += 2
                        "Xenon" -> totalXenonGain += 2
                        "Antimatter" -> totalAntimatterGain += 1
                    }
                    totalEpGain += buildingEp
                    totalRpGain += ((buildingRes + (planet.pops.count { it.job == PopJob.SCIENTIST } * 10) + (planet.researchAlloc / 2)) * (1.0 + landmarkBonus)).roundToInt()

                    val rawPollution = ((popCount * 2 + buildingProd / 2) * (if (ecoAccordActive) 0.65 else 1.0) * (1.0 - polEco)).roundToInt()
                    val nextPollution = if (emp.category == RaceCategory.MECHANICAL || emp.race == RaceId.SILICOID) {
                        0
                    } else {
                        (planet.pollution + max(0, rawPollution - 8 - buildingCleanup)).coerceIn(0, 100)
                    }
                    val bioAscend = if (emp.researchedTechs.contains("planet_4")) 15 else 0
                    val targetMorale = (100 - emp.taxRate / 2 - nextPollution / 3 + buildingCulture / 3 + govMorale + polMorale + bioAscend).coerceIn(25, 100)

                    val growthChance = when (emp.category) {
                        RaceCategory.BIOLOGICAL -> (0.14f + (planet.foodAlloc + buildingFood) / 220f + emp.bonuses.growth.toFloat() + (if (polEco > 0) 0.12f else 0f) - nextPollution / 300f)
                        RaceCategory.MECHANICAL -> (0.16f + (planet.prodAlloc + buildingProd) / 240f + emp.bonuses.growth.toFloat())
                        RaceCategory.SEMI_MECHANICAL -> (0.15f + (planet.foodAlloc + planet.prodAlloc) / 420f + emp.bonuses.growth.toFloat() - nextPollution / 400f)
                    }.coerceIn(0.05f, 0.78f)

                    val newPops = if (popCount < planet.maxPopulation && Random.nextFloat() < growthChance) {
                        planet.pops + PopUnit(
                            id = "pop_${UUID.randomUUID().toString().take(6)}",
                            species = emp.race,
                            job = PopJob.entries[popCount % PopJob.entries.size],
                            happiness = targetMorale
                        )
                    } else planet.pops

                    var curBuild = planet.currentBuild
                    var nextQueue = planet.buildQueue
                    var updatedBuildings = planet.buildings
                    var updatedType = planet.type
                    var updatedMaxPop = planet.maxPopulation

                    if (curBuild != null) {
                        val prodRaw = max(6, ((popCount * 6 + buildingProd + (planet.prodAlloc / 3)) * richnessMult * (1.0 + emp.bonuses.production + govProd + polProd + govBonus + landmarkBonus) * blockadeMult * moraleFactor).roundToInt())
                        val nextProg = curBuild.progress + prodRaw
                        if (nextProg >= curBuild.cost) {
                            var completed = true
                            when (curBuild.type) {
                                BuildItemType.BUILDING -> {
                                    val bType = BuildingType.valueOf(curBuild.itemId)
                                    updatedBuildings = (updatedBuildings + bType).distinct()
                                    val bName = GameData.BUILDINGS[bType]?.name ?: bType.name
                                    logs.add("Turn $nextTurn: Completed $bName on ${planet.name}.")
                                    summary.add("${planet.name}: Built $bName")
                                }
                                BuildItemType.SHIP -> {
                                    // Hulls are paid in alloys when they leave the yard; an unpaid hull waits fully assembled.
                                    val alloyCost = alloyCostOf(curBuild, emp)
                                    val shipName = curBuild.designId?.let { id -> emp.customDesigns.firstOrNull { it.id == id }?.name }
                                        ?: GameData.shipDisplayName(curBuild.itemId)
                                    if (emp.alloys + totalAlloysGain - alloysSpent >= alloyCost) {
                                        alloysSpent += alloyCost
                                        val shipKey = curBuild.designId ?: curBuild.itemId
                                        fleets = addShipToSystemFleet(fleets, emp.id, sys, shipKey)
                                        logs.add("Turn $nextTurn: Commissioned $shipName at ${planet.name}.")
                                        summary.add("${planet.name}: Commissioned $shipName (-$alloyCost Alloys)")
                                    } else {
                                        completed = false
                                        curBuild = curBuild.copy(progress = curBuild.cost)
                                        stalledShips.add("${planet.name}: $shipName waits for $alloyCost Alloys (${emp.alloys + totalAlloysGain - alloysSpent} available)")
                                    }
                                }
                                BuildItemType.TERRAFORM -> {
                                    if (canTerraform(planet, emp)) {
                                        updatedType = when (planet.type) {
                                            PlanetType.BARREN, PlanetType.VOLCANIC, PlanetType.ARID, PlanetType.TUNDRA -> PlanetType.TERRAN
                                            PlanetType.TERRAN, PlanetType.OCEAN -> PlanetType.GAIA
                                            PlanetType.GAIA -> PlanetType.GAIA
                                        }
                                        updatedMaxPop = min(22, updatedMaxPop + 3)
                                        logs.add("Turn $nextTurn: Terraformed ${planet.name} to ${updatedType.name}!")
                                        summary.add("${planet.name}: Terraformed to ${updatedType.name}")
                                    } else {
                                        logs.add("Turn $nextTurn: Terraforming on ${planet.name} was skipped because its requirements are no longer met.")
                                        summary.add("${planet.name}: Terraforming skipped; requirements no longer met")
                                    }
                                }
                                BuildItemType.MEGASTRUCTURE -> {
                                    val mType = MegastructureType.valueOf(curBuild.itemId)
                                    nextMega = Megastructure(mType, mType.displayName, sys.id, mType.cost, mType.cost, true, mType.bonusDesc)
                                    if (mType == MegastructureType.RING_WORLD) {
                                        updatedType = PlanetType.GAIA
                                        updatedMaxPop = 30
                                    }
                                    logs.add("Turn $nextTurn: Completed Megastructure ${mType.displayName} in ${sys.name}!")
                                    summary.add("MEGASTRUCTURE: ${mType.displayName} online in ${sys.name}")
                                }
                                else -> {}
                            }
                            if (completed) {
                                curBuild = nextQueue.firstOrNull()
                                nextQueue = if (nextQueue.isNotEmpty()) nextQueue.drop(1) else emptyList()
                            }
                        } else {
                            curBuild = curBuild.copy(progress = nextProg)
                        }
                    }

                    if (curBuild == null && planet.autoGovernor) {
                        val candidate = listOf(BuildingType.FACTORY, BuildingType.RESEARCH_LAB, BuildingType.ECOLOGY_PURIFIER, BuildingType.ALLOY_FOUNDRY)
                            .firstOrNull { b ->
                                val req = GameData.BUILDINGS[b]?.requiredTechId
                                !updatedBuildings.contains(b) && (req == null || emp.researchedTechs.contains(req))
                            }
                        if (candidate != null) {
                            val bDef = GameData.BUILDINGS.getValue(candidate)
                            curBuild = BuildQueueItem(BuildItemType.BUILDING, candidate.name, 0, bDef.cost)
                        }
                    }

                    planet.copy(
                        type = updatedType,
                        maxPopulation = updatedMaxPop,
                        pops = newPops,
                        buildings = updatedBuildings,
                        currentBuild = curBuild,
                        buildQueue = nextQueue,
                        pollution = nextPollution,
                        morale = targetMorale,
                        blockadedBy = hostileBlockader
                    )
                }
                if (changed) {
                    sys.copy(
                        planets = updatedPlanets,
                        megastructure = nextMega,
                        culturalInfluence = sys.culturalInfluence + (emp.id to ((sys.culturalInfluence[emp.id] ?: 0) + 12))
                    )
                } else sys
            }.toMutableList()

            // Leader XP gain & auto-leveling
            val updatedLeaders = emp.leaders.map { ldr ->
                val newXp = ldr.xp + 15
                if (newXp >= 100 && ldr.level < 5) ldr.copy(xp = newXp - 100, level = ldr.level + 1)
                else ldr.copy(xp = newXp)
            }

            // Fleet Upkeep
            val empFleets = fleets.filter { it.empireId == emp.id }
            val fleetUpkeepRaw = empFleets.sumOf { f ->
                f.ships.sumOf { s ->
                    val hull = hullOf(s.designId, emp)
                    (hull?.let { GameData.SHIP_HULLS[it]?.upkeepBc } ?: 0) * s.count
                }
            }
            val fleetUpkeep = (fleetUpkeepRaw * (1.0 + emp.bonuses.upkeepMod + govUpkeep + (if (armsLimitActive) 0.15 else 0.0))).roundToInt().coerceAtLeast(0)
            val tradeRouteIncome = (emp.tradeRoutes.sumOf { it.value } * (1.0 + emp.bonuses.trade + govTrade + polTrade + (if (freeTradeActive) 0.15 else 0.0))).roundToInt()
            // Senate laws: Colonial Development Fund & Mutual Defense Doctrine.
            val colonialFundIncome = if (senate.enactedLaws.contains("res_colonial_fund")) colonyCount * 3 else 0
            val mutualDefenseActive = senate.enactedLaws.contains("res_mutual_defense")
            val alliedTradeBonus = if (mutualDefenseActive) {
                emp.tradeRoutes.count { route ->
                    (emp.status[route.partnerEmpireId] == DiplomaticStatus.ALLIANCE ||
                        empires.firstOrNull { it.id == route.partnerEmpireId }?.status?.get(emp.id) == DiplomaticStatus.ALLIANCE)
                } * 0.10
            } else 0.0

            // Research calculation with MoO2 Exclusive Lockouts
            var updatedTechId = emp.currentTechId
            var updatedResearched: List<String> = emp.researchedTechs
            var updatedLocked: List<String> = emp.lockedTechIds
            val updatedProgress = emp.techProgress.toMutableMap()

            val openSciBonus = if (openScienceActive) 0.15 else 0.0
            val rpMult = 1.0 + emp.bonuses.research + govRes + polRes + leadSciBonus + openSciBonus +
                emp.researchPactPartners.size * 0.08
            val rpBase = totalRpGain + emp.researchedTechs.size * 4
            val tech = updatedTechId?.let { id -> GameData.TECHNOLOGIES.firstOrNull { it.id == id } }
            if (tech != null) {
                val dirBonus = when (emp.researchDirective) {
                    ResearchDirective.WEAPONS_FOCUS -> if (tech.category == TechCategory.WEAPONS) 0.25 else -0.05
                    ResearchDirective.PROPULSION_FOCUS -> if (tech.category == TechCategory.PROPULSION) 0.25 else -0.05
                    ResearchDirective.ECONOMY_FOCUS -> if (tech.category == TechCategory.CONSTRUCTION || tech.category == TechCategory.PLANETOLOGY) 0.25 else -0.05
                    ResearchDirective.BALANCED -> 0.0
                }
                val effectiveRp = max(20, (rpBase * (rpMult + dirBonus)).roundToInt())
                val newProg = (updatedProgress[tech.id] ?: 0) + effectiveRp + bankedRp
                bankedRp = 0
                updatedProgress[tech.id] = newProg
                if (newProg >= tech.cost) {
                    val done = withCompletedTech(updatedResearched, updatedLocked, tech, emp.bonuses.creativeResearch, state.settings.researchMode == ResearchMode.MOO2_EXCLUSIVE)
                    updatedResearched = done.first
                    updatedLocked = done.second
                    updatedTechId = null
                    logs.add("Turn $nextTurn: ${emp.name} researched ${tech.name}!")
                    summary.add("Breakthrough: ${tech.name}")
                }
            } else {
                bankedRp += max(20, (rpBase * rpMult).roundToInt())
                summary.add("No research project selected: RP banked (choose one in Research).")
            }
            summary.addAll(stalledShips)

            val epGain = (totalEpGain * (1.0 + emp.bonuses.espionageBonus + polShadow)).roundToInt()
            val netBc = totalBcDelta + tradeRouteIncome + colonialFundIncome + (tradeRouteIncome * alliedTradeBonus).roundToInt() - fleetUpkeep
            val nextScore = (colonyCount * 50) + (updatedResearched.size * 35) + (empFleets.sumOf { f -> f.ships.sumOf { it.count } } * 15) + ((emp.bc + netBc) / 25)

            emp = emp.copy(
                bc = max(0, emp.bc + netBc),
                alloys = emp.alloys + totalAlloysGain - alloysSpent,
                neutronium = emp.neutronium + totalNeutroniumGain,
                xenon = emp.xenon + totalXenonGain,
                antimatter = emp.antimatter + totalAntimatterGain,
                espionagePoints = emp.espionagePoints + epGain,
                leaders = updatedLeaders,
                currentTechId = updatedTechId,
                researchedTechs = updatedResearched,
                lockedTechIds = updatedLocked,
                techProgress = updatedProgress,
                researchPoints = bankedRp,
                empireScore = nextScore
            )
            val empIdx = empires.indexOfFirst { it.id == emp.id }
            if (empIdx >= 0) empires[empIdx] = emp
            if (emp.id == humanEmpires.first().id) {
                summary.add("Economy: ${if (netBc >= 0) "+$netBc" else "$netBc"} BC, +$totalAlloysGain Alloys • Score $nextScore")
            }
        }

        // 2. Human Fleet Movements, Auto-Explore & Fog of War Exploration
        var combatTriggeredSystem: StarSystem? = null
        var combatAttackerId: String? = null
        var combatEnemyId: String? = null

        val humanIds = humanEmpires.map { it.id }.toSet()
        val empireById = empires.associateBy { it.id }
        fun atWarWith(empireId: String, otherId: String): Boolean {
            val a = empireById[empireId] ?: return false
            val b = empireById[otherId] ?: return false
            return isAtWar(a, b)
        }
        val guardianRewards = mutableMapOf<String, Int>()
        fleets = fleets.map { fleet ->
            if (!humanIds.contains(fleet.empireId)) return@map fleet
            val fleetEmpire = empireById[fleet.empireId] ?: return@map fleet
            // Accumulates guardian salvage claims during this map loop (credited below).

            // Auto-Explore assignment if idle & toggled
            var activeFleet = fleet
            if (activeFleet.autoExplore && activeFleet.targetSystemId == null) {
                val nearestUnexplored = systems
                    .filter { !it.exploredBy.contains(activeFleet.empireId) && it.id != activeFleet.originSystemId }
                    .minByOrNull { hypot(it.x - activeFleet.x, it.y - activeFleet.y) }
                if (nearestUnexplored != null) {
                    val origin = systems.firstOrNull { it.id == activeFleet.originSystemId }
                    activeFleet = activeFleet.copy(
                        targetSystemId = nearestUnexplored.id,
                        progress = 0,
                        currentTurn = 0,
                        totalTurns = travelTurnsBetween(origin, nearestUnexplored, fleetEmpire)
                    )
                }
            }

            if (activeFleet.targetSystemId == null) return@map activeFleet
            val nextCur = activeFleet.currentTurn + 1
            val prog = min(100, (nextCur * 100) / max(1, activeFleet.totalTurns))
            val targetSys = systems.firstOrNull { it.id == activeFleet.targetSystemId }

            if (nextCur >= activeFleet.totalTurns && targetSys != null) {
                systems = systems.map { s ->
                    if (s.id == targetSys.id && !s.exploredBy.contains(activeFleet.empireId)) {
                        s.copy(exploredBy = s.exploredBy + activeFleet.empireId)
                    } else s
                }.toMutableList()

                // Ancient guardians: weak fleets are destroyed, strong ones claim the reward.
                val activeGuardian = targetSys.guardian?.takeIf { !it.defeated }
                if (activeGuardian != null) {
                    val strength = warshipStrength(activeFleet, fleetEmpire)
                    if (strength >= activeGuardian.power) {
                        systems = systems.map { s ->
                            if (s.id == targetSys.id) {
                                s.copy(guardian = activeGuardian.copy(defeated = true, defeatedBy = activeFleet.empireId))
                            } else s
                        }.toMutableList()
                        guardianRewards[activeFleet.empireId] = (guardianRewards[activeFleet.empireId] ?: 0) + activeGuardian.rewardBc
                        logs.add("Turn $nextTurn [GUARDIAN]: ${activeFleet.empireId} destroyed the ${activeGuardian.name} at ${targetSys.name}! Salvage: ${activeGuardian.rewardBc} BC.")
                        summary.add("GUARDIAN SLAIN at ${targetSys.name}: +${activeGuardian.rewardBc} BC salvage!")
                    } else {
                        logs.add("Turn $nextTurn [GUARDIAN]: The ${activeGuardian.name} at ${targetSys.name} obliterated a ${activeFleet.empireId} fleet (strength $strength < ${activeGuardian.power}).")
                        summary.add("Fleet lost to the ${activeGuardian.name} at ${targetSys.name}!")
                        return@map null
                    }
                }

                // Only war lets a fleet open fire on sight; at peace rival fleets share a system.
                val hostileFleet = fleets.firstOrNull {
                    it.originSystemId == targetSys.id && it.targetSystemId == null &&
                        it.empireId != activeFleet.empireId && atWarWith(activeFleet.empireId, it.empireId)
                }
                val hostilePlanetOwner = targetSys.planets.firstNotNullOfOrNull { p ->
                    p.owner?.takeIf { it != activeFleet.empireId && atWarWith(activeFleet.empireId, it) }
                }
                val enemyOwner = hostileFleet?.empireId ?: hostilePlanetOwner
                val arrivedWithEscorts = warshipStrength(activeFleet, fleetEmpire) > 0
                if (enemyOwner != null && combatTriggeredSystem == null && arrivedWithEscorts) {
                    combatTriggeredSystem = targetSys
                    combatAttackerId = activeFleet.empireId
                    combatEnemyId = enemyOwner
                }
                logs.add("Turn $nextTurn: Fleet arrived at ${targetSys.name}.")
                summary.add("Fleet arrived at ${targetSys.name}")
                if (hostileFleet != null && !arrivedWithEscorts && warshipStrength(hostileFleet, empireById.getValue(hostileFleet.empireId)) > 0) {
                    // Unarmed ships that jump into a hostile battle fleet are lost with all hands.
                    val hostileName = empireById[hostileFleet.empireId]?.name ?: "hostile fleet"
                    logs.add("Turn $nextTurn: Unarmed fleet destroyed at ${targetSys.name} by the $hostileName.")
                    summary.add("Fleet lost: unarmed ships destroyed at ${targetSys.name} by $hostileName")
                    null
                } else {
                    activeFleet.copy(
                        x = targetSys.x,
                        y = targetSys.y,
                        originSystemId = targetSys.id,
                        targetSystemId = null,
                        progress = 100,
                        currentTurn = 0
                    )
                }
            } else if (targetSys != null) {
                val remaining = max(1, activeFleet.totalTurns - activeFleet.currentTurn)
                val stepFraction = 1f / remaining.toFloat()
                activeFleet.copy(
                    x = activeFleet.x + (targetSys.x - activeFleet.x) * stepFraction,
                    y = activeFleet.y + (targetSys.y - activeFleet.y) * stepFraction,
                    currentTurn = nextCur,
                    progress = prog
                )
            } else activeFleet
        }.filterNotNull().toMutableList()

        // Credit guardian salvage to the victors.
        if (guardianRewards.isNotEmpty()) {
            empires.replaceAll { emp ->
                guardianRewards[emp.id]?.let { bonus -> emp.copy(bc = emp.bc + bonus) } ?: emp
            }
        }

        // 3. AI Empires Turn
        val aiOutcome = runAITurn(empires, systems, fleets, nextTurn, state.settings.difficulty, state.senate.enactedLaws)
        empires.clear()
        empires.addAll(aiOutcome.empires)
        systems = aiOutcome.systems.toMutableList()
        fleets = aiOutcome.fleets.toMutableList()
        logs.addAll(aiOutcome.logs)
        summary.addAll(aiOutcome.summary)
        // A human-initiated battle this turn takes the table; otherwise an AI raid opens one.
        if (combatTriggeredSystem == null && aiOutcome.attack != null) {
            combatTriggeredSystem = systems.firstOrNull { it.id == aiOutcome.attack?.systemId }
            combatAttackerId = aiOutcome.attack?.attackerId
            combatEnemyId = aiOutcome.attack?.defenderId
        }
        // Colonies are sensor posts: everything in their range is surveyed.
        systems = revealAroundColonies(systems).toMutableList()

        // 4. Galactic Senate: auto-resolve stale sessions, then open new ones.
        senate = resolveStaleSenateSession(senate, empires, systems, fleets, nextTurn, logs, summary)
        if (senate.activeResolution == null && nextTurn >= senate.nextSessionTurn) {
            val resDef = senatePool[(nextTurn / 6) % senatePool.size]
            val president = empires.maxByOrNull { it.empireScore }
            senate = senate.copy(
                activeResolution = SenateResolution(
                    id = resDef.first,
                    title = resDef.second,
                    description = resDef.third,
                    effectCode = resDef.first,
                    votesFor = 0,
                    votesAgainst = 0,
                    playerVoted = false,
                    sessionTurn = nextTurn
                ),
                nextSessionTurn = nextTurn + 6,
                presidentEmpireId = president?.id ?: ""
            )
            summary.add("Senate Session: ${resDef.second}")
            logs.add("Turn $nextTurn [SENATE]: ${resDef.second} brought to Galactic Vote. President: ${president?.name ?: "—"}.")
        }

        // 5. Endgame Crisis Trigger
        if (state.settings.enableCrisis && !crisis.isActive && nextTurn >= 24) {
            val outerSys = systems.lastOrNull()
            if (outerSys != null) {
                crisis = CrisisState(
                    isActive = true,
                    name = "The Cybernetic Void Purge",
                    waveCount = 1,
                    targetSystemId = outerSys.id
                )
                val crisisEmpireId = "emp_crisis"
                val humans = empires.filter { it.isPlayer }
                if (empires.none { it.id == crisisEmpireId }) {
                    empires.add(
                        Empire(
                            id = crisisEmpireId,
                            name = "Void Purge Vanguard",
                            race = RaceId.VALHALLA_ENGINES,
                            category = RaceCategory.MECHANICAL,
                            leader = "Harbinger-Omega",
                            colorHex = 0xFFFF0055,
                            isPlayer = false,
                            bc = 9999,
                            status = empires.associate { it.id to DiplomaticStatus.WAR },
                            relations = empires.associate { it.id to -100 }
                        )
                    )
                }
                // Every empire is at war with the Purge: blockades, battle on sight and the diplomacy screen follow from that.
                empires.replaceAll { it.copy(status = it.status + (crisisEmpireId to DiplomaticStatus.WAR), relations = it.relations + (crisisEmpireId to -100)) }
                // The armada carries troops and heads for the nearest human colony.
                val crisisTarget = systems
                    .filter { s -> s.planets.any { p -> p.owner != null && humans.any { it.id == p.owner } } }
                    .minByOrNull { hypot(it.x - outerSys.x, it.y - outerSys.y) } ?: systems.first()
                fleets.add(
                    Fleet(
                        id = "fleet_crisis_$nextTurn",
                        empireId = crisisEmpireId,
                        x = outerSys.x,
                        y = outerSys.y,
                        originSystemId = outerSys.id,
                        targetSystemId = crisisTarget.id,
                        progress = 0,
                        totalTurns = 4,
                        currentTurn = 0,
                        ships = listOf(FleetShip("dreadnought", 2), FleetShip("cruiser", 4), FleetShip("transport_ship", 3))
                    )
                )
                summary.add("CRISIS: Void Purge Armada detected at ${outerSys.name}!")
                logs.add("Turn $nextTurn [CRISIS]: Cybernetic Void Purge vanguard entered ${outerSys.name}!")
            }
        }

        // 6. Random & Choice Events
        var triggeredEvent: RandomEvent? = null
        if (state.settings.randomEventsEnabled && Random.nextFloat() < 0.18f) {
            val ev = GameData.RANDOM_EVENTS.random()
            triggeredEvent = ev
            logs.add("Turn $nextTurn [EVENT]: ${ev.title}")
            if (ev.effectType != RandomEventEffect.CHOICE_DILEMMA) {
                empires.replaceAll { emp ->
                    if (!emp.isPlayer) return@replaceAll emp
                    when (ev.effectType) {
                        RandomEventEffect.BONUS_BC, RandomEventEffect.COMET_DISCOVERY -> emp.copy(bc = emp.bc + ev.effectValue)
                        RandomEventEffect.PIRATE_ATTACK, RandomEventEffect.PLAGUE_OUTBREAK -> emp.copy(bc = max(0, emp.bc - ev.effectValue))
                        RandomEventEffect.ALLOY_CACHE -> emp.copy(alloys = emp.alloys + ev.effectValue)
                        RandomEventEffect.ANTIMATTER_SURGE -> emp.copy(antimatter = emp.antimatter + ev.effectValue)
                        RandomEventEffect.TECH_BOOST -> {
                            val tid = emp.currentTechId
                            if (tid != null) {
                                val newMap = emp.techProgress.toMutableMap()
                                newMap[tid] = (newMap[tid] ?: 0) + ev.effectValue
                                emp.copy(techProgress = newMap)
                            } else emp
                        }
                        RandomEventEffect.CHOICE_DILEMMA -> emp
                    }
                }
            }
        }

        // 7. 4X Multi-Victory Check
        val firstPlayerId = humanEmpires.first().id
        val firstPlayer = empires.first { it.id == firstPlayerId }
        val playerPlanets = systems.sumOf { sys -> sys.planets.count { it.owner == firstPlayerId } }
        val totalPlanets = systems.sumOf { it.planets.size }
        // The Nexus only counts when it stands in one of the player's own systems.
        val hasScienceVictory = firstPlayer.researchedTechs.contains("mega_2") &&
            systems.any { s ->
                val ms = s.megastructure
                ms != null && ms.id == MegastructureType.SCIENCE_NEXUS && ms.isComplete && s.planets.any { it.owner == firstPlayerId }
            }
        val hasEcoVictory = firstPlayer.bc >= 15000 && firstPlayer.tradeRoutes.size >= 2
        val nonCrisisRivals = empires.filter { !it.isPlayer && it.id != "emp_crisis" }
        val hasDiploVictory = nonCrisisRivals.isNotEmpty() && nonCrisisRivals.all { firstPlayer.status[it.id] == DiplomaticStatus.ALLIANCE }
        val scoreLimitReached = nextTurn >= state.settings.maxTurnsScoreLimit
        val topScoreEmpire = empires.maxByOrNull { it.empireScore }

        var detectedVictoryType: String? = state.victoryType
        val newStatus = when {
            humanEmpires.all { h -> systems.sumOf { s -> s.planets.count { it.owner == h.id } } == 0 } -> GameStateStatus.DEFEAT
            totalPlanets > 0 && playerPlanets >= ceil(totalPlanets * 0.7) -> {
                detectedVictoryType = "Galactic Conquest"
                GameStateStatus.VICTORY
            }
            hasScienceVictory -> {
                detectedVictoryType = "Scientific Ascension"
                GameStateStatus.VICTORY
            }
            hasEcoVictory -> {
                detectedVictoryType = "Economic Hegemony"
                GameStateStatus.VICTORY
            }
            hasDiploVictory -> {
                detectedVictoryType = "Diplomatic Federation"
                GameStateStatus.VICTORY
            }
            scoreLimitReached -> {
                if (topScoreEmpire?.isPlayer == true) {
                    detectedVictoryType = "Score Supremacy (${topScoreEmpire.empireScore} pts)"
                    GameStateStatus.VICTORY
                } else GameStateStatus.DEFEAT
            }
            else -> state.status
        }

        val activeCombat = if (combatTriggeredSystem != null && combatAttackerId != null && combatEnemyId != null) {
            createCombatState(combatTriggeredSystem!!.id, combatAttackerId!!, combatEnemyId!!, state.copy(empires = empires, systems = systems, fleets = fleets))
        } else null

        val nextState = state.copy(
            turn = nextTurn,
            playerEmpireId = firstPlayerId,
            activeHumanIndex = 0,
            awaitingHotseatHandoff = humanEmpires.size > 1,
            empires = empires,
            systems = systems,
            fleets = fleets,
            status = newStatus,
            victoryType = detectedVictoryType,
            activeEvent = triggeredEvent,
            activeCombat = activeCombat,
            pendingProposal = aiOutcome.proposal,
            senate = senate,
            crisis = crisis,
            lastTurnSummary = summary.ifEmpty { listOf("Turn $nextTurn processed smoothly.") }
        )
        return TurnResult(nextState, logs)
    }

    fun applyEventChoice(state: GameState, choiceId: String): GameState {
        val ev = state.activeEvent ?: return state
        val choice = ev.choices.firstOrNull { it.id == choiceId } ?: return state.copy(activeEvent = null)
        val updatedEmpires = state.empires.map { emp ->
            if (emp.id != state.playerEmpireId) emp
            else {
                val tid = emp.currentTechId
                val prog = emp.techProgress.toMutableMap()
                if (tid != null && choice.rpDelta != 0) prog[tid] = (prog[tid] ?: 0) + choice.rpDelta
                emp.copy(
                    bc = max(0, emp.bc + choice.bcDelta),
                    alloys = max(0, emp.alloys + choice.alloysDelta),
                    espionagePoints = max(0, emp.espionagePoints + choice.epDelta),
                    techProgress = prog
                )
            }
        }
        val updatedSystems = if (choice.moraleDelta != 0) {
            state.systems.map { sys ->
                sys.copy(planets = sys.planets.map { p ->
                    if (p.owner == state.playerEmpireId) p.copy(morale = (p.morale + choice.moraleDelta).coerceIn(15, 100)) else p
                })
            }
        } else state.systems

        return state.copy(
            empires = updatedEmpires,
            systems = updatedSystems,
            activeEvent = null,
            lastTurnSummary = state.lastTurnSummary + "${ev.title}: ${choice.effectSummary}"
        )
    }

    private fun addShipToSystemFleet(
        fleets: MutableList<Fleet>,
        empireId: String,
        sys: StarSystem,
        designId: String
    ): MutableList<Fleet> {
        val existingIdx = fleets.indexOfFirst { it.empireId == empireId && it.originSystemId == sys.id && it.targetSystemId == null }
        if (existingIdx >= 0) {
            val existing = fleets[existingIdx]
            val ships = existing.ships.toMutableList()
            val shipIdx = ships.indexOfFirst { it.designId == designId }
            if (shipIdx >= 0) {
                ships[shipIdx] = ships[shipIdx].copy(count = ships[shipIdx].count + 1)
            } else {
                ships.add(FleetShip(designId, 1))
            }
            fleets[existingIdx] = existing.copy(ships = ships)
        } else {
            fleets.add(
                Fleet(
                    id = "fleet_${UUID.randomUUID().toString().take(7)}",
                    empireId = empireId,
                    x = sys.x,
                    y = sys.y,
                    originSystemId = sys.id,
                    targetSystemId = null,
                    progress = 100,
                    totalTurns = 1,
                    currentTurn = 1,
                    ships = listOf(FleetShip(designId, 1))
                )
            )
        }
        return fleets
    }

    // A battle the AI opened against a human colony this turn: where, by whom, against whom.
    private data class AIAttack(val systemId: String, val attackerId: String, val defenderId: String)

    private data class AIOutcome(
        val empires: List<Empire>,
        val systems: List<StarSystem>,
        val fleets: List<Fleet>,
        val logs: List<String>,
        val summary: List<String>,
        val attack: AIAttack?,
        val proposal: DiplomaticProposal? = null
    )

    private fun runAITurn(
        inputEmpires: List<Empire>,
        inputSystems: List<StarSystem>,
        inputFleets: List<Fleet>,
        turnNum: Int,
        difficulty: Difficulty,
        senateLaws: List<String>
    ): AIOutcome {
        val empires = inputEmpires.toMutableList()
        var systems = inputSystems.toMutableList()
        var fleets = inputFleets.toMutableList()
        val logs = mutableListOf<String>()
        val summary = mutableListOf<String>()
        var attack: AIAttack? = null
        val humans = empires.filter { it.isPlayer }
        val humanIds = humans.map { it.id }.toSet()
        var proposal: DiplomaticProposal? = null

        for (i in empires.indices) {
            val emp = empires[i]
            if (emp.isPlayer) continue
            val isCrisis = emp.id == "emp_crisis"

            // Diplomacy: relations drift with the balance of power, and a weak neighbour looks like prey.
            var status = emp.status
            var relations = emp.relations
            if (!isCrisis) {
                val aiStrength = empireWarshipStrength(fleets, emp)
                for (human in humans) {
                    val hStrength = empireWarshipStrength(fleets, human)
                    val atWar = status[human.id] == DiplomaticStatus.WAR
                    val stance = status[human.id]
                    var rel = (relations[human.id] ?: 50).toFloat()
                    when (stance) {
                        DiplomaticStatus.ALLIANCE -> rel += 2f
                        DiplomaticStatus.NON_AGGRESSION -> rel += 1f
                        else -> {}
                    }
                    if (emp.tradeRoutes.any { it.partnerEmpireId == human.id } || human.tradeRoutes.any { it.partnerEmpireId == emp.id }) rel += 1f
                    val playerStrong = hStrength >= aiStrength * 1.5
                    val playerWeak = aiStrength >= hStrength * 1.5
                    when (difficulty) {
                        Difficulty.EASY -> if (playerStrong) rel += 1f
                        Difficulty.NORMAL -> {
                            if (playerStrong) rel += 1f
                            if (playerWeak) rel -= 2f
                        }
                        Difficulty.HARD -> {
                            rel -= 1f
                            if (playerStrong) rel += 1f
                            if (playerWeak) rel -= 2f
                        }
                    }
                    rel = rel.coerceIn(0f, 100f)
                    relations = relations + (human.id to rel.toInt())
                    val pactProtected = stance == DiplomaticStatus.NON_AGGRESSION || stance == DiplomaticStatus.ALLIANCE ||
                        human.status[emp.id] == DiplomaticStatus.NON_AGGRESSION || human.status[emp.id] == DiplomaticStatus.ALLIANCE
                    if (!atWar && !pactProtected && turnNum >= 10 && aiStrength > 0 && rel <= warRelationThreshold(difficulty) && aiStrength >= hStrength * warStrengthRatio(difficulty)) {
                        status = status + (human.id to DiplomaticStatus.WAR)
                        empires.replaceAll { if (it.id == human.id) it.copy(status = it.status + (emp.id to DiplomaticStatus.WAR)) else it }
                        logs.add("Turn $turnNum [WAR]: ${emp.name} declared war on ${human.name}!")
                        summary.add("WAR: ${emp.name} declared war on ${human.name}!")
                    } else if (atWar && hStrength > 0 && aiStrength < hStrength * 0.5) {
                        // Beaten back, the AI sues for peace.
                        status = status + (human.id to DiplomaticStatus.PEACE)
                        relations = relations + (human.id to 35)
                        empires.replaceAll { if (it.id == human.id) it.copy(status = it.status + (emp.id to DiplomaticStatus.PEACE)) else it }
                        logs.add("Turn $turnNum [PEACE]: ${emp.name} sued for peace with ${human.name}.")
                        summary.add("PEACE: ${emp.name} sued for peace with ${human.name}.")
                    }

                    // Diplomatic outreach: with warm relations the AI may offer a treaty.
                    if (proposal == null && !atWar) {
                        val myTrade = emp.tradeRoutes.any { it.partnerEmpireId == human.id }
                        val theirTrade = human.tradeRoutes.any { it.partnerEmpireId == emp.id }
                        val myResearch = emp.researchPactPartners.contains(human.id)
                        val offerKind = when {
                            stance != DiplomaticStatus.ALLIANCE && rel >= 75 && Random.nextFloat() < 0.10f -> TreatyKind.ALLIANCE
                            stance != DiplomaticStatus.ALLIANCE && stance != DiplomaticStatus.NON_AGGRESSION &&
                                rel >= 55 && Random.nextFloat() < 0.15f -> TreatyKind.NON_AGGRESSION
                            !theirTrade && rel >= 45 && Random.nextFloat() < 0.15f -> TreatyKind.TRADE
                            !myResearch && rel >= 40 && Random.nextFloat() < 0.15f -> TreatyKind.RESEARCH
                            else -> null
                        }
                        if (offerKind != null) {
                            proposal = DiplomaticProposal(
                                fromEmpireId = emp.id, kind = offerKind, createdTurn = turnNum, targetEmpireId = human.id
                            )
                            logs.add("Turn $turnNum [DIPLOMACY]: ${emp.name} proposes a ${offerKind.title}!")
                        }
                    }
                }
            }

            var currentTechId = emp.currentTechId
            val researched = emp.researchedTechs.toMutableList()
            val progress = emp.techProgress.toMutableMap()
            if (currentTechId == null) {
                val available = GameData.TECHNOLOGIES.filter { t ->
                    !researched.contains(t.id) && !emp.lockedTechIds.contains(t.id) && t.prereqs.all { researched.contains(it) }
                }
                if (available.isNotEmpty()) currentTechId = available.random().id
            } else {
                val tech = GameData.TECHNOLOGIES.firstOrNull { it.id == currentTechId }
                if (tech != null) {
                    val gain = ((24 + Random.nextInt(14)) * (1.0 + emp.bonuses.research + emp.researchPactPartners.size * 0.08)).roundToInt()
                    val cur = (progress[tech.id] ?: 0) + gain
                    progress[tech.id] = cur
                    if (cur >= tech.cost) {
                        researched.add(tech.id)
                        currentTechId = null
                    }
                }
            }

            var bcDelta = 0
            var alloyDelta = 0
            var alloysSpent = 0
            // The AI keeps a colony ship in stock so it can keep expanding
            // (colonization consumes the ship).
            val hasColonyShip = fleets.any { f ->
                f.empireId == emp.id && f.ships.any { hullOf(it.designId, emp) == HullSize.COLONY_SHIP && it.count > 0 }
            }
            var colonyShipQueued = systems.any { s ->
                s.planets.any { p ->
                    p.owner == emp.id && p.currentBuild?.let { hullOf(it.designId ?: it.itemId, emp) == HullSize.COLONY_SHIP } == true
                }
            }
            // From turn 12 a warring AI adds troop transports so its raids can take colonies.
            val atWarWithHuman = humans.any { status[it.id] == DiplomaticStatus.WAR }
            var transportQueued = systems.any { s ->
                s.planets.any { p ->
                    p.owner == emp.id && p.currentBuild?.let { hullOf(it.designId ?: it.itemId, emp) == HullSize.TRANSPORT_SHIP } == true
                }
            }
            systems = systems.map { sys ->
                val newPlanets = sys.planets.map { planet ->
                    if (planet.owner != emp.id) return@map planet

                    val newPops = if (planet.pops.size < planet.maxPopulation && Random.nextFloat() < 0.30f) {
                        planet.pops + PopUnit("pop_${UUID.randomUUID().toString().take(5)}", emp.race, PopJob.WORKER, 85)
                    } else planet.pops
                    bcDelta += newPops.size * 4
                    alloyDelta += 3 + (if (planet.mineralRichness == MineralRichness.ULTRA_RICH) 6 else 0)

                    val curBuild = planet.currentBuild
                    if (curBuild == null) {
                        val unbuilt = if (planet.buildings.size < 4) {
                            listOf(BuildingType.FACTORY, BuildingType.ORBITAL_SHIPYARD, BuildingType.RESEARCH_LAB, BuildingType.HYDROPONICS_FARM)
                                .firstOrNull { !planet.buildings.contains(it) }
                        } else null
                        val nextBuild = when {
                            unbuilt != null -> BuildQueueItem(BuildItemType.BUILDING, unbuilt.name, 0, GameData.BUILDINGS.getValue(unbuilt).cost)
                            !hasColonyShip && !colonyShipQueued -> {
                                colonyShipQueued = true
                                BuildQueueItem(BuildItemType.SHIP, "colony_ship", 0, GameData.SHIP_HULLS.getValue(HullSize.COLONY_SHIP).cost)
                            }
                            atWarWithHuman && turnNum >= 12 && !transportQueued -> {
                                transportQueued = true
                                BuildQueueItem(BuildItemType.SHIP, "transport_ship", 0, GameData.SHIP_HULLS.getValue(HullSize.TRANSPORT_SHIP).cost)
                            }
                            else -> BuildQueueItem(BuildItemType.SHIP, "destroyer", 0, GameData.SHIP_HULLS.getValue(HullSize.DESTROYER).cost)
                        }
                        planet.copy(pops = newPops, currentBuild = nextBuild)
                    } else {
                        val nextProg = curBuild.progress + max(5, newPops.size * 4)
                        if (nextProg >= curBuild.cost) {
                            if (curBuild.type == BuildItemType.BUILDING) {
                                planet.copy(
                                    pops = newPops,
                                    buildings = planet.buildings + BuildingType.valueOf(curBuild.itemId),
                                    currentBuild = null
                                )
                            } else {
                                // AI hulls are paid in alloys like the player's; an unpaid hull waits fully assembled.
                                val alloyCost = alloyCostOf(curBuild, emp)
                                if (alloyDelta - alloysSpent >= alloyCost) {
                                    alloysSpent += alloyCost
                                    fleets = addShipToSystemFleet(fleets, emp.id, sys, curBuild.designId ?: curBuild.itemId)
                                    planet.copy(pops = newPops, currentBuild = null)
                                } else {
                                    planet.copy(pops = newPops, currentBuild = curBuild.copy(progress = curBuild.cost))
                                }
                            }
                        } else {
                            planet.copy(pops = newPops, currentBuild = curBuild.copy(progress = nextProg))
                        }
                    }
                }
                sys.copy(planets = newPlanets)
            }.toMutableList()

            // A warring AI with spare credits raises a starbase over its home system.
            val homeSystem = systems.firstOrNull { s -> s.planets.any { it.owner == emp.id } }
            if (!isCrisis && atWarWithHuman && emp.bc >= 500 && homeSystem?.starbase == null && homeSystem != null) {
                systems = systems.map { s -> if (s.id == homeSystem.id) s.copy(starbase = Starbase("sb_${UUID.randomUUID().toString().take(6)}", homeSystem.id, "${homeSystem.name} Starbase", 1, 100, 40)) else s }.toMutableList()
                bcDelta -= 150
                logs.add("Turn $turnNum: ${emp.name} raised a starbase over ${homeSystem.name}.")
            }

            fleets = fleets.mapNotNull { fleet ->
                if (fleet.empireId != emp.id) return@mapNotNull fleet
                if (fleet.targetSystemId == null) {
                    // Idle: raid the nearest enemy colony when at war (the one it sits over counts, its troops
                    // land next turn), else claim the nearest free system none of this empire's fleets heads for.
                    val targeted = fleets.filter { it.empireId == emp.id && it.targetSystemId != null }.mapNotNull { it.targetSystemId }.toSet()
                    val enemies = humans.filter { status[it.id] == DiplomaticStatus.WAR }.map { it.id }.toSet()
                    val aiFleetPower = warshipStrength(fleet, emp)
                    val guardianBlocks = { s: StarSystem -> s.guardian != null && !s.guardian.defeated && aiFleetPower < s.guardian.power }
                    val enemyColony = if (enemies.isEmpty()) null else systems
                        .filter { s -> s.planets.any { p -> p.owner != null && enemies.contains(p.owner) } && !guardianBlocks(s) }
                        .minByOrNull { hypot(it.x - fleet.x, it.y - fleet.y) }
                    val unclaimedSys = systems
                        .filter { s -> s.id != fleet.originSystemId && s.planets.any { it.owner == null } && !targeted.contains(s.id) && !guardianBlocks(s) }
                        .minByOrNull { hypot(it.x - fleet.x, it.y - fleet.y) }
                    val nextDest = enemyColony ?: unclaimedSys
                    if (nextDest != null) {
                        val origin = systems.firstOrNull { it.id == fleet.originSystemId }
                        val turns = travelTurnsBetween(origin, nextDest, emp)
                        fleet.copy(targetSystemId = nextDest.id, progress = 0, totalTurns = turns, currentTurn = 0)
                    } else fleet
                } else {
                    val nextTurnCnt = fleet.currentTurn + 1
                    if (nextTurnCnt >= fleet.totalTurns) {
                        val targetSys = systems.firstOrNull { it.id == fleet.targetSystemId }
                        if (targetSys != null) {
                            val uncol = targetSys.planets.firstOrNull { it.owner == null }
                            val colonyShip = fleet.ships.firstOrNull { hullOf(it.designId, emp) == HullSize.COLONY_SHIP && it.count > 0 }
                            if (uncol != null && colonyShip != null && !isCrisis) {
                                systems = systems.map { s ->
                                    if (s.id == targetSys.id) {
                                        s.copy(planets = s.planets.map { p ->
                                            if (p.id == uncol.id) {
                                                p.copy(owner = emp.id, pops = listOf(PopUnit("pop_${UUID.randomUUID().toString().take(5)}", emp.race, PopJob.WORKER, 80)))
                                            } else p
                                        })
                                    } else s
                                }.toMutableList()
                                logs.add("Turn $turnNum: ${emp.name} colonized ${uncol.name}.")
                            }
                            var remainingShips = fleet.ships.mapNotNull { s ->
                                if (uncol != null && colonyShip != null && s.designId == colonyShip.designId) {
                                    val next = s.count - 1
                                    if (next > 0) s.copy(count = next) else null
                                } else s
                            }

                            // Raid: a human colony this empire is at war with. Defended colonies get a battle
                            // the human fights out; undefended ones are stormed by any transports present.
                            val raidTarget = targetSys.planets.firstOrNull { p ->
                                p.owner != null && humanIds.contains(p.owner) && status[p.owner] == DiplomaticStatus.WAR
                            }
                            val raidOwner = raidTarget?.owner
                            if (raidTarget != null && raidOwner != null) {
                                val defenderId = raidOwner
                                val defended = fleets.any { candidate ->
                                    val defender = empires.firstOrNull { it.id == defenderId }
                                    candidate.empireId == defenderId && candidate.originSystemId == targetSys.id && candidate.targetSystemId == null &&
                                        defender != null && warshipStrength(candidate, defender) > 0
                                } ||
                                    targetSys.starbase != null ||
                                    targetSys.planets.any { it.owner == defenderId && it.buildings.contains(BuildingType.MISSILE_BASE) }
                                val transports = remainingShips.filter { hullOf(it.designId, emp) == HullSize.TRANSPORT_SHIP }.sumOf { it.count }
                                if (defended || transports == 0) {
                                    if (defended && warshipStrength(fleet, emp) > 0 && attack == null) {
                                        attack = AIAttack(targetSys.id, emp.id, defenderId)
                                        summary.add("${emp.name} fleet arrived at ${targetSys.name}: orbital battle!")
                                    }
                                } else {
                                    var inv = InvasionState(
                                        systemId = targetSys.id,
                                        planetId = raidTarget.id,
                                        attackerEmpireId = emp.id,
                                        defenderEmpireId = defenderId,
                                        attackerTroops = transports * GameData.TROOPS_PER_TRANSPORT,
                                        defenderTroops = garrisonTroops(raidTarget),
                                        log = listOf("${emp.name} troops land on ${raidTarget.name}.")
                                    )
                                    while (!inv.isFinished) inv = resolveInvasionRound(inv)
                                    if (inv.success) {
                                        systems = systems.map { s ->
                                            if (s.id != targetSys.id) s
                                            else s.copy(planets = s.planets.map { p ->
                                                if (p.id == raidTarget.id) p.copy(owner = emp.id, morale = 50, currentBuild = null, buildQueue = emptyList(), blockadedBy = null) else p
                                            })
                                        }.toMutableList()
                                        logs.add("Turn $turnNum [INVASION]: ${emp.name} conquered ${raidTarget.name} from ${humans.firstOrNull { it.id == defenderId }?.name ?: defenderId}!")
                                        summary.add("COLONY LOST: ${raidTarget.name} fell to ${emp.name}!")
                                    } else {
                                        logs.add("Turn $turnNum [INVASION]: Garrison of ${raidTarget.name} repelled ${emp.name}.")
                                        summary.add("${raidTarget.name}: garrison repelled ${emp.name}!")
                                    }
                                    remainingShips = remainingShips.mapNotNull { s ->
                                        if (hullOf(s.designId, emp) == HullSize.TRANSPORT_SHIP) null else s
                                    }
                                }
                            }

                            if (remainingShips.isEmpty()) null
                            else fleet.copy(
                                ships = remainingShips,
                                x = targetSys.x,
                                y = targetSys.y,
                                originSystemId = targetSys.id,
                                targetSystemId = null,
                                progress = 100,
                                currentTurn = 0
                            )
                        } else fleet
                    } else {
                        fleet.copy(currentTurn = nextTurnCnt, progress = (nextTurnCnt * 100) / max(1, fleet.totalTurns))
                    }
                }
            }.toMutableList()

            // Score is kept the same way for every empire: colonies, techs, ships, credits.
            val colonies = systems.sumOf { s -> s.planets.count { it.owner == emp.id } }
            val shipCount = fleets.filter { it.empireId == emp.id }.sumOf { f -> f.ships.sumOf { it.count } }
            // Senate law: Colonial Development Fund (+3 BC per colony, all empires).
            val senateFundIncome = if (senateLaws.contains("res_colonial_fund")) colonies * 3 else 0
            val nextScore = (colonies * 50) + (researched.size * 35) + (shipCount * 15) + ((emp.bc + bcDelta + senateFundIncome) / 25)
            empires[i] = emp.copy(
                bc = emp.bc + bcDelta + senateFundIncome,
                alloys = emp.alloys + alloyDelta - alloysSpent,
                status = status,
                relations = relations,
                currentTechId = currentTechId,
                researchedTechs = researched,
                techProgress = progress,
                empireScore = nextScore
            )
        }

        return AIOutcome(empires, systems, fleets, logs, summary, attack, proposal)
    }

    /**
     * Battle for a system. Only fleets sitting in orbit take part. The attacker needs at least one warship
     * there, otherwise there is nothing to fight with and null is returned. The defender fields its own
     * orbiting fleet, the starbase and an orbital battery on colonies with a Surface Missile Base; with
     * nothing to defend, the battle ends at once in the attacker's favour.
     */
    fun createCombatState(
        systemId: String,
        attackerId: String,
        defenderId: String,
        gameState: GameState? = null
    ): CombatState? {
        val atkEmp = gameState?.empires?.firstOrNull { it.id == attackerId } ?: return null
        val defEmp = gameState?.empires?.firstOrNull { it.id == defenderId }
        val atkFleet = gameState?.fleets?.firstOrNull { it.empireId == attackerId && it.originSystemId == systemId && it.targetSystemId == null }
        val defFleet = gameState?.fleets?.firstOrNull { it.empireId == defenderId && it.originSystemId == systemId && it.targetSystemId == null }
        val sys = gameState?.systems?.firstOrNull { it.id == systemId }
        val isNebula = sys?.nebula == true
        val rawAtkShips = atkFleet?.ships.orEmpty().mapNotNull { ship ->
            combatHull(ship.designId, atkEmp)?.let { ship to it }
        }
        if (rawAtkShips.isEmpty()) return null

        val atkFormation = atkFleet?.formation ?: BattleFormation.STANDARD
        val atkAdmiral = atkEmp?.leaders?.firstOrNull { it.id == atkFleet?.admiralId && it.role == LeaderRole.ADMIRAL }
        val govCombat = if (atkEmp.government == GovernmentType.AUTOCRACY) 0.20 else 0.0
        val admiralBonus = (atkAdmiral?.bonusVal ?: 0.0) * (1.0 + ((atkAdmiral?.level ?: 1) - 1) * 0.2)
        val atkMod = 1.0 + atkEmp.bonuses.combat + govCombat + admiralBonus + (if (atkFormation == BattleFormation.WEDGE) 0.20 else 0.0)
        val atkDefMod = 1.0 + (if (atkFormation == BattleFormation.PHALANX) 0.25 else 0.0)
        val atkSpdBonus = (if (atkFormation == BattleFormation.FLANK) 1 else 0) + (if (atkAdmiral != null) 1 else 0)
        val atkShieldMod = 1.0 + atkEmp.bonuses.shieldBonus

        val atkUnits = rawAtkShips.take(4).mapIndexed { idx, (fs, hullDef) ->
            val custom = atkEmp.customDesigns.firstOrNull { it.id == fs.designId }
            val hull = hullDef.id
            val vetMult = 1.0 + (fs.vetLevel * 0.12)
            val baseHp = ((custom?.hp ?: hullDef.hp) * vetMult).roundToInt()
            val baseAtk = custom?.attack ?: (hullDef.defaultSlots * 6)
            val baseDef = custom?.defense ?: (hullDef.defaultSlots * 4)
            val maxShd = (30 * atkShieldMod + idx * 10).roundToInt()
            TacticalUnit(
                id = "atk_${idx + 1}",
                designId = fs.designId,
                name = "${custom?.name ?: hullDef.name} (${fs.count}x)",
                empireId = attackerId,
                hull = hull,
                x = 1,
                y = (1 + (idx * 2)) % 7,
                hp = baseHp,
                maxHp = baseHp,
                shield = maxShd * 4,
                maxShield = maxShd,
                shieldFacings = spawnShieldFacings(maxShd, facing = 1),
                facing = 1,
                shieldRegen = 10,
                attack = (baseAtk * atkMod * vetMult).roundToInt(),
                defense = (baseDef * atkDefMod).roundToInt(),
                range = if (hull == HullSize.DREADNOUGHT || hull == HullSize.BATTLESHIP) 5 else 4,
                speed = (if (hull == HullSize.SCOUT || hull == HullSize.DESTROYER) 3 else 2) + atkSpdBonus,
                special = custom?.special ?: SpecialModule.NONE,
                pointDefense = if (custom?.special == SpecialModule.POINT_DEFENSE) 30 else 0,
                vetLevel = fs.vetLevel
            )
        }

        val defUnits = mutableListOf<TacticalUnit>()
        if (sys?.starbase != null) {
            defUnits.add(
                TacticalUnit(
                    id = "def_sb",
                    designId = "starbase",
                    name = sys.starbase.name,
                    empireId = defenderId,
                    hull = HullSize.BATTLESHIP,
                    x = 8,
                    y = 3,
                    hp = 140 + sys.starbase.level * 50,
                    maxHp = 140 + sys.starbase.level * 50,
                    shield = sys.starbase.shieldStrength * 4,
                    maxShield = sys.starbase.shieldStrength,
                    shieldFacings = List(4) { sys.starbase.shieldStrength },
                    shieldRegen = 15,
                    attack = sys.starbase.weaponPower,
                    defense = 30 + sys.starbase.level * 8,
                    range = 5,
                    speed = 0,
                    pointDefense = 20,
                    isStarbase = true
                )
            )
        }
        val defFormation = defFleet?.formation ?: BattleFormation.STANDARD
        val defMod = 1.0 + (defEmp?.bonuses?.combat ?: 0.0) + (if (defFormation == BattleFormation.WEDGE) 0.20 else 0.0)
        val defDefMod = 1.0 + (if (defFormation == BattleFormation.PHALANX) 0.25 else 0.0)
        val rawDefShips = defFleet?.ships.orEmpty().mapNotNull { ship ->
            defEmp?.let { combatHull(ship.designId, it) }?.let { ship to it }
        }
        rawDefShips.take(3).forEachIndexed { idx, (fs, hullDef) ->
            val custom = defEmp?.customDesigns?.firstOrNull { it.id == fs.designId }
            val hull = hullDef.id
            val baseAtk = custom?.attack ?: (hullDef.defaultSlots * 6)
            val baseDef = custom?.defense ?: (hullDef.defaultSlots * 4)
            defUnits.add(
                TacticalUnit(
                    id = "def_${idx + 1}",
                    designId = fs.designId,
                    name = "${custom?.name ?: hullDef.name} (${fs.count}x)",
                    empireId = defenderId,
                    hull = hull,
                    x = 7,
                    y = (1 + idx * 2) % 7,
                    hp = custom?.hp ?: hullDef.hp,
                    maxHp = custom?.hp ?: hullDef.hp,
                    shield = 120,
                    maxShield = 30,
                    shieldFacings = spawnShieldFacings(30, facing = 3),
                    facing = 3,
                    attack = (baseAtk * defMod).roundToInt(),
                    defense = (baseDef * defDefMod).roundToInt(),
                    range = if (hull == HullSize.DREADNOUGHT || hull == HullSize.BATTLESHIP) 5 else 4,
                    speed = if (hull == HullSize.SCOUT || hull == HullSize.DESTROYER) 3 else 2
                )
            )
        }
        val hasMissileBase = sys?.planets?.any { it.owner == defenderId && it.buildings.contains(BuildingType.MISSILE_BASE) } == true
        if (hasMissileBase) {
            defUnits.add(TacticalUnit("def_batt", "missile_base", "Orbital Missile Battery", defenderId, HullSize.CRUISER, 8, 2, 130, 130, 45, 45, 12, 40, 28, 5, 0, shieldFacings = List(4) { 45 }, isStarbase = true))
        }

        val nebNote = if (isNebula) " Nebula interference (-15% accuracy) detected!" else ""
        if (defUnits.isEmpty()) {
            return CombatState(
                systemId = systemId,
                attackerEmpireId = attackerId,
                defenderEmpireId = defenderId,
                units = atkUnits,
                log = listOf("Tactical combat initiated (${atkFormation.displayName}).$nebNote", "No defenders in orbit: the system lies open."),
                turn = 1,
                isNebula = isNebula,
                isFinished = true,
                winner = attackerId
            )
        }
        return CombatState(
            systemId = systemId,
            attackerEmpireId = attackerId,
            defenderEmpireId = defenderId,
            units = atkUnits + defUnits,
            log = listOf(
                "Tactical combat initiated (${atkFormation.displayName}).$nebNote",
                "Tap cyan cells to MOVE, or tap enemy hulls to FIRE."
            ),
            turn = 1,
            isNebula = isNebula
        )
    }

    fun moveTacticalUnit(combat: CombatState, unitId: String, targetX: Int, targetY: Int): CombatState {
        if (combat.isFinished) return combat
        val unit = combat.units.firstOrNull { it.id == unitId } ?: return combat
        if (unit.hasMoved || unit.empStunned || unit.speed <= 0) return combat
        if (targetX !in 0..9 || targetY !in 0..6) return combat
        if (combat.units.any { it.x == targetX && it.y == targetY }) return combat

        val dist = max(abs(targetX - unit.x), abs(targetY - unit.y))
        if (dist > unit.speed) return combat

        val newFacing = facingIndexToward(unit.x, unit.y, targetX, targetY)
        val updated = combat.units.map {
            if (it.id == unitId) it.copy(x = targetX, y = targetY, facing = newFacing, hasMoved = true) else it
        }
        return combat.copy(
            units = updated,
            log = combat.log + "${unit.name} maneuvered to ($targetX, $targetY), facing ${facingName(newFacing)}."
        )
    }

    fun activateOverdrive(combat: CombatState, unitId: String): CombatState {
        if (combat.isFinished) return combat
        val unit = combat.units.firstOrNull { it.id == unitId } ?: return combat
        if (unit.overdriveUsed || unit.empStunned) return combat
        val updated = combat.units.map {
            if (it.id == unitId) it.copy(
                overdriveUsed = true,
                speed = it.speed + 2,
                attack = (it.attack * 1.25).roundToInt(),
                shield = facingsOf(it).sum(),
                shieldFacings = facingsOf(it).map { f -> min(shieldCapFor(it, facingsOf(it).indexOf(f)), f + 15) }
            ) else it
        }
        return combat.copy(
            units = updated,
            log = combat.log + "${unit.name} engaged REACTOR OVERDRIVE (+2 SPD, +25% ATK, +15 SHD)!"
        )
    }

    /** Free rotation once per round: repositions the shield arcs. */
    fun rotateTacticalUnit(combat: CombatState, unitId: String, clockwise: Boolean): CombatState {
        if (combat.isFinished) return combat
        val unit = combat.units.firstOrNull { it.id == unitId } ?: return combat
        if (unit.hasRotated || unit.empStunned) return combat
        val newFacing = if (clockwise) (unit.facing + 1) % 4 else (unit.facing + 3) % 4
        val updated = combat.units.map {
            if (it.id == unitId) it.copy(facing = newFacing, hasRotated = true) else it
        }
        return combat.copy(
            units = updated,
            log = combat.log + "${unit.name} turned ${facingName(newFacing)} — shields realigned."
        )
    }

    fun resolveTacticalAttack(combat: CombatState, attackerUnitId: String, targetUnitId: String): CombatState {
        val attacker = combat.units.firstOrNull { it.id == attackerUnitId } ?: return combat
        val defender = combat.units.firstOrNull { it.id == targetUnitId } ?: return combat
        if (attacker.empireId == defender.empireId || attacker.hasActed || attacker.empStunned) return combat

        val dist = max(abs(attacker.x - defender.x), abs(attacker.y - defender.y))
        if (dist > attacker.range) {
            return combat.copy(log = combat.log + "${attacker.name}: Target out of range (Dist $dist > Rng ${attacker.range}). Move closer!")
        }

        if (defender.special == SpecialModule.CLOAKING && Random.nextFloat() < 0.25f) {
            val unitsAfterMiss = combat.units.map { if (it.id == attackerUnitId) it.copy(hasActed = true) else it }
            return combat.copy(
                units = unitsAfterMiss,
                log = combat.log + "${defender.name}'s Phase Cloak evaded ${attacker.name}'s volley!",
                lastBeamFromX = attacker.x,
                lastBeamFromY = attacker.y,
                lastBeamToX = defender.x,
                lastBeamToY = defender.y
            )
        }

        val bonusMod = if (attacker.special == SpecialModule.PLANETARY_BOMBS) 1.25 else 1.0
        val nebulaMod = if (combat.isNebula) 0.85 else 1.0
        val pdReduction = if (defender.pointDefense > 0) 0.72 else 1.0
        val rawDmg = max(12, (((attacker.attack * bonusMod * nebulaMod) - defender.defense / 3.0) * pdReduction).roundToInt())
        val hitFacing = facingIndexToward(defender.x, defender.y, attacker.x, attacker.y)
        val damaged = absorbFacingDamage(defender, attacker.x, attacker.y, rawDmg)
        val absorbed = min(facingsOf(defender)[hitFacing], rawDmg)
        val hullDmg = rawDmg - absorbed
        val remainingHp = max(0, damaged.hp - hullDmg)
        val stunApplied = attacker.special == SpecialModule.EMP_PULSE

        val updatedUnits = combat.units.mapNotNull { u ->
            when (u.id) {
                targetUnitId -> if (remainingHp > 0) {
                    damaged.copy(hp = remainingHp, empStunned = stunApplied || u.empStunned)
                } else null
                attackerUnitId -> u.copy(hasActed = true)
                else -> u
            }
        }

        val pdTag = if (defender.pointDefense > 0) " [PD Flak]" else ""
        val stunTxt = if (stunApplied && remainingHp > 0) " [EMP STUNNED!]" else ""
        val newLog = combat.log + "T${combat.turn}: ${attacker.name} hits ${defender.name} ($absorbed SHD ${facingName(hitFacing)}, $hullDmg HP)$pdTag$stunTxt."
        val attackersLeft = updatedUnits.any { it.empireId == combat.attackerEmpireId }
        val defendersLeft = updatedUnits.any { it.empireId == combat.defenderEmpireId }

        val winner = when {
            !defendersLeft -> combat.attackerEmpireId
            !attackersLeft -> combat.defenderEmpireId
            else -> null
        }

        return combat.copy(
            units = updatedUnits,
            log = newLog,
            isFinished = winner != null,
            winner = winner,
            lastBeamFromX = attacker.x,
            lastBeamFromY = attacker.y,
            lastBeamToX = defender.x,
            lastBeamToY = defender.y,
            lastActionType = if (stunApplied) "EMP" else "BEAM"
        )
    }

    /** Ends the player's battle turn: every unit of the opposing side then moves and fires once. */
    fun endTacticalTurn(combat: CombatState, playerEmpireId: String): CombatState {
        if (combat.isFinished) return combat
        // The side the player fights on acts by hand; the other side is run from here, whichever it is.
        val playerIsAttacker = playerEmpireId == combat.attackerEmpireId
        val aiSide = if (playerIsAttacker) combat.defenderEmpireId else combat.attackerEmpireId
        val playerSide = if (playerIsAttacker) combat.attackerEmpireId else combat.defenderEmpireId
        var units = combat.units.map { u ->
            val regenHp = if (u.special == SpecialModule.REPAIR_BOTS) min(u.maxHp, u.hp + 18) else u.hp
            regenFacings(u).copy(hp = regenHp, hasActed = false, hasMoved = false, hasRotated = false, empStunned = false)
        }.toMutableList()
        val newLogs = combat.log.toMutableList()

        val enemies = units.filter { it.empireId == aiSide }
        for (enemy in enemies) {
            val targets = units.filter { it.empireId == playerSide }
            if (targets.isEmpty()) break
            val target = targets.minByOrNull { max(abs(it.x - enemy.x), abs(it.y - enemy.y)) } ?: break
            var currentEnemy = units.firstOrNull { it.id == enemy.id } ?: continue
            var dist = max(abs(target.x - currentEnemy.x), abs(target.y - currentEnemy.y))

            if (dist > currentEnemy.range && currentEnemy.speed > 0) {
                val dx = (target.x - currentEnemy.x).coerceIn(-currentEnemy.speed, currentEnemy.speed)
                val dy = (target.y - currentEnemy.y).coerceIn(-currentEnemy.speed, currentEnemy.speed)
                val nx = (currentEnemy.x + dx).coerceIn(0, 9)
                val ny = (currentEnemy.y + dy).coerceIn(0, 6)
                if (units.none { it.x == nx && it.y == ny }) {
                    currentEnemy = currentEnemy.copy(x = nx, y = ny, facing = facingIndexToward(currentEnemy.x, currentEnemy.y, nx, ny))
                    units = units.map { if (it.id == currentEnemy.id) currentEnemy else it }.toMutableList()
                    dist = max(abs(target.x - currentEnemy.x), abs(target.y - currentEnemy.y))
                }
            }

            if (dist <= currentEnemy.range) {
                val pdMult = if (target.pointDefense > 0) 0.72 else 1.0
                val rawDmg = max(10, ((currentEnemy.attack - target.defense / 3) * pdMult).roundToInt())
                val hitFacing = facingIndexToward(target.x, target.y, currentEnemy.x, currentEnemy.y)
                val damaged = absorbFacingDamage(target, currentEnemy.x, currentEnemy.y, rawDmg)
                val absorbed = min(facingsOf(target)[hitFacing], rawDmg)
                val hullDmg = rawDmg - absorbed
                val nextHp = max(0, damaged.hp - hullDmg)
                units = units.mapNotNull { u ->
                    if (u.id == target.id) {
                        if (nextHp > 0) damaged.copy(hp = nextHp) else null
                    } else u
                }.toMutableList()
                newLogs.add("Enemy ${currentEnemy.name} fires on ${target.name} ($absorbed SHD ${facingName(hitFacing)}, $hullDmg HP)!")
            }
        }

        val attackersLeft = units.any { it.empireId == combat.attackerEmpireId }
        val defendersLeft = units.any { it.empireId == combat.defenderEmpireId }
        val winner = when {
            !defendersLeft -> combat.attackerEmpireId
            !attackersLeft -> combat.defenderEmpireId
            else -> null
        }

        return combat.copy(
            units = units,
            log = newLogs,
            turn = combat.turn + 1,
            isFinished = winner != null,
            winner = winner,
            lastBeamFromX = null,
            lastBeamFromY = null,
            lastBeamToX = null,
            lastBeamToY = null
        )
    }

    fun applyOrbitalBombardment(invasion: InvasionState): InvasionState {
        if (invasion.isFinished || !invasion.bombardmentAvailable) return invasion
        val shieldBreak = min(invasion.shieldRemaining, Random.nextInt(30, 50))
        val garrisonKills = Random.nextInt(2, 5)
        val nextDef = max(1, invasion.defenderTroops - garrisonKills)
        return invasion.copy(
            shieldRemaining = invasion.shieldRemaining - shieldBreak,
            defenderTroops = nextDef,
            bombardmentAvailable = false,
            log = invasion.log + "Orbital Bombardment reduced shield by $shieldBreak and eliminated $garrisonKills garrison divisions!"
        )
    }

    fun resolveInvasionRound(invasion: InvasionState): InvasionState {
        if (invasion.isFinished) return invasion
        if (invasion.shieldRemaining > 0) {
            val shieldDmg = when (invasion.tactic) {
                InvasionTactic.BLITZ -> Random.nextInt(25, 42)
                InvasionTactic.SIEGE -> Random.nextInt(18, 28)
                InvasionTactic.STANDARD -> Random.nextInt(20, 35)
            }
            val nextShield = max(0, invasion.shieldRemaining - shieldDmg)
            val loss = if (invasion.tactic == InvasionTactic.SIEGE) 1 else Random.nextInt(1, 3)
            val nextAttacker = max(0, invasion.attackerTroops - loss)
            return invasion.copy(
                shieldRemaining = nextShield,
                attackerTroops = nextAttacker,
                log = invasion.log + "[${invasion.tactic.displayName}] hammered planetary shield ($nextShield left); lost $loss squadrons.",
                isFinished = nextAttacker == 0,
                success = false
            )
        }

        val attackLoss = when (invasion.tactic) {
            InvasionTactic.BLITZ -> Random.nextInt(2, 5)
            InvasionTactic.SIEGE -> Random.nextInt(1, 2)
            InvasionTactic.STANDARD -> Random.nextInt(1, 4)
        }
        val defendLoss = when (invasion.tactic) {
            InvasionTactic.BLITZ -> Random.nextInt(3, 7)
            InvasionTactic.SIEGE -> Random.nextInt(2, 4)
            InvasionTactic.STANDARD -> Random.nextInt(2, 6)
        }

        val newAttacker = max(0, invasion.attackerTroops - attackLoss)
        val newDefender = max(0, invasion.defenderTroops - defendLoss)
        val newLog = invasion.log + "[${invasion.tactic.displayName}] Neutralized $defendLoss garrison troops, lost $attackLoss divisions."

        val finished = newDefender == 0 || newAttacker == 0
        return invasion.copy(
            attackerTroops = newAttacker,
            defenderTroops = newDefender,
            log = newLog,
            isFinished = finished,
            success = newDefender == 0
        )
    }
}
