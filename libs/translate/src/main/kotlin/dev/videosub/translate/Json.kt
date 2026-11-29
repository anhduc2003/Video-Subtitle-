package dev.videosub.translate

/**
 * A tiny JSON reader and writer. The library speaks JSON to an OpenAI-compatible endpoint and takes no
 * dependency beyond Kotlin and coroutines, so this is deliberately small: it writes the request bodies we
 * build ourselves and reads responses that gateways wrap in whatever shape they like.
 */
internal object Json {

    private const val MAX_DEPTH = 64

    fun obj(vararg fields: Pair<String, Any?>): String = write(linkedMapOf(*fields))

    fun write(value: Any?): String {
        val out = StringBuilder()
        writeTo(out, value)
        return out.toString()
    }

    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (char in value) {
            when (char) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else ->
                    if (char < ' ' || char == '\u2028' || char == '\u2029') {
                        out.append("\\u").append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        out.append(char)
                    }
            }
        }
        out.append('"')
        return out.toString()
    }

    /** Parses one JSON value into `Map`, `List`, `String`, `Double`, `Boolean`, or `null`. */
    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = reader.readValue(0)
        reader.skipWhitespace()
        if (!reader.atEnd()) throw ResponseParseException("trailing characters at offset ${reader.position}")
        return value
    }

    private fun writeTo(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is String -> out.append(quote(value))
            is Boolean -> out.append(if (value) "true" else "false")
            is Number -> out.append(value.toString())
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, nested) in value) {
                    if (!first) out.append(',')
                    first = false
                    out.append(quote(key.toString())).append(':')
                    writeTo(out, nested)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (nested in value) {
                    if (!first) out.append(',')
                    first = false
                    writeTo(out, nested)
                }
                out.append(']')
            }
            is Array<*> -> writeTo(out, value.asList())
            else -> out.append(quote(value.toString()))
        }
    }

    private class Reader(private val text: String) {
        var position = 0
            private set

        fun atEnd(): Boolean = position >= text.length

        fun skipWhitespace() {
            while (position < text.length && text[position].isWhitespace()) position++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw ResponseParseException("JSON nested deeper than $MAX_DEPTH")
            skipWhitespace()
            return when (val char = peek()) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (char == '-' || char.isDigit()) readNumber() else unexpected(char)
            }
        }

        private fun peek(): Char =
            if (position < text.length) text[position]
            else throw ResponseParseException("unexpected end of JSON at offset $position")

        private fun unexpected(char: Char): Nothing =
            throw ResponseParseException("unexpected character '$char' at offset $position")

        private fun expect(char: Char) {
            if (peek() != char) unexpected(peek())
            position++
        }

        private fun <T> literal(word: String, value: T): T {
            if (!text.startsWith(word, position)) {
                throw ResponseParseException("expected '$word' at offset $position")
            }
            position += word.length
            return value
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                position++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                map[key] = readValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> position++
                    '}' -> {
                        position++
                        return map
                    }
                    else -> unexpected(peek())
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                position++
                return list
            }
            while (true) {
                list += readValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> position++
                    ']' -> {
                        position++
                        return list
                    }
                    else -> unexpected(peek())
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                if (position >= text.length) throw ResponseParseException("unterminated string")
                when (val char = text[position++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (position >= text.length) throw ResponseParseException("unterminated escape")
                        when (val escape = text[position++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (position + 4 > text.length) {
                                    throw ResponseParseException("truncated \\u escape at offset $position")
                                }
                                val hex = text.substring(position, position + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw ResponseParseException("bad \\u escape '$hex' at offset $position")
                                out.append(code.toChar())
                                position += 4
                            }
                            else -> out.append(escape)
                        }
                    }
                    else -> out.append(char)
                }
            }
        }

        private fun readNumber(): Double {
            val start = position
            if (position < text.length && text[position] == '-') position++
            while (position < text.length) {
                val char = text[position]
                if (char == '.' || char == 'e' || char == 'E' || char == '+' || char == '-' || char.isDigit()) {
                    position++
                } else {
                    break
                }
            }
            val token = text.substring(start, position)
            return token.toDoubleOrNull()
                ?: throw ResponseParseException("bad number '$token' at offset $start")
        }
    }
}
