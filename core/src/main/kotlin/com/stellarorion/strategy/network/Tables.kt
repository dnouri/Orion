package com.stellarorion.strategy.network

import com.stellarorion.strategy.domain.model.GameSettings
import com.stellarorion.strategy.domain.model.GameState
import com.stellarorion.strategy.domain.model.RaceId
import com.stellarorion.strategy.domain.order.Order
import com.stellarorion.strategy.domain.order.OwnNotice
import com.stellarorion.strategy.domain.order.Reason
import com.stellarorion.strategy.domain.view.GuestSeat
import com.stellarorion.strategy.domain.view.Seat
import com.stellarorion.strategy.domain.view.SeatView
import com.stellarorion.strategy.network.transport.CertificatePin
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/** A player's display name and built-in race preference. Custom races belong to host setup only. */
@Serializable
data class PlayerProfile(val name: String, val race: RaceId) {
    init {
        validateProfileName(name)
        require(race != RaceId.CUSTOM) { "Guests may only use a built-in race" }
    }

    companion object {
        const val MAX_NAME_CHARS = 48
        const val MAX_NAME_UTF8_BYTES = 128
    }
}

private fun validateProfileName(name: String): String {
    require(name.isNotBlank() && name == name.trim()) { "Player name must be non-blank and trimmed" }
    require(name.length <= PlayerProfile.MAX_NAME_CHARS) { "Player name is too long" }
    require(name.toByteArray(Charsets.UTF_8).size <= PlayerProfile.MAX_NAME_UTF8_BYTES) { "Player name is too long" }
    require(name.none { it.code < 0x20 || it.code == 0x7f || Character.isISOControl(it) }) {
        "Player name must be printable"
    }
    return name
}

sealed interface HostRoute {
    /** The advertised host is copied into invitations. Port zero binds and advertises the actual listener port. */
    data class Direct(val bind: InetSocketAddress, val advertised: InetSocketAddress) : HostRoute {
        init {
            requireConcrete(advertised, allowPortZero = bind.port == 0)
            require(!bind.isUnresolved) { "The direct bind address must be resolved" }
            require(bind.port in 0..65535) { "Invalid direct bind port" }
            require(bind.port == 0 || bind.port == advertised.port) {
                "A bound direct port must match its advertised port"
            }
        }
    }

    /** The relay terminates TLS and can read routed game content. */
    class Relayed(
        val address: InetSocketAddress,
        val pin: CertificatePin,
        creatorCredential: ByteArray
    ) : HostRoute {
        val creatorCredential = creatorCredential.copyOf()

        init {
            requireConcrete(address)
            require(this.creatorCredential.size == 32) { "Expected a 32-byte relay creator credential" }
        }
    }
}

private fun requireConcrete(address: InetSocketAddress, allowPortZero: Boolean = false) {
    require(!address.isUnresolved) { "Invitation endpoints must be resolved" }
    require(address.port in (if (allowPortZero) 0 else 1)..65535) { "Invitation endpoints cannot use port 0" }
    require(!address.address.isAnyLocalAddress && !address.address.isMulticastAddress) {
        "Invitation endpoints must name a concrete unicast host"
    }
}

internal sealed interface InvitationRoute {
    data class Direct(val address: InetSocketAddress, val pin: CertificatePin) : InvitationRoute
    data class Relayed(
        val address: InetSocketAddress,
        val pin: CertificatePin,
        val roomId: ByteArray,
        val roomKey: ByteArray
    ) : InvitationRoute {
        init {
            require(roomId.size == 16 && roomKey.size == 32)
        }
    }
}

/** A private, one-use seat offer. Its text contains bearer credentials and must be shared privately. */
class Invitation internal constructor(
    internal val route: InvitationRoute,
    internal val ticket: ByteArray,
    val proposedSeat: GuestSeat,
    val expiresAtMillis: Long
) {
    init {
        require(ticket.size == 32 && expiresAtMillis > 0)
    }

    private val ticketCopy = ticket.copyOf()

    fun forSharing(): String = encodeInvitation(this)

    override fun toString(): String = "Invitation(<redacted>, seat=$proposedSeat)"

    internal fun ticketBytes(): ByteArray = ticketCopy.copyOf()

    internal fun consumeSecrets() {
        ticket.fill(0)
        ticketCopy.fill(0)
        (route as? InvitationRoute.Relayed)?.roomKey?.fill(0)
    }

    companion object {
        const val PREFIX = "ORION-V2."
        const val MAX_TEXT_CHARS = PREFIX.length + 2 * 142

        fun fromPrivateText(text: String): Invitation = decodeInvitation(text)
    }
}

private const val INVITE_VERSION = 2
private const val ROUTE_DIRECT = 1
private const val ROUTE_RELAY = 2

