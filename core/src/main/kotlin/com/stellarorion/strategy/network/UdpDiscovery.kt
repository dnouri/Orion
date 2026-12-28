package com.stellarorion.strategy.network

import kotlinx.serialization.Serializable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

@Serializable
data class DiscoveredHost(
    val serviceName: String,
    val hostIp: String,
    val port: Int
)

/** Discovery carries an unverified address hint, never an invitation or certificate pin. */
object DirectNet {
    const val DEFAULT_SESSION_PORT = 49490
    const val DISCOVERY_PORT = 49491
    const val MAGIC = "ORION4X|2"
    private const val MAX_LABEL_BYTES = 48

    fun encodeAnnounce(roomName: String, tcpPort: Int): ByteArray {
        require(tcpPort in 1..65535)
        val clean = buildString {
            roomName.forEach { c ->
                if (c != '|' && c.code >= 0x20 && c.code != 0x7f) append(c)
            }
        }.trim().ifBlank { "Orion Room" }
        var bytes = clean.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_LABEL_BYTES) {
            var end = clean.length
            while (end > 1 && clean.substring(0, end).toByteArray(Charsets.UTF_8).size > MAX_LABEL_BYTES) end--
            bytes = clean.substring(0, end).toByteArray(Charsets.UTF_8)
        }
        return "$MAGIC|${bytes.toString(Charsets.UTF_8)}|$tcpPort".toByteArray(Charsets.UTF_8)
    }

    fun decodeAnnounce(payload: ByteArray, sender: SocketAddress): DiscoveredHost? =
        decodeAnnounce(payload, 0, payload.size, sender)

    fun decodeAnnounce(payload: ByteArray, offset: Int, length: Int, sender: SocketAddress): DiscoveredHost? {
        if (offset < 0 || length <= 0 || length > 128 || offset + length > payload.size) return null
        val text = String(payload, offset, length, Charsets.UTF_8)
        val parts = text.split("|")
        if (parts.size != 4 || parts[0] != "ORION4X" || parts[1] != "2") return null
        val tcpPort = parts[3].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val label = parts[2].takeIf { it.isNotBlank() && it.toByteArray(Charsets.UTF_8).size <= 48 } ?: return null
        val ip = (sender as? InetSocketAddress)?.address?.hostAddress ?: return null
        return DiscoveredHost(label, ip, tcpPort)
    }

    fun localIpv4(): String = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { addr -> addr is Inet4Address && !addr.isLoopbackAddress }
            ?.hostAddress ?: "127.0.0.1"
    } catch (_: Exception) {
        "127.0.0.1"
    }
}

class UdpGameAdvertiser {
    private val generations = AtomicLong()
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var stopper: CountDownLatch? = null

    fun start(roomName: String, tcpPort: Int) {
        stop()
        val generation = generations.incrementAndGet()
        val sock = DatagramSocket().apply { broadcast = true }
        val latch = CountDownLatch(1)
        socket = sock
        stopper = latch
        val payload = DirectNet.encodeAnnounce(roomName, tcpPort)
        val packet = DatagramPacket(
            payload, payload.size, InetAddress.getByName("255.255.255.255"), DirectNet.DISCOVERY_PORT
        )
        thread(isDaemon = true, name = "orion-udp-advertiser") {
            try {
                while (generations.get() == generation && !sock.isClosed) {
                    try {
                        sock.send(packet)
                    } catch (_: java.io.IOException) {
                        // A later broadcast may succeed after the network changes.
                    }
                    latch.await(2, TimeUnit.SECONDS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                sock.close()
            }
        }
    }

    fun stop() {
        generations.incrementAndGet()
        socket?.close()
        stopper?.countDown()
        socket = null
        stopper = null
    }
}

class UdpGameScanner {
    private val generations = AtomicLong()
    @Volatile private var socket: DatagramSocket? = null

    fun start(onFound: (DiscoveredHost) -> Unit, onLost: (DiscoveredHost) -> Unit = {}) {
        stop()
        val generation = generations.incrementAndGet()
        val sock = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(DirectNet.DISCOVERY_PORT))
            soTimeout = 1000
        }
        socket = sock
        thread(isDaemon = true, name = "orion-udp-scanner") {
            val found = LinkedHashMap<String, Pair<DiscoveredHost, Long>>()
            val buffer = ByteArray(256)
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                while (generations.get() == generation && !sock.isClosed) {
                    val now = System.nanoTime()
                    val expired = found.entries.filter { now - it.value.second >= TimeUnit.SECONDS.toNanos(10) }
                    expired.forEach { (key, value) ->
                        found.remove(key)
                        if (generations.get() == generation) onLost(value.first)
                    }
                    packet.length = buffer.size
                    try {
                        sock.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val host = DirectNet.decodeAnnounce(packet.data, packet.offset, packet.length, packet.socketAddress) ?: continue
                    val key = "${host.hostIp}:${host.port}"
                    if (key !in found && found.size >= 32) continue
                    val isNew = found.put(key, host to System.nanoTime()) == null
                    if (isNew && generations.get() == generation) onFound(host)
                }
            } catch (_: java.io.IOException) {
                // The socket was closed or the network became unavailable.
            } finally {
                sock.close()
            }
        }
    }

    fun stop() {
        generations.incrementAndGet()
        socket?.close()
        socket = null
    }
}
