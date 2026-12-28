package com.stellarorion.strategy.network.transport

import java.net.ProtocolException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

object WireJson {
    /** Validate a size-bounded frame without constructing a JSON tree. Count each key and each value. */
    fun preflight(
        body: ByteArray,
        maxDepth: Int = 16,
        maxTokens: Int = 65_536,
        maxStringChars: Int = 4_096
    ): String {
        require(maxDepth in 1..32 && maxTokens > 0 && maxStringChars > 0)
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString()
        } catch (_: CharacterCodingException) {
            throw ProtocolException("Malformed UTF-8")
        }
        Scanner(text, maxDepth, maxTokens, maxStringChars).check()
        return text
    }

    private class Scanner(
        private val text: String,
        private val maxDepth: Int,
        private var remaining: Int,
        private val maxStringChars: Int
    ) {
        private var offset = 0

        fun check() {
            value(0)
            space()
            if (offset != text.length) invalid()
        }

        private fun value(depth: Int) {
            if (--remaining < 0) invalid()
            space()
            when (val first = peek()) {
                '[', '{' -> {
                    if (depth >= maxDepth) invalid()
                    offset++
                    space()
                    val close = if (first == '[') ']' else '}'
                    if (take(close)) return
                    do {
                        if (first == '{') {
                            if (--remaining < 0) invalid()
                            space()
                            string()
                            space()
                            if (!take(':')) invalid()
                        }
                        value(depth + 1)
                        space()
                    } while (take(','))
                    if (!take(close)) invalid()
                }
                '"' -> string()
                'n' -> literal("null")
                't' -> literal("true")
                'f' -> literal("false")
                '-', in '0'..'9' -> number()
                else -> invalid()
            }
        }

        private fun string() {
            if (!take('"')) invalid()
            var chars = 0
            var highSurrogate = false
            while (!take('"')) {
                if (++chars > maxStringChars || peek() < ' ') invalid()
                val c = if (take('\\')) escape() else text[offset++]
                if (highSurrogate != c.isLowSurrogate()) invalid()
                highSurrogate = c.isHighSurrogate()
            }
            if (highSurrogate) invalid()
        }

        private fun escape(): Char {
            if (offset == text.length) invalid()
            return when (val escape = text[offset++]) {
                '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> escape
                'u' -> {
                    var code = 0
                    repeat(4) {
                        val c = peek()
                        if (c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F') invalid()
                        code = code * 16 + c.digitToInt(16)
                        offset++
                    }
                    code.toChar()
                }
                else -> invalid()
            }
        }

        private fun number() {
            val start = offset
            take('-')
            if (!take('0')) digits()
            if (take('.')) digits()
            if (take('e') || take('E')) {
                if (!take('+')) take('-')
                digits()
            }
            if (offset - start > 64) invalid()
        }

        private fun digits() {
            if (peek() !in '0'..'9') invalid()
            while (peek() in '0'..'9') offset++
        }

        private fun literal(expected: String) {
            if (!text.startsWith(expected, offset)) invalid()
            offset += expected.length
        }

        private fun space() {
            while (peek() == ' ' || peek() == '\t' || peek() == '\r' || peek() == '\n') offset++
        }

        private fun peek() = text.getOrNull(offset) ?: '\u0000'

        private fun take(c: Char): Boolean {
            if (peek() != c) return false
            offset++
            return true
        }

        private fun invalid(): Nothing = throw ProtocolException("Invalid JSON or syntax budget exceeded")
    }
}
