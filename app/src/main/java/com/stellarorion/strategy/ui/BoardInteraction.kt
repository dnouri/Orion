package com.stellarorion.strategy.ui

import androidx.compose.runtime.compositionLocalOf
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.view.BoardSource
import com.stellarorion.strategy.domain.view.MyFleet
import com.stellarorion.strategy.domain.view.UiGameBoard
import com.stellarorion.strategy.domain.view.localPlayerFleets

data class BoardInteraction(
    val board: UiGameBoard,
    val orderPending: Boolean
) {
    val online: Boolean get() = board.source != BoardSource.LOCAL
    val canOrder: Boolean get() = board.canMove && !orderPending
}

internal fun BoardInteraction?.playerFleets(state: GameState): List<MyFleet> =
    this?.board?.observation?.ownFleets ?: state.localPlayerFleets()

val LocalBoardInteraction = compositionLocalOf<BoardInteraction?> { null }
