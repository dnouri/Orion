package com.stellarorion.strategy.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class GameStateStatus {
    TITLE, PLAYING, COMBAT, INVASION, EVENT, VICTORY, DEFEAT
}

@Serializable
enum class RaceCategory(val displayName: String) {
    BIOLOGICAL("Biological"),
    MECHANICAL("Mechanical"),
    SEMI_MECHANICAL("Semi-Mechanical")
}

@Serializable
enum class RaceId {
    // Original 8
    TERRAN, MECHANOID, PSILON, KLACKON, SILICOID, DRACONIS, ZEEDIAN, ORION_SYNDICATE,
    // 7 Biological
    SYLVARI, AETHERION, VESPERA, SOLARIX, MYKORRHIZA, KAELOR, IGNIS,
    // 6 Mechanical
    CHRONOS_PRIME, AEGIS_BASTION, FERRUM_SWARM, VALHALLA_ENGINES, ARCHIVIST_ZERO, HELIOS_AUTOMATA,
    // 7 Semi-Mechanical
    NEXIS_CYBORG, VALKYRIA_ORDER, SYNAPSE_HIVE, TACHYON_CORSAIRS, XENO_GRAFT, AURELIA_ARISTOCRACY, OBSIDIAN_WALKERS,
    // Custom Point-Buy
    CUSTOM
}

@Serializable
data class RaceBonuses(
    val research: Double = 0.0,
    val production: Double = 0.0,
    val growth: Double = 0.0,
    val combat: Double = 0.0,
    val culture: Double = 0.0,
    val trade: Double = 0.0,
    val diplomacy: Int = 0,
    val upkeepMod: Double = 0.0,
    val shieldBonus: Double = 0.0,
    val empVulnerability: Double = 0.0,
    val espionageBonus: Double = 0.0,
    val sensorBonus: Int = 0,
    val creativeResearch: Boolean = false
)

@Serializable
data class SubspeciesTrait(
    val id: String,
    val name: String,
    val pros: String,
    val cons: String,
    val preferredBiome: PlanetType = PlanetType.TERRAN,
    val bonuses: RaceBonuses = RaceBonuses()
)

@Serializable
data class RaceTrait(
    val id: RaceId,
    val name: String,
    val adjective: String,
    val leader: String,
    val category: RaceCategory,
    val colorHex: Long,
    val description: String,
    val bonuses: RaceBonuses,
    val subspecies: List<SubspeciesTrait> = emptyList()
)

@Serializable
data class CustomTraitOption(
    val id: String,
    val name: String,
    val description: String,
    val pickCost: Int,
    val bonuses: RaceBonuses
)

@Serializable
data class CustomRaceConfig(
    val id: String = "custom_emp",
    val name: String = "Nova Vanguard",
    val adjective: String = "Vanguard",
    val leader: String = "Archon Lyra",
    val category: RaceCategory = RaceCategory.BIOLOGICAL,
    val preferredBiome: PlanetType = PlanetType.TERRAN,
    val colorHex: Long = 0xFF06B6D4,
    val selectedTraitIds: List<String> = listOf("trait_genius")
)

@Serializable
enum class GovernmentType(val displayName: String, val desc: String) {
    DEMOCRACY("Galactic Democracy", "+20% Research, +15% Morale & Trade"),
    OLIGARCHY("Corporate Oligarchy", "+20% Trade, +10% Production"),
    AUTOCRACY("Imperial Autocracy", "+20% Fleet ATK, -15% Upkeep"),
    TECHNOCRACY("Technocratic Directorate", "+25% Research, +10% Shield Bonus"),
    HIVE_MIND("Synthetic Consensus", "+20% Growth, Zero Unrest")
}

@Serializable
enum class PolicyEdict(val title: String, val desc: String, val upkeepBc: Int) {
    FREE_MARKET("Freeport Tariffs", "+25% Trade BC across all colonies", 10),
    WAR_ECONOMY("Total War Mobilization", "+25% Production, -10 Colony Morale", 15),
    SCIENCE_GRANTS("Federal Research Grants", "+25% Science output empire-wide", 20),
    ECO_SUBSIDIES("Biosphere Reclamation", "-40% Pollution, +15% Bio Growth", 12),
    SHADOW_DECREE("Black-Ops Surveillance", "+35% Espionage Generation", 14)
}

