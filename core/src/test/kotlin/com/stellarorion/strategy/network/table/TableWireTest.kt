package com.stellarorion.strategy.network.table

import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.network.GuestFrame
import com.stellarorion.strategy.network.HostFrame
import com.stellarorion.strategy.network.HostPhase
import com.stellarorion.strategy.network.LobbyPlayer
import com.stellarorion.strategy.network.GuestPhase
import com.stellarorion.strategy.network.PlayerProfile
import com.stellarorion.strategy.network.TableWire
import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.validChat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ProtocolException

class TableWireTest {
    @Test
    fun guestFramesRejectLegacyStateWrongVersionUnknownFieldsWrongPhaseAndKindMismatch() {
        val legacy = TableWire.json.encodeToString(GameState.serializer(), GameState()).toByteArray()
        assertThrows(ProtocolException::class.java) {
            TableWire.decodeGuest(Packet(TableWire.SUBMIT, legacy), GuestPhase.PLAYING, direct = true)
        }
        assertThrows(ProtocolException::class.java) {
            TableWire.decodeGuest(
                Packet(TableWire.PONG, """{"kind":"pong","version":3}""".toByteArray()),
                GuestPhase.LOBBY,
                direct = true
            )
        }
        assertThrows(ProtocolException::class.java) {
            TableWire.decodeGuest(
                Packet(TableWire.PONG, """{"kind":"pong","version":2,"sender":"two"}""".toByteArray()),
                GuestPhase.LOBBY,
                direct = true
            )
        }
        val submit = TableWire.guest(GuestFrame.Submit(1, 1, Order.EndStrategyTurn))
        assertThrows(ProtocolException::class.java) {
            TableWire.decodeGuest(submit, GuestPhase.PREAUTH, direct = true)
        }
        val pong = TableWire.guest(GuestFrame.Pong())
        assertThrows(ProtocolException::class.java) {
            TableWire.decodeGuest(Packet(TableWire.SUBMIT, pong.body), GuestPhase.PLAYING, direct = true)
        }
        assertThrows(ProtocolException::class.java) {
            TableWire.decodeGuest(Packet(99, byteArrayOf(1)), GuestPhase.PLAYING, direct = true)
        }
    }

    @Test
    fun hostFramesRejectLobbyAfterPlayBegins() {
        val lobby = TableWire.host(HostFrame.Lobby(
            "Orion",
            listOf(LobbyPlayer(Seat.HOST, PlayerProfile("Host", RaceId.TERRAN)))
        ))
        assertThrows(ProtocolException::class.java) {
            TableWire.decodeHost(lobby, HostPhase.PLAYING, direct = true)
        }
    }

    @Test
    fun profilesAndChatEnforcePrintableBoundsAndUtf8Bytes() {
        assertThrows(IllegalArgumentException::class.java) { PlayerProfile(" ", RaceId.TERRAN) }
        assertThrows(IllegalArgumentException::class.java) { PlayerProfile("bad\nname", RaceId.TERRAN) }
        assertThrows(IllegalArgumentException::class.java) { PlayerProfile("Custom", RaceId.CUSTOM) }
        assertThrows(IllegalArgumentException::class.java) { PlayerProfile("x".repeat(49), RaceId.TERRAN) }
        assertTrue(validChat("é".repeat(128)))
        assertFalse(validChat("é".repeat(129)))
        assertFalse(validChat("line\nbreak"))
        assertFalse(validChat(" "))
    }
}
