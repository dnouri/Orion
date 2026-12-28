package com.stellarorion.strategy.network.transport

import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

object PrivateTls {
    fun serverContext(identity: TlsIdentity): SSLContext = SSLContext.getInstance("TLS").apply {
        init(identity.keyManagers(), null, null)
    }

    fun listen(context: SSLContext, address: InetSocketAddress, backlog: Int = 16): SSLServerSocket {
        val listener = context.serverSocketFactory.createServerSocket() as SSLServerSocket
        return listener.closeOnFailure {
            listener.useClientMode = false
            listener.enabledProtocols = allowed(listener.supportedProtocols)
            listener.bind(address, backlog)
            listener
        }
    }

    fun connect(
        address: InetSocketAddress,
        pin: CertificatePin,
        timer: ScheduledExecutorService,
        connectTimeoutMs: Int = 5_000,
        handshakeTimeoutMs: Int = 5_000,
        onSocket: (SSLSocket) -> Unit = {}
    ): SSLSocket {
        require(!address.isUnresolved) { "Resolve the endpoint before connecting" }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(PinnedLeaf(pin)), null) }
        val socket = context.socketFactory.createSocket() as SSLSocket
        socket.beforeDeadline(timer, connectTimeoutMs, "Connect") {
            onSocket(socket)
            socket.useClientMode = true
            socket.enabledProtocols = allowed(socket.supportedProtocols)
            socket.connect(address, connectTimeoutMs)
        }
        return handshake(socket, timer, handshakeTimeoutMs)
    }

    fun handshake(socket: SSLSocket, timer: ScheduledExecutorService, timeoutMs: Int = 5_000): SSLSocket =
        socket.beforeDeadline(timer, timeoutMs, "TLS handshake") {
            socket.enabledProtocols = allowed(socket.enabledProtocols)
            socket.tcpNoDelay = true
            socket.startHandshake()
            socket
        }

    private fun allowed(protocols: Array<String>) = protocols.filter {
        it == "TLSv1.2" || it == "TLSv1.3"
    }.toTypedArray().also { check(it.isNotEmpty()) { "TLS 1.2 or 1.3 is required" } }

    private class PinnedLeaf(private val pin: CertificatePin) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing TLS certificate")
            leaf.checkValidity()
            if (CertificatePin.of(leaf) != pin) throw CertificateException("Certificate pin mismatch")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Client certificates are not accepted")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

// SO_TIMEOUT restarts on each underlying read, including reads inside one TLS record.
internal fun <T> Socket.beforeDeadline(
    timer: ScheduledExecutorService,
    timeoutMs: Int,
    stage: String,
    action: () -> T
): T = closeOnFailure {
    require(timeoutMs > 0)
    val armed = AtomicBoolean(true)
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
    val alarm = timer.schedule({
        if (armed.getAndSet(false)) abort()
    }, timeoutMs.toLong(), TimeUnit.MILLISECONDS)
    try {
        val result = action()
        if (!armed.getAndSet(false) || System.nanoTime() - deadline >= 0) {
            throw SocketTimeoutException("$stage timed out")
        }
        result
    } catch (error: IOException) {
        if (!armed.get() && error !is SocketTimeoutException) {
            throw SocketTimeoutException("$stage timed out").apply { initCause(error) }
        }
        throw error
    } finally {
        armed.set(false)
        alarm.cancel(false)
    }
}

private inline fun <T> Closeable.closeOnFailure(action: () -> T): T = try {
    action()
} catch (error: Throwable) {
    if (this is Socket) abort() else closeQuietly()
    throw error
}

// JSSE can otherwise wait for a blocked writer's lock to send close_notify.
internal fun Socket.abort() {
    try {
        setSoLinger(true, 0)
    } catch (_: IOException) {
    }
    closeQuietly()
}

internal fun Closeable.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
    }
}