private fun encodeInvitation(invitation: Invitation): String {
    val address = when (val route = invitation.route) {
        is InvitationRoute.Direct -> route.address
        is InvitationRoute.Relayed -> route.address
    }.address.address
    val relayBytes = when (invitation.route) {
        is InvitationRoute.Direct -> 0
        is InvitationRoute.Relayed -> 48
    }
    val buffer = ByteBuffer.allocate(3 + address.size + 2 + 32 + 32 + 1 + 8 + relayBytes)
        .put(INVITE_VERSION.toByte())
        .put((if (invitation.route is InvitationRoute.Direct) ROUTE_DIRECT else ROUTE_RELAY).toByte())
        .put(address.size.toByte())
        .put(address)
    val port = when (val route = invitation.route) {
        is InvitationRoute.Direct -> route.address.port
        is InvitationRoute.Relayed -> route.address.port
    }
    buffer.putShort(port.toShort())
    when (val route = invitation.route) {
        is InvitationRoute.Direct -> buffer.put(route.pin.hex().decodeHex())
        is InvitationRoute.Relayed -> {
            buffer.put(route.pin.hex().decodeHex())
        }
    }
    buffer.put(invitation.ticketBytes())
    buffer.put((invitation.proposedSeat.ordinal + 2).toByte())
    buffer.putLong(invitation.expiresAtMillis)
    if (invitation.route is InvitationRoute.Relayed) {
        val relay = invitation.route as InvitationRoute.Relayed
        require(relay.roomId.size == 16 && relay.roomKey.size == 32)
        buffer.put(relay.roomId).put(relay.roomKey)
    }
    require(!buffer.hasRemaining())
    return Invitation.PREFIX + buffer.array().toHex()
}

private fun decodeInvitation(text: String): Invitation = try {
    require(text.length in (Invitation.PREFIX.length + 2)..Invitation.MAX_TEXT_CHARS) { "Invitation size is invalid" }
    require(text.startsWith(Invitation.PREFIX)) { "A secure ORION-V2 invitation is required" }
    val payload = text.substring(Invitation.PREFIX.length).decodeHex()
    val input = ByteBuffer.wrap(payload)
    require(payload.size >= 3 && input.get() == INVITE_VERSION.toByte()) { "Invitation version is unsupported" }
    val route = input.get().toInt()
    require(route == ROUTE_DIRECT || route == ROUTE_RELAY) { "Invitation route is unsupported" }
    val addressLength = input.get().toInt() and 255
    require(addressLength == 4 || addressLength == 16) { "Invitation address is invalid" }
    require(payload.size >= 3 + addressLength + 2 + 32 + 32 + 1 + 8) { "Invitation is truncated" }
    val addressBytes = ByteArray(addressLength).also(input::get)
    val port = input.short.toInt() and 0xffff
    val address = InetSocketAddress(InetAddress.getByAddress(addressBytes), port)
    requireConcrete(address)
    val pin = CertificatePin(ByteArray(32).also(input::get))
    val ticket = ByteArray(32).also(input::get)
    val seat = when (input.get().toInt()) {
        2 -> GuestSeat.TWO
        3 -> GuestSeat.THREE
        4 -> GuestSeat.FOUR
        else -> throw IllegalArgumentException("Invitation seat is invalid")
    }
    val expiry = input.long
    require(expiry > 0) { "Invitation expiry is invalid" }
    val inviteRoute = if (route == ROUTE_DIRECT) {
        InvitationRoute.Direct(address, pin)
    } else {
        InvitationRoute.Relayed(
            address,
            pin,
            ByteArray(16).also(input::get),
            ByteArray(32).also(input::get)
        )
    }
    require(!input.hasRemaining()) { "Invitation has trailing data" }
    val expected = when (inviteRoute) {
        is InvitationRoute.Direct -> 3 + addressLength + 2 + 32 + 32 + 1 + 8
        is InvitationRoute.Relayed -> 3 + addressLength + 2 + 32 + 32 + 1 + 8 + 48
    }
    require(payload.size == expected) { "Invitation size is invalid" }
    Invitation(inviteRoute, ticket, seat, expiry)
} catch (failure: java.nio.BufferUnderflowException) {
    throw IllegalArgumentException("Invitation is truncated", failure)
}

private fun ByteArray.toHex(): String = buildString(size * 2) {
    val digits = "0123456789abcdef"
    for (byte in this@toHex) {
        append(digits[(byte.toInt() and 255) ushr 4])
        append(digits[byte.toInt() and 15])
    }
}

private fun String.decodeHex(): ByteArray {
    require(length % 2 == 0) { "Hex input must have an even length" }
    return ByteArray(length / 2) { index ->
        val high = this[index * 2].hexDigit()
        val low = this[index * 2 + 1].hexDigit()
        ((high shl 4) or low).toByte()
    }
}

