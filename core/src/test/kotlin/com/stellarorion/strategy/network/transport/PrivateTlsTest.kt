package com.stellarorion.strategy.network.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

class PrivateTlsTest {
    private val timer = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val worker = Executors.newSingleThreadExecutor()
    private val listener = PrivateTls.listen(context, InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
    private val address = listener.localSocketAddress as InetSocketAddress

    @After
    fun stop() {
        listener.close()
        worker.shutdownNow()
        timer.shutdownNow()
    }

    @Test(timeout = 15_000)
    fun exactLeafPinAllowsTls12AndTls13AndRoundTripsRoutedBytes() {
        for (version in listOf("TLSv1.2", "TLSv1.3")) {
            listener.enabledProtocols = arrayOf(version)
            withSockets { client, server ->
                assertEquals(version, client.session.protocol)
                val leaf = client.session.peerCertificates.first()
                assertEquals(CertificatePin(MessageDigest.getInstance("SHA-256").digest(leaf.encoded)), identity.pin)
                withStreams(client, server, Preface.RELAY) { sender, receiver ->
                    sender.write(Packet(255, byteArrayOf(1, 2, 3), Long.MIN_VALUE))
                    val packet = receiver.read { kind, route -> if (kind == 255 && route == Long.MIN_VALUE) 3 else null }
                    assertArrayEquals(byteArrayOf(1, 2, 3), packet.body)
                    assertEquals(255, packet.kind)
                    assertEquals(Long.MIN_VALUE, packet.route)
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun wrongPinFailsDuringHandshake() {
        val accepted = worker.submit {
            (listener.accept() as SSLSocket).use { server ->
                try {
                    PrivateTls.handshake(server, timer)
                } catch (_: IOException) {
                    // The client aborts its handshake before any ticket can be sent.
                }
            }
        }
        val otherPin = TlsIdentity.generate().pin
        assertNotEquals(identity.pin, otherPin)
        assertThrows(SSLHandshakeException::class.java) {
            PrivateTls.connect(address, otherPin, timer).close()
        }
        accepted.get(5, TimeUnit.SECONDS)
    }

    @Test(timeout = 10_000)
    fun aPeerThatNeverFinishesTheTlsRecordLosesItsSocket() {
        Socket().use { client ->
            client.connect(address, 2_000)
            (listener.accept() as SSLSocket).use { server ->
                client.getOutputStream().write(byteArrayOf(22, 3, 3, 0, 100, 1))
                assertThrows(SocketTimeoutException::class.java) {
                    PrivateTls.handshake(server, timer, timeoutMs = 250)
                }
                assertTrue(server.isClosed)
            }
        }
    }

    @Test(timeout = 10_000)
    fun wrongVersionOrWrongProtocolIsRejectedBeforeGameData() {
        for (badPreface in listOf("ORNG\u0001", "ORNR\u0002")) {
            withSockets { client, server ->
                client.outputStream.write(badPreface.toByteArray())
                val error = assertThrows(ProtocolException::class.java) { PacketStream(server, Preface.GAME, timer) }
                assertTrue(error.message!!.contains("ORNG"))
                assertTrue(error.message!!.contains("2"))
                assertTrue(server.isClosed)
            }
        }
    }

    @Test(timeout = 15_000)
    fun badLengthDirectionOrDirectRouteFailsWithOnlyTheHeaderOnTheWire() {
        val headers = listOf(
            header(7, 0), header(7, 65), header(7, Int.MAX_VALUE), header(7, -1),
            header(8, 1), header(7, 1, route = 1)
        )
        for (badHeader in headers) {
            withSockets { client, server ->
                client.outputStream.write("ORNG\u0002".toByteArray() + badHeader)
                PacketStream(server, Preface.GAME, timer).use { receiver ->
                    assertThrows(ProtocolException::class.java) {
                        receiver.read(frameTimeoutMs = 1_000) { kind, _ -> if (kind == 7) 64 else null }
                    }
                    assertTrue(server.isClosed)
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun theIdleAndPartialFrameDeadlinesAreSeparateAndDripsDoNotRenewThem() {
        withSockets { client, server ->
            withStreams(client, server) { _, receiver ->
                assertThrows(SocketTimeoutException::class.java) {
                    receiver.read(idleTimeoutMs = 200) { _, _ -> 100 }
                }
                assertTrue(server.isClosed)
            }
        }
        withSockets { client, server ->
            withStreams(client, server) { _, receiver ->
                client.outputStream.write(header(1, 20))
                val drip = worker.submit {
                    try {
                        repeat(20) {
                            client.outputStream.write(42)
                            Thread.sleep(50)
                        }
                    } catch (_: IOException) {
                        // The deadline closes the receiver while the sender is still writing.
                    }
                }
                assertThrows(SocketTimeoutException::class.java) {
                    receiver.read(idleTimeoutMs = 2_000, frameTimeoutMs = 300) { _, _ -> 20 }
                }
                assertTrue(server.isClosed)
                drip.get(3, TimeUnit.SECONDS)
            }
        }
    }

    @Test(timeout = 10_000)
    fun writerOverflowClosesOnlyTheOffendingConnectionOnce() {
        withSockets { a, b ->
            withStreams(a, b) { offender, _ ->
                withSockets { c, d ->
                    withStreams(c, d) { healthy, peer ->
                        var closes = 0
                        runBlocking {
                            val writer = PacketWriter(this, offender, maxFrames = 1, maxBytes = 1_024) { closes++ }
                            assertTrue(writer.offer(Packet(1, byteArrayOf(1))))
                            assertEquals(14, writer.queuedBytes)
                            assertFalse(writer.offer(Packet(1, byteArrayOf(2))))
                            assertFalse(writer.offer(Packet(1, byteArrayOf(3))))
                            writer.close()
                            writer.job.join()
                            assertEquals(0, writer.queuedBytes)
                            assertEquals(1, closes)
                            assertTrue(a.isClosed)
                            assertEquals(-1, b.inputStream.read())
                            val goodWriter = PacketWriter(this, healthy)
                            assertTrue(goodWriter.offer(Packet(4, byteArrayOf(9))))
                            kotlinx.coroutines.yield()
                            val body = peer.read(idleTimeoutMs = 2_000) { kind, _ -> if (kind == 4) 1 else null }.body
                            assertArrayEquals(byteArrayOf(9), body)
                            goodWriter.close()
                            goodWriter.job.join()
                        }
                    }
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun writerByteLimitIncludesTheHeaderAndQueuedBodies() {
        withSockets { client, server ->
            withStreams(client, server) { stream, _ ->
                runBlocking {
                    val writer = PacketWriter(this, stream, maxFrames = 8, maxBytes = 27)
                    assertTrue(writer.offer(Packet(1, byteArrayOf(1))))
                    assertFalse(writer.offer(Packet(2, byteArrayOf(2))))
                    writer.job.join()
                    assertTrue(client.isClosed)
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun writerDeadlineClosesANonReadingPeerAndReleasesItsBytes() {
        withSockets { client, server ->
            client.sendBufferSize = 1_024
            server.receiveBufferSize = 1_024
            withStreams(client, server) { stream, _ ->
                val closed = CountDownLatch(1)
                val scope = CoroutineScope(worker.asCoroutineDispatcher())
                val writer = PacketWriter(scope, stream, writeTimeoutMs = 300) { closed.countDown() }
                assertTrue(writer.offer(Packet(1, ByteArray(900_000))))
                assertTrue(closed.await(3, TimeUnit.SECONDS))
                assertEquals(0, writer.queuedBytes)
                assertTrue(client.isClosed)
            }
        }
    }

    @Test(timeout = 10_000)
    fun overflowDoesNotWaitForAnInFlightWriteOrItsTimeout() {
        withSockets { client, server ->
            client.sendBufferSize = 1_024
            server.receiveBufferSize = 1_024
            withStreams(client, server) { stream, _ ->
                val scope = CoroutineScope(worker.asCoroutineDispatcher())
                val writer = PacketWriter(scope, stream, maxFrames = 1, writeTimeoutMs = 5_000)
                assertTrue(writer.offer(Packet(1, ByteArray(900_000))))
                server.soTimeout = 2_000
                assertEquals(1, server.inputStream.read())
                assertEquals(900_013, writer.queuedBytes)
                val overflow = timer.submit<Boolean> { writer.offer(Packet(1, byteArrayOf(1))) }
                assertFalse(overflow.get(1, TimeUnit.SECONDS))
                assertTrue(client.isClosed)
            }
        }
    }

    @Test
    fun relayCanPersistItsIdentityAndReuseItsPin() {
        val password = "test-password".toCharArray()
        val bytes = ByteArrayOutputStream()
        identity.writePkcs12(bytes, password)
        val restored = TlsIdentity.readPkcs12(bytes.toByteArray().inputStream(), password)
        assertEquals(identity.pin, restored.pin)
        PrivateTls.serverContext(restored)
        assertThrows(IOException::class.java) {
            TlsIdentity.readPkcs12(bytes.toByteArray().inputStream(), "wrong".toCharArray())
        }
    }

    private fun withSockets(action: (SSLSocket, SSLSocket) -> Unit) {
        val accepted = worker.submit<SSLSocket> { PrivateTls.handshake(listener.accept() as SSLSocket, timer) }
        PrivateTls.connect(address, identity.pin, timer).use { client ->
            accepted.get(5, TimeUnit.SECONDS).use { server -> action(client, server) }
        }
    }

    private fun withStreams(
        client: SSLSocket,
        server: SSLSocket,
        preface: Preface = Preface.GAME,
        action: (PacketStream, PacketStream) -> Unit
    ) {
        val remote = worker.submit<PacketStream> { PacketStream(server, preface, timer) }
        PacketStream(client, preface, timer).use { sender ->
            remote.get(5, TimeUnit.SECONDS).use { receiver -> action(sender, receiver) }
        }
    }

    private fun header(kind: Int, length: Int, route: Long = 0) =
        ByteBuffer.allocate(13).put(kind.toByte()).putInt(length).putLong(route).array()

    private companion object {
        val identity = TlsIdentity.generate()
        val context = PrivateTls.serverContext(identity)
    }
}
