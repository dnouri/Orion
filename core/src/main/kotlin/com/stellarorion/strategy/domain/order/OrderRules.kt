package com.stellarorion.strategy.domain.order

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.engine.TurnResult
import com.stellarorion.strategy.domain.model.*
import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

@Serializable
enum class Reason {
    UNAVAILABLE, INSUFFICIENT, WRONG_PHASE, STALE, BUSY, LIMIT, CLOSED
}

@Serializable
data class OwnNotice(
    val text: String,
    val achievement: String? = null
)

sealed interface RuleResult {
    data class Accepted(
        val next: GameState,
        val issuerOnly: OwnNotice? = null,
        val localOnlyLogs: List<String> = emptyList()
    ) : RuleResult

    data class Rejected(val reason: Reason) : RuleResult
}

enum class ActivePhase {
    FINISHED, BATTLE, LANDING, EVENT, STRATEGY
}

object OrderRules {
    const val MAX_POLICIES = 3
    const val MAX_BUILD_QUEUE = 5
    const val MAX_CUSTOM_DESIGNS = 32
    const val MAX_HULLS = 256
    internal const val MAX_AI_COUNT = 4
    internal const val MAX_TURN_LIMIT = 80
    private const val STARBASE_COST_BC = 150
    private const val STARBASE_MAX_LEVEL = 3
    private const val MINING_STATION_COST_BC = 100
    private const val TERRAFORM_COST = 220

    fun activeDecision(world: GameState): Pair<ActivePhase, String?> {
        if (world.status != GameStateStatus.PLAYING) return ActivePhase.FINISHED to null
        val combat = world.activeCombat
        if (combat != null) {
            val atkIsHuman = world.empires.firstOrNull { it.id == combat.attackerEmpireId }?.isPlayer == true
            val defIsHuman = world.empires.firstOrNull { it.id == combat.defenderEmpireId }?.isPlayer == true
            val owner = when {
                atkIsHuman -> combat.attackerEmpireId
                defIsHuman -> combat.defenderEmpireId
                else -> combat.attackerEmpireId
            }
            return ActivePhase.BATTLE to owner
        }
        val invasion = world.activeInvasion
        if (invasion != null) return ActivePhase.LANDING to invasion.attackerEmpireId
        if (world.activeEvent != null) return ActivePhase.EVENT to world.playerEmpireId
        return ActivePhase.STRATEGY to world.playerEmpireId
    }

    fun apply(world: GameState, actorEmpireId: String, order: Order): RuleResult {
        val actor = world.empires.firstOrNull { it.id == actorEmpireId && it.isPlayer }
            ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
        val (phase, ownerId) = activeDecision(world)
        if (phase == ActivePhase.FINISHED) return RuleResult.Rejected(Reason.CLOSED)
        if (ownerId != actorEmpireId) return RuleResult.Rejected(Reason.WRONG_PHASE)

        return when (phase) {
            ActivePhase.BATTLE -> {
                if (order !is Order.Battle) RuleResult.Rejected(Reason.WRONG_PHASE)
                else applyBattle(world, actor, order.op)
            }
            ActivePhase.LANDING -> {
                if (order !is Order.Landing) RuleResult.Rejected(Reason.WRONG_PHASE)
                else applyLanding(world, actor, order.op)
            }
            ActivePhase.EVENT -> {
                if (order !is Order.Event) RuleResult.Rejected(Reason.WRONG_PHASE)
                else applyEvent(world, actor, order.event, order.op)
            }
            ActivePhase.STRATEGY -> when (order) {
                is Order.Empire -> applyEmpire(world, actor, order.op)
                is Order.Colony -> applyColony(world, actor, order.id, order.op)
                is Order.System -> applySystem(world, actor, order.id, order.op)
                is Order.AtPlanet -> applyAtPlanet(world, actor, order.id, order.op)
                is Order.Fleet -> applyFleet(world, actor, order.id, order.op)
                is Order.Contact -> applyContact(world, actor, order.other, order.op)
                is Order.Ballot -> applyBallot(world, actor, order.resolution, order.aye)
                Order.EndStrategyTurn -> applyEndStrategyTurn(world)
                is Order.Battle, is Order.Landing, is Order.Event -> RuleResult.Rejected(Reason.WRONG_PHASE)
            }
            ActivePhase.FINISHED -> RuleResult.Rejected(Reason.CLOSED)
        }
    }

