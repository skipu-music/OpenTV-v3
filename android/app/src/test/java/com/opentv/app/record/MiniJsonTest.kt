package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MiniJsonTest {
    @Test
    fun readsObjectsArraysAndNumbers() {
        val m = MiniJson.parse(""" {"id":"ab","n":12,"big":1797041700000,"f":1.5,"ok":true,"no":false,"nil":null,"list":[1,"x",{"a":[]}]} """) as Map<*, *>
        assertEquals("ab", m.jsonString("id"))
        assertEquals(12L, m.jsonLong("n"))
        assertEquals(1_797_041_700_000L, m.jsonLong("big"))
        assertEquals(1L, m.jsonLong("f")) // a fraction is cut, never an exception
        assertEquals(true, m.jsonBool("ok"))
        assertEquals(false, m.jsonBool("no"))
        assertNull(m.jsonString("nil"))
        assertNull(m.jsonString("missing"))
        assertNull(m.jsonLong("id")) // wrong type -> null
        val list = m["list"] as List<*>
        assertEquals(3, list.size)
        assertEquals(1L, list[0])
        assertEquals("x", list[1])
    }

    @Test
    fun stringsKeepEscapesAndAnyLanguage() {
        val text = "এটিএন বাংলা \"News\" \\ / \n\t ü 😀"
        val json = MiniJson.write(mapOf("name" to text))
        assertEquals(text, (MiniJson.parse(json) as Map<*, *>)["name"])
        assertEquals("a\u00e9\u09ac", MiniJson.parse("\"a\\u00e9\\u09ac\""))
        assertEquals("line\nbreak", MiniJson.parse("\"line\\nbreak\""))
    }

    @Test
    fun writesWhatItReads() {
        val value = linkedMapOf<String, Any?>("a" to 1, "b" to listOf("x", null, true), "c" to linkedMapOf("d" to 2.5), "e" to null)
        assertEquals("""{"a":1,"b":["x",null,true],"c":{"d":2.5},"e":null}""", MiniJson.write(value))
        assertEquals(MiniJson.write(value), MiniJson.write(MiniJson.parse(MiniJson.write(value))))
        assertEquals("\"\\u0001\"", MiniJson.write("\u0001"))
        assertEquals("null", MiniJson.write(Double.NaN))
    }

    @Test
    fun badInputIsReportedNotCrashed() {
        for (bad in listOf("", "{", "{\"a\"}", "[1,]", "{\"a\":1,}", "tru", "\"abc", "{\"a\":1} x", "\"\\q\"", "\"\\u12\"", "-", "<html>")) {
            try {
                MiniJson.parse(bad)
                fail("should not parse: $bad")
            } catch (e: MiniJson.ParseException) {
                assertTrue(e.message!!.isNotEmpty())
            }
        }
    }

    @Test
    fun deepNestingIsRefused() {
        val deep = "[".repeat(200) + "]".repeat(200)
        try {
            MiniJson.parse(deep)
            fail("too deep")
        } catch (e: MiniJson.ParseException) {
            // fine
        }
    }
}
