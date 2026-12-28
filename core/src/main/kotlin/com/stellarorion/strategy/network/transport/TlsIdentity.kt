package com.stellarorion.strategy.network.transport

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory

class CertificatePin(bytes: ByteArray) {
    init {
        require(bytes.size == 32) { "Expected a SHA-256 certificate pin" }
    }

    private val digest = bytes.copyOf()

    fun hex(): String = buildString(64) {
        for (byte in digest) {
            append(HEX[(byte.toInt() and 255) ushr 4])
            append(HEX[byte.toInt() and 15])
        }
    }

    override fun equals(other: Any?) = other is CertificatePin && MessageDigest.isEqual(digest, other.digest)
    override fun hashCode() = digest.contentHashCode()
    override fun toString() = "CertificatePin(<redacted>)"

    companion object {
        private const val HEX = "0123456789abcdef"

        fun parse(hex: String): CertificatePin {
            require(hex.length == 64) { "Expected 64 hexadecimal characters" }
            return CertificatePin(ByteArray(32) { i ->
                ((digit(hex[i * 2]) shl 4) or digit(hex[i * 2 + 1])).toByte()
            })
        }

        private fun digit(c: Char) = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> throw IllegalArgumentException("Invalid hexadecimal character")
        }

        fun of(leaf: X509Certificate) = CertificatePin(MessageDigest.getInstance("SHA-256").digest(leaf.encoded))
    }
}

class TlsIdentity private constructor(private val key: PrivateKey, val certificate: X509Certificate) {
    val pin = CertificatePin.of(certificate)

    internal fun keyManagers(): Array<KeyManager> {
        val password = CharArray(0)
        return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore(password), password)
        }.keyManagers
    }

    private fun keyStore(password: CharArray) = KeyStore.getInstance("PKCS12").apply {
        load(null, null)
        setKeyEntry(ALIAS, key, password, arrayOf(certificate))
    }

    fun writePkcs12(output: OutputStream, password: CharArray) {
        require(password.isNotEmpty()) { "A password is required for a persisted identity" }
        keyStore(password).store(output, password)
    }

    companion object {
        private const val ALIAS = "orion"

        fun generate(validityDays: Int = 7): TlsIdentity {
            require(validityDays in 1..3650)
            val random = SecureRandom()
            val keys = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"), random)
            }.generateKeyPair()
            val name = X500Name("CN=Orion")
            val now = System.currentTimeMillis()
            val certificate = JcaX509v3CertificateBuilder(
                name, BigInteger(159, random).setBit(158), Date(now - 300_000),
                Date(now + validityDays * 86_400_000L), name, keys.public
            ).build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private))
            val leaf = CertificateFactory.getInstance("X.509")
                .generateCertificate(certificate.encoded.inputStream()) as X509Certificate
            return TlsIdentity(keys.private, leaf)
        }

        fun readPkcs12(input: InputStream, password: CharArray): TlsIdentity {
            require(password.isNotEmpty()) { "A password is required for a persisted identity" }
            val store = KeyStore.getInstance("PKCS12").apply { load(input, password) }
            val key = store.getKey(ALIAS, password) as? PrivateKey ?: error("Missing Orion private key")
            val leaf = store.getCertificate(ALIAS) as? X509Certificate ?: error("Missing Orion certificate")
            leaf.checkValidity()
            return TlsIdentity(key, leaf)
        }
    }
}