    private fun applyEmpire(world: GameState, actor: Empire, op: EmpireOp): RuleResult {
        return when (op) {
        is EmpireOp.Government -> acceptEmpire(
            world,
            actor.copy(government = op.value),
            OwnNotice("Adopted ${op.value.displayName}.")
        )
        is EmpireOp.Policy -> {
            val active = actor.activePolicies
            val next = if (op.on) {
                if (active.contains(op.edict)) active
                else {
                    if (active.size >= MAX_POLICIES) return RuleResult.Rejected(Reason.LIMIT)
                    active + op.edict
                }
            } else {
                active - op.edict
            }
            acceptEmpire(world, actor.copy(activePolicies = next))
        }
        is EmpireOp.Tax -> acceptEmpire(world, actor.copy(taxRate = op.rate.value))
        is EmpireOp.Directive -> acceptEmpire(world, actor.copy(researchDirective = op.value))
        is EmpireOp.Research -> {
            val tech = GameData.TECHNOLOGIES.firstOrNull { it.id == op.tech.value }
                ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
            if (actor.lockedTechIds.contains(tech.id) || actor.researchedTechs.contains(tech.id)) {
                return RuleResult.Rejected(Reason.UNAVAILABLE)
            }
            if (!tech.prereqs.all { actor.researchedTechs.contains(it) }) {
                return RuleResult.Rejected(Reason.UNAVAILABLE)
            }
            val bank = actor.researchPoints
            val priorCursor = world.playerEmpireId
            val scoped = if (priorCursor == actor.id) world else world.copy(playerEmpireId = actor.id)
            val updated = GameEngine.selectResearch(scoped, tech.id)
            val restored = if (updated.playerEmpireId == priorCursor) updated else updated.copy(playerEmpireId = priorCursor)
            val notice = if (bank > 0) "Researching ${tech.name} (+$bank banked RP applied)." else "Now researching ${tech.name}."
            RuleResult.Accepted(restored, OwnNotice(notice))
        }
        is EmpireOp.Recruit -> {
            val candidate = actor.availableLeaders.firstOrNull { it.id == op.candidate.value }
                ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
            if (actor.bc < candidate.hireCostBc) return RuleResult.Rejected(Reason.INSUFFICIENT)
            val autoTarget = when (candidate.role) {
                LeaderRole.ADMIRAL -> world.fleets.firstOrNull { it.empireId == actor.id }?.id
                LeaderRole.GOVERNOR -> world.systems.flatMap { it.planets }.firstOrNull { it.owner == actor.id }?.id
                LeaderRole.SCIENTIST -> "empire_science"
            }
            val hired = candidate.copy(assignedTargetId = autoTarget)
            val updatedEmpires = world.empires.map { emp ->
                if (emp.id != actor.id) emp else emp.copy(
                    bc = emp.bc - candidate.hireCostBc,
                    leaders = emp.leaders + hired,
                    availableLeaders = emp.availableLeaders.filterNot { it.id == candidate.id }
                )
            }
            val updatedFleets = if (hired.role == LeaderRole.ADMIRAL && autoTarget != null) {
                world.fleets.map { if (it.id == autoTarget) it.copy(admiralId = hired.id) else it }
            } else world.fleets
            RuleResult.Accepted(
                world.copy(empires = updatedEmpires, fleets = updatedFleets),
                OwnNotice("Recruited ${hired.name} (${hired.role.displayName}).", achievement = "hire_leader")
            )
        }
        is EmpireOp.Market -> {
            val buy = op.side == MarketSide.BUY
            val updated = when (op.resource) {
                Resource.ALLOYS -> if (buy && actor.bc >= 80) actor.copy(bc = actor.bc - 80, alloys = actor.alloys + 40)
                else if (!buy && actor.alloys >= 40) actor.copy(bc = actor.bc + 60, alloys = actor.alloys - 40) else null
                Resource.NEUTRONIUM -> if (buy && actor.bc >= 120) actor.copy(bc = actor.bc - 120, neutronium = actor.neutronium + 10)
                else if (!buy && actor.neutronium >= 10) actor.copy(bc = actor.bc + 90, neutronium = actor.neutronium - 10) else null
                Resource.XENON -> if (buy && actor.bc >= 120) actor.copy(bc = actor.bc - 120, xenon = actor.xenon + 10)
                else if (!buy && actor.xenon >= 10) actor.copy(bc = actor.bc + 90, xenon = actor.xenon - 10) else null
                Resource.ANTIMATTER -> if (buy && actor.bc >= 160) actor.copy(bc = actor.bc - 160, antimatter = actor.antimatter + 5)
                else if (!buy && actor.antimatter >= 5) actor.copy(bc = actor.bc + 120, antimatter = actor.antimatter - 5) else null
            } ?: return RuleResult.Rejected(Reason.INSUFFICIENT)
            acceptEmpire(
                world,
                updated,
                OwnNotice("${if (buy) "Purchased" else "Sold"} ${op.resource.name.lowercase()} on Galactic Market.")
            )
        }
        is EmpireOp.Blueprint -> {
            if (actor.customDesigns.size >= MAX_CUSTOM_DESIGNS) return RuleResult.Rejected(Reason.LIMIT)
            val knownTechs = actor.researchedTechs.map(::TechId).toSet()
            Shipyard.validateReason(op.spec, knownTechs)?.let { return RuleResult.Rejected(it) }
            val quote = Shipyard.quote(op.spec, knownTechs) ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
            val existingIds = actor.customDesigns.map { it.id }.toSet()
            val derivedId = generateUniqueId("design", existingIds)
            val design = ShipDesign(
                id = derivedId,
                empireId = actor.id,
                name = op.spec.name.text,
                hull = op.spec.hull,
                components = op.spec.components.map { it.value },
                attack = quote.attack,
                defense = quote.defense,
                hp = quote.hp,
                speed = quote.speed,
                cost = quote.cost,
                special = quote.special
            )
            acceptEmpire(
                world,
                actor.copy(customDesigns = actor.customDesigns + design),
                OwnNotice("Blueprint '${design.name}' saved to imperial dockyards.")
            )
        }
        }
    }

    private fun applyColony(world: GameState, actor: Empire, planetId: PlanetId, op: ColonyOp): RuleResult {
        val (sys, planet) = findPlanet(world, planetId.value) ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
        if (planet.owner != actor.id) return RuleResult.Rejected(Reason.UNAVAILABLE)

        return when (op) {
            is ColonyOp.Allocate -> {
                val total = (op.food.value + op.industry.value + op.research.value)
                if (total <= 0) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val normFood = ((op.food.value * 100f) / total).toInt().coerceIn(0, 100)
                val normProd = ((op.industry.value * 100f) / total).toInt().coerceIn(0, 100)
                val normRes = (100 - normFood - normProd).coerceIn(0, 100)
                RuleResult.Accepted(
                    replacePlanet(world, planet.copy(foodAlloc = normFood, prodAlloc = normProd, researchAlloc = normRes))
                )
            }
            is ColonyOp.Governor -> RuleResult.Accepted(replacePlanet(world, planet.copy(autoGovernor = op.on)))
            is ColonyOp.Enqueue -> {
                if (planet.currentBuild != null && planet.buildQueue.size >= MAX_BUILD_QUEUE) {
                    return RuleResult.Rejected(Reason.LIMIT)
                }
                val item = resolveProject(sys, planet, actor, op.project)
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (item.type == BuildItemType.SHIP && reservedHulls(world, actor.id) >= MAX_HULLS) {
                    return RuleResult.Rejected(Reason.LIMIT)
                }
                val nextPlanet = if (planet.currentBuild == null) {
                    planet.copy(currentBuild = item)
                } else {
                    planet.copy(buildQueue = planet.buildQueue + item)
                }
                val achievement = when (op.project) {
                    Project.Terraform -> "terraform_world"
                    is Project.Mega -> "megastructure_built"
                    else -> null
                }
                RuleResult.Accepted(
                    replacePlanet(world, nextPlanet),
                    OwnNotice("Queued ${item.itemId} on ${planet.name}.", achievement = achievement)
                )
            }
            ColonyOp.Rush -> {
                val cur = planet.currentBuild ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (cur.progress >= cur.cost) return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (cur.type == BuildItemType.MEGASTRUCTURE && !sys.controlledBy(actor.id)) {
                    return RuleResult.Rejected(Reason.UNAVAILABLE)
                }
                val remaining = (cur.cost - cur.progress).coerceAtLeast(1)
                val bcCost = remaining * 2
                if (actor.bc < bcCost) return RuleResult.Rejected(Reason.INSUFFICIENT)
                val nextState = replacePlanet(world, planet.copy(currentBuild = cur.copy(progress = cur.cost)))
                    .let { s -> s.copy(empires = s.empires.map { if (it.id == actor.id) it.copy(bc = it.bc - bcCost) else it }) }
                RuleResult.Accepted(nextState, OwnNotice("Rush-bought ${cur.itemId} for $bcCost BC!"))
            }
        }
    }

