package com.stellarorion.strategy.domain.order

import com.stellarorion.strategy.domain.model.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.encoding.encodeStructure

private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

internal fun requireBoundedId(raw: String, label: String): String {
    if (!ID_PATTERN.matches(raw)) {
        throw IllegalArgumentException("Invalid $label identifier")
    }
    return raw
}

private fun decodeBoundedId(decoder: Decoder, label: String): String {
    val raw = decoder.decodeString()
    return try {
        requireBoundedId(raw, label)
    } catch (e: IllegalArgumentException) {
        throw SerializationException(e.message)
    }
}

private class BoundedIdSerializer<T>(
    name: String,
    private val label: String,
    private val wrap: (String) -> T,
    private val unwrap: (T) -> String
) : KSerializer<T> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: T) = encoder.encodeString(unwrap(value))
    override fun deserialize(decoder: Decoder): T = wrap(decodeBoundedId(decoder, label))
}

@Serializable(with = EmpireIdSerializer::class)
@JvmInline
value class EmpireId(val value: String) {
    init { requireBoundedId(value, "empire") }
}
object EmpireIdSerializer : KSerializer<EmpireId> by BoundedIdSerializer("EmpireId", "empire", ::EmpireId, EmpireId::value)

@Serializable(with = PlanetIdSerializer::class)
@JvmInline
value class PlanetId(val value: String) {
    init { requireBoundedId(value, "planet") }
}
object PlanetIdSerializer : KSerializer<PlanetId> by BoundedIdSerializer("PlanetId", "planet", ::PlanetId, PlanetId::value)

@Serializable(with = BeaconIdSerializer::class)
@JvmInline
value class BeaconId(val value: String) {
    init { requireBoundedId(value, "beacon") }
}
object BeaconIdSerializer : KSerializer<BeaconId> by BoundedIdSerializer("BeaconId", "beacon", ::BeaconId, BeaconId::value)

@Serializable(with = FleetIdSerializer::class)
@JvmInline
value class FleetId(val value: String) {
    init { requireBoundedId(value, "fleet") }
}
object FleetIdSerializer : KSerializer<FleetId> by BoundedIdSerializer("FleetId", "fleet", ::FleetId, FleetId::value)

@Serializable(with = UnitIdSerializer::class)
@JvmInline
value class UnitId(val value: String) {
    init { requireBoundedId(value, "unit") }
}
object UnitIdSerializer : KSerializer<UnitId> by BoundedIdSerializer("UnitId", "unit", ::UnitId, UnitId::value)

@Serializable(with = LeaderIdSerializer::class)
@JvmInline
value class LeaderId(val value: String) {
    init { requireBoundedId(value, "leader") }
}
object LeaderIdSerializer : KSerializer<LeaderId> by BoundedIdSerializer("LeaderId", "leader", ::LeaderId, LeaderId::value)

@Serializable(with = TechIdSerializer::class)
@JvmInline
value class TechId(val value: String) {
    init { requireBoundedId(value, "tech") }
}
object TechIdSerializer : KSerializer<TechId> by BoundedIdSerializer("TechId", "tech", ::TechId, TechId::value)

@Serializable(with = DesignIdSerializer::class)
@JvmInline
value class DesignId(val value: String) {
    init { requireBoundedId(value, "design") }
}
object DesignIdSerializer : KSerializer<DesignId> by BoundedIdSerializer("DesignId", "design", ::DesignId, DesignId::value)

@Serializable(with = ComponentIdSerializer::class)
@JvmInline
value class ComponentId(val value: String) {
    init { requireBoundedId(value, "component") }
}
object ComponentIdSerializer : KSerializer<ComponentId> by BoundedIdSerializer("ComponentId", "component", ::ComponentId, ComponentId::value)

@Serializable(with = ResolutionIdSerializer::class)
@JvmInline
value class ResolutionId(val value: String) {
    init { requireBoundedId(value, "resolution") }
}
object ResolutionIdSerializer : KSerializer<ResolutionId> by BoundedIdSerializer("ResolutionId", "resolution", ::ResolutionId, ResolutionId::value)

@Serializable(with = EventIdSerializer::class)
@JvmInline
value class EventId(val value: String) {
    init { requireBoundedId(value, "event") }
}
object EventIdSerializer : KSerializer<EventId> by BoundedIdSerializer("EventId", "event", ::EventId, EventId::value)