@Serializable
enum class LeaderRole(val displayName: String) {
    ADMIRAL("Fleet Admiral"),
    GOVERNOR("Colony Governor"),
    SCIENTIST("Lead Scientist")
}

@Serializable
data class Leader(
    val id: String,
    val name: String,
    val role: LeaderRole,
    val level: Int = 1,
    val xp: Int = 0,
    val bonusDesc: String,
    val bonusVal: Double,
    val hireCostBc: Int,
    val assignedTargetId: String? = null
)

@Serializable
enum class TechCategory(val displayName: String) {
    COMPUTERS("Computers & AI"),
    CONSTRUCTION("Construction & Armor"),
    FORCE_FIELDS("Force Fields & Shields"),
    PLANETOLOGY("Planetology & Life"),
    PROPULSION("Propulsion & Warp"),
    WEAPONS("Weapons & Artillery"),
    MEGASTRUCTURES("Megastructures")
}

@Serializable
enum class ResearchDirective(val displayName: String) {
    BALANCED("Balanced Science"),
    WEAPONS_FOCUS("Weapons Focus (+25%)"),
    PROPULSION_FOCUS("Propulsion Focus (+25%)"),
    ECONOMY_FOCUS("Economy Focus (+25% Prod/Bio)")
}

@Serializable
enum class ResearchMode(val displayName: String) {
    FULL_TREE("Open Tech Tree"),
    MOO2_EXCLUSIVE("MoO2 Tier Choice")
}

@Serializable
data class TechUnlocks(
    val building: BuildingType? = null,
    val shipComponent: String? = null,
    val hull: HullSize? = null,
    val megastructure: MegastructureType? = null
)

@Serializable
data class TechItem(
    val id: String,
    val name: String,
    val category: TechCategory,
    val tier: Int,
    val cost: Int,
    val description: String,
    val prereqs: List<String> = emptyList(),
    val unlocks: TechUnlocks = TechUnlocks(),
    val exclusiveGroup: String? = null
)

@Serializable
enum class BuildingType {
    FACTORY, ORBITAL_SHIPYARD, RESEARCH_LAB, PLANETARY_SHIELD, MISSILE_BASE,
    HYDROPONICS_FARM, CULTURAL_CENTER, TRADE_EXCHANGE, DEEP_SPACE_SCANNER,
    ECOLOGY_PURIFIER, SPY_ACADEMY, ALLOY_FOUNDRY
}

@Serializable
data class BuildingOutputBonus(
    val production: Int = 0,
    val research: Int = 0,
    val food: Int = 0,
    val shield: Int = 0,
    val culture: Int = 0,
    val trade: Int = 0,
    val sensor: Int = 0,
    val alloys: Int = 0,
    val cleanup: Int = 0,
    val espionage: Int = 0
)

@Serializable
data class Building(
    val id: BuildingType,
    val name: String,
    val cost: Int,
    val maintenance: Int,
    val outputBonus: BuildingOutputBonus,
    val description: String,
    val requiredTechId: String? = null
)

@Serializable
enum class MegastructureType(val displayName: String, val cost: Int, val bonusDesc: String) {
    DYSON_SPHERE("Dyson Sphere", 900, "+150 BC & +30 Alloys/turn"),
    RING_WORLD("Ring World Habitat", 1100, "Max Pop 30 & Gaia Biosphere"),
    SCIENCE_NEXUS("Science Nexus", 850, "+90 Research Points/turn"),
    TITAN_SHIPYARD("Titan Forge Yard", 950, "+45 Alloys/turn & Elite Ship XP")
}

@Serializable
data class Megastructure(
    val id: MegastructureType,
    val name: String,
    val systemId: String,
    val cost: Int,
    val progress: Int,
    val isComplete: Boolean,
    val bonus: String
)