    private fun StarSystem.controlledBy(empireId: String): Boolean =
        planets.any { it.owner == empireId } && planets.none { it.owner != null && it.owner != empireId }

    private fun reservedHulls(world: GameState, empireId: String): Int {
        val built = world.fleets.filter { it.empireId == empireId }.sumOf { f -> f.ships.sumOf { it.count } }
        val pending = world.systems.sumOf { system ->
            system.planets.filter { it.owner == empireId }.sumOf { planet ->
                (listOfNotNull(planet.currentBuild) + planet.buildQueue).count { it.type == BuildItemType.SHIP }
            }
        }
        return built + pending
    }

    private fun resolveProject(sys: StarSystem, planet: Planet, actor: Empire, project: Project): BuildQueueItem? {
        return when (project) {
            is Project.Building -> {
                val def = GameData.BUILDINGS[project.type] ?: return null
                val req = def.requiredTechId
                if (req != null && !actor.researchedTechs.contains(req)) return null
                if (planet.buildings.contains(project.type)) return null
                val alreadyQueued = (listOfNotNull(planet.currentBuild) + planet.buildQueue)
                    .any { it.type == BuildItemType.BUILDING && it.itemId == project.type.name }
                if (alreadyQueued) return null
                BuildQueueItem(BuildItemType.BUILDING, project.type.name, 0, def.cost)
            }
            is Project.Hull -> {
                val def = GameData.SHIP_HULLS[project.hull] ?: return null
                val req = def.requiredTechId
                if (req != null && !actor.researchedTechs.contains(req)) return null
                BuildQueueItem(BuildItemType.SHIP, project.hull.name.lowercase(), 0, def.cost)
            }
            is Project.Blueprint -> {
                val design = actor.customDesigns.firstOrNull { it.id == project.myDesign.value } ?: return null
                BuildQueueItem(BuildItemType.SHIP, design.name, 0, design.cost, designId = design.id)
            }
            Project.Terraform -> {
                if (planet.type == PlanetType.GAIA || "planet_3" !in actor.researchedTechs) return null
                BuildQueueItem(BuildItemType.TERRAFORM, "Planetary Terraforming", 0, TERRAFORM_COST)
            }
            is Project.Mega -> {
                if ("mega_1" !in actor.researchedTechs || !sys.controlledBy(actor.id) || sys.megastructure != null) return null
                val reserved = sys.planets.any { p ->
                    p.currentBuild?.type == BuildItemType.MEGASTRUCTURE || p.buildQueue.any { it.type == BuildItemType.MEGASTRUCTURE }
                }
                if (reserved) return null
                BuildQueueItem(BuildItemType.MEGASTRUCTURE, project.type.name, 0, project.type.cost)
            }
        }
    }

    private fun applySystem(world: GameState, actor: Empire, beaconId: BeaconId, op: SystemOp): RuleResult {
        val sys = world.systems.firstOrNull { it.id == beaconId.value }
            ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
        val hasColony = sys.planets.any { it.owner == actor.id }
        val hasStationaryFleet = world.fleets.any {
            it.empireId == actor.id && it.originSystemId == sys.id && it.targetSystemId == null
        }

        return when (op) {
            SystemOp.SCAN -> {
                if (!hasColony && !hasStationaryFleet) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val anomaly = sys.anomaly ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (sys.anomalyScannedBy.contains(actor.id)) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val nextActor = when (anomaly) {
                    AnomalyType.PRECURSOR_RUINS -> {
                        val tid = actor.currentTechId
                        val map = actor.techProgress.toMutableMap()
                        if (tid != null) map[tid] = (map[tid] ?: 0) + 180
                        actor.copy(bc = actor.bc + 100, techProgress = map)
                    }
                    AnomalyType.ANCIENT_SHIPYARD -> actor.copy(alloys = actor.alloys + 80, neutronium = actor.neutronium + 10)
                    AnomalyType.XENON_CRYSTAL_VEIN -> actor.copy(xenon = actor.xenon + 15)
                    AnomalyType.SUBSPACE_RIFT -> actor.copy(antimatter = actor.antimatter + 10)
                    AnomalyType.PIRATE_CACHE -> actor.copy(bc = actor.bc + 250)
                }
                val nextSystems = world.systems.map {
                    if (it.id == sys.id) it.copy(
                        anomalyScannedBy = it.anomalyScannedBy + actor.id,
                        exploredBy = (it.exploredBy + actor.id).distinct()
                    ) else it
                }
                val nextEmpires = world.empires.map { if (it.id == actor.id) nextActor else it }
                RuleResult.Accepted(
                    world.copy(empires = nextEmpires, systems = nextSystems),
                    OwnNotice("Anomaly scanned: ${anomaly.rewardDesc}"),
                    listOf("Scanned ${anomaly.title} in ${sys.name}: ${anomaly.rewardDesc}.")
                )
            }
            SystemOp.MINE -> {
                if (!hasColony && !hasStationaryFleet) return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (!sys.hasAsteroidBelt || sys.miningStationOwner != null) return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (actor.bc < MINING_STATION_COST_BC) return RuleResult.Rejected(Reason.INSUFFICIENT)
                val nextSystems = world.systems.map { if (it.id == sys.id) it.copy(miningStationOwner = actor.id) else it }
                val nextEmpires = world.empires.map { if (it.id == actor.id) it.copy(bc = it.bc - MINING_STATION_COST_BC) else it }
                RuleResult.Accepted(
                    world.copy(empires = nextEmpires, systems = nextSystems),
                    OwnNotice("Asteroid Mining Rig operational (+10 Alloys, +12 BC/turn).")
                )
            }
            SystemOp.STARBASE -> {
                if (!sys.controlledBy(actor.id)) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val curSb = sys.starbase
                if (curSb != null && curSb.level >= STARBASE_MAX_LEVEL) return RuleResult.Rejected(Reason.LIMIT)
                if (actor.bc < STARBASE_COST_BC) return RuleResult.Rejected(Reason.INSUFFICIENT)
                val nextSb = if (curSb == null) {
                    Starbase("sb_${UUID.randomUUID().toString().take(8)}", sys.id, "${sys.name} Starbase", 1, 100, 40)
                } else {
                    curSb.copy(
                        level = min(STARBASE_MAX_LEVEL, curSb.level + 1),
                        shieldStrength = curSb.shieldStrength + 100,
                        weaponPower = curSb.weaponPower + 50
                    )
                }
                val nextSystems = world.systems.map { if (it.id == sys.id) it.copy(starbase = nextSb) else it }
                val nextEmpires = world.empires.map { if (it.id == actor.id) it.copy(bc = it.bc - STARBASE_COST_BC) else it }
                RuleResult.Accepted(
                    world.copy(empires = nextEmpires, systems = nextSystems),
                    OwnNotice("Starbase constructed/upgraded at ${sys.name}.", achievement = "first_starbase"),
                    listOf("Starbase constructed/upgraded at ${sys.name}.")
                )
            }
            SystemOp.MERGE -> {
                val playerFleetsHere = world.fleets.filter {
                    it.empireId == actor.id && it.originSystemId == sys.id && it.targetSystemId == null
                }
                if (playerFleetsHere.size < 2) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val combined = linkedMapOf<String, Int>()
                val maxVet = linkedMapOf<String, Int>()
                val maxXp = linkedMapOf<String, Int>()
                for (f in playerFleetsHere) {
                    for (s in f.ships) {
                        combined[s.designId] = (combined[s.designId] ?: 0) + s.count
                        maxVet[s.designId] = max(maxVet[s.designId] ?: 0, s.vetLevel)
                        maxXp[s.designId] = max(maxXp[s.designId] ?: 0, s.xp)
                    }
                }
                val master = playerFleetsHere.first().copy(
                    ships = combined.entries.map { (designId, count) ->
                        FleetShip(designId, count, xp = maxXp[designId] ?: 0, vetLevel = maxVet[designId] ?: 0)
                    }
                )
                val mergedIds = playerFleetsHere.drop(1).map { it.id }.toSet()
                val nextFleets = world.fleets.filterNot { mergedIds.contains(it.id) }.map { if (it.id == master.id) master else it }
                RuleResult.Accepted(
                    world.copy(fleets = nextFleets),
                    OwnNotice("Merged ${playerFleetsHere.size} task forces in ${sys.name}.")
                )
            }
        }
    }

