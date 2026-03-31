package ru.arklual.protocol

import ru.arklual.BusinessLogicException
import ru.arklual.ExceptionCode

object WireFormat {

    fun encode(fields: Map<String, Any?>): String {
        val sb = StringBuilder()
        appendObject(sb, fields)
        return sb.toString()
    }

    private fun appendObject(sb: StringBuilder, map: Map<*, *>) {
        sb.append('{')
        var first = true
        for ((key, value) in map) {
            if (!first) sb.append(',')
            first = false
            appendString(sb, key.toString())
            sb.append(':')
            appendValue(sb, value)
        }
        sb.append('}')
    }

    private fun appendValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> appendString(sb, value)
            is Int -> sb.append(value)
            is Long -> sb.append(value)
            is Double -> sb.append(value)
            is Number -> sb.append(value)
            is Boolean -> sb.append(value)
            is List<*> -> {
                sb.append('[')
                value.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    appendValue(sb, item)
                }
                sb.append(']')
            }
            is Map<*, *> -> appendObject(sb, value)
            else -> appendString(sb, value.toString())
        }
    }

    private fun appendString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (c.code < 0x20) {
                        sb.append("\\u%04x".format(c.code))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
    }

    fun decode(rawLine: String): Map<String, Any?> {
        val line = rawLine.trim()
        if (line.isEmpty()) {
            throw BusinessLogicException.of(ExceptionCode.PROTOCOL_ERROR, "empty frame")
        }
        return Parser(line).readObject()
    }

    fun getString(msg: Map<String, Any?>, key: String): String? = msg[key]?.toString()

    fun requireString(msg: Map<String, Any?>, key: String): String =
        msg[key]?.toString()
            ?: throw BusinessLogicException.of(ExceptionCode.PROTOCOL_ERROR, "missing field: $key")

    fun getInt(msg: Map<String, Any?>, key: String): Int? {
        val v = msg[key] ?: return null
        return when (v) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull()
            else -> null
        }
    }

    fun requireInt(msg: Map<String, Any?>, key: String): Int =
        getInt(msg, key)
            ?: throw BusinessLogicException.of(ExceptionCode.PROTOCOL_ERROR, "missing or non-integer field: $key")

    fun getLong(msg: Map<String, Any?>, key: String): Long? {
        val v = msg[key] ?: return null
        return when (v) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull()
            else -> null
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun getObject(msg: Map<String, Any?>, key: String): Map<String, Any?>? {
        val raw = msg[key] ?: return null
        return raw as? Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    fun getStringList(msg: Map<String, Any?>, key: String): List<String> {
        val raw = msg[key] ?: return emptyList()
        val list = raw as? List<*> ?: return emptyList()
        return list.map { it.toString() }
    }

    @Suppress("UNCHECKED_CAST")
    fun getNodesList(msg: Map<String, Any?>): List<Map<String, Any?>> {
        val raw = msg["nodes"] ?: return emptyList()
        return (raw as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
    }

    private class Parser(private val input: String) {
        private var pos = 0

        fun readObject(): LinkedHashMap<String, Any?> {
            skipWs()
            expect('{')
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (peek() == '}') { pos++; return map }
            while (true) {
                skipWs()
                val key = readString()
                skipWs()
                expect(':')
                skipWs()
                map[key] = readValue()
                skipWs()
                when {
                    peek() == ',' -> pos++
                    peek() == '}' -> { pos++; return map }
                    else -> parseError("expected ',' or '}'")
                }
            }
        }

        private fun readValue(): Any? {
            skipWs()
            return when (peek()) {
                '"' -> readString()
                '{' -> readObject()
                '[' -> readArray()
                'n' -> readLiteral("null", null)
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                '-', in '0'..'9' -> readNumber()
                else -> parseError("unexpected char '${peek()}'")
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val c = input[pos++]
                if (c == '"') {
                    return sb.toString()
                }
                if (c == '\\') {
                    if (pos >= input.length) {
                        parseError("unexpected end of escape")
                    }
                    when (val esc = input[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > input.length) {
                                parseError("incomplete unicode escape")
                            }
                            val hex = input.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> {
                            sb.append('\\')
                            sb.append(esc)
                        }
                    }
                } else {
                    sb.append(c)
                }
            }
            parseError("unterminated string")
        }

        private fun readNumber(): Any {
            val start = pos
            if (peek() == '-') pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
            val hasDecimal = pos < input.length && input[pos] == '.'
            if (hasDecimal) {
                pos++
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
                pos++
                if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            val raw = input.substring(start, pos)
            return if (hasDecimal) raw.toDouble() else raw.toLong()
        }

        private fun readArray(): List<Any?> {
            expect('[')
            val list = mutableListOf<Any?>()
            skipWs()
            if (peek() == ']') { pos++; return list }
            while (true) {
                skipWs()
                list += readValue()
                skipWs()
                when {
                    peek() == ',' -> pos++
                    peek() == ']' -> { pos++; return list }
                    else -> parseError("expected ',' or ']'")
                }
            }
        }

        private fun readLiteral(expected: String, result: Any?): Any? {
            for (ch in expected) {
                if (pos >= input.length || input[pos] != ch) {
                    parseError("expected '$expected'")
                }
                pos++
            }
            return result
        }

        private fun skipWs() {
            while (pos < input.length && input[pos] in " \t\r\n") pos++
        }

        private fun peek(): Char {
            if (pos >= input.length) {
                parseError("unexpected end of input")
            }
            return input[pos]
        }

        private fun expect(c: Char) {
            if (peek() != c) {
                parseError("expected '$c' but got '${peek()}'")
            }
            pos++
        }

        private fun parseError(msg: String): Nothing {
            throw BusinessLogicException.of(
                ExceptionCode.PROTOCOL_ERROR,
                "$msg at pos $pos in: ${input.take(200)}",
            )
        }
    }
}
