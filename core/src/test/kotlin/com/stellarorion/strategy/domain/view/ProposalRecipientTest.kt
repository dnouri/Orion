package com.stellarorion.strategy.domain.view

import com.stellarorion.strategy.domain.engine.GameEngine
import com.stellarorion.strategy.domain.model.*
import com.stellarorion.strategy.domain.order.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ProposalRecipientTest {
    @Test
    fun onlyTheAddressedHumanCanSeeAndAnswerAnOfferAndSavesKeepTheOldShape() {
        val base = GameEngine.createNewGame(
            RaceId.TERRAN,
            GameSettings(humanPlayerCount = 2, aiCount = 4, randomEventsEnabled = false)
        )
        val host = base.playerEmpireId
        val recipient = base.empires.single { it.isPlayer && it.id != host }.id
        val mapping = mapOf(Seat.HOST to host, Seat.TWO to recipient)
        val ready = base.copy(
            playerEmpireId = recipient,
            activeHumanIndex = 1,
            empires = base.empires.map {
                if (it.isPlayer) it.copy(relations = it.relations.mapValues { 100 })
                else it.copy(relations = mapOf(host to 0, recipient to 100))
            }
        )
        val offered = generateSequence { GameEngine.processNextTurn(ready).nextState }
            .take(64).first { it.pendingProposal != null }
        val proposal = offered.pendingProposal!!
        assertEquals(recipient, proposal.targetEmpireId)
        val json = Json { encodeDefaults = true }
        val save = json.encodeToString(offered)
        val legacy = offered.copy(pendingProposal = proposal.copy(targetEmpireId = null))
        assertFalse(save.contains("targetEmpireId"))
        assertEquals(json.encodeToString(legacy), save)
        assertEquals(legacy, json.decodeFromString<GameState>(save))

        fun view(world: GameState, seat: Seat) = SeatProjector.project(world, seat, mapping, emptyMap())
        assertNull(view(offered, Seat.HOST).public.pendingProposal)
        assertNull(view(offered, Seat.TWO).public.pendingProposal)
        val next = (OrderRules.apply(offered, host, Order.EndStrategyTurn) as RuleResult.Accepted).next
        val addressed = view(next, Seat.TWO)
        assertEquals(proposal.fromEmpireId, addressed.public.pendingProposal?.from?.value)
        assertEquals(recipient, addressed.toUiGameBoard(2, BoardSource.JOINED_ONLINE, true).gameState.pendingProposal?.targetEmpireId)
        SeatViewValidator.validate(addressed)
        for (intent in listOf(TreatyIntent.ACCEPT_PROPOSAL, TreatyIntent.DECLINE_PROPOSAL)) {
            val answer = Order.Contact(EmpireId(proposal.fromEmpireId), ForeignOp.Treaty(intent))
            assertEquals(RuleResult.Rejected(Reason.UNAVAILABLE), OrderRules.apply(offered, host, answer))
            val answered = OrderRules.apply(next, recipient, answer) as RuleResult.Accepted
            assertNull(answered.next.pendingProposal)
        }
    }
}