@Serializable(with = ChoiceIdSerializer::class)
@JvmInline
value class ChoiceId(val value: String) {
    init { requireBoundedId(value, "choice") }
}
object ChoiceIdSerializer : KSerializer<ChoiceId> by BoundedIdSerializer("ChoiceId", "choice", ::ChoiceId, ChoiceId::value)

@Serializable(with = DisplayNameSerializer::class)
@JvmInline
value class DisplayName private constructor(val text: String) {
    companion object {
        const val MAX_CHARS = 48
        const val MAX_UTF8_BYTES = 128

        internal fun requireCanonical(text: String) {
            require(text.length <= MAX_CHARS && text == parse(text).text)
        }

        fun parse(text: String): DisplayName {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) throw IllegalArgumentException("Display name must not be blank")
            if (trimmed.length > MAX_CHARS) throw IllegalArgumentException("Display name exceeds $MAX_CHARS characters")
            if (trimmed.toByteArray(Charsets.UTF_8).size > MAX_UTF8_BYTES) {
                throw IllegalArgumentException("Display name exceeds $MAX_UTF8_BYTES UTF-8 bytes")
            }
            if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) {
                throw IllegalArgumentException("Display name must not contain control characters")
            }
            return DisplayName(trimmed)
        }
    }
}

object DisplayNameSerializer : KSerializer<DisplayName> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("DisplayName", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: DisplayName) = encoder.encodeString(value.text)
    override fun deserialize(decoder: Decoder): DisplayName = try {
        DisplayName.parse(decoder.decodeString())
    } catch (e: IllegalArgumentException) {
        throw SerializationException(e.message)
    }
}

@Serializable(with = TaxPercentSerializer::class)
@JvmInline
value class TaxPercent private constructor(val value: Int) {
    companion object {
        fun from(n: Int): TaxPercent {
            if (n !in 0..50) throw IllegalArgumentException("Tax rate must be in 0..50")
            return TaxPercent(n)
        }
    }
}

object TaxPercentSerializer : KSerializer<TaxPercent> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("TaxPercent", PrimitiveKind.INT)
    override fun serialize(encoder: Encoder, value: TaxPercent) = encoder.encodeInt(value.value)
    override fun deserialize(decoder: Decoder): TaxPercent = try {
        TaxPercent.from(decoder.decodeInt())
    } catch (e: IllegalArgumentException) {
        throw SerializationException(e.message)
    }
}

@Serializable(with = WeightSerializer::class)
@JvmInline
value class Weight private constructor(val value: Int) {
    companion object {
        fun from(n: Int): Weight {
            if (n !in 0..100) throw IllegalArgumentException("Allocation weight must be in 0..100")
            return Weight(n)
        }
    }
}

object WeightSerializer : KSerializer<Weight> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Weight", PrimitiveKind.INT)
    override fun serialize(encoder: Encoder, value: Weight) = encoder.encodeInt(value.value)
    override fun deserialize(decoder: Decoder): Weight = try {
        Weight.from(decoder.decodeInt())
    } catch (e: IllegalArgumentException) {
        throw SerializationException(e.message)
    }
}

@Serializable(with = CellSerializer::class)
class Cell private constructor(val x: Int, val y: Int) {
    override fun equals(other: Any?): Boolean = other is Cell && x == other.x && y == other.y
    override fun hashCode(): Int = 31 * x + y
    override fun toString(): String = "Cell($x,$y)"

    companion object {
        const val WIDTH = 10
        const val HEIGHT = 7

        fun at(x: Int, y: Int): Cell {
            if (x !in 0 until WIDTH || y !in 0 until HEIGHT) {
                throw IllegalArgumentException("Cell ($x, $y) outside tactical grid 0..${WIDTH - 1} x 0..${HEIGHT - 1}")
            }
            return Cell(x, y)
        }
    }
}

object CellSerializer : KSerializer<Cell> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("Cell") {
        element<Int>("x")
        element<Int>("y")
    }

    override fun serialize(encoder: Encoder, value: Cell) {
        encoder.encodeStructure(descriptor) {
            encodeIntElement(descriptor, 0, value.x)
            encodeIntElement(descriptor, 1, value.y)
        }
    }

    override fun deserialize(decoder: Decoder): Cell {
        var x: Int? = null
        var y: Int? = null
        decoder.decodeStructure(descriptor) {
            while (true) {
                when (val index = decodeElementIndex(descriptor)) {
                    0 -> x = decodeIntElement(descriptor, 0)
                    1 -> y = decodeIntElement(descriptor, 1)
                    CompositeDecoder.DECODE_DONE -> break
                    else -> throw SerializationException("Unexpected field index $index in Cell")
                }
            }
        }
        val rx = x ?: throw SerializationException("Missing Cell.x")
        val ry = y ?: throw SerializationException("Missing Cell.y")
        return try {
            Cell.at(rx, ry)
        } catch (e: IllegalArgumentException) {
            throw SerializationException(e.message)
        }
    }
}

