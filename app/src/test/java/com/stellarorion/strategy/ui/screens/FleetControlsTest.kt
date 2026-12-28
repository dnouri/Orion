package com.stellarorion.strategy.ui.screens

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import com.stellarorion.strategy.domain.view.*
import com.stellarorion.strategy.ui.BoardInteraction
import com.stellarorion.strategy.ui.playerFleets
import org.junit.Assert.*
import org.junit.Test

class FleetControlsTest {
    @Test
    fun unknownTransitStaysInTheRosterButNotInOrbitOrOnTheMap() {
        val base = GameEngine.createNewGame(RaceId.TERRAN, GameSettings(aiCount = 0))
        val me = base.playerEmpireId
        val home = base.fleets.single().originSystemId
        val destination = base.systems.first { it.id != home }.id
        val fleet = base.fleets.single().copy(x = 0.1f, y = 0.1f)
        val guard = fleet.copy(id = "guard", ships = listOf(FleetShip("destroyer", 1)))
        val ready = base.copy(
            fleets = listOf(guard, fleet),
            systems = base.systems.map { system ->
                when (system.id) {
                    home -> system.copy(x = fleet.x, y = fleet.y, wormholeTargetId = destination)
                    destination -> system.copy(x = 0.9f, y = 0.9f, exploredBy = emptyList(), wormholeTargetId = home)
                    else -> system.copy(wormholeTargetId = null)
                }
            }
        )
        fun interaction(state: GameState): BoardInteraction {
            val view = SeatProjector.project(state, Seat.HOST, mapOf(Seat.HOST to me), emptyMap())
            return BoardInteraction(view.toUiGameBoard(1, BoardSource.HOSTED_ONLINE, true), orderPending = false)
        }
        val before = interaction(ready)
        val docked = before.playerFleets(before.board.gameState)
        assertEquals(listOf(home), docked.mergeableSystems())
        assertTrue(docked.all { it.stationedAt == home && !it.canDispatchTo(home) && it.mapSystemId == home })

        val send = Order.Fleet(FleetId(fleet.id), FleetOp.Send(BeaconId(destination)))
        val dispatched = (OrderRules.apply(ready, me, send) as RuleResult.Accepted).next
        val after = interaction(dispatched)
        val map = after.board.gameState
        val roster = after.playerFleets(map)
        assertEquals(2, roster.size)
        assertEquals(guard.id, map.fleets.single().id)
        assertEquals(guard.id, roster.single { it.stationedAt == home }.id.value)
        assertTrue(roster.none { it.stationedAt == home && it.colonyShips > 0 })
        assertTrue(roster.mergeableSystems().isEmpty())
        val moving = roster.single { it.id.value == fleet.id }
        assertEquals("In transit. Destination and arrival time unknown.", moving.statusText(map.systems))
        assertNull(moving.mapSystemId)
        assertTrue(moving.canDispatchTo(home))
        assertFalse(moving.canFightInOrbit)

        val revealed = interaction(dispatched.copy(settings = dispatched.settings.copy(enableFogOfWar = false)))
        val visibleMap = revealed.board.gameState
        val known = revealed.playerFleets(visibleMap).single { it.id == moving.id }
        assertEquals(destination, known.mapSystemId)
        assertFalse(known.canDispatchTo(destination))
        assertEquals(destination, visibleMap.fleets.single { it.id == fleet.id }.targetSystemId)
        assertEquals(known, dispatched.localPlayerFleets().single { it.id == moving.id })
    }
}
