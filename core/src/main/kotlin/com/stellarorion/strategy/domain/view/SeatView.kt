package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class Seat {
    HOST, TWO, THREE, FOUR;

    fun toGuestSeatOrNull(): GuestSeat? = when (this) {
        HOST -> null
        TWO -> GuestSeat.TWO
        THREE -> GuestSeat.THREE
        FOUR -> GuestSeat.FOUR
    }
}

@Serializable
enum class GuestSeat {
    TWO, THREE, FOUR;

    fun toSeat(): Seat = when (this) {
        TWO -> Seat.TWO
        THREE -> Seat.THREE
        FOUR -> Seat.FOUR
    }
}

@Serializable
data class Beacon(val id: BeaconId, val x: Float, val y: Float)

@Serializable
data class ContactCard(
    val id: EmpireId,
    val name: String,
    val race: RaceId,
    val category: RaceCategory,
    val leader: String,
    val color: Long
)

@Serializable
data class Wallet(
    val bc: Int,
    val alloys: Int,
    val neutronium: Int,
    val xenon: Int,
    val antimatter: Int,
    val espionage: Int
)

@Serializable
data class ResearchPanel(
    val directive: ResearchDirective,
    val current: TechId?,
    val bank: Int,
    val learned: Set<TechId>,
    val locked: Set<TechId>,
    val progress: Map<TechId, Int>,
    val creative: Boolean
)

@Serializable
data class CouncilMember(
    val id: LeaderId,
    val name: String,
    val role: LeaderRole,
    val level: Int,
    val description: String,
    val xp: Int = 0,
    val bonusVal: Double = 0.0,
    val assignedTargetId: String? = null
)

@Serializable
data class RecruitCard(val member: CouncilMember, val price: Int)

@Serializable
data class MyDesign(val id: DesignId, val spec: BlueprintSpec, val quote: DesignQuote)

@Serializable
data class Relationship(
    val other: EmpireId,
    val status: DiplomaticStatus,
    val score: Int,
    val trading: Boolean,
    val researchPact: Boolean = false
)

@Serializable
data class MyEmpire(
    val card: ContactCard,
    val wallet: Wallet,
    val government: GovernmentType,
    val policies: Set<PolicyEdict>,
    val tax: TaxPercent,
    val score: Int,
    val council: List<CouncilMember>,
    val recruits: List<RecruitCard>,
    val research: ResearchPanel,
    val designs: List<MyDesign>,
    val diplomacy: List<Relationship>,
    val spyAgents: Int = 1,
    val tradePartnerIds: Set<EmpireId> = emptySet(),
    val subspeciesId: String? = null,
    val bonuses: RaceBonuses = RaceBonuses()
)

/** A stale survey may retain the last observed biome, but never a live population limit. */
@Serializable
data class PlanetSighting(
    val id: PlanetId,
    val name: String,
    val type: PlanetType?,
    val minerals: MineralRichness,
    val maxPopulation: Int? = null,
    val landmark: String?,
    val surfaceResource: String?
)

@Serializable
data class Occupation(val planet: PlanetId, val ruler: EmpireId?)

@Serializable
data class VisibleBase(val level: Int, val name: String)

@Serializable
data class VisibleGuardian(val name: String, val power: Int, val defeated: Boolean)

@Serializable
data class LiveSurvey(
    val occupations: List<Occupation>,
    val mineOwner: EmpireId?,
    val base: VisibleBase?,
    val mega: MegastructureType?,
    val guardian: VisibleGuardian? = null
)

@Serializable
data class Survey(
    val at: BeaconId,
    val name: String,
    val spectral: StarSpectralClass,
    val nebula: Boolean,
    val orion: Boolean,
    val planets: List<PlanetSighting>,
    val anomaly: AnomalyType?,
    val scannedByMe: Boolean,
    val belt: Boolean,
    val live: LiveSurvey?,
    val knownWormholeTo: BeaconId?
)

@Serializable
data class BuildLine(val project: Project, val label: String, val progress: Int, val cost: Int)

@Serializable
data class MyPop(val id: String, val species: RaceId, val job: PopJob, val happiness: Int)

@Serializable
data class MyColony(
    val id: PlanetId,
    val at: BeaconId,
    val population: Int,
    val maxPopulation: Int,
    val food: Int,
    val industry: Int,
    val research: Int,
    val morale: Int,
    val pollution: Int,
    val governor: Boolean,
    val blockaded: Boolean,
    val buildings: Set<BuildingType>,
    val building: BuildLine?,
    val queue: List<BuildLine>,
    val cultureScore: Int = 0,
    val pops: List<MyPop> = emptyList()
)