    private fun applyAtPlanet(world: GameState, actor: Empire, planetId: PlanetId, op: OrbitOp): RuleResult {
        val (sys, planet) = findPlanet(world, planetId.value) ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
        val orbiting = world.fleets.filter {
            it.empireId == actor.id && it.originSystemId == sys.id && it.targetSystemId == null
        }

        return when (op) {
            OrbitOp.SETTLE -> {
                if (planet.owner != null) return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (sys.guardian != null && !sys.guardian.defeated) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val carrier = orbiting.firstOrNull { f ->
                    f.ships.any { GameEngine.hullOf(it.designId, actor.customDesigns) == HullSize.COLONY_SHIP && it.count > 0 }
                } ?: return RuleResult.Rejected(Reason.UNAVAILABLE)

                val nextSystems = world.systems.map { s ->
                    if (s.id != sys.id) s
                    else s.copy(
                        exploredBy = (s.exploredBy + actor.id).distinct(),
                        planets = s.planets.map { p ->
                            if (p.id != planet.id) p else p.copy(
                                owner = actor.id,
                                pops = listOf(
                                    PopUnit("pop_${UUID.randomUUID().toString().take(8)}", actor.race, PopJob.WORKER, 85),
                                    PopUnit("pop_${UUID.randomUUID().toString().take(8)}", actor.race, PopJob.SCIENTIST, 85)
                                )
                            )
                        }
                    )
                }
                var consumed = false
                val nextFleets = world.fleets.mapNotNull { f ->
                    if (f.id != carrier.id) return@mapNotNull f
                    val ships = f.ships.mapNotNull { s ->
                        if (!consumed && GameEngine.hullOf(s.designId, actor.customDesigns) == HullSize.COLONY_SHIP && s.count > 0) {
                            consumed = true
                            if (s.count > 1) s.copy(count = s.count - 1) else null
                        } else s
                    }
                    if (ships.isEmpty()) null else f.copy(ships = ships)
                }
                RuleResult.Accepted(
                    world.copy(systems = nextSystems, fleets = nextFleets),
                    OwnNotice("Colony established in ${sys.name}.", achievement = "first_colony"),
                    listOf("Colonized ${planet.name} in ${sys.name}.")
                )
            }
            OrbitOp.ENGAGE -> {
                val defenderId = planet.owner ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (defenderId == actor.id) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val defender = world.empires.firstOrNull { it.id == defenderId }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                val hasEscort = orbiting.any { combatWarshipStrength(it, actor.customDesigns) > 0 }
                if (!hasEscort) return RuleResult.Rejected(Reason.UNAVAILABLE)

                val warWorld = if (GameEngine.isAtWar(actor, defender)) world
                else updateDiplomacy(world, actor.id, defenderId, DiplomaticStatus.WAR, -100)
                val combatWorld = warWorld.copy(
                    fleets = warWorld.fleets.mapNotNull { fleet ->
                        val designs = warWorld.empires.firstOrNull { it.id == fleet.empireId }?.customDesigns.orEmpty()
                        val warships = fleet.ships.filter { combatHull(it.designId, designs) != null }
                        if (warships.isEmpty()) null else fleet.copy(ships = warships)
                    }
                )
                val combat = GameEngine.createCombatState(sys.id, actor.id, defenderId, combatWorld)
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(
                    warWorld.copy(activeCombat = combat),
                    OwnNotice("Orbital battle engaged at ${sys.name}.", achievement = "first_battle")
                )
            }
            OrbitOp.LAND -> {
                val defenderId = planet.owner ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (defenderId == actor.id) return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (world.empires.none { it.id == defenderId }) return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (sys.guardian != null && !sys.guardian.defeated) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val transports = orbiting.sumOf { GameEngine.transportCount(it, actor.customDesigns) }
                if (transports <= 0) return RuleResult.Rejected(Reason.UNAVAILABLE)

                val shieldStrength = planet.buildings.sumOf { GameData.BUILDINGS[it]?.outputBonus?.shield ?: 0 }
                val invasion = InvasionState(
                    systemId = sys.id,
                    planetId = planet.id,
                    attackerEmpireId = actor.id,
                    defenderEmpireId = defenderId,
                    attackerTroops = transports * GameData.TROOPS_PER_TRANSPORT,
                    defenderTroops = GameEngine.garrisonTroops(planet),
                    shieldRemaining = shieldStrength,
                    bombardmentAvailable = orbiting.any { combatWarshipStrength(it, actor.customDesigns) > 0 },
                    transportsCommitted = transports,
                    log = listOf("Planetary ground invasion commenced!")
                )
                RuleResult.Accepted(
                    world.copy(activeInvasion = invasion),
                    OwnNotice("Ground invasion launched against ${planet.name}.")
                )
            }
        }
    }