@Serializable(with = BlueprintSpecSerializer::class)
class BlueprintSpec private constructor(
    val name: DisplayName,
    val hull: HullSize,
    val components: List<ComponentId>
) {
    override fun equals(other: Any?): Boolean =
        other is BlueprintSpec && name == other.name && hull == other.hull && components == other.components

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + hull.hashCode()
        result = 31 * result + components.hashCode()
        return result
    }

    override fun toString(): String = "BlueprintSpec(name=${name.text}, hull=$hull, components=$components)"

    companion object {
        const val MAX_COMPONENTS = 14

        fun from(name: DisplayName, hull: HullSize, parts: List<ComponentId>): BlueprintSpec {
            if (parts.isEmpty() || parts.size > MAX_COMPONENTS) {
                throw IllegalArgumentException("Blueprint must include 1..$MAX_COMPONENTS components")
            }
            return BlueprintSpec(name, hull, parts.toList())
        }
    }
}

object BlueprintSpecSerializer : KSerializer<BlueprintSpec> {
    private val partsSerializer = ListSerializer(ComponentIdSerializer)
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("BlueprintSpec") {
        element("name", DisplayNameSerializer.descriptor)
        element("hull", HullSize.serializer().descriptor)
        element("components", partsSerializer.descriptor)
    }

    override fun serialize(encoder: Encoder, value: BlueprintSpec) {
        encoder.encodeStructure(descriptor) {
            encodeSerializableElement(descriptor, 0, DisplayNameSerializer, value.name)
            encodeSerializableElement(descriptor, 1, HullSize.serializer(), value.hull)
            encodeSerializableElement(descriptor, 2, partsSerializer, value.components)
        }
    }

    override fun deserialize(decoder: Decoder): BlueprintSpec {
        var name: DisplayName? = null
        var hull: HullSize? = null
        var components: List<ComponentId>? = null
        decoder.decodeStructure(descriptor) {
            while (true) {
                when (val index = decodeElementIndex(descriptor)) {
                    0 -> name = decodeSerializableElement(descriptor, 0, DisplayNameSerializer)
                    1 -> hull = decodeSerializableElement(descriptor, 1, HullSize.serializer())
                    2 -> components = decodeSerializableElement(descriptor, 2, partsSerializer)
                    CompositeDecoder.DECODE_DONE -> break
                    else -> throw SerializationException("Unexpected field index $index in BlueprintSpec")
                }
            }
        }
        val rName = name ?: throw SerializationException("Missing BlueprintSpec.name")
        val rHull = hull ?: throw SerializationException("Missing BlueprintSpec.hull")
        val rParts = components ?: throw SerializationException("Missing BlueprintSpec.components")
        return try {
            BlueprintSpec.from(rName, rHull, rParts)
        } catch (e: IllegalArgumentException) {
            throw SerializationException(e.message)
        }
    }
}

@Serializable
sealed interface Order {
    @Serializable @SerialName("empire") data class Empire(val op: EmpireOp) : Order
    @Serializable @SerialName("colony") data class Colony(val id: PlanetId, val op: ColonyOp) : Order
    @Serializable @SerialName("system") data class System(val id: BeaconId, val op: SystemOp) : Order
    @Serializable @SerialName("at_planet") data class AtPlanet(val id: PlanetId, val op: OrbitOp) : Order
    @Serializable @SerialName("fleet") data class Fleet(val id: FleetId, val op: FleetOp) : Order
    @Serializable @SerialName("contact") data class Contact(val other: EmpireId, val op: ForeignOp) : Order
    @Serializable @SerialName("ballot") data class Ballot(val resolution: ResolutionId, val aye: Boolean) : Order
    @Serializable @SerialName("battle") data class Battle(val op: BattleOp) : Order
    @Serializable @SerialName("landing") data class Landing(val op: LandingOp) : Order
    @Serializable @SerialName("event") data class Event(val event: EventId, val op: EventOp) : Order
    @Serializable @SerialName("end_strategy_turn") data object EndStrategyTurn : Order
}