@Serializable
data class Starbase(
    val id: String,
    val systemId: String,
    val name: String,
    val level: Int,
    val shieldStrength: Int,
    val weaponPower: Int,
    val modules: List<String> = emptyList()
)

@Serializable
enum class PopJob {
    WORKER, SCIENTIST, ADMINISTRATOR, SOLDIER
}

@Serializable
data class PopUnit(
    val id: String,
    val species: RaceId,
    val job: PopJob,
    val happiness: Int
)

@Serializable
enum class PlanetType {
    TERRAN, OCEAN, ARID, BARREN, TUNDRA, VOLCANIC, GAIA
}

@Serializable
enum class MineralRichness {
    POOR, MODERATE, RICH, ULTRA_RICH
}

@Serializable
enum class BuildItemType {
    BUILDING, SHIP, STARBASE, MEGASTRUCTURE, TERRAFORM
}

@Serializable
data class BuildQueueItem(
    val type: BuildItemType,
    val itemId: String,
    val progress: Int,
    val cost: Int,
    val designId: String? = null
)

@Serializable
data class Planet(
    val id: String,
    val systemId: String,
    val name: String,
    val type: PlanetType,
    val maxPopulation: Int,
    val mineralRichness: MineralRichness,
    val pops: List<PopUnit>,
    val foodAlloc: Int = 30,
    val prodAlloc: Int = 50,
    val researchAlloc: Int = 20,
    val owner: String? = null,
    val cultureScore: Int = 10,
    val buildings: List<BuildingType> = emptyList(),
    val currentBuild: BuildQueueItem? = null,
    val buildQueue: List<BuildQueueItem> = emptyList(),
    val pollution: Int = 0,
    val morale: Int = 85,
    val autoGovernor: Boolean = false,
    val rarityYield: String? = null,
    val landmark: String? = null,
    val blockadedBy: String? = null
)

@Serializable
enum class StarSpectralClass {
    BLUE_O, WHITE_A, YELLOW_G, ORANGE_K, RED_M, PULSAR, BLACK_HOLE
}

@Serializable
enum class AnomalyType(val title: String, val rewardDesc: String) {
    PRECURSOR_RUINS("Precursor Monolith", "+180 RP & +100 BC"),
    ANCIENT_SHIPYARD("Derelict Shipyard", "+80 Alloys & +10 Neutronium"),
    XENON_CRYSTAL_VEIN("Xenon Crystal Vein", "+15 Xenon Crystals"),
    SUBSPACE_RIFT("Antimatter Rift", "+10 Antimatter"),
    PIRATE_CACHE("Smuggler Vault", "+250 BC")
}

@Serializable
data class StarSystem(
    val id: String,
    val name: String,
    val x: Float,
    val y: Float,
    val planets: List<Planet>,
    val starbase: Starbase? = null,
    val megastructure: Megastructure? = null,
    val isOrion: Boolean = false,
    val nebula: Boolean = false,
    val spectralClass: StarSpectralClass = StarSpectralClass.YELLOW_G,
    val anomaly: AnomalyType? = null,
    val anomalyScannedBy: List<String> = emptyList(),
    val exploredBy: List<String> = emptyList(),
    val wormholeTargetId: String? = null,
    val hasAsteroidBelt: Boolean = false,
    val miningStationOwner: String? = null,
    val culturalInfluence: Map<String, Int> = emptyMap(),
    /** Ancient guardian monster blocking the system until destroyed. */
    val guardian: PlanetGuardian? = null
)

/** Ancient war machine guarding a rich system (MoO2 Guardian style). */
@Serializable
data class PlanetGuardian(
    val name: String,
    val power: Int,
    val rewardBc: Int,
    val defeated: Boolean = false,
    val defeatedBy: String? = null
)

@Serializable
enum class HullSize {
    SCOUT, DESTROYER, CRUISER, BATTLESHIP, DREADNOUGHT, COLONY_SHIP, TRANSPORT_SHIP, SCIENCE_VESSEL
}