    private fun applyFleet(world: GameState, actor: Empire, fleetId: FleetId, op: FleetOp): RuleResult {
        val fleet = world.fleets.firstOrNull { it.id == fleetId.value }
            ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
        if (fleet.empireId != actor.id) return RuleResult.Rejected(Reason.UNAVAILABLE)

        return when (op) {
            is FleetOp.Send -> {
                val dest = world.systems.firstOrNull { it.id == op.destination.value }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (fleet.targetSystemId == dest.id || (fleet.targetSystemId == null && fleet.originSystemId == dest.id)) {
                    return RuleResult.Rejected(Reason.UNAVAILABLE)
                }
                val origin = world.systems.firstOrNull { it.id == fleet.originSystemId }
                val isWormhole = origin?.wormholeTargetId == dest.id
                val dist = hypot(dest.x - fleet.x, dest.y - fleet.y)
                val travelTurns = if (isWormhole) 1 else GameEngine.travelTurns(dist, actor)
                val nextFleet = fleet.copy(
                    targetSystemId = dest.id,
                    progress = 0,
                    currentTurn = 0,
                    totalTurns = travelTurns,
                    autoExplore = false
                )
                val routeSurveyed = origin != null && actor.id in origin.exploredBy && actor.id in dest.exploredBy
                val notice = if (routeSurveyed) {
                    "Fleet dispatched. Turns to arrival: $travelTurns."
                } else {
                    "Fleet dispatched. Arrival time uncertain until the destination is surveyed."
                }
                RuleResult.Accepted(replaceFleet(world, nextFleet), OwnNotice(notice))
            }
            is FleetOp.Formation -> RuleResult.Accepted(
                replaceFleet(world, fleet.copy(formation = op.value)),
                OwnNotice("Formation set: ${op.value.displayName}")
            )
            is FleetOp.Explore -> RuleResult.Accepted(replaceFleet(world, fleet.copy(autoExplore = op.on)))
        }
    }

    private fun applyContact(world: GameState, actor: Empire, otherId: EmpireId, op: ForeignOp): RuleResult {
        if (otherId.value == actor.id) return RuleResult.Rejected(Reason.UNAVAILABLE)
        val target = world.empires.firstOrNull { it.id == otherId.value }
            ?: return RuleResult.Rejected(Reason.UNAVAILABLE)

        return when (op) {
            is ForeignOp.Treaty -> applyTreaty(world, actor, target, op.intent)
            is ForeignOp.Spy -> {
                if (actor.espionagePoints < op.mission.costEp) return RuleResult.Rejected(Reason.INSUFFICIENT)
                val successChance = (0.70 + actor.bonuses.espionageBonus).coerceIn(0.3, 0.95)
                val success = Random.nextDouble() < successChance

                var updatedEmpires = world.empires.map { emp ->
                    if (emp.id != actor.id) emp else emp.copy(espionagePoints = emp.espionagePoints - op.mission.costEp)
                }
                var updatedSystems = world.systems
                val notice: OwnNotice
                if (success) {
                    when (op.mission) {
                        EspionageMission.STEAL_TECH -> {
                            updatedEmpires = updatedEmpires.map { emp ->
                                if (emp.id != actor.id) emp else {
                                    val tid = emp.currentTechId
                                    val map = emp.techProgress.toMutableMap()
                                    if (tid != null) map[tid] = (map[tid] ?: 0) + 120
                                    emp.copy(techProgress = map)
                                }
                            }
                        }
                        EspionageMission.SABOTAGE_INDUSTRY -> {
                            updatedSystems = updatedSystems.map { sys ->
                                sys.copy(planets = sys.planets.map { p ->
                                    val cur = p.currentBuild
                                    if (p.owner == target.id && cur != null) {
                                        p.copy(currentBuild = cur.copy(progress = max(0, cur.progress - 60)))
                                    } else p
                                })
                            }
                        }
                        EspionageMission.INCITE_UNREST -> {
                            updatedSystems = updatedSystems.map { sys ->
                                sys.copy(planets = sys.planets.map { p ->
                                    if (p.owner == target.id) p.copy(morale = max(20, p.morale - 25)) else p
                                })
                            }
                        }
                        EspionageMission.STEAL_MAPS -> {
                            updatedSystems = updatedSystems.map { sys ->
                                if (sys.exploredBy.contains(target.id) && !sys.exploredBy.contains(actor.id)) {
                                    sys.copy(exploredBy = sys.exploredBy + actor.id)
                                } else sys
                            }
                        }
                    }
                    notice = OwnNotice("Espionage success: ${op.mission.title} against ${target.name}!", achievement = "espionage_op")
                } else {
                    updatedEmpires = updatedEmpires.map { emp ->
                        if (emp.id == target.id) {
                            emp.copy(relations = emp.relations + (actor.id to ((emp.relations[actor.id] ?: 0) - 15)))
                        } else emp
                    }
                    notice = OwnNotice("Agent compromised! ${op.mission.title} failed (-15 relations).")
                }
                RuleResult.Accepted(world.copy(empires = updatedEmpires, systems = updatedSystems), notice)
            }
        }
    }

