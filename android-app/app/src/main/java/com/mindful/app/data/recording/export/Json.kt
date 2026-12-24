package com.mindful.app.data.recording.export

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Streaming JSON writer for exports. Containers are indented one item per line;
 * arrays opened with `inline = true` (sample data) are written on one line.
 * Numbers are written exactly: integers as digits, doubles in their shortest
 * round-trip form. Non-finite doubles are refused.
 */
class JsonWriter(private val out: Appendable) {
    private val hasItems = ArrayList<Boolean>()
    private val inline = ArrayList<Boolean>()
    private var afterName = false

    fun beginObject(): JsonWriter = open('{', false)

    fun endObject(): JsonWriter = close('}')

    fun beginArray(inline: Boolean = false): JsonWriter = open('[', inline)

    fun endArray(): JsonWriter = close(']')

    fun name(name: String): JsonWriter {
        separator()
        string(name)
        out.append(": ")
        afterName = true
        return this
    }

    fun value(v: String?): JsonWriter = scalar { if (v == null) out.append("null") else string(v) }

    fun value(v: Long): JsonWriter = scalar { out.append(v.toString()) }

    fun value(v: Int): JsonWriter = value(v.toLong())

    fun value(v: Long?): JsonWriter = if (v == null) nullValue() else value(v)

    fun value(v: Boolean): JsonWriter = scalar { out.append(if (v) "true" else "false") }

    fun value(v: Double?): JsonWriter = scalar {
        if (v == null) {
            out.append("null")
        } else {
            require(v.isFinite()) { "JSON cannot carry $v" }
            out.append(v.toString())
        }
    }

    fun nullValue(): JsonWriter = scalar { out.append("null") }

    private inline fun scalar(write: () -> Unit): JsonWriter {
        separator()
        write()
        return this
    }

    private fun open(c: Char, inlineItems: Boolean): JsonWriter {
        separator()
        out.append(c)
        hasItems += false
        inline += inlineItems
        return this
    }

    private fun close(c: Char): JsonWriter {
        val had = hasItems.removeAt(hasItems.size - 1)
        val wasInline = inline.removeAt(inline.size - 1)
        if (had && !wasInline) newline()
        out.append(c)
        return this
    }

    private fun separator() {
        if (afterName) {
            afterName = false
            return
        }
        if (hasItems.isEmpty()) return
        if (hasItems.last()) out.append(',')
        hasItems[hasItems.size - 1] = true
        if (!inline.last()) newline()
    }

    private fun newline() {
        out.append('\n')
        repeat(hasItems.size) { out.append("  ") }
    }

    private fun string(s: String) {
        out.append('"')
        for (ch in s) {
            when {
                ch == '"' -> out.append("\\\"")
                ch == '\\' -> out.append("\\\\")
                ch == '\n' -> out.append("\\n")
                ch == '\r' -> out.append("\\r")
                ch == '\t' -> out.append("\\t")
                ch < ' ' -> out.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", ch.code))
                else -> out.append(ch)
            }
        }
        out.append('"')
    }
}

/** The input is not valid JSON, or is JSON that could be read in more than one way. */
class JsonSyntaxException(message: String) : IOException(message)

/**
 * RFC 8259 parser that refuses anything ambiguous: invalid UTF-8, a byte-order
 * mark, duplicate object keys, data after the value, NaN or Infinity, leading
 * zeros, integers outside 64 bits and lone surrogates.
 *
 * Objects become [Map]s (in file order), arrays [List]s, integers [Long], other
 * numbers [Double], plus [String], [Boolean] and null.
 */
object StrictJson {
    private const val MAX_DEPTH = 64

    fun parse(bytes: ByteArray): Any? {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw JsonSyntaxException("not valid UTF-8")
        }
        if (text.startsWith('\uFEFF')) throw JsonSyntaxException("byte-order mark is not allowed")
        return parse(text)
    }

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i != text.length) p.fail("unexpected data after the JSON value")
        return v
    }

    private class Parser(val s: String) {
        var i = 0

        fun fail(msg: String): Nothing = throw JsonSyntaxException("$msg at character $i")

        fun ws() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nesting deeper than $MAX_DEPTH")
            if (i >= s.length) fail("unexpected end of input")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected character '$c'")
            }
        }

        fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail("invalid literal")
            i += word.length
            return v
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') {
                i++
                return m
            }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected an object key")
                val k = str()
                if (m.containsKey(k)) fail("duplicate key \"$k\"")
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                ws()
                m[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unterminated object")
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return m
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        fun arr(depth: Int): List<Any?> {
            i++
            val l = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') {
                i++
                return l
            }
            while (true) {
                ws()
                l += value(depth + 1)
                ws()
                if (i >= s.length) fail("unterminated array")
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return l
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        fun str(): String {
            i++
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val u = hex4()
                                if (u in 0xD800..0xDBFF) {
                                    if (!s.startsWith("\\u", i)) fail("lone high surrogate")
                                    i += 2
                                    val low = hex4()
                                    if (low !in 0xDC00..0xDFFF) fail("invalid low surrogate")
                                    sb.append(u.toChar()).append(low.toChar())
                                } else {
                                    if (u in 0xDC00..0xDFFF) fail("lone low surrogate")
                                    sb.append(u.toChar())
                                }
                            }
                            else -> fail("invalid escape \\$e")
                        }
                    }
                    c < ' ' -> fail("unescaped control character in string")
                    c.isHighSurrogate() -> {
                        if (i >= s.length || !s[i].isLowSurrogate()) fail("lone high surrogate")
                        sb.append(c).append(s[i++])
                    }
                    c.isLowSurrogate() -> fail("lone low surrogate")
                    else -> sb.append(c)
                }
            }
        }

        fun hex4(): Int {
            if (i + 4 > s.length) fail("short \\u escape")
            val v = s.substring(i, i + 4).toIntOrNull(16) ?: fail("bad \\u escape")
            if (s.substring(i, i + 4).any { it == '+' || it == '-' }) fail("bad \\u escape")
            i += 4
            return v
        }

        fun num(): Any {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length) fail("bad number")
            if (s[i] == '0') {
                i++
                if (i < s.length && s[i] in '0'..'9') fail("leading zero")
            } else if (s[i] in '1'..'9') {
                while (i < s.length && s[i] in '0'..'9') i++
            } else {
                fail("bad number")
            }
            var integer = true
            if (i < s.length && s[i] == '.') {
                integer = false
                i++
                if (i >= s.length || s[i] !in '0'..'9') fail("bad fraction")
                while (i < s.length && s[i] in '0'..'9') i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                integer = false
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || s[i] !in '0'..'9') fail("bad exponent")
                while (i < s.length && s[i] in '0'..'9') i++
            }
            val text = s.substring(start, i)
            if (integer) return text.toLongOrNull() ?: fail("integer outside 64 bits")
            val d = text.toDouble()
            if (!d.isFinite()) fail("number out of range")
            return d
        }
    }
}
