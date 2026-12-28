package com.stellarorion.strategy.ui

import androidx.compose.runtime.compositionLocalOf
import com.stellarorion.strategy.domain.view.BoardSource
import com.stellarorion.strategy.domain.view.UiGameBoard

data class BoardInteraction(
    val board: UiGameBoard,
    val orderPending: Boolean
) {
    val online: Boolean get() = board.source != BoardSource.LOCAL
    val canOrder: Boolean get() = board.canMove && !orderPending
}

val LocalBoardInteraction = compositionLocalOf<BoardInteraction?> { null }
