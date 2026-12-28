package com.stellarorion.strategy.network

import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.order.OwnNotice
import com.stellarorion.strategy.domain.order.Reason
import com.stellarorion.strategy.domain.view.GuestSeat
import com.stellarorion.strategy.domain.view.SeatView
import com.stellarorion.strategy.domain.view.SeatViewValidator
import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.WireJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.ProtocolException

internal const val WIRE_VERSION = 2
internal const val MAX_HANDSHAKE_BYTES = 2 * 1024
internal const val MAX_COMMAND_BYTES = 4 * 1024
internal const val MAX_CHAT_UTF8_BYTES = 256
internal const val MAX_CHAT_FRAME_BYTES = 1024
internal const val MAX_VIEW_FRAME_BYTES = 512 * 1024

internal enum class GuestPhase { PREAUTH, PENDING, LOBBY, PLAYING }
internal enum class HostPhase { AWAITING, ADMITTED, PLAYING }

@Serializable
internal sealed interface GuestFrame {
    @Serializable
    @SerialName("present")
    data class Present(
        val ticket: ByteArray,
        val profile: PlayerProfile,
        val version: Int = WIRE_VERSION
    ) : GuestFrame {
        init {
            require(version == WIRE_VERSION && ticket.size == 32)
        }
    }

    @Serializable
    @SerialName("submit")
    data class Submit(
        val seq: Long,
        val basedOn: Long,
        val order: Order,
        val version: Int = WIRE_VERSION
    ) : GuestFrame {
        init { require(version == WIRE_VERSION && seq > 0 && basedOn > 0) }
    }

    @Serializable
    @SerialName("chat")
    data class Chat(val text: String, val version: Int = WIRE_VERSION) : GuestFrame {
        init { require(version == WIRE_VERSION) }
    }

    @Serializable
    @SerialName("pong")
    data class Pong(val version: Int = WIRE_VERSION) : GuestFrame {
        init { require(version == WIRE_VERSION) }
    }
}

@Serializable
internal sealed interface WireResult {
    @Serializable
    @SerialName("accepted")
    data class Accepted(val revision: Long, val notice: OwnNotice?) : WireResult {
        init { require(revision > 0) }
    }

    @Serializable
    @SerialName("rejected")
    data class Rejected(val revision: Long, val reason: Reason) : WireResult {
        init { require(revision >= 0) }
    }
}

@Serializable
internal sealed interface HostFrame {
    @Serializable
    @SerialName("admitted")
    data class Admitted(val seat: GuestSeat, val version: Int = WIRE_VERSION) : HostFrame {
        init { require(version == WIRE_VERSION) }
    }

    @Serializable
    @SerialName("lobby")
    data class Lobby(
        val label: String,
        val players: List<LobbyPlayer>,
        val version: Int = WIRE_VERSION
    ) : HostFrame {
        init {
            require(version == WIRE_VERSION && players.size in 1..4)
            require(label.isNotBlank() && label == label.trim() && label.length <= PlayerProfile.MAX_NAME_CHARS &&
                label.toByteArray(Charsets.UTF_8).size <= PlayerProfile.MAX_NAME_UTF8_BYTES &&
                label.none { it.code < 0x20 || it.code == 0x7f })
            require(players.map { it.seat }.distinct().size == players.size)
            require(players.count { it.seat == com.stellarorion.strategy.domain.view.Seat.HOST } == 1)
        }
    }

    @Serializable
    @SerialName("position")
    data class Position(
        val revision: Long,
        val view: SeatView,
        val version: Int = WIRE_VERSION
    ) : HostFrame {
        init { require(version == WIRE_VERSION && revision > 0) }
    }

    @Serializable
    @SerialName("reply")
    data class Reply(
        val seq: Long,
        val result: WireResult,
        val positionRevision: Long,
        val view: SeatView,
        val version: Int = WIRE_VERSION
    ) : HostFrame {
        init { require(version == WIRE_VERSION && seq > 0 && positionRevision > 0) }
    }

    @Serializable
    @SerialName("chat")
    data class Chat(val message: TableChat, val version: Int = WIRE_VERSION) : HostFrame {
        init { require(version == WIRE_VERSION) }
    }

    @Serializable
    @SerialName("closed")
    data class Closed(val version: Int = WIRE_VERSION) : HostFrame {
        init { require(version == WIRE_VERSION) }
    }

    @Serializable
    @SerialName("ping")
    data class Ping(val version: Int = WIRE_VERSION) : HostFrame {
        init { require(version == WIRE_VERSION) }
    }
}

internal val WireResult.revision: Long
    get() = when (this) {
        is WireResult.Accepted -> revision
        is WireResult.Rejected -> revision
    }

internal object TableWire {
    const val PRESENT = 1
    const val SUBMIT = 2
    const val GUEST_CHAT = 3
    const val PONG = 4
    const val ADMITTED = 65
    const val LOBBY = 66
    const val POSITION = 67
    const val REPLY = 68
    const val HOST_CHAT = 69
    const val CLOSED = 70
    const val PING = 71

    val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    fun guestLimit(kind: Int, route: Long, phase: GuestPhase, direct: Boolean): Int? {
        if (direct && route != 0L || !direct && route <= 0L) return null
        return when (kind) {
            PRESENT -> if (phase == GuestPhase.PREAUTH) MAX_HANDSHAKE_BYTES else null
            SUBMIT -> if (phase == GuestPhase.PLAYING) MAX_COMMAND_BYTES else null
            GUEST_CHAT -> if (phase == GuestPhase.LOBBY || phase == GuestPhase.PLAYING) MAX_CHAT_FRAME_BYTES else null
            PONG -> if (phase != GuestPhase.PREAUTH) 64 else null
            else -> null
        }
    }

