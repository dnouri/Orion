package com.stellarorion.strategy.ui

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.GameStateStatus
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.view.BoardSource
import org.junit.Assert.*
import org.junit.Test

class CampaignTableTransitionTest {
    @Test
    fun attachingToTheLobbyClearsEvenALoadedLocalCampaign() {
        val loaded = localBoard(GameEngine.createNewGame(RaceId.TERRAN, GameSettings()))
        assertEquals(GameStateStatus.PLAYING, loaded.gameState.status)
        assertTrue(loaded.gameState.systems.isNotEmpty())
        assertNull(loaded.resetForTableChange(attached = false))
        assertEquals(GameState(), loaded.resetForTableChange(attached = true))
        for (source in listOf(BoardSource.JOINED_ONLINE, BoardSource.HOSTED_ONLINE)) {
            assertEquals(GameState(), loaded.copy(source = source).resetForTableChange(attached = false))
        }
    }
}
