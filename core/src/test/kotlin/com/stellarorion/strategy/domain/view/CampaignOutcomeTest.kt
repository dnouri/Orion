package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GameStateStatus
import com.stellarorion.strategy.domain.model.GalaxySize
import com.stellarorion.strategy.domain.model.RaceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CampaignOutcomeTest {
    @Test
    fun onlyTheWinningSeatReceivesVictory() {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(galaxySize = GalaxySize.SMALL, humanPlayerCount = 2, aiCount = 1)
        )
        val host = base.empires.first { it.isPlayer }
        val guest = base.empires.first { it.isPlayer && it.id != host.id }
        val world = base.copy(
            status = GameStateStatus.VICTORY,
            playerEmpireId = host.id,
            victoryType = "Scientific Ascension"
        )
        val seats = mapOf(Seat.HOST to host.id, Seat.TWO to guest.id)
        val hostView = SeatProjector.project(world, Seat.HOST, seats, emptyMap())
        val guestView = SeatProjector.project(world, Seat.TWO, seats, emptyMap())

        assertEquals(CampaignOutcome.VICTORY, hostView.public.outcome)
        assertEquals("Scientific Ascension", hostView.public.terminalResult)
        assertEquals(CampaignOutcome.DEFEAT, guestView.public.outcome)
        assertTrue(guestView.public.terminalResult!!.contains(host.name))
        assertEquals(GameStateStatus.DEFEAT, guestView.toUiGameBoard(1, BoardSource.JOINED_ONLINE, false).gameState.status)
    }
}
