package es.codeoverdose.taskify.personal

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** The configuration grammar is exactly one flat JSON object with a single integer
 * schemaVersion and string values. Decode before checking keys, reject duplicates,
 * trailing tokens, malformed UTF-8 and unescaped controls. Never expose input in errors. */
internal object StrictPersonalJson {
    fun parse(bytes: ByteArray): Map<String, Any> {
        try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            return Reader(text).read()
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid private configuration JSON")
        }
    }

    private class Reader(private val text: String) {
        private var position = 0
        private fun error(): Nothing = throw IllegalArgumentException("Invalid private configuration JSON")
        private fun whitespace() {
            while (position < text.length && text[position] in charArrayOf(' ', '\t', '\r', '\n')) position++
        }
        private fun consume(char: Char): Boolean {
            whitespace()
            if (position >= text.length || text[position] != char) return false
            position++
            return true
        }
        private fun expect(char: Char) { if (!consume(char)) error() }

        fun read(): Map<String, Any> {
            expect('{')
            val values = linkedMapOf<String, Any>()
            if (!consume('}')) {
                while (true) {
                    val key = string()
                    if (values.containsKey(key)) error()
                    expect(':')
                    val value = if (key == "schemaVersion") {
                        whitespace()
                        // Only the literal integer 1: not a string, boolean, decimal,
                        // exponent, sign or other numeric representation.
                        if (position >= text.length || text[position++] != '1') error()
                        1
                    } else string()
                    values[key] = value
                    if (consume('}')) break
                    expect(',')
                }
            }
            whitespace()
            if (position != text.length) error()
            return values
        }

        private fun string(): String {
            expect('"')
            val builder = StringBuilder()
            while (position < text.length) {
                val ch = text[position++]
                when {
                    ch == '"' -> return builder.toString().also(::validateSurrogates)
                    ch == '\\' -> {
                        if (position >= text.length) error()
                        when (val escaped = text[position++]) {
                            '"', '\\', '/' -> builder.append(escaped)
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000c')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                if (position + 4 > text.length) error()
                                val hex = text.substring(position, position + 4)
                                if (hex.any { it !in "0123456789abcdefABCDEF" }) error()
                                builder.append(hex.toInt(16).toChar())
                                position += 4
                            }
                            else -> error()
                        }
                    }
                    ch < '\u0020' -> error()
                    else -> builder.append(ch)
                }
            }
            error()
        }

        private fun validateSurrogates(value: String) {
            var index = 0
            while (index < value.length) {
                val ch = value[index++]
                if (ch.isHighSurrogate()) {
                    if (index >= value.length || !value[index++].isLowSurrogate()) error()
                } else if (ch.isLowSurrogate()) error()
            }
        }
    }
}
