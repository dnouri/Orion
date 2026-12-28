package com.stellarorion.strategy.domain.engine

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.model.BuildingType
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.StarSystem
import kotlin.math.hypot

internal class SystemVisibility(world: GameState, empireId: String, rememberedPlanets: Set<String>) {
    val observed: Set<String> = world.systems.filter { world.observes(empireId, it) }.mapTo(mutableSetOf()) { it.id }
    val surveyed: Set<String> = world.systems.filter { system ->
        system.id in observed || empireId in system.exploredBy || system.planets.any { it.id in rememberedPlanets }
    }.mapTo(mutableSetOf()) { it.id }

    fun knowsRoute(from: String, to: String): Boolean = from in surveyed && to in surveyed
}

internal fun GameState.observes(empireId: String, system: StarSystem): Boolean {
    if (!settings.enableFogOfWar || system.planets.any { it.owner == empireId }) return true
    if (fleets.any { it.empireId == empireId && it.originSystemId == system.id && it.targetSystemId == null }) return true
    return systems.any { home ->
        if (home.planets.none { it.owner == empireId }) return@any false
        val scanner = home.planets.any { it.owner == empireId && BuildingType.DEEP_SPACE_SCANNER in it.buildings }
        val range = if (scanner) GameData.SENSOR_RANGE_SCANNER else GameData.SENSOR_RANGE_COLONY
        hypot(home.x - system.x, home.y - system.y) <= range
    }
}