@Serializable
data class ShipHull(
    val id: HullSize,
    val name: String,
    val cost: Int,
    val alloyCost: Int,
    val upkeepBc: Int,
    val space: Int,
    val hp: Int,
    val defaultSlots: Int,
    val isCivilian: Boolean = false,
    val requiredTechId: String? = null
)

@Serializable
enum class ComponentType {
    ENGINE, ARMOR, SHIELD, WEAPON, COMPUTER, SPECIAL
}

@Serializable
enum class SpecialModule {
    NONE, CLOAKING, TRACTOR_BEAM, REPAIR_BOTS, EMP_PULSE, PLANETARY_BOMBS, POINT_DEFENSE
}

@Serializable
data class ShipComponent(
    val id: String,
    val name: String,
    val type: ComponentType,
    val space: Int,
    val cost: Int,
    val power: Int,
    val range: Int = 0,
    val special: SpecialModule = SpecialModule.NONE,
    val requiredTechId: String? = null
)

@Serializable
data class ShipDesign(
    val id: String,
    val empireId: String,
    val name: String,
    val hull: HullSize,
    val components: List<String>,
    val attack: Int,
    val defense: Int,
    val hp: Int,
    val speed: Int,
    val cost: Int,
    val special: SpecialModule = SpecialModule.NONE
)

@Serializable
data class FleetShip(
    val designId: String,
    val count: Int,
    val xp: Int = 0,
    val vetLevel: Int = 0
)

@Serializable
enum class BattleFormation(val displayName: String) {
    STANDARD("Balanced Line"),
    WEDGE("Spearhead Wedge (+20% ATK)"),
    PHALANX("Shield Phalanx (+25% DEF)"),
    FLANK("Pincer Flank (+1 SPD)")
}

@Serializable
data class Fleet(
    val id: String,
    val empireId: String,
    val x: Float,
    val y: Float,
    val targetSystemId: String? = null,
    val originSystemId: String,
    val progress: Int,
    val totalTurns: Int,
    val currentTurn: Int,
    val ships: List<FleetShip>,
    val formation: BattleFormation = BattleFormation.STANDARD,
    val admiralId: String? = null,
    val autoExplore: Boolean = false
)

@Serializable
data class TradeRoute(
    val id: String,
    val empireId: String,
    val partnerEmpireId: String,
    val value: Int
)

@Serializable
enum class DiplomaticStatus {
    PEACE, WAR, ALLIANCE, NON_AGGRESSION, VASSAL
}

/** Bilateral agreement kinds that can be proposed, signed and broken. */
@Serializable
enum class TreatyKind(val title: String) {
    TRADE("Trade Pact"),
    RESEARCH("Research Pact"),
    NON_AGGRESSION("Non-Aggression Pact"),
    ALLIANCE("Alliance")
}

/** An offer from an AI empire awaiting the commander's answer. */
@Serializable
data class DiplomaticProposal(
    val fromEmpireId: String,
    val kind: TreatyKind,
    val createdTurn: Int,
    @Transient val targetEmpireId: String? = null
)

@Serializable
enum class EspionageMission(val title: String, val costEp: Int, val description: String) {
    STEAL_TECH("Steal Technology", 40, "Infiltrate research vaults for +120 RP progress."),
    SABOTAGE_INDUSTRY("Sabotage Industry", 35, "Disrupt enemy colony build progress & morale."),
    INCITE_UNREST("Incite Unrest", 45, "Drop target colony morale by 25 points."),
    STEAL_MAPS("Steal Star Charts", 25, "Reveal systems explored by the target empire.")
}

@Serializable
data class SenateResolution(
    val id: String,
    val title: String,
    val description: String,
    val effectCode: String,
    val votesFor: Int = 0,
    val votesAgainst: Int = 0,
    val playerVoted: Boolean = false,
    /** Turn the resolution was brought to the floor; auto-resolves next turn. */
    val sessionTurn: Int = 0
)