private fun Char.hexDigit(): Int = when (this) {
    in '0'..'9' -> this - '0'
    in 'a'..'f' -> this - 'a' + 10
    in 'A'..'F' -> this - 'A' + 10
    else -> throw IllegalArgumentException("Invalid hexadecimal invitation")
}

internal fun ticketDigest(ticket: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(ticket)

@Serializable
data class LobbyPlayer(val seat: Seat, val profile: PlayerProfile)

@Serializable
data class TableChat(val seat: Seat, val name: String, val text: String)

sealed interface TableScreen {
    data object Connecting : TableScreen
    data object AwaitingApproval : TableScreen
    data class Lobby(val label: String, val seat: Seat, val players: List<LobbyPlayer>) : TableScreen
    data class Playing(val revision: Long, val view: SeatView, val move: MoveWindow?) : TableScreen
    data object Closed : TableScreen
}

sealed interface MoveResult {
    data class Accepted(val revision: Long, val notice: OwnNotice?) : MoveResult
    data class Rejected(val revision: Long, val reason: Reason) : MoveResult
}

data class MoveReceipt(val seq: Long, val result: MoveResult, val position: TableScreen.Playing)

/** A handle tied to the exact position that displayed an action. */
class MoveWindow internal constructor(
    internal val ownerGeneration: Long,
    internal val revision: Long,
    private val action: suspend (MoveWindow, Order) -> MoveReceipt
) {
    internal var sequence: Long = 0
    internal var firstOrder: Order? = null

    suspend fun play(order: Order): MoveReceipt = action(this, order)
}

class TableApplication internal constructor(
    internal val id: Long,
    internal val offerGeneration: Long,
    internal val connectionId: Long,
    internal val sessionGeneration: Long,
    val proposedSeat: GuestSeat,
    val profile: PlayerProfile
) {
    override fun toString(): String = "TableApplication(seat=$proposedSeat, profile=$profile)"
}

enum class Decision { ADMIT, DECLINE }

interface PlayerTable : Closeable {
    val screen: StateFlow<TableScreen>
    val chat: StateFlow<List<TableChat>>
    suspend fun sendChat(text: String): Boolean
}

class HostedTable internal constructor(internal val session: HostSession) : PlayerTable {
    override val screen: StateFlow<TableScreen> = session.screen
    override val chat: StateFlow<List<TableChat>> = session.chat
    val applications: StateFlow<List<TableApplication>> = session.applications
    val localEndpoint: InetSocketAddress get() = session.localEndpoint

    suspend fun invite(seat: GuestSeat): Invitation = session.invite(seat)
    suspend fun decide(application: TableApplication, decision: Decision): Boolean = session.decide(application, decision)
    suspend fun vacate(seat: GuestSeat): Boolean = session.vacate(seat)
    suspend fun start(race: RaceId, settings: GameSettings): Boolean = session.start(race, settings)
    suspend fun snapshotForLocalSave(): GameState? = session.snapshotForLocalSave()
    override suspend fun sendChat(text: String): Boolean = session.sendChat(text)
    override fun close() = session.close()
}

class JoinedTable internal constructor(internal val session: GuestSession) : PlayerTable {
    override val screen: StateFlow<TableScreen> = session.screen
    override val chat: StateFlow<List<TableChat>> = session.chat
    override suspend fun sendChat(text: String): Boolean = session.sendChat(text)
    override fun close() = session.close()
}

object Tables {
    private val generations = AtomicLong()

    internal fun nextGeneration(): Long = generations.incrementAndGet()

    suspend fun host(route: HostRoute, label: String, profile: PlayerProfile): HostedTable {
        val cleanLabel = if (label.isBlank()) "Orion Table" else label
        require(cleanLabel == cleanLabel.trim() && cleanLabel.length <= PlayerProfile.MAX_NAME_CHARS &&
            cleanLabel.toByteArray(Charsets.UTF_8).size <= PlayerProfile.MAX_NAME_UTF8_BYTES &&
            cleanLabel.none { it.code < 0x20 || it.code == 0x7f }) { "Table label must be bounded and printable" }
        val session = HostSession(route, cleanLabel, profile, nextGeneration())
        try {
            session.open()
            return withContext(NonCancellable) { HostedTable(session) }
        } catch (failure: Throwable) {
            session.close()
            throw failure
        }
    }

    suspend fun join(invitation: Invitation, profile: PlayerProfile): JoinedTable {
        require(invitation.expiresAtMillis > System.currentTimeMillis()) { "Invitation has expired" }
        val session = GuestSession(invitation, profile, nextGeneration())
        try {
            session.open()
            return withContext(NonCancellable) { JoinedTable(session) }
        } catch (failure: Throwable) {
            session.close()
            throw failure
        }
    }
}
