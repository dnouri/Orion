package com.stellarorion.strategy.network.transport

import org.junit.Assert.*
import org.junit.Test
import java.net.ProtocolException

class WireValuesTest {
    @Test
    fun pinsAreImmutableStrictHexAndNeverPrintedByDefault() {
        val raw = ByteArray(32) { it.toByte() }
        val pin = CertificatePin(raw)
        raw.fill(0)
        val hex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        assertEquals(hex, pin.hex())
        assertEquals(pin, CertificatePin.parse(hex.uppercase()))
        assertEquals(pin.hashCode(), CertificatePin.parse(hex).hashCode())
        assertNotEquals(pin, CertificatePin(raw))
        assertFalse(pin.toString().contains(hex))
        for (invalid in listOf(hex.drop(1), hex + "f", " " + hex.drop(1), "g" + hex.drop(1), "１" + hex.drop(1))) {
            assertThrows(IllegalArgumentException::class.java) { CertificatePin.parse(invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) { CertificatePin(ByteArray(31)) }
        assertThrows(IllegalArgumentException::class.java) { CertificatePin(ByteArray(33)) }
    }

    @Test
    fun preflightAcceptsEscapedAndMultibyteTextWithinBudget() {
        val json = """ {"k":["é\"{}[",-2.5e+4,true,false,null,"\u0041"]} """
        assertEquals(json, WireJson.preflight(json.toByteArray(), maxDepth = 2, maxTokens = 9, maxStringChars = 5))
    }

    @Test
    fun malformedUtf8JsonAndOversizedStructuresNeverReachTheDtoDecoder() {
        assertThrows(ProtocolException::class.java) {
            WireJson.preflight(byteArrayOf(34, 0xc3.toByte(), 40, 34))
        }
        for (bad in listOf("", "[", "{]", "[0,]", "[1 2]", "{x:2}", "null{}", "01", "1.", "\"\\x\"", "\"x\ny\"")) {
            assertThrows(bad, ProtocolException::class.java) { WireJson.preflight(bad.toByteArray()) }
        }
        assertThrows(ProtocolException::class.java) { WireJson.preflight("[[[]]]".toByteArray(), maxDepth = 2) }
        assertThrows(ProtocolException::class.java) { WireJson.preflight("[1,2,3]".toByteArray(), maxTokens = 3) }
        assertThrows(ProtocolException::class.java) { WireJson.preflight("\"abcd\"".toByteArray(), maxStringChars = 3) }
        assertThrows(ProtocolException::class.java) { WireJson.preflight("\"a\\u0062\"".toByteArray(), maxStringChars = 1) }
    }
}
