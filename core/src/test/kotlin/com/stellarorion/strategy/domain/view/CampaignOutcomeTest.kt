package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.EmpireId
import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.network.HostLedger
import com.stellarorion.strategy.network.LedgerStartResult
import com.stellarorion.strategy.network.LedgerSubmitResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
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
        assertEquals("Scientific Ascension", guestView.public.terminalResult)
        assertEquals(EmpireId(host.id), guestView.public.winner)
        assertEquals(host.name, (guestView.others + guestView.me.card).single { it.id.value == host.id }.name)
        val guestBoard = guestView.toUiGameBoard(1, BoardSource.JOINED_ONLINE, false)
        assertEquals(GameStateStatus.DEFEAT, guestBoard.gameState.status)
        assertEquals(EmpireId(host.id), guestBoard.observation.campaignWinner)
    }

    @Test
    fun legalMultibyteWinnerNameDoesNotBlockWinningTurnOrLosingDisplay() = runBlocking {
        val legalName = "星".repeat(42) + "aa"
        assertEquals(128, legalName.toByteArray(Charsets.UTF_8).size)
        val faction = CustomRaceConfig(name = legalName)
        val seats = mapOf(Seat.HOST to RaceId.CUSTOM, Seat.TWO to RaceId.TERRAN)
        val settings = GameSettings(
            galaxySize = GalaxySize.SMALL,
            humanPlayerCount = 2,
            aiCount = 0,
            randomEventsEnabled = false,
            enableCrisis = false,
            customRace = faction
        )
        val mapping = HostLedger.defaultEmpireIds(seats.keys)
        val host = mapping.getValue(Seat.HOST)
        val guest = mapping.getValue(Seat.TWO)
        val opening = HostLedger().use { ledger ->
            val started = ledger.startGame(seats, settings, customRace = faction) as LedgerStartResult.Started
            assertEquals(legalName, started.views.getValue(Seat.HOST).me.card.name)
            ledger.snapshotForLocalSave()!!
        }
        val homeId = opening.systems.single { system -> system.planets.any { it.owner == host } }.id
        val winningSetup = opening.copy(
            playerEmpireId = guest,
            activeHumanIndex = 1,
            empires = opening.empires.map { empire ->
                if (empire.id != host) empire
                else empire.copy(researchedTechs = empire.researchedTechs + "mega_2")
            },
            systems = opening.systems.map { system ->
                if (system.id != homeId) system
                else system.copy(
                    megastructure = Megastructure(
                        id = MegastructureType.SCIENCE_NEXUS,
                        name = MegastructureType.SCIENCE_NEXUS.displayName,
                        systemId = homeId,
                        cost = MegastructureType.SCIENCE_NEXUS.cost,
                        progress = MegastructureType.SCIENCE_NEXUS.cost,
                        isComplete = true,
                        bonus = MegastructureType.SCIENCE_NEXUS.bonusDesc
                    )
                )
            }
        )
        HostLedger().use { ledger ->
            val started = ledger.startFromWorld(winningSetup, mapping) as LedgerStartResult.Started
            val result = ledger.submit(
                Seat.TWO,
                started.sessionGeneration,
                started.bindings.getValue(Seat.TWO),
                1,
                started.revision,
                Order.EndStrategyTurn
            ) as LedgerSubmitResult.Accepted
            val guestView = result.views.getValue(Seat.TWO)
            val hostView = result.views.getValue(Seat.HOST)
            assertEquals(CampaignOutcome.DEFEAT, guestView.public.outcome)
            assertEquals(CampaignOutcome.VICTORY, hostView.public.outcome)
            assertEquals("Scientific Ascension", guestView.public.terminalResult)
            assertEquals("Scientific Ascension", hostView.public.terminalResult)
            assertEquals(EmpireId(host), guestView.public.winner)
            assertEquals(EmpireId(host), hostView.public.winner)
            assertFalse(guestView.public.terminalResult!!.contains(legalName))
            assertEquals(legalName, (guestView.others + guestView.me.card).single { it.id.value == host }.name)
            val board = guestView.toUiGameBoard(result.revision, BoardSource.JOINED_ONLINE, false)
            assertEquals(GameStateStatus.DEFEAT, board.gameState.status)
            assertEquals("Scientific Ascension", board.gameState.victoryType)
            assertEquals(EmpireId(host), board.observation.campaignWinner)
        }
    }
}
