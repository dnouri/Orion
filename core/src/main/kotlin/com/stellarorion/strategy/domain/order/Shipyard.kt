package com.stellarorion.strategy.domain.order

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.model.ComponentType
import com.stellarorion.strategy.domain.model.SpecialModule
import kotlinx.serialization.Serializable
import kotlin.math.max

@Serializable
data class DesignQuote(
    val space: Int,
    val slots: Int,
    val attack: Int,
    val defense: Int,
    val hp: Int,
    val speed: Int,
    val cost: Int,
    val special: SpecialModule
)

object Shipyard {
    private val componentById = GameData.SHIP_COMPONENTS.associateBy { it.id }

    fun quote(spec: BlueprintSpec, knownTechs: Set<TechId>): DesignQuote? {
        if (validateReason(spec, knownTechs) != null) return null
        val hullDef = GameData.SHIP_HULLS[spec.hull] ?: return null
        val comps = spec.components.mapNotNull { componentById[it.value] }
        val usedSpace = comps.sumOf { it.space }
        val attack = comps.filter { it.type == ComponentType.WEAPON }.sumOf { it.power } +
            comps.filter { it.type == ComponentType.COMPUTER }.sumOf { it.power / 2 }
        val defense = comps.filter { it.type == ComponentType.SHIELD || it.type == ComponentType.ARMOR }.sumOf { it.power }
        val hp = hullDef.hp + comps.filter { it.type == ComponentType.ARMOR }.sumOf { it.power }
        val speed = max(1, comps.filter { it.type == ComponentType.ENGINE }.sumOf { it.power } + 1)
        val cost = hullDef.cost + comps.sumOf { it.cost }
        val special = comps.firstOrNull { it.special != SpecialModule.NONE }?.special ?: SpecialModule.NONE
        return DesignQuote(
            space = usedSpace,
            slots = comps.size,
            attack = attack,
            defense = defense,
            hp = hp,
            speed = speed,
            cost = cost,
            special = special
        )
    }

    internal fun validateReason(spec: BlueprintSpec, knownTechs: Set<TechId>): Reason? {
        val hullDef = GameData.SHIP_HULLS[spec.hull] ?: return Reason.UNAVAILABLE
        val hullReq = hullDef.requiredTechId
        if (hullReq != null && TechId(hullReq) !in knownTechs) return Reason.UNAVAILABLE
        if (spec.components.isEmpty()) return Reason.UNAVAILABLE
        if (spec.components.size > hullDef.defaultSlots) return Reason.LIMIT

        val resolved = spec.components.map { id ->
            componentById[id.value] ?: return Reason.UNAVAILABLE
        }
        for (comp in resolved) {
            val req = comp.requiredTechId
            if (req != null && TechId(req) !in knownTechs) return Reason.UNAVAILABLE
        }
        if (resolved.sumOf { it.space } > hullDef.space) return Reason.LIMIT
        return null
    }
}
