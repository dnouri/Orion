package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.data.GameData
import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.engine.SystemVisibility
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.BeaconId
import com.stellarorion.strategy.domain.order.FleetId
import com.stellarorion.strategy.domain.order.LeaderId

fun GameState.localPlayerFleets(): List<MyFleet> {
    val owner = empires.firstOrNull { it.id == playerEmpireId } ?: return emptyList()
    return fleets.filter { it.empireId == owner.id }.map { it.toMyFleet(owner, visibility = null) }
}

internal fun Fleet.toMyFleet(owner: Empire, visibility: SystemVisibility?): MyFleet {
    val journey = when {
        targetSystemId == null -> FleetJourney.Stationed
        visibility != null && !visibility.knowsRoute(originSystemId, targetSystemId) -> FleetJourney.UnknownTransit
        else -> FleetJourney.Transit(BeaconId(targetSystemId), x, y, progress, totalTurns, currentTurn)
    }
    val stacks = ships.map { ship ->
        ShipStack(
            designId = ship.designId,
            label = GameData.shipDisplayName(ship.designId, owner.customDesigns),
            hull = GameEngine.hullOf(ship.designId, owner),
            count = ship.count,
            veteran = ship.vetLevel,
            xp = ship.xp
        )
    }
    return MyFleet(
        id = FleetId(id),
        from = BeaconId(originSystemId),
        journey = journey,
        formation = formation,
        exploring = autoExplore,
        admiral = admiralId?.let(::LeaderId),
        ships = stacks,
        canFightInOrbit = journey == FleetJourney.Stationed && GameEngine.warshipStrength(this, owner) > 0,
        troopTransports = GameEngine.transportCount(this, owner),
        colonyShips = stacks.filter { it.hull == HullSize.COLONY_SHIP }.sumOf { it.count }
    )
}

val MyFleet.stationedAt: String?
    get() = from.value.takeIf { journey == FleetJourney.Stationed }

val MyFleet.mapSystemId: String?
    get() = when (val route = journey) {
        FleetJourney.Stationed -> from.value
        FleetJourney.UnknownTransit -> null
        is FleetJourney.Transit -> route.to.value
    }

fun MyFleet.canDispatchTo(systemId: String): Boolean = mapSystemId != systemId

fun MyFleet.statusText(systems: List<StarSystem>): String {
    fun name(beacon: BeaconId) = systems.firstOrNull { it.id == beacon.value }?.name ?: beacon.value
    return when (val route = journey) {
        FleetJourney.Stationed -> "Orbiting ${name(from)}"
        FleetJourney.UnknownTransit -> "In transit. Destination and arrival time unknown."
        is FleetJourney.Transit -> "En route: ${name(from)} -> ${name(route.to)} (${route.progress}%)"
    }
}

fun List<MyFleet>.mergeableSystems(): List<String> = mapNotNull { it.stationedAt }
    .groupingBy { it }.eachCount().filterValues { it > 1 }.keys.toList()