    private fun applyTreaty(world: GameState, actor: Empire, target: Empire, intent: TreatyIntent): RuleResult {
        val status = actor.status[target.id] ?: DiplomaticStatus.PEACE
        val relation = actor.relations[target.id] ?: 50
        return when (intent) {
            TreatyIntent.DECLARE_WAR -> {
                if (GameEngine.isAtWar(actor, target)) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(
                    updateDiplomacy(world, actor.id, target.id, DiplomaticStatus.WAR, -100),
                    OwnNotice("War declared against ${target.name}.")
                )
            }
            TreatyIntent.PROPOSE_PEACE -> {
                if (!GameEngine.isAtWar(actor, target)) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val aiStrength = GameEngine.empireWarshipStrength(world.fleets, target.id)
                val ownStrength = GameEngine.empireWarshipStrength(world.fleets, actor.id)
                if (!target.isPlayer && aiStrength >= ownStrength * 1.25 && Random.nextFloat() >= 0.3f) {
                    return RuleResult.Accepted(
                        world,
                        OwnNotice("${target.name} rejects peace: their fleets hold the upper hand.")
                    )
                }
                RuleResult.Accepted(
                    updateDiplomacy(world, actor.id, target.id, DiplomaticStatus.PEACE, 35),
                    OwnNotice("Peace treaty signed with ${target.name}.")
                )
            }
            TreatyIntent.ALLY -> {
                if (status == DiplomaticStatus.ALLIANCE || GameEngine.isAtWar(actor, target)) {
                    return RuleResult.Rejected(Reason.UNAVAILABLE)
                }
                if (!target.isPlayer && relation < 55) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(
                    updateDiplomacy(world, actor.id, target.id, DiplomaticStatus.ALLIANCE, max(relation, 85)),
                    OwnNotice("Grand Alliance formed with ${target.name}.")
                )
            }
            TreatyIntent.NON_AGGRESSION -> {
                if (status == DiplomaticStatus.NON_AGGRESSION || status == DiplomaticStatus.ALLIANCE || GameEngine.isAtWar(actor, target)) {
                    return RuleResult.Rejected(Reason.UNAVAILABLE)
                }
                if (!target.isPlayer && relation < 30) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(
                    updateDiplomacy(world, actor.id, target.id, DiplomaticStatus.NON_AGGRESSION, max(relation, 45)),
                    OwnNotice("Non-Aggression Pact signed with ${target.name}.")
                )
            }
            TreatyIntent.TRADE -> {
                if (actor.tradeRoutes.any { it.partnerEmpireId == target.id } || GameEngine.isAtWar(actor, target)) {
                    return RuleResult.Rejected(Reason.UNAVAILABLE)
                }
                if (!target.isPlayer && relation < 25) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(signTradeTreaty(world, actor, target), OwnNotice("Trade pact signed with ${target.name} (+35 BC/turn)."))
            }
            TreatyIntent.RESEARCH_PACT -> {
                if (actor.researchPactPartners.contains(target.id) || GameEngine.isAtWar(actor, target)) {
                    return RuleResult.Rejected(Reason.UNAVAILABLE)
                }
                if (!target.isPlayer && relation < 40) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(signResearchPact(world, actor, target), OwnNotice("Research pact signed with ${target.name} (+8% RP)."))
            }
            TreatyIntent.BREAK_TREATY -> {
                val hadTreaties = actor.tradeRoutes.any { it.partnerEmpireId == target.id } ||
                    actor.researchPactPartners.contains(target.id) ||
                    status in setOf(DiplomaticStatus.NON_AGGRESSION, DiplomaticStatus.ALLIANCE)
                if (!hadTreaties) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val wasAllied = status == DiplomaticStatus.ALLIANCE
                val updatedEmpires = world.empires.map { emp ->
                    when (emp.id) {
                        actor.id -> emp.copy(
                            tradeRoutes = emp.tradeRoutes.filterNot { it.partnerEmpireId == target.id },
                            researchPactPartners = emp.researchPactPartners - target.id,
                            status = emp.status + (target.id to if (wasAllied) DiplomaticStatus.WAR else DiplomaticStatus.PEACE),
                            relations = emp.relations + (target.id to ((emp.relations[target.id] ?: 50) - 50).coerceIn(0, 100))
                        )
                        target.id -> emp.copy(
                            tradeRoutes = emp.tradeRoutes.filterNot { it.partnerEmpireId == actor.id },
                            researchPactPartners = emp.researchPactPartners - actor.id,
                            status = emp.status + (actor.id to if (wasAllied) DiplomaticStatus.WAR else DiplomaticStatus.PEACE),
                            relations = emp.relations + (actor.id to 0)
                        )
                        else -> emp.copy(
                            relations = emp.relations + (actor.id to ((emp.relations[actor.id] ?: 50) - 12).coerceIn(0, 100))
                        )
                    }
                }
                RuleResult.Accepted(
                    world.copy(empires = updatedEmpires),
                    OwnNotice("Treaties with ${target.name} broken${if (wasAllied) " — war!" else ""}.")
                )
            }
            TreatyIntent.ACCEPT_PROPOSAL, TreatyIntent.DECLINE_PROPOSAL -> {
                val proposal = world.pendingProposal ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (proposal.fromEmpireId != target.id || proposal.targetEmpireId != actor.id) {
                    return RuleResult.Rejected(Reason.UNAVAILABLE)
                }
                val cleared = world.copy(pendingProposal = null)
                if (intent == TreatyIntent.DECLINE_PROPOSAL) {
                    val next = updateDiplomacy(cleared, actor.id, target.id, status, relation - 8)
                    return RuleResult.Accepted(next, OwnNotice("${target.name} notes your refusal."))
                }
                val mapped = when (proposal.kind) {
                    TreatyKind.TRADE -> TreatyIntent.TRADE
                    TreatyKind.RESEARCH -> TreatyIntent.RESEARCH_PACT
                    TreatyKind.NON_AGGRESSION -> TreatyIntent.NON_AGGRESSION
                    TreatyKind.ALLIANCE -> TreatyIntent.ALLY
                }
                applyTreaty(cleared, actor, target, mapped)
            }
        }
    }

    private fun signTradeTreaty(world: GameState, actor: Empire, target: Empire): GameState {
        val routeId = "tr_${UUID.randomUUID().toString().take(8)}"
        val updated = world.empires.map { emp ->
            when (emp.id) {
                actor.id -> emp.copy(
                    tradeRoutes = emp.tradeRoutes + TradeRoute(routeId, emp.id, target.id, 35),
                    relations = emp.relations + (target.id to max(actor.relations[target.id] ?: 50, 40))
                )
                target.id -> emp.copy(
                    tradeRoutes = emp.tradeRoutes + TradeRoute(routeId, emp.id, actor.id, 35),
                    relations = emp.relations + (actor.id to max(target.relations[actor.id] ?: 50, 40))
                )
                else -> emp
            }
        }
        return world.copy(empires = updated)
    }

    private fun signResearchPact(world: GameState, actor: Empire, target: Empire): GameState {
        val updated = world.empires.map { emp ->
            when (emp.id) {
                actor.id -> emp.copy(
                    researchPactPartners = emp.researchPactPartners + target.id,
                    relations = emp.relations + (target.id to max(actor.relations[target.id] ?: 50, 50))
                )
                target.id -> emp.copy(
                    researchPactPartners = emp.researchPactPartners + actor.id,
                    relations = emp.relations + (actor.id to max(target.relations[actor.id] ?: 50, 50))
                )
                else -> emp
            }
        }
        return world.copy(empires = updated)
    }