@Serializable
data class SenateState(
    val nextSessionTurn: Int = 6,
    val activeResolution: SenateResolution? = null,
    val enactedLaws: List<String> = emptyList(),
    /** Empire currently chairing the council (highest empire score) — double vote weight. */
    val presidentEmpireId: String = ""
)

@Serializable
data class CrisisState(
    val isActive: Boolean = false,
    val name: String = "Cybernetic Purge",
    val waveCount: Int = 0,
    val targetSystemId: String? = null
)

@Serializable
data class Empire(
    val id: String,
    val name: String,
    val race: RaceId,
    val category: RaceCategory = RaceCategory.BIOLOGICAL,
    val subspeciesId: String? = null,
    val leader: String,
    val colorHex: Long,
    val isPlayer: Boolean,
    val bc: Int,
    val alloys: Int = 120,
    val neutronium: Int = 10,
    val xenon: Int = 10,
    val antimatter: Int = 5,
    val taxRate: Int = 20,
    val government: GovernmentType = GovernmentType.OLIGARCHY,
    val activePolicies: List<PolicyEdict> = emptyList(),
    val leaders: List<Leader> = emptyList(),
    val availableLeaders: List<Leader> = emptyList(),
    val researchPoints: Int = 0,
    val researchDirective: ResearchDirective = ResearchDirective.BALANCED,
    val currentTechId: String? = null,
    val researchedTechs: List<String> = emptyList(),
    val lockedTechIds: List<String> = emptyList(),
    val techProgress: Map<String, Int> = emptyMap(),
    val customDesigns: List<ShipDesign> = emptyList(),
    val relations: Map<String, Int> = emptyMap(),
    val status: Map<String, DiplomaticStatus> = emptyMap(),
    val tradeRoutes: List<TradeRoute> = emptyList(),
    val researchPactPartners: List<String> = emptyList(),
    val embargoedEmpires: List<String> = emptyList(),
    val spyAgents: Int = 1,
    val espionagePoints: Int = 20,
    val empireScore: Int = 100,
    val bonuses: RaceBonuses = RaceBonuses()
)

@Serializable
data class TacticalUnit(
    val id: String,
    val designId: String,
    val name: String,
    val empireId: String,
    val hull: HullSize = HullSize.DESTROYER,
    val x: Int,
    val y: Int,
    val hp: Int,
    val maxHp: Int,
    val shield: Int = 30,
    val maxShield: Int = 30,
    val shieldRegen: Int = 8,
    val attack: Int,
    val defense: Int,
    val range: Int,
    val speed: Int = 2,
    val special: SpecialModule = SpecialModule.NONE,
    val pointDefense: Int = 0,
    val vetLevel: Int = 0,
    val isStarbase: Boolean = false,
    /** Ship orientation: 0=N, 1=E, 2=S, 3=W — defines the rear shield arc. */
    val facing: Int = 0,
    /** Remaining shield points per absolute facing [N, E, S, W]. Empty = legacy single-shield. */
    val shieldFacings: List<Int> = emptyList(),
    val hasMoved: Boolean = false,
    val hasActed: Boolean = false,
    /** Free rotation already used this combat round. */
    val hasRotated: Boolean = false,
    val empStunned: Boolean = false,
    val overdriveUsed: Boolean = false
)

@Serializable
data class CombatState(
    val systemId: String,
    val attackerEmpireId: String,
    val defenderEmpireId: String,
    val units: List<TacticalUnit>,
    val log: List<String>,
    val turn: Int,
    val isNebula: Boolean = false,
    val isFinished: Boolean = false,
    val winner: String? = null,
    val lastBeamFromX: Int? = null,
    val lastBeamFromY: Int? = null,
    val lastBeamToX: Int? = null,
    val lastBeamToY: Int? = null,
    val lastActionType: String = "BEAM"
)

@Serializable
enum class InvasionTactic(val displayName: String, val desc: String) {
    STANDARD("Combined Arms", "Balanced attrition & shield assault"),
    BLITZ("Blitz Drop", "+35% Assault DMG, +25% Drop Losses"),
    SIEGE("Orbital Siege", "-30% Troop Losses, steady shield drain")
}