    fun hostLimit(kind: Int, route: Long, phase: HostPhase, direct: Boolean): Int? {
        if (direct && route != 0L || !direct && route != 0L) return null
        return when (kind) {
            ADMITTED -> if (phase == HostPhase.AWAITING) MAX_HANDSHAKE_BYTES else null
            LOBBY -> if (phase == HostPhase.ADMITTED) MAX_HANDSHAKE_BYTES else null
            POSITION, REPLY -> if (phase != HostPhase.AWAITING) MAX_VIEW_FRAME_BYTES else null
            HOST_CHAT -> if (phase != HostPhase.AWAITING) MAX_CHAT_FRAME_BYTES else null
            CLOSED, PING -> 64
            else -> null
        }
    }

    fun decodeGuest(packet: Packet, phase: GuestPhase, direct: Boolean): GuestFrame {
        requireAllowed(guestLimit(packet.kind, packet.route, phase, direct), packet.body.size)
        val frame = decode(packet.body, GuestFrame.serializer())
        val expected = when (frame) {
            is GuestFrame.Present -> PRESENT
            is GuestFrame.Submit -> SUBMIT
            is GuestFrame.Chat -> GUEST_CHAT
            is GuestFrame.Pong -> PONG
        }
        if (expected != packet.kind) throw ProtocolException("Packet kind and body disagree")
        if (frame is GuestFrame.Chat) validateChat(frame.text)
        return frame
    }

    fun decodeHost(packet: Packet, phase: HostPhase, direct: Boolean): HostFrame {
        requireAllowed(hostLimit(packet.kind, packet.route, phase, direct), packet.body.size)
        val frame = decode(packet.body, HostFrame.serializer())
        val expected = when (frame) {
            is HostFrame.Admitted -> ADMITTED
            is HostFrame.Lobby -> LOBBY
            is HostFrame.Position -> POSITION
            is HostFrame.Reply -> REPLY
            is HostFrame.Chat -> HOST_CHAT
            is HostFrame.Closed -> CLOSED
            is HostFrame.Ping -> PING
        }
        if (expected != packet.kind) throw ProtocolException("Packet kind and body disagree")
        when (frame) {
            is HostFrame.Position -> SeatViewValidator.validate(frame.view)
            is HostFrame.Reply -> SeatViewValidator.validate(frame.view)
            else -> Unit
        }
        if (frame is HostFrame.Chat) validateChat(frame.message.text)
        return frame
    }

    fun guest(frame: GuestFrame, route: Long = 0): Packet {
        val kind = when (frame) {
            is GuestFrame.Present -> PRESENT
            is GuestFrame.Submit -> SUBMIT
            is GuestFrame.Chat -> GUEST_CHAT
            is GuestFrame.Pong -> PONG
        }
        val limit = when (frame) {
            is GuestFrame.Present -> MAX_HANDSHAKE_BYTES
            is GuestFrame.Submit -> MAX_COMMAND_BYTES
            is GuestFrame.Chat -> MAX_CHAT_FRAME_BYTES
            is GuestFrame.Pong -> 64
        }
        return packet(kind, GuestFrame.serializer(), frame, limit, route)
    }

    fun host(frame: HostFrame, route: Long = 0): Packet {
        val kind = when (frame) {
            is HostFrame.Admitted -> ADMITTED
            is HostFrame.Lobby -> LOBBY
            is HostFrame.Position -> POSITION
            is HostFrame.Reply -> REPLY
            is HostFrame.Chat -> HOST_CHAT
            is HostFrame.Closed -> CLOSED
            is HostFrame.Ping -> PING
        }
        val limit = when (frame) {
            is HostFrame.Admitted, is HostFrame.Lobby -> MAX_HANDSHAKE_BYTES
            is HostFrame.Position, is HostFrame.Reply -> MAX_VIEW_FRAME_BYTES
            is HostFrame.Chat -> MAX_CHAT_FRAME_BYTES
            is HostFrame.Closed, is HostFrame.Ping -> 64
        }
        return packet(kind, HostFrame.serializer(), frame, limit, route)
    }

    private fun <T> packet(
        kind: Int,
        serializer: kotlinx.serialization.KSerializer<T>,
        frame: T,
        limit: Int,
        route: Long
    ): Packet {
        val body = json.encodeToString(serializer, frame).toByteArray(Charsets.UTF_8)
        if (body.size !in 1..limit) throw ProtocolException("Frame exceeds its $limit-byte budget")
        return Packet(kind, body, route)
    }

    private fun <T> decode(body: ByteArray, serializer: kotlinx.serialization.KSerializer<T>): T {
        val text = WireJson.preflight(body)
        return try {
            json.decodeFromString(serializer, text)
        } catch (failure: Exception) {
            throw ProtocolException("Strict frame decode failed").apply { initCause(failure) }
        }
    }

    private fun requireAllowed(limit: Int?, actual: Int) {
        if (limit == null || actual !in 1..limit) throw ProtocolException("Frame is forbidden or oversized")
    }
}

internal fun validateChat(text: String) {
    val valid = text.isNotBlank() && text.toByteArray(Charsets.UTF_8).size <= MAX_CHAT_UTF8_BYTES &&
        text.none { it.code < 0x20 || it.code == 0x7f }
    if (!valid) throw ProtocolException("Chat must be printable and at most 256 UTF-8 bytes")
}

internal fun validChat(text: String): Boolean = try {
    validateChat(text)
    true
} catch (_: ProtocolException) {
    false
}