@Serializable
data class ShipStack(
    val designId: String,
    val label: String,
    val hull: HullSize?,
    val count: Int,
    val veteran: Int,
    val xp: Int = 0
)

@Serializable
sealed interface FleetJourney {
    @Serializable @SerialName("stationed") data object Stationed : FleetJourney
    @Serializable @SerialName("unknown_transit") data object UnknownTransit : FleetJourney
    @Serializable @SerialName("transit") data class Transit(
        val to: BeaconId,
        val x: Float,
        val y: Float,
        val progress: Int,
        val totalTurns: Int,
        val currentTurn: Int
    ) : FleetJourney
}

@Serializable
data class MyFleet(
    val id: FleetId,
    val from: BeaconId,
    val journey: FleetJourney,
    val formation: BattleFormation,
    val exploring: Boolean,
    val admiral: LeaderId?,
    val ships: List<ShipStack>,
    val canFightInOrbit: Boolean,
    val troopTransports: Int,
    val colonyShips: Int
)

@Serializable
data class FleetSighting(val owner: EmpireId, val at: BeaconId)

@Serializable
data class PublicResolution(
    val id: ResolutionId,
    val title: String,
    val description: String,
    val votesFor: Int = 0,
    val votesAgainst: Int = 0,
    val sessionTurn: Int = 0
)

@Serializable
data class SenatePanel(
    val nextTurn: Int,
    val resolution: PublicResolution?,
    val laws: List<String>,
    val president: EmpireId? = null
)

@Serializable
data class PublicProposal(
    val from: EmpireId,
    val kind: TreatyKind,
    val turn: Int
)

@Serializable
enum class CampaignOutcome { VICTORY, DEFEAT }

@Serializable
data class PublicBoard(
    val turn: Int,
    val actingSeat: Seat?,
    val terminalResult: String?,
    val outcome: CampaignOutcome? = null,
    val winner: EmpireId? = null,
    val researchMode: ResearchMode,
    val crisisAnnounced: Boolean,
    val senate: SenatePanel,
    val pendingProposal: PublicProposal? = null
)

@Serializable
data class VisibleUnit(
    val id: UnitId,
    val cell: Cell,
    val hull: HullSize,
    val structure: Boolean,
    val hp: Int,
    val maxHp: Int,
    val shield: Int,
    val stunned: Boolean,
    val facing: Int = 0,
    val maxShield: Int = 0,
    val shieldFacings: List<Int> = emptyList()
)

@Serializable
data class MyUnit(
    val visible: VisibleUnit,
    val label: String,
    val range: Int,
    val speed: Int,
    val acted: Boolean,
    val moved: Boolean,
    val boosted: Boolean,
    val veteran: Int,
    val rotated: Boolean = false
)

@Serializable
data class Shot(val from: Cell, val to: Cell, val emp: Boolean)

@Serializable
data class ChoiceCard(val id: ChoiceId, val title: String, val effect: String)

@Serializable
sealed interface MyDecision {
    @Serializable @SerialName("waiting") data object Waiting : MyDecision
    @Serializable @SerialName("strategy") data object Strategy : MyDecision
    @Serializable @SerialName("battle") data class Battle(
        val turn: Int,
        val nebula: Boolean,
        val mine: List<MyUnit>,
        val hostile: List<VisibleUnit>,
        val lastShot: Shot?,
        val winner: EmpireId?
    ) : MyDecision
    @Serializable @SerialName("landing") data class Landing(
        val tactic: InvasionTactic,
        val troops: Int,
        val garrison: Int,
        val shields: Int,
        val canBombard: Boolean,
        val finished: Boolean,
        val won: Boolean
    ) : MyDecision
    @Serializable @SerialName("event") data class Event(
        val id: EventId,
        val title: String,
        val description: String,
        val choices: List<ChoiceCard>
    ) : MyDecision
}

@Serializable
data class SeatView(
    val seat: Seat,
    val public: PublicBoard,
    val me: MyEmpire,
    val others: List<ContactCard>,
    val chart: List<Beacon>,
    val surveys: List<Survey>,
    val ownColonies: List<MyColony>,
    val ownFleets: List<MyFleet>,
    val sightings: List<FleetSighting>,
    val decision: MyDecision,
    val myDigest: List<String>
)