    private fun applyBallot(world: GameState, actor: Empire, resolutionId: ResolutionId, aye: Boolean): RuleResult {
        val res = world.senate.activeResolution ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
        if (res.id != resolutionId.value) return RuleResult.Rejected(Reason.UNAVAILABLE)

        val president = world.senate.presidentEmpireId
        val topMilitaryId = world.empires.maxByOrNull { GameEngine.empireWarshipStrength(world.fleets, it.id) }?.id

        var votesFor = res.votesFor
        var votesAgainst = res.votesAgainst
        val myWeight = GameEngine.senateVoteWeight(actor, world.systems, president)
        if (aye) votesFor += myWeight else votesAgainst += myWeight

        world.empires.filter { it.id != actor.id }.forEach { other ->
            val weight = GameEngine.senateVoteWeight(other, world.systems, president)
            val atWar = GameEngine.isAtWar(other, actor) || world.empires.any { it.id != other.id && GameEngine.isAtWar(other, it) }
            if (GameEngine.aiSenateVote(res.effectCode, atWar, other.id == topMilitaryId)) {
                votesFor += weight
            } else {
                votesAgainst += weight
            }
        }

        val passed = votesFor > votesAgainst
        val nextLaws = if (passed) (world.senate.enactedLaws + res.effectCode).distinct() else world.senate.enactedLaws
        var nextState = world.copy(
            senate = world.senate.copy(activeResolution = null, enactedLaws = nextLaws)
        )
        if (passed && res.effectCode == "res_peace_summit") {
            nextState = GameEngine.enactPeaceSummit(nextState)
        }
        val outcome = if (passed) "passed" else "rejected"
        return RuleResult.Accepted(
            nextState,
            OwnNotice("Senate $outcome '${res.title}' ($votesFor-$votesAgainst).", achievement = "senate_vote")
        )
    }

    private fun applyBattle(world: GameState, actor: Empire, op: BattleOp): RuleResult {
        val combat = world.activeCombat ?: return RuleResult.Rejected(Reason.WRONG_PHASE)
        return when (op) {
            is BattleOp.Move -> {
                if (combat.isFinished) return RuleResult.Rejected(Reason.WRONG_PHASE)
                val unit = combat.units.firstOrNull { it.id == op.own.value && it.empireId == actor.id }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (unit.hasMoved || unit.empStunned || unit.speed <= 0) return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (combat.units.any { it.x == op.to.x && it.y == op.to.y }) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val dist = max(kotlin.math.abs(op.to.x - unit.x), kotlin.math.abs(op.to.y - unit.y))
                if (dist > unit.speed) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val next = GameEngine.moveTacticalUnit(combat, unit.id, op.to.x, op.to.y)
                RuleResult.Accepted(world.copy(activeCombat = next))
            }
            is BattleOp.Boost -> {
                if (combat.isFinished) return RuleResult.Rejected(Reason.WRONG_PHASE)
                val unit = combat.units.firstOrNull { it.id == op.own.value && it.empireId == actor.id }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (unit.overdriveUsed || unit.empStunned) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(world.copy(activeCombat = GameEngine.activateOverdrive(combat, unit.id)))
            }
            is BattleOp.Rotate -> {
                if (combat.isFinished) return RuleResult.Rejected(Reason.WRONG_PHASE)
                val unit = combat.units.firstOrNull { it.id == op.own.value && it.empireId == actor.id }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (unit.hasRotated || unit.empStunned) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(world.copy(activeCombat = GameEngine.rotateTacticalUnit(combat, unit.id, op.clockwise)))
            }
            is BattleOp.Fire -> {
                if (combat.isFinished) return RuleResult.Rejected(Reason.WRONG_PHASE)
                val own = combat.units.firstOrNull { it.id == op.own.value && it.empireId == actor.id }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                val target = combat.units.firstOrNull { it.id == op.target.value && it.empireId != actor.id }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                if (own.hasActed || own.empStunned) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val dist = max(kotlin.math.abs(own.x - target.x), kotlin.math.abs(own.y - target.y))
                if (dist > own.range) return RuleResult.Rejected(Reason.UNAVAILABLE)
                val next = GameEngine.resolveTacticalAttack(combat, own.id, target.id)
                RuleResult.Accepted(world.copy(activeCombat = next))
            }
            BattleOp.EndRound -> {
                if (combat.isFinished) return RuleResult.Rejected(Reason.WRONG_PHASE)
                val next = GameEngine.endTacticalTurn(combat, actor.id)
                RuleResult.Accepted(world.copy(activeCombat = next))
            }
            BattleOp.Close -> {
                if (combat.winner != null) {
                    val loserId = if (combat.winner == combat.attackerEmpireId) combat.defenderEmpireId else combat.attackerEmpireId
                    val nextFleets = world.fleets.filterNot { f ->
                        f.empireId == loserId && f.originSystemId == combat.systemId && f.targetSystemId == null
                    }.map { f ->
                        if (f.empireId == combat.winner && f.originSystemId == combat.systemId) {
                            f.copy(ships = f.ships.map { it.copy(xp = it.xp + 30, vetLevel = min(3, (it.xp + 30) / 30)) })
                        } else f
                    }
                    RuleResult.Accepted(world.copy(fleets = nextFleets, activeCombat = null), OwnNotice("Orbital battle concluded."))
                } else {
                    RuleResult.Accepted(world.copy(activeCombat = null), OwnNotice("Fleet withdrew from orbital battle."))
                }
            }
        }
    }