@Serializable
data class InvasionState(
    val systemId: String,
    val planetId: String,
    val attackerEmpireId: String,
    val defenderEmpireId: String,
    val attackerTroops: Int,
    val defenderTroops: Int,
    val shieldRemaining: Int = 0,
    val tactic: InvasionTactic = InvasionTactic.STANDARD,
    val bombardmentAvailable: Boolean = false,
    // Transport hulls that carried the troops; they are consumed when the invasion concludes.
    val transportsCommitted: Int = 0,
    val log: List<String>,
    val isFinished: Boolean = false,
    val success: Boolean = false
)

@Serializable
data class EventChoice(
    val id: String,
    val label: String,
    val effectSummary: String,
    val bcDelta: Int = 0,
    val alloysDelta: Int = 0,
    val rpDelta: Int = 0,
    val moraleDelta: Int = 0,
    val epDelta: Int = 0
)

@Serializable
enum class RandomEventEffect {
    BONUS_BC, TECH_BOOST, PIRATE_ATTACK, COMET_DISCOVERY, ALLOY_CACHE, ANTIMATTER_SURGE, PLAGUE_OUTBREAK, CHOICE_DILEMMA
}

@Serializable
data class RandomEvent(
    val id: String,
    val title: String,
    val description: String,
    val effectType: RandomEventEffect,
    val effectValue: Int,
    val choices: List<EventChoice> = emptyList()
)

@Serializable
enum class GalaxySize {
    SMALL, MEDIUM, MASSIVE
}

@Serializable
enum class GalaxyShape(val displayName: String) {
    SPIRAL("Spiral Galaxy"),
    RING("Ring Halo"),
    CLUSTER("Dense Clusters"),
    ELLIPTICAL("Elliptical Core")
}

@Serializable
enum class Difficulty {
    EASY, NORMAL, HARD
}

@Serializable
enum class MapOverlayMode(val label: String) {
    STANDARD("Standard"),
    SENSORS("Sensors"),
    TRADE("Trade"),
    DIPLOMACY("Borders")
}

@Serializable
enum class HudThemeMode(val label: String, val accentHex: Long) {
    OBSIDIAN_CYAN("Obsidian Cyan", 0xFF06B6D4),
    IMPERIAL_AMBER("Imperial Amber", 0xFFF59E0B),
    BIO_EMERALD("Bio Emerald", 0xFF10B981),
    CRIMSON_WAR("Crimson War", 0xFFEF4444)
}

@Serializable
data class GameSettings(
    val galaxySize: GalaxySize = GalaxySize.MEDIUM,
    val galaxyShape: GalaxyShape = GalaxyShape.SPIRAL,
    val difficulty: Difficulty = Difficulty.NORMAL,
    val aiCount: Int = 3,
    val humanPlayerCount: Int = 1,
    val randomEventsEnabled: Boolean = true,
    val enableFogOfWar: Boolean = true,
    val enableCrisis: Boolean = true,
    val researchMode: ResearchMode = ResearchMode.FULL_TREE,
    val maxTurnsScoreLimit: Int = 80,
    val subspeciesId: String? = null,
    val customRace: CustomRaceConfig? = null
)

@Serializable
data class GameState(
    val status: GameStateStatus = GameStateStatus.TITLE,
    val turn: Int = 1,
    val playerEmpireId: String = "emp_player_1",
    val activeHumanIndex: Int = 0,
    val awaitingHotseatHandoff: Boolean = false,
    val empires: List<Empire> = emptyList(),
    val systems: List<StarSystem> = emptyList(),
    val fleets: List<Fleet> = emptyList(),
    val activeCombat: CombatState? = null,
    val activeInvasion: InvasionState? = null,
    val activeEvent: RandomEvent? = null,
    val senate: SenateState = SenateState(),
    val crisis: CrisisState = CrisisState(),
    val lastTurnSummary: List<String> = emptyList(),
    val settings: GameSettings = GameSettings(),
    val victoryType: String? = null,
    val pendingProposal: DiplomaticProposal? = null
)
