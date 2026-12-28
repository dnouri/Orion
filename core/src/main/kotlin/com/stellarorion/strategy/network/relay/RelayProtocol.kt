package com.stellarorion.strategy.network.relay

import com.stellarorion.strategy.network.transport.Packet
import com.stellarorion.strategy.network.transport.Preface
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

internal const val HELLO = 1
internal const val ACCEPTED = 2
internal const val REFUSED = 3
internal const val PEER_UP = 4
internal const val PEER_DOWN = 5
internal const val GAME = 6
internal const val KEEPALIVE = 7
internal const val REMOVE_GUEST = 8
internal const val KEY_BYTES = 32
private const val GUEST_HELLO_BYTES = 2 + 16 + KEY_BYTES
internal const val MAX_HELLO_BYTES = GUEST_HELLO_BYTES + KEY_BYTES
internal const val MAX_GAME_BYTES = 512 * 1024
internal const val MAX_ROUTED_BYTES = 1 + MAX_GAME_BYTES
internal const val MAX_WRITER_BYTES = 1_100_000
internal const val MAX_GUESTS = 3

internal fun control(kind: Int, peerId: Long = 0) = Packet(kind, byteArrayOf(0), peerId)

internal enum class Role(val code: Byte, val credentialBytes: Int) { OWNER(1, KEY_BYTES), GUEST(2, 0) }

internal class Hello private constructor(val role: Role, val roomId: UUID, val keyDigest: ByteArray) {
    companion object {
        fun encode(role: Role, roomId: ByteArray, roomKey: ByteArray, creatorCredential: ByteArray): Packet {
            require(roomId.size == 16 && roomKey.size == KEY_BYTES && creatorCredential.size == role.credentialBytes) {
                "Invalid relay credentials"
            }
            val bytes = ByteBuffer.allocate(GUEST_HELLO_BYTES + role.credentialBytes)
                .put(Preface.MAJOR.toByte()).put(role.code).put(roomId).put(roomKey).put(creatorCredential).array()
            return Packet(HELLO, bytes)
        }

        fun parse(bytes: ByteArray, creatorDigest: ByteArray): Hello? {
            try {
                val input = ByteBuffer.wrap(bytes)
                if (bytes.size < GUEST_HELLO_BYTES || input.get() != Preface.MAJOR.toByte()) return null
                val code = input.get()
                val role = Role.entries.firstOrNull { it.code == code } ?: return null
                if (bytes.size != GUEST_HELLO_BYTES + role.credentialBytes) return null
                val id = UUID(input.long, input.long)
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(bytes, input.position(), KEY_BYTES)
                val roomDigest = digest.digest()
                if (role == Role.OWNER) {
                    digest.update(bytes, GUEST_HELLO_BYTES, KEY_BYTES)
                    if (!MessageDigest.isEqual(creatorDigest, digest.digest()) ||
                        MessageDigest.isEqual(creatorDigest, roomDigest)
                    ) return null
                }
                return Hello(role, id, roomDigest)
            } finally {
                bytes.fill(0)
            }
        }
    }
}
