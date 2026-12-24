package com.mindful.app.data.recording.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StrictJsonTest {

    @Test
    fun `parses values with exact types, order and escapes`() {
        val v = StrictJson.parse("""{"a": [1, -0, 2.5, 1e3, true, false, null], "s": "x\"\\\/\n\u00e9\ud83d\ude00", "o": {}}""")
        val m = v as Map<*, *>
        assertEquals(listOf("a", "s", "o"), m.keys.toList())
        assertEquals(listOf(1L, 0L, 2.5, 1000.0, true, false, null), m["a"])
        assertEquals("x\"\\/\n\u00e9\uD83D\uDE00", m["s"])
        assertEquals(emptyMap<String, Any?>(), m["o"])
        assertEquals(Long.MAX_VALUE, StrictJson.parse(Long.MAX_VALUE.toString()))
    }

    @Test
    fun `writer output parses back to the same values`() {
        val sb = StringBuilder()
        JsonWriter(sb).beginObject()
            .name("t\"ab\u0001").value("line\nnext")
            .name("n").value(-8_388_608L)
            .name("d").value(124.67082294264339)
            .name("x").nullValue()
            .name("arr").beginArray(inline = true).value(1L).value(2L).endArray()
            .name("objs").beginArray().beginObject().name("k").value(true).endObject().endArray()
            .endObject()
        val m = StrictJson.parse(sb.toString()) as Map<*, *>
        assertEquals("line\nnext", m["t\"ab\u0001"])
        assertEquals(-8_388_608L, m["n"])
        assertEquals(124.67082294264339, m["d"])
        assertEquals(listOf(1L, 2L), m["arr"])
        assertEquals(listOf(mapOf("k" to true)), m["objs"])
    }

    @Test
    fun `anything ambiguous or invalid is refused`() {
        val bad = listOf(
            """{"a": 1, "a": 2}""" to "duplicate key",
            """[1, 2,]""" to "unexpected character",
            """[01]""" to "leading zero",
            """[NaN]""" to "unexpected character",
            """[Infinity]""" to "unexpected character",
            """[1e400]""" to "out of range",
            """[99999999999999999999]""" to "outside 64 bits",
            """{"a": 1} x""" to "after the JSON value",
            "[\"tab\there\"]" to "control character",
            """["\ud800"]""" to "lone high surrogate",
            """["\udc00"]""" to "lone low surrogate",
            """["\x"]""" to "invalid escape",
            """{a: 1}""" to "expected an object key",
            """[1""" to "unterminated array",
            "[".repeat(70) + "]".repeat(70) to "nesting deeper",
            "" to "unexpected end"
        )
        for ((text, expected) in bad) {
            try {
                StrictJson.parse(text)
                fail("accepted: $text")
            } catch (e: JsonSyntaxException) {
                assertTrue("for $text expected '$expected', got '${e.message}'", e.message!!.contains(expected))
            }
        }
        for ((bytes, expected) in listOf(
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), '1'.code.toByte()) to "byte-order mark",
            byteArrayOf('"'.code.toByte(), 0xC3.toByte(), '"'.code.toByte()) to "UTF-8"
        )) {
            try {
                StrictJson.parse(bytes)
                fail("accepted bytes")
            } catch (e: JsonSyntaxException) {
                assertTrue(e.message!!, e.message!!.contains(expected))
            }
        }
    }
}
