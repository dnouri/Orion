package com.stellarorion.strategy.server

import com.stellarorion.strategy.network.relay.RelayServer
import com.stellarorion.strategy.network.transport.Preface
import com.stellarorion.strategy.network.transport.TlsIdentity
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.CountDownLatch

fun main(args: Array<String>) {
    val options = parseOptions(args)
    if ("--version" in options) {
        println("Orion relay protocol ${Preface.MAJOR}")
        return
    }
    val keyStore = Path.of(requireNotNull(options["--keystore"]) { "Specify --keystore PATH" })
    val creatorKey = Path.of(requireNotNull(options["--creator-key"]) { "Specify --creator-key PATH" })
    require(keyStore.toAbsolutePath().normalize() != creatorKey.toAbsolutePath().normalize()) {
        "Use separate files for --keystore and --creator-key"
    }
    val passwordVariable = options["--password-env"] ?: "ORION_RELAY_PASSWORD"
    val password = System.getenv(passwordVariable)?.toCharArray()
        ?: throw IllegalArgumentException("Set $passwordVariable to the relay key-store password")
    val identity = try {
        if ("--init" in options) {
            initialize(keyStore, creatorKey, password)
            return
        }
        Files.newInputStream(keyStore).use { TlsIdentity.readPkcs12(it, password) }
    } finally {
        password.fill('\u0000')
    }
    val port = (options["--port"] ?: "49490").toIntOrNull()
    require(port != null && port in 0..65535) { "Expected --port between 0 and 65535" }
    val bind = InetSocketAddress(requireNotNull(options["--bind"]) { "Specify --bind ADDRESS" }, port)
    val credential = readCreatorKey(creatorKey)
    val relay = try {
        RelayServer(identity, bind, creatorCredential = credential)
    } finally {
        credential.fill(0)
    }
    Runtime.getRuntime().addShutdownHook(Thread { relay.close() })
    relay.start()
    println("Orion trusted relay listening on ${relay.boundAddress}")
    println("Relay certificate SHA-256: ${identity.pin.hex()}")
    println("TLS terminates at this relay. Routed game traffic is readable here.")
    CountDownLatch(1).await()
}

private fun parseOptions(args: Array<String>): Map<String, String> {
    val options = mutableMapOf<String, String>()
    val input = args.iterator()
    while (input.hasNext()) {
        val option = input.next()
        val value = when (option) {
            "--init", "--version" -> ""
            "--keystore", "--creator-key", "--password-env", "--bind", "--port" -> {
                val next = if (input.hasNext()) input.next() else ""
                require(next.isNotBlank() && !next.startsWith("--")) { "Missing value for $option" }
                next
            }
            else -> throw IllegalArgumentException(
                "Use --version or --keystore PATH --creator-key PATH [--password-env NAME] " +
                    "with either --init or --bind ADDRESS [--port PORT]"
            )
        }
        require(options.put(option, value) == null) { "Duplicate option $option" }
    }
    return options
}

private fun initialize(keyStore: Path, creatorKey: Path, password: CharArray) {
    val identity = TlsIdentity.generate(validityDays = 3650)
    val credential = ByteArray(32).also(SecureRandom()::nextBytes)
    try {
        writePrivate(keyStore) { store ->
            identity.writePkcs12(store, password)
            writePrivate(creatorKey) { key ->
                key.write(HexFormat.of().formatHex(credential).toByteArray(Charsets.US_ASCII))
            }
        }
    } finally {
        credential.fill(0)
    }
    println("Created an owner-only PKCS12 key store and a separate owner-only creator key (64 hex digits).")
    println("Relay certificate SHA-256: ${identity.pin.hex()}")
    println("Give the fingerprint and creator key privately to trusted hosts. Never include the creator key in invitations.")
    println("TLS terminates at this relay. Routed game traffic is readable here.")
}

private fun writePrivate(path: Path, write: (OutputStream) -> Unit) {
    path.parent?.let { Files.createDirectories(it) }
    val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    val channel = try {
        Files.newByteChannel(path, setOf(CREATE_NEW, WRITE), permissions)
    } catch (_: UnsupportedOperationException) {
        Files.newByteChannel(path, setOf(CREATE_NEW, WRITE))
    }
    try {
        Channels.newOutputStream(channel).use(write)
    } catch (failure: Exception) {
        Files.deleteIfExists(path)
        throw failure
    }
    val file = path.toFile()
    file.setReadable(false, false)
    file.setReadable(true, true)
    file.setWritable(false, false)
    file.setWritable(true, true)
}

private fun readCreatorKey(path: Path): ByteArray {
    val text = Files.newInputStream(path).use { it.readNBytes(67) }.toString(Charsets.US_ASCII)
    require(text.matches(Regex("[0-9a-fA-F]{64}(\\r?\\n)?"))) { "Expected 64 hex digits in --creator-key file" }
    return HexFormat.of().parseHex(text, 0, 64)
}