@Serializable
sealed interface EmpireOp {
    @Serializable @SerialName("government") data class Government(val value: GovernmentType) : EmpireOp
    @Serializable @SerialName("policy") data class Policy(val edict: PolicyEdict, val on: Boolean) : EmpireOp
    @Serializable @SerialName("tax") data class Tax(val rate: TaxPercent) : EmpireOp
    @Serializable @SerialName("directive") data class Directive(val value: ResearchDirective) : EmpireOp
    @Serializable @SerialName("research") data class Research(val tech: TechId) : EmpireOp
    @Serializable @SerialName("recruit") data class Recruit(val candidate: LeaderId) : EmpireOp
    @Serializable @SerialName("market") data class Market(val resource: Resource, val side: MarketSide) : EmpireOp
    @Serializable @SerialName("blueprint") data class Blueprint(val spec: BlueprintSpec) : EmpireOp
}

@Serializable
enum class Resource { ALLOYS, NEUTRONIUM, XENON, ANTIMATTER }

@Serializable
enum class MarketSide { BUY, SELL }

@Serializable
sealed interface ColonyOp {
    @Serializable @SerialName("allocate") data class Allocate(val food: Weight, val industry: Weight, val research: Weight) : ColonyOp
    @Serializable @SerialName("governor") data class Governor(val on: Boolean) : ColonyOp
    @Serializable @SerialName("enqueue") data class Enqueue(val project: Project) : ColonyOp
    @Serializable @SerialName("rush") data object Rush : ColonyOp
}

@Serializable
sealed interface Project {
    @Serializable @SerialName("building") data class Building(val type: BuildingType) : Project
    @Serializable @SerialName("hull") data class Hull(val hull: HullSize) : Project
    @Serializable @SerialName("blueprint") data class Blueprint(val myDesign: DesignId) : Project
    @Serializable @SerialName("terraform") data object Terraform : Project
    @Serializable @SerialName("mega") data class Mega(val type: MegastructureType) : Project
}

@Serializable
enum class SystemOp { SCAN, MINE, STARBASE, MERGE }

@Serializable
enum class OrbitOp { SETTLE, ENGAGE, LAND }

@Serializable
sealed interface FleetOp {
    @Serializable @SerialName("send") data class Send(val destination: BeaconId) : FleetOp
    @Serializable @SerialName("formation") data class Formation(val value: BattleFormation) : FleetOp
    @Serializable @SerialName("explore") data class Explore(val on: Boolean) : FleetOp
}

@Serializable
enum class TreatyIntent {
    DECLARE_WAR,
    PROPOSE_PEACE,
    ALLY,
    NON_AGGRESSION,
    TRADE,
    RESEARCH_PACT,
    BREAK_TREATY,
    ACCEPT_PROPOSAL,
    DECLINE_PROPOSAL
}

@Serializable
sealed interface ForeignOp {
    @Serializable @SerialName("treaty") data class Treaty(val intent: TreatyIntent) : ForeignOp
    @Serializable @SerialName("spy") data class Spy(val mission: EspionageMission) : ForeignOp
}

@Serializable
sealed interface BattleOp {
    @Serializable @SerialName("move") data class Move(val own: UnitId, val to: Cell) : BattleOp
    @Serializable @SerialName("boost") data class Boost(val own: UnitId) : BattleOp
    @Serializable @SerialName("rotate") data class Rotate(val own: UnitId, val clockwise: Boolean) : BattleOp
    @Serializable @SerialName("fire") data class Fire(val own: UnitId, val target: UnitId) : BattleOp
    @Serializable @SerialName("end_round") data object EndRound : BattleOp
    @Serializable @SerialName("close") data object Close : BattleOp
}

@Serializable
sealed interface LandingOp {
    @Serializable @SerialName("tactic") data class Tactic(val value: InvasionTactic) : LandingOp
    @Serializable @SerialName("bombard") data object Bombard : LandingOp
    @Serializable @SerialName("wave") data object Wave : LandingOp
    @Serializable @SerialName("close") data object Close : LandingOp
}

@Serializable
sealed interface EventOp {
    @Serializable @SerialName("choose") data class Choose(val id: ChoiceId) : EventOp
    @Serializable @SerialName("acknowledge") data object Acknowledge : EventOp
}