    private fun applyLanding(world: GameState, actor: Empire, op: LandingOp): RuleResult {
        val inv = world.activeInvasion ?: return RuleResult.Rejected(Reason.WRONG_PHASE)
        return when (op) {
            is LandingOp.Tactic -> {
                if (inv.isFinished) return RuleResult.Rejected(Reason.WRONG_PHASE)
                RuleResult.Accepted(world.copy(activeInvasion = inv.copy(tactic = op.value)))
            }
            LandingOp.Bombard -> {
                if (inv.isFinished || !inv.bombardmentAvailable) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(world.copy(activeInvasion = GameEngine.applyOrbitalBombardment(inv)))
            }
            LandingOp.Wave -> {
                if (inv.isFinished) return RuleResult.Rejected(Reason.WRONG_PHASE)
                RuleResult.Accepted(world.copy(activeInvasion = GameEngine.resolveInvasionRound(inv)))
            }
            LandingOp.Close -> {
                var remaining = inv.transportsCommitted
                val nextFleets = world.fleets.mapNotNull { f ->
                    if (remaining == 0 || f.empireId != inv.attackerEmpireId || f.originSystemId != inv.systemId || f.targetSystemId != null) {
                        return@mapNotNull f
                    }
                    val spentHere = min(remaining, GameEngine.transportCount(f, actor.customDesigns))
                    if (spentHere == 0) return@mapNotNull f
                    remaining -= spentHere
                    var toRemove = spentHere
                    val ships = f.ships.mapNotNull { s ->
                        val isTransport = GameEngine.hullOf(s.designId, actor.customDesigns) == HullSize.TRANSPORT_SHIP
                        if (!isTransport || toRemove == 0) s
                        else {
                            val used = min(toRemove, s.count)
                            toRemove -= used
                            if (s.count > used) s.copy(count = s.count - used) else null
                        }
                    }
                    if (ships.isEmpty()) null else f.copy(ships = ships)
                }
                val nextSystems = if (!inv.success) world.systems else world.systems.map { sys ->
                    if (sys.id != inv.systemId) sys else sys.copy(
                        planets = sys.planets.map { p ->
                            if (p.id != inv.planetId) p else {
                                val pops = p.pops.ifEmpty {
                                    listOf(PopUnit("pop_${UUID.randomUUID().toString().take(8)}", actor.race, PopJob.WORKER, 75))
                                }
                                p.copy(
                                    owner = inv.attackerEmpireId,
                                    pops = pops,
                                    morale = 50,
                                    currentBuild = null,
                                    buildQueue = emptyList(),
                                    blockadedBy = null
                                )
                            }
                        }
                    )
                }
                val notice = if (inv.success) OwnNotice("Colony conquered via ground invasion!", achievement = "first_invasion")
                else OwnNotice("Ground invasion concluded.")
                RuleResult.Accepted(world.copy(systems = nextSystems, fleets = nextFleets, activeInvasion = null), notice)
            }
        }
    }

    private fun applyEvent(world: GameState, actor: Empire, eventId: EventId, op: EventOp): RuleResult {
        val ev = world.activeEvent ?: return RuleResult.Rejected(Reason.WRONG_PHASE)
        if (ev.id != eventId.value) return RuleResult.Rejected(Reason.UNAVAILABLE)
        return when (op) {
            is EventOp.Choose -> {
                val choice = ev.choices.firstOrNull { it.id == op.id.value }
                    ?: return RuleResult.Rejected(Reason.UNAVAILABLE)
                val priorCursor = world.playerEmpireId
                val scoped = if (priorCursor == actor.id) world else world.copy(playerEmpireId = actor.id)
                val updated = GameEngine.applyEventChoice(scoped, choice.id)
                val restored = if (updated.playerEmpireId == priorCursor) updated else updated.copy(playerEmpireId = priorCursor)
                RuleResult.Accepted(restored, OwnNotice("${ev.title}: ${choice.effectSummary}"))
            }
            EventOp.Acknowledge -> {
                if (ev.choices.isNotEmpty()) return RuleResult.Rejected(Reason.UNAVAILABLE)
                RuleResult.Accepted(world.copy(activeEvent = null), OwnNotice(ev.title))
            }
        }
    }

    private fun advanceOnlineTurn(world: GameState): TurnResult {
        val paused = world.systems.flatMap { system ->
            system.planets.filter { planet ->
                planet.currentBuild?.type == BuildItemType.MEGASTRUCTURE && planet.owner != null &&
                    !system.controlledBy(planet.owner)
            }
        }.associateBy { it.id }
        if (paused.isEmpty()) return GameEngine.processNextTurn(world)

        fun GameState.updatePaused(change: (Planet, Planet) -> Planet) = copy(systems = systems.map { system ->
            system.copy(planets = system.planets.map { current ->
                val original = paused[current.id]
                if (original != null && original.owner == current.owner) change(current, original) else current
            })
        })
        val pending = world.updatePaused { p, _ -> p.copy(currentBuild = null, autoGovernor = false) }
        val result = GameEngine.processNextTurn(pending)
        return result.copy(nextState = result.nextState.updatePaused { p, original ->
            p.copy(currentBuild = original.currentBuild, autoGovernor = original.autoGovernor)
        })
    }

    private fun applyEndStrategyTurn(world: GameState): RuleResult {
        val result = advanceOnlineTurn(world)
        val onlineNext = if (result.nextState.awaitingHotseatHandoff) {
            result.nextState.copy(awaitingHotseatHandoff = false)
        } else {
            result.nextState
        }
        val notice = if (onlineNext.turn > world.turn) {
            OwnNotice("Turn ${onlineNext.turn} started.")
        } else {
            OwnNotice("Turn handed to next commander.")
        }
        return RuleResult.Accepted(onlineNext, notice, result.generatedLogs)
    }

    private fun acceptEmpire(world: GameState, updated: Empire, notice: OwnNotice? = null): RuleResult.Accepted =
        RuleResult.Accepted(
            world.copy(empires = world.empires.map { if (it.id == updated.id) updated else it }),
            notice
        )

    private fun findPlanet(world: GameState, planetId: String): Pair<StarSystem, Planet>? {
        for (sys in world.systems) {
            val planet = sys.planets.firstOrNull { it.id == planetId }
            if (planet != null) return sys to planet
        }
        return null
    }

    private fun replacePlanet(world: GameState, updated: Planet): GameState =
        world.copy(
            systems = world.systems.map { sys ->
                if (sys.id != updated.systemId) sys
                else sys.copy(planets = sys.planets.map { if (it.id == updated.id) updated else it })
            }
        )

    private fun replaceFleet(world: GameState, updated: Fleet): GameState =
        world.copy(fleets = world.fleets.map { if (it.id == updated.id) updated else it })

    private fun updateDiplomacy(world: GameState, aId: String, bId: String, status: DiplomaticStatus, score: Int): GameState {
        val clamped = score.coerceIn(0, 100)
        return world.copy(
            empires = world.empires.map { emp ->
                when (emp.id) {
                    aId -> emp.copy(status = emp.status + (bId to status), relations = emp.relations + (bId to clamped))
                    bId -> emp.copy(status = emp.status + (aId to status), relations = emp.relations + (aId to clamped))
                    else -> emp
                }
            }
        )
    }

    internal fun combatWarshipStrength(fleet: Fleet, customDesigns: List<ShipDesign>): Int =
        fleet.ships.sumOf { stack ->
            val hull = combatHull(stack.designId, customDesigns)
            if (hull == null) 0 else hull.defaultSlots * 6 * stack.count
        }

    private fun combatHull(designId: String, customDesigns: List<ShipDesign>) =
        GameEngine.hullOf(designId, customDesigns)
            ?.let(GameData.SHIP_HULLS::get)
            ?.takeUnless { it.isCivilian }

    private fun generateUniqueId(prefix: String, existing: Set<String>): String {
        while (true) {
            val candidate = "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
            if (candidate !in existing) return candidate
        }
    }
}
